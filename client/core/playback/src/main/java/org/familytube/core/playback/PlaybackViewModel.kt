package org.familytube.core.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.familytube.core.model.Video

@HiltViewModel
class PlaybackViewModel @Inject constructor(private val coordinator: PlaybackCoordinator) : ViewModel() {
    val state = coordinator.state
    val player = coordinator.player
    val nextState = coordinator.nextState
    val preloadedMediaIds = coordinator.preloadedMediaIds
    private var positionJob: Job? = null

    fun play(video: Video, loop: Boolean = false, startAtMs: Long = 0) {
        coordinator.play(video, loop, startAtMs)
        startPositionUpdates()
    }

    fun resume() {
        coordinator.resume()
        startPositionUpdates()
    }

    fun pause() = coordinator.pause()
    fun seekTo(positionMs: Long) = coordinator.seekTo(positionMs)
    fun setNextCandidates(video: Video, candidates: List<Video>) = coordinator.setNextCandidates(video, candidates)
    fun playNext() { coordinator.playNext(); startPositionUpdates() }
    fun cancelNext() = coordinator.cancelNext()
    fun setPreloadFeed(feed: List<PreloadItem>, index: Int) = coordinator.setPreloadFeed(feed, index)
    fun clearPreloads() = coordinator.clearPreloads()

    fun stop() {
        positionJob?.cancel()
        coordinator.stop()
    }

    fun onBackground() {
        positionJob?.cancel()
        coordinator.releaseForBackground()
    }

    private fun startPositionUpdates() {
        positionJob?.cancel()
        positionJob = viewModelScope.launch {
            while (true) {
                coordinator.samplePosition()
                delay(250)
            }
        }
    }

    override fun onCleared() {
        coordinator.release()
    }
}
