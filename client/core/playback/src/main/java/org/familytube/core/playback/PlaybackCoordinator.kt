package org.familytube.core.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.session.MediaSession
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.familytube.core.model.Video
import org.familytube.core.model.WatchSnapshot
import java.util.UUID
import kotlinx.coroutines.*

enum class PlaybackPhase { IDLE, PREPARING, BUFFERING, PAUSED, PLAYING, ENDED, FAILED }

data class PlaybackState(
    val video: Video? = null,
    val phase: PlaybackPhase = PlaybackPhase.IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val firstFrameMs: Long? = null,
    val error: String? = null,
    /** The selection started from a source the preload manager had already prepared. */
    val preloaded: Boolean = false,
)

/** One entry of a swipe feed (Shorts); [startAtMs] must match what [PlaybackCoordinator.play] is given. */
data class PreloadItem(val video: Video, val startAtMs: Long = 0)

/** The same video and start always map to an equal MediaItem, so a preloaded source can be found again. */
internal fun mediaItemFor(video: Video, clipStartMs: Long): MediaItem {
    val item = MediaItem.Builder().setMediaId("${video.libraryId}/${video.id}").setUri(video.streamUrl)
    if (clipStartMs > 0) item.setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clipStartMs).build())
    return item.build()
}

/**
 * Feed preloading around the current index: neighbours are registered with the preload manager, and the
 * next two and the previous one have their first seconds buffered so a swipe starts without network wait.
 */
internal object FeedPreloadPolicy {
    const val BUFFER_MS = 3_000L
    fun window(current: Int, size: Int): List<Int> = (current - 1..current + 3).filter { it in 0 until size }
    /** Milliseconds to buffer for the item at [offset] from the current one; 0 prepares only; null nothing. */
    fun bufferMs(offset: Int): Long? = when (offset) { -1, 1, 2 -> BUFFER_MS; 3 -> 0; else -> null }
}

/** Main-thread owner of the only player, preload manager and MediaSession in an app session. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackCoordinator @Inject constructor(@ApplicationContext private val context: Context,
    private val persistence: PlaybackPersistence) {
    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
    private val mutablePlayer = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = mutablePlayer.asStateFlow()
    private var exoPlayer: ExoPlayer? = null
    private var session: MediaSession? = null
    private var selection = 0L
    private var startedAtMs = 0L
    private var watchSession: WatchSession? = null
    private var lastSavedMs = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nextVideo = NextVideoController(scope, ::play)
    val nextState = nextVideo.state
    private var selectionJob: Job? = null
    private var switching = false
    /** Per selection: Shorts repeat the current item; ordinary watch playback ends and may advance. */
    private var looping = false
    /**
     * Per selection: the player sees a clip starting here, so loops restart at it too. Positions in
     * [state], [seekTo] and saved progress stay in whole-file time.
     */
    private var clipStartMs = 0L
    /** Built with the player from one builder, so preloaded sources are compatible; released before it. */
    private var preloadManager: DefaultPreloadManager? = null
    private var preloadFeed: List<PreloadItem> = emptyList()
    @Volatile private var preloadIndex = -1
    private val registered = mutableMapOf<MediaItem, Int>()
    private var preloadDirty = false
    private var currentItem: MediaItem? = null
    private val mutablePreloadedIds = MutableStateFlow<Set<String>>(emptySet())
    /** Media IDs whose preload completed and are still registered. */
    val preloadedMediaIds: StateFlow<Set<String>> = mutablePreloadedIds.asStateFlow()

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val builder = DefaultPreloadManager.Builder(context,
            TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> { index ->
                when (val ms = FeedPreloadPolicy.bufferMs(index - preloadIndex)) {
                    null -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
                    0L ->DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED
                    else -> DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(ms)
                }
            })
        val created = builder.buildExoPlayer(ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true))
        preloadManager = builder.build().also { manager ->
            manager.addListener(object : PreloadManagerListener {
                override fun onCompleted(mediaItem: MediaItem) {
                    if (preloadManager === manager && mediaItem in registered) mutablePreloadedIds.value += mediaItem.mediaId
                }
                override fun onError(error: PreloadException) {
                    Log.w("FamilyTubePlayback", "Preload failed; the item will load on selection", error)
                }
            })
        }
        preloadDirty = true
        created.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!switching) { updatePhase(); persistProgress() }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!switching) {
                    watchSession?.sample(SystemClock.elapsedRealtime())
                    watchSession?.playing = isPlaying
                    updatePhase()
                    persistProgress()
                }
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo, reason: Int) {
                if (!switching && reason == Player.DISCONTINUITY_REASON_SEEK) { samplePosition(); persistProgress() }
            }
            override fun onPlayerError(error: PlaybackException) {
                mutableState.value = mutableState.value.copy(
                    phase = PlaybackPhase.FAILED,
                    error = error.localizedMessage ?: "This video could not be played",
                )
                nextVideo.updatePlayback(mutableState.value.video, false)
                Log.e("FamilyTubePlayback", "Playback failed for selected video", error)
                persistProgress()
            }
            override fun onRenderedFirstFrame() {
                val current = mutableState.value
                if (current.video != null && current.firstFrameMs == null && selection > 0) {
                    val elapsed = SystemClock.elapsedRealtime() - startedAtMs
                    mutableState.value = current.copy(firstFrameMs = elapsed)
                    Log.i("FamilyTubePlayback", "first_frame_ms=$elapsed video_id=${current.video.id} preloaded=${current.preloaded}")
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                for (group in tracks.groups) for (index in 0 until group.length) {
                    if (group.isTrackSelected(index)) {
                        val format = group.getTrackFormat(index)
                        Log.i("FamilyTubePlayback", "selected_track mime=${format.sampleMimeType} size=${format.width}x${format.height} codecs=${format.codecs}")
                    }
                }
            }
        })
        exoPlayer = created
        session = MediaSession.Builder(context, created).build()
        mutablePlayer.value = created
        return created
    }

    fun play(video: Video, loop: Boolean = false, startAtMs: Long = 0) {
        stop()
        looping = loop
        clipStartMs = startAtMs.coerceAtLeast(0)
        val token = ++selection
        startedAtMs = SystemClock.elapsedRealtime()
        mutableState.value = PlaybackState(video = video, phase = PlaybackPhase.PREPARING)
        nextVideo.updatePlayback(video, false)
        selectionJob = scope.launch {
            val position = persistence.position(video)
            if (token != selection) return@launch
            watchSession = WatchSession(UUID.randomUUID().toString(), SystemClock.elapsedRealtime())
            lastSavedMs = SystemClock.elapsedRealtime()
            startPlayer(video, position)
        }
    }

    private fun startPlayer(video: Video, positionMs: Long) {
        val player = ensurePlayer()
        switching = true
        try {
            val item = mediaItemFor(video, clipStartMs)
            val start = (positionMs - clipStartMs).coerceAtLeast(0)
            val preloaded = preloadManager?.getMediaSource(item)
            if (preloaded != null) player.setMediaSource(preloaded, start) else player.setMediaItem(item, start)
            currentItem = item
            mutableState.value = mutableState.value.copy(preloaded = preloaded != null)
            player.repeatMode = if (looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.prepare()
            player.play()
        } finally { switching = false }
        watchSession?.playing = player.isPlaying
        updatePhase()
    }

    fun resume() {
        nextVideo.cancel()
        val video = mutableState.value.video ?: return
        if (exoPlayer == null) {
            if (selectionJob?.isActive == true) return
            if (watchSession == null) { play(video, looping, clipStartMs); return }
            startPlayer(video, mutableState.value.positionMs)
            return
        }
        exoPlayer?.let { player ->
            if (player.playerError != null) {
                mutableState.value = mutableState.value.copy(error = null, phase = PlaybackPhase.PREPARING)
                player.prepare()
            }
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    fun pause() {
        nextVideo.cancel()
        exoPlayer?.pause()
        samplePosition()
    }

    fun seekTo(positionMs: Long) {
        nextVideo.cancel()
        exoPlayer?.seekTo((positionMs - clipStartMs).coerceAtLeast(0))
        samplePosition()
    }

    fun samplePosition() {
        watchSession?.sample(SystemClock.elapsedRealtime())
        val player = exoPlayer ?: return
        mutableState.value = mutableState.value.copy(
            positionMs = player.currentPosition.coerceAtLeast(0) + clipStartMs,
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.plus(clipStartMs) ?: 0,
        )
        if (player.isPlaying && SystemClock.elapsedRealtime() - lastSavedMs >= 5_000) persistProgress()
    }

    private fun persistProgress() {
        val video = mutableState.value.video ?: return
        val currentSession = watchSession ?: return
        val now = SystemClock.elapsedRealtime()
        currentSession.sample(now)
        val player = exoPlayer
        val position = player?.currentPosition?.coerceAtLeast(0)?.plus(clipStartMs) ?: mutableState.value.positionMs
        val duration = player?.duration?.takeIf { it > 0 && it != C.TIME_UNSET }?.plus(clipStartMs) ?: mutableState.value.durationMs
        persistence.save(WatchSnapshot(video.libraryId, video.id, currentSession.id,
            currentSession.nextSequence(), position, duration, currentSession.watchedMs, System.currentTimeMillis()))
        lastSavedMs = now
    }

    fun stop() {
        nextVideo.reset()
        samplePosition()
        persistProgress()
        selectionJob?.cancel()
        selectionJob = null
        selection++
        watchSession = null
        looping = false
        clipStartMs = 0
        currentItem = null
        switching = true
        try { exoPlayer?.stop(); exoPlayer?.clearMediaItems() } finally { switching = false }
        mutableState.value = PlaybackState()
    }

    /** A non-configuration background transition releases decoder/network resources. */
    fun releaseForBackground() {
        nextVideo.cancel()
        pause()
        persistProgress()
        selectionJob?.cancel()
        selectionJob = null
        selection++
        val previous = mutableState.value
        releasePreloads()
        session?.release()
        session = null
        exoPlayer?.release()
        exoPlayer = null
        mutablePlayer.value = null
        if (previous.video != null) mutableState.value = previous.copy(phase = PlaybackPhase.PAUSED)
    }

    fun release() {
        nextVideo.reset()
        samplePosition()
        persistProgress()
        scope.cancel()
        releasePreloads()
        session?.release()
        session = null
        exoPlayer?.release()
        exoPlayer = null
        mutablePlayer.value = null
    }

    private fun updatePhase() {
        val player = exoPlayer ?: return
        if (mutableState.value.video == null) return
        val phase = when {
            player.playerError != null -> PlaybackPhase.FAILED
            player.playbackState == Player.STATE_ENDED -> PlaybackPhase.ENDED
            player.playbackState == Player.STATE_BUFFERING -> PlaybackPhase.BUFFERING
            player.isPlaying -> PlaybackPhase.PLAYING
            player.playbackState == Player.STATE_READY -> PlaybackPhase.PAUSED
            else -> PlaybackPhase.PREPARING
        }
        mutableState.value = mutableState.value.copy(phase = phase)
        nextVideo.updatePlayback(mutableState.value.video, phase == PlaybackPhase.ENDED)
        samplePosition()
        // Playback first: speculative loading starts once the current selection is actually playing.
        if (phase == PlaybackPhase.PLAYING && preloadDirty) applyPreloads()
    }

    /** Keeps [feed] neighbours of [index] preloaded; the caller plays feed items with the same start. */
    fun setPreloadFeed(feed: List<PreloadItem>, index: Int) {
        preloadFeed = feed
        preloadIndex = index
        preloadDirty = true
        if (mutableState.value.phase == PlaybackPhase.PLAYING) applyPreloads()
    }

    fun clearPreloads() {
        preloadFeed = emptyList()
        preloadIndex = -1
        preloadDirty = false
        preloadManager?.reset()
        registered.clear()
        mutablePreloadedIds.value = emptySet()
    }

    private fun applyPreloads() {
        val manager = preloadManager ?: return
        preloadDirty = false
        val wanted = FeedPreloadPolicy.window(preloadIndex, preloadFeed.size)
            .associateBy { mediaItemFor(preloadFeed[it].video, preloadFeed[it].startAtMs) }
        // Never release the source the player is using; a reordered current item keeps its old rank.
        for ((item, index) in registered.toList()) {
            if (wanted[item] != index && item != currentItem) {
                manager.remove(item)
                registered.remove(item)
            }
        }
        for ((item, index) in wanted) if (item !in registered) {
            manager.add(item, index)
            registered[item] = index
        }
        mutablePreloadedIds.value = mutablePreloadedIds.value.filterTo(HashSet()) { id -> registered.keys.any { it.mediaId == id } }
        manager.setCurrentPlayingIndex(preloadIndex)
        manager.invalidate()
    }

    private fun releasePreloads() {
        preloadManager?.release()
        preloadManager = null
        registered.clear()
        mutablePreloadedIds.value = emptySet()
        preloadDirty = preloadFeed.isNotEmpty()
    }

    fun setNextCandidates(video: Video, candidates: List<Video>) = nextVideo.setCandidates(video, candidates)
    fun playNext() = nextVideo.playNext()
    fun cancelNext() = nextVideo.cancel()
}
