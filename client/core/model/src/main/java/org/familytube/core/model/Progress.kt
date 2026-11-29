package org.familytube.core.model

data class WatchSnapshot(
    val libraryId: String,
    val videoId: String,
    val sessionId: String,
    val sequence: Long,
    val positionMs: Long,
    val durationMs: Long,
    val watchedMs: Long,
    val updatedAtEpochMs: Long,
)

/** Implemented by data; playback never depends on Room, networking, or app modules. */
interface ProgressStore {
    suspend fun resumePositionMs(libraryId: String, videoId: String): Long
    suspend fun save(snapshot: WatchSnapshot)
}

/** Videos with a known duration below this are short: they appear in Shorts and always start from the beginning. */
const val SHORT_VIDEO_LIMIT_MS = 5 * 60_000L

/** Unknown (zero or negative) duration is never classified as short. */
fun isShortVideo(durationMs: Long): Boolean = durationMs in 1 until SHORT_VIDEO_LIMIT_MS

/** Shorts start, and loop, from here to skip intros. */
const val SHORTS_START_MS = 10_000L

/** Unknown or very short durations start at 0, so the offset never cuts most of a video or passes its end. */
fun shortsStartMs(durationMs: Long): Long = if (durationMs > 2 * SHORTS_START_MS) SHORTS_START_MS else 0

fun resumePositionMs(positionMs: Long, durationMs: Long): Long {
    val position = positionMs.coerceAtLeast(0)
    if (durationMs <= 0) return position
    if (isShortVideo(durationMs)) return 0
    val clamped = position.coerceAtMost(durationMs)
    return if (durationMs - clamped <= 10_000 || clamped.toDouble() / durationMs >= 0.95) 0 else clamped
}
