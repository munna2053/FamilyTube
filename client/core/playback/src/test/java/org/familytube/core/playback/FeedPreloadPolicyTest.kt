package org.familytube.core.playback

import org.junit.Assert.*
import org.junit.Test

class FeedPreloadPolicyTest {
    @Test fun windowIsBoundedAroundCurrentAndClippedToFeed() {
        assertEquals(listOf(4, 5, 6, 7, 8), FeedPreloadPolicy.window(5, 100))
        assertEquals(listOf(0, 1, 2, 3), FeedPreloadPolicy.window(0, 100))
        assertEquals(listOf(8, 9), FeedPreloadPolicy.window(9, 10))
        assertTrue(FeedPreloadPolicy.window(-1, 10).all { it in 0..2 })
    }

    @Test fun nextTwoAndPreviousAreBufferedFurtherOnlyPreparedCurrentAndRestNothing() {
        assertEquals(FeedPreloadPolicy.BUFFER_MS, FeedPreloadPolicy.bufferMs(1))
        assertEquals(FeedPreloadPolicy.BUFFER_MS, FeedPreloadPolicy.bufferMs(2))
        assertEquals(FeedPreloadPolicy.BUFFER_MS, FeedPreloadPolicy.bufferMs(-1))
        assertEquals(0L, FeedPreloadPolicy.bufferMs(3))
        assertNull(FeedPreloadPolicy.bufferMs(0))
        assertNull(FeedPreloadPolicy.bufferMs(4))
        assertNull(FeedPreloadPolicy.bufferMs(-2))
        // Every buffered or prepared offset is inside the registered window.
        val window = FeedPreloadPolicy.window(10, 100).map { it - 10 }
        assertTrue((-5..5).filter { FeedPreloadPolicy.bufferMs(it) != null }.all { it in window })
    }
}
