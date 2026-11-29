package org.familytube.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import coil3.compose.AsyncImage
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.familytube.core.data.secondsToMs
import org.familytube.core.designsystem.FamilyColors
import org.familytube.core.model.SHORTS_START_MS
import org.familytube.core.model.Video
import org.familytube.core.model.shortsStartMs
import org.familytube.core.playback.PlaybackPhase
import org.familytube.core.playback.PlaybackViewModel
import org.familytube.core.playback.PreloadItem

/** Video and poster are drawn at 120% of the fitted size; the page clips the overflow. */
internal const val SHORTS_ZOOM = 1.2f

/** Videos from Shorts-only folders are made for this format and are shown unzoomed. */
internal fun shortsZoom(video: Video) = if (video.shortsOnly) 1f else SHORTS_ZOOM

private val loadingPhases = setOf(PlaybackPhase.PREPARING, PlaybackPhase.BUFFERING)

/**
 * One looping video at a time, chosen by the settled page. Swiping changes the selection through the
 * shared coordinator; leaving the tab is handled by the caller, which stops playback.
 */
@Composable
internal fun PhoneShorts(shorts: List<Video>, loading: Boolean, pagerState: PagerState, playback: PlaybackViewModel,
    modifier: Modifier = Modifier) {
    var anchorId by rememberSaveable { mutableStateOf<String?>(null) }
    val preloadFeed = remember(shorts) { shorts.map { PreloadItem(it, shortsStartAt(it)) } }
    LaunchedEffect(shorts) {
        // A catalog refresh can reorder the feed: keep the video in view rather than its old index.
        anchorId?.let { id ->
            val index = shorts.indexOfFirst { it.id == id }
            if (index >= 0 && index != pagerState.currentPage) pagerState.scrollToPage(index)
        }
        snapshotFlow { pagerState.settledPage }.collect { page ->
            val video = shorts.getOrNull(page) ?: return@collect
            anchorId = video.id
            val current = playback.state.value.video
            // Recreation or returning from the background keeps the selection; only a new page starts playback.
            if (current?.id != video.id || current.libraryId != video.libraryId) playback.playShort(video)
            // Buffer the first seconds of the neighbouring shorts once this one plays.
            playback.setPreloadFeed(preloadFeed, page)
        }
    }
    Box(modifier.fillMaxSize().background(Color.Black).testTag("shorts")) {
        if (shorts.isEmpty()) {
            if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
            else Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                FamilyIcon(Glyph.SHORTS, Modifier.size(48.dp), FamilyColors.muted)
                Text("No short videos yet", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
                Text("Videos under five minutes from your library appear here.", color = FamilyColors.muted, textAlign = TextAlign.Center)
            }
        } else {
            val player by playback.player.collectAsState()
            // Adjacent pages are composed for their posters only; no player or decoder is created for them.
            VerticalPager(pagerState, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { shorts[it].id }) { page ->
                ShortPage(shorts[page], page == pagerState.settledPage, player, playback)
            }
        }
    }
}

@Composable
private fun ShortPage(video: Video, settled: Boolean, player: Player?, playback: PlaybackViewModel) {
    val selected by remember(playback, video.id, video.libraryId) {
        playback.state.map { state -> state.video.let { it?.id == video.id && it.libraryId == video.libraryId } }.distinctUntilChanged()
    }.collectAsState(false)
    val current = settled && selected
    val phase by remember(playback) { playback.state.map { it.phase }.distinctUntilChanged() }.collectAsState(PlaybackPhase.IDLE)
    val firstFrame by remember(playback) { playback.state.map { it.firstFrameMs }.distinctUntilChanged() }.collectAsState(null)
    val playing = current && (phase == PlaybackPhase.PLAYING || phase in loadingPhases)
    fun toggle() {
        val state = playback.state.value
        val selection = state.video
        when {
            selection?.id != video.id || selection.libraryId != video.libraryId -> playback.playShort(video)
            state.phase == PlaybackPhase.PLAYING || state.phase in loadingPhases -> playback.pause()
            else -> playback.resume()
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().background(Color.Black).testTag("short:${video.id}")
        .pointerInput(video.id, video.libraryId) { detectTapGestures(onTap = { toggle() }) }
        .semantics {
            contentDescription = "Short: ${video.title}"
            stateDescription = when {
                !current -> "Not playing"
                phase == PlaybackPhase.FAILED -> "Playback failed"
                phase in loadingPhases -> "Loading"
                phase == PlaybackPhase.PLAYING -> "Playing"
                else -> "Paused"
            }
            onClick(label = if (playing) "Pause" else "Play") { toggle(); true }
        }) {
        Box(Modifier.fillMaxSize().zoomed(shortsZoom(video))) {
            val showVideo = current && player != null
            if (showVideo) ShortSurface(player)
            if (!showVideo || firstFrame == null) AsyncImage(model = video.thumbnailUrl, contentDescription = null,
                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        if (current) when {
            phase == PlaybackPhase.FAILED -> Text("This video could not be played. Tap to retry.",
                Modifier.align(Alignment.Center).padding(32.dp).testTag("short-error"), color = Color.White, textAlign = TextAlign.Center)
            phase in loadingPhases -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(40.dp), color = Color.White)
            phase != PlaybackPhase.PLAYING -> Box(Modifier.align(Alignment.Center).size(72.dp)
                .background(Color.Black.copy(alpha = .45f), CircleShape), contentAlignment = Alignment.Center) {
                FamilyIcon(Glyph.PLAY, Modifier.size(36.dp), Color.White)
            }
        }
        Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .75f))))
            .padding(start = 16.dp, end = 16.dp, top = 32.dp)) {
            Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Color.White,
                style = MaterialTheme.typography.titleMedium)
            Text(video.category.ifBlank { "Family video" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            if (current) ShortProgress(playback) else Spacer(Modifier.height(3.dp))
        }
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun ShortSurface(player: Player) {
    // TextureView follows Compose clipping and page movement, unlike SurfaceView.
    ContentFrame(player = player, modifier = Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
}

/** Position ticks recompose only this bar, not the page or pager. */
@Composable
private fun ShortProgress(playback: PlaybackViewModel) {
    val fraction by remember(playback) {
        playback.state.map { if (it.durationMs > 0) (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) else 0f }
            .distinctUntilChanged()
    }.collectAsState(0f)
    Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = .3f)).testTag("short-progress")) {
        Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(FamilyColors.accent))
    }
}

/** Shorts loop and start at [SHORTS_START_MS] when the catalog duration allows it. */
private fun shortsStartAt(video: Video) = shortsStartMs(secondsToMs(video.durationSeconds))

private fun PlaybackViewModel.playShort(video: Video) = play(video, loop = true, startAtMs = shortsStartAt(video))

/** Lays the content out at [zoom] times the available size, centred; the caller clips what overflows. */
private fun Modifier.zoomed(zoom: Float) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val placeable = measurable.measure(Constraints.fixed((width * zoom).roundToInt(), (height * zoom).roundToInt()))
    layout(width, height) { placeable.place((width - placeable.width) / 2, (height - placeable.height) / 2) }
}
