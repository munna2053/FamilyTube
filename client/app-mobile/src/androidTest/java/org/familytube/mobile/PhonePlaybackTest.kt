package org.familytube.mobile

import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.familytube.core.data.CatalogViewModel
import org.familytube.core.data.shortsFeed
import org.familytube.core.model.SHORT_VIDEO_LIMIT_MS
import org.familytube.core.playback.PlaybackPhase
import org.familytube.core.playback.PlaybackViewModel
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Supply fixtureServer only for an isolated emulator fixture, never a live library. */
class PhonePlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun nextCountdownCancellationManualSelectionAndBackgroundUseTheSamePlayer() {
        val origin = InstrumentationRegistry.getArguments().getString("fixtureServer")
        assumeTrue("Supply an isolated fixtureServer", origin != null)
        val previous = runBlocking { compose.activity.settings.serverUrl.first() }
        lateinit var playback: PlaybackViewModel
        lateinit var catalog: CatalogViewModel
        try {
            runBlocking { compose.activity.settings.saveServerUrl(checkNotNull(origin)) }
            compose.runOnIdle {
                playback = ViewModelProvider(compose.activity)[PlaybackViewModel::class.java]
                catalog = ViewModelProvider(compose.activity)[CatalogViewModel::class.java]
            }
            compose.waitUntil(15_000) { catalog.state.value.allVideos.size >= 3 }
            val first = catalog.state.value.allVideos.first()
            // Enter watch through the catalog so automatic selections must also update the route.
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("catalog").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()
            }
            if (compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Open library").performClick()
            compose.onNodeWithText("Library", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("catalog").performScrollToNode(hasTestTag("video:${first.id}"))
            compose.onNodeWithTag("video:${first.id}").performClick()
            compose.waitUntil(20_000) { playback.state.value.phase == PlaybackPhase.PLAYING && playback.nextState.value.video != null }
            val player = playback.player.value!!
            val nextId = playback.nextState.value.video!!.id
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs) }
            compose.waitUntil(10_000) { playback.nextState.value.secondsRemaining != null }
            compose.onNodeWithTag("next-countdown").assertIsDisplayed()
            compose.onNodeWithTag("cancel-next").performClick()
            val cancelledAt = android.os.SystemClock.elapsedRealtime()
            compose.waitUntil(7_000) { android.os.SystemClock.elapsedRealtime() - cancelledAt >= 5_500 }
            compose.runOnIdle { assertEquals(first.id, playback.state.value.video!!.id) }
            compose.onNodeWithContentDescription("Next video").performClick()
            compose.waitUntil(20_000) { playback.state.value.video?.id == nextId && playback.state.value.phase == PlaybackPhase.PLAYING && playback.nextState.value.video != null }
            compose.runOnIdle { assertSame(player, playback.player.value) }
            val automatic = playback.nextState.value.video!!
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs) }
            compose.waitUntil(10_000) { playback.nextState.value.secondsRemaining != null }
            compose.onNodeWithContentDescription("Fullscreen").performClick()
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            compose.runOnIdle { assertSame(player, playback.player.value) }
            compose.waitUntil(15_000) { playback.state.value.video?.id == automatic.id && playback.state.value.phase == PlaybackPhase.PLAYING }
            compose.onNodeWithContentDescription("Video player").performSemanticsAction(SemanticsActions.OnClick) { it() }
            compose.onNodeWithText(automatic.title).assertExists()
            compose.runOnIdle { assertSame(player, playback.player.value) }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
            compose.waitUntil(5_000) { playback.nextState.value.video != null }
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs) }
            compose.waitUntil(10_000) { playback.nextState.value.secondsRemaining != null }
            val manual = catalog.state.value.allVideos.first { it.id != automatic.id && it.id != playback.nextState.value.video!!.id }
            compose.runOnIdle { playback.play(manual) }
            compose.waitUntil(20_000) { playback.state.value.phase == PlaybackPhase.PLAYING }
            val selectedAt = android.os.SystemClock.elapsedRealtime()
            compose.waitUntil(7_000) { android.os.SystemClock.elapsedRealtime() - selectedAt >= 5_500 }
            compose.runOnIdle { assertEquals(manual.id, playback.state.value.video!!.id) }
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs) }
            compose.waitUntil(10_000) { playback.nextState.value.secondsRemaining != null }
            compose.runOnIdle { playback.onBackground() }
            val backgroundAt = android.os.SystemClock.elapsedRealtime()
            compose.waitUntil(7_000) { android.os.SystemClock.elapsedRealtime() - backgroundAt >= 5_500 }
            compose.runOnIdle {
                assertEquals(manual.id, playback.state.value.video!!.id)
                assertNull(playback.player.value)
                assertNull(playback.nextState.value.secondsRemaining)
            }
        } finally {
            compose.runOnIdle { ViewModelProvider(compose.activity)[PlaybackViewModel::class.java].stop() }
            if (previous.isNotBlank()) runBlocking { compose.activity.settings.saveServerUrl(previous) }
        }
    }

    @Test fun fullscreenRetainsPlayerBackStopsAndSelectionResumes() {
        val origin = InstrumentationRegistry.getArguments().getString("fixtureServer")
        assumeTrue("Pass fixtureServer to run the real playback journey", origin != null)
        val previous = runBlocking { compose.activity.settings.serverUrl.first() }
        try {
            runBlocking { compose.activity.settings.saveServerUrl(checkNotNull(origin)) }
            lateinit var catalog: CatalogViewModel
            compose.runOnIdle { catalog = ViewModelProvider(compose.activity)[CatalogViewModel::class.java] }
            // Close setup if this installation had no saved origin.
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("catalog").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()
            }
            if (compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Open library").performClick()
            compose.waitUntil(15_000) { catalog.state.value.videos.any { it.id == "story" } }
            compose.onNodeWithText("Library", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("catalog").performScrollToNode(hasTestTag("video:story"))
            compose.onNodeWithTag("video:story").performClick()
            lateinit var playback: PlaybackViewModel
            compose.runOnIdle { playback = ViewModelProvider(compose.activity)[PlaybackViewModel::class.java] }
            compose.waitUntil(20_000) { playback.state.value.phase == PlaybackPhase.PLAYING && playback.state.value.durationMs > 0 }
            compose.onNodeWithContentDescription("Video player").performSemanticsAction(SemanticsActions.OnClick) { it() }
            // Reveal through accessibility semantics, then pause and seek a known resume point.
            compose.onNodeWithContentDescription("Pause").performClick()
            compose.runOnIdle { playback.seekTo(42_000) }
            compose.waitUntil(5_000) { playback.state.value.positionMs in 41_000..43_000 }
            val player = playback.player.value!!
            var itemId = ""
            compose.runOnIdle { itemId = player.currentMediaItem!!.mediaId; playback.resume() }
            compose.waitUntil(5_000) { playback.state.value.phase == PlaybackPhase.PLAYING }
            compose.onNodeWithContentDescription("Video player").performSemanticsAction(SemanticsActions.OnClick) { it() }
            compose.onNodeWithContentDescription("Fullscreen").performClick()
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            compose.runOnIdle {
                assertSame(player, playback.player.value)
                assertEquals(itemId, player.currentMediaItem!!.mediaId)
                assertTrue(playback.state.value.positionMs in 41_000L..70_000L)
                assertEquals(PlaybackPhase.PLAYING, playback.state.value.phase)
            }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
            compose.runOnIdle { assertSame(player, playback.player.value); assertEquals(itemId, player.currentMediaItem!!.mediaId) }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) { playback.state.value.video == null }
            compose.runOnIdle { assertFalse(player.isPlaying); assertEquals(0, player.mediaItemCount) }
            compose.onNodeWithTag("video:story").assertIsDisplayed().performClick()
            compose.waitUntil(20_000) { playback.state.value.phase == PlaybackPhase.PLAYING }
            compose.runOnIdle { assertEquals("story", playback.state.value.video!!.id); assertTrue(playback.state.value.positionMs >= 41_000) }
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs) }
            compose.waitUntil(10_000) { playback.state.value.phase == PlaybackPhase.ENDED }
            compose.onNodeWithContentDescription("Replay").performClick()
            compose.waitUntil(10_000) { playback.state.value.phase == PlaybackPhase.PLAYING }
            compose.runOnIdle { assertTrue(playback.state.value.positionMs < 10_000) }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        } finally {
            compose.runOnIdle { ViewModelProvider(compose.activity)[PlaybackViewModel::class.java].stop() }
            if (previous.isNotBlank()) runBlocking { compose.activity.settings.saveServerUrl(previous) }
        }
    }

    /** Needs the fixture started with --short-sample (a clip under five minutes, id "short"). */
    @Test fun shortVideoStartsFromBeginningDespiteSavedProgress() {
        val origin = InstrumentationRegistry.getArguments().getString("fixtureServer")
        assumeTrue("Pass fixtureServer to run the real playback journey", origin != null)
        val previous = runBlocking { compose.activity.settings.serverUrl.first() }
        try {
            runBlocking { compose.activity.settings.saveServerUrl(checkNotNull(origin)) }
            lateinit var catalog: CatalogViewModel
            lateinit var playback: PlaybackViewModel
            compose.runOnIdle {
                catalog = ViewModelProvider(compose.activity)[CatalogViewModel::class.java]
                playback = ViewModelProvider(compose.activity)[PlaybackViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("catalog").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()
            }
            if (compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Open library").performClick()
            compose.waitUntil(15_000) { catalog.state.value.allVideos.isNotEmpty() }
            assumeTrue("Start the fixture with --short-sample", catalog.state.value.allVideos.any { it.id == "short" })
            compose.onNodeWithText("Library", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("catalog").performScrollToNode(hasTestTag("video:short"))
            compose.onNodeWithTag("video:short").performClick()
            compose.waitUntil(20_000) { playback.state.value.phase == PlaybackPhase.PLAYING && playback.state.value.durationMs > 0 }
            compose.runOnIdle { assertTrue(playback.state.value.durationMs < SHORT_VIDEO_LIMIT_MS) }
            // A mid-video position that the ordinary near-end rule would resume.
            compose.runOnIdle { playback.pause(); playback.seekTo(42_000) }
            compose.waitUntil(5_000) { playback.state.value.positionMs in 41_000..43_000 }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) { playback.state.value.video == null }
            // Progress is still saved; only the resume decision ignores it.
            compose.waitUntil(5_000) { catalog.state.value.progress["short"]?.positionMs?.let { it in 41_000L..43_000L } == true }
            compose.onNodeWithTag("video:short").assertIsDisplayed().assert(!hasText("Resume", substring = true))
            compose.onNodeWithTag("video:short").performClick()
            compose.waitUntil(20_000) {
                playback.state.value.video?.id == "short" && playback.state.value.phase == PlaybackPhase.PLAYING &&
                    playback.state.value.durationMs > 0
            }
            compose.runOnIdle {
                assertTrue(playback.state.value.positionMs < 10_000)
                assertTrue(playback.player.value!!.currentPosition < 10_000)
            }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        } finally {
            compose.runOnIdle { ViewModelProvider(compose.activity)[PlaybackViewModel::class.java].stop() }
            if (previous.isNotBlank()) runBlocking { compose.activity.settings.saveServerUrl(previous) }
        }
    }

    /** Needs the fixture started with --short-sample, which adds two clips under five minutes. */
    @Test fun shortsSwipeChangesVideoWithOnePlayerLoopsAndLeavingStops() {
        val origin = InstrumentationRegistry.getArguments().getString("fixtureServer")
        assumeTrue("Pass fixtureServer to run the real playback journey", origin != null)
        val previous = runBlocking { compose.activity.settings.serverUrl.first() }
        try {
            runBlocking { compose.activity.settings.saveServerUrl(checkNotNull(origin)) }
            lateinit var catalog: CatalogViewModel
            lateinit var playback: PlaybackViewModel
            compose.runOnIdle {
                catalog = ViewModelProvider(compose.activity)[CatalogViewModel::class.java]
                playback = ViewModelProvider(compose.activity)[PlaybackViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("catalog").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()
            }
            if (compose.onAllNodesWithText("Open library").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Open library").performClick()
            // Shorts follows the server ranking; wait for it so the expected order is the app's order.
            compose.waitUntil(15_000) { catalog.state.value.rankingVersion > 0 && catalog.state.value.allVideos.isNotEmpty() }
            val shorts = shortsFeed(catalog.state.value.rankedVideos, catalog.state.value.progress)
            assumeTrue("Start the fixture with --short-sample", shorts.size >= 2)
            val ids = shorts.map { it.id }.toSet()
            assertTrue("Ordinary-length fixture videos must stay out of Shorts", "story" !in ids && "song" !in ids)
            compose.onNodeWithTag("tab:Shorts").performClick()
            compose.waitUntil(20_000) { playback.state.value.video?.id in ids && playback.state.value.phase == PlaybackPhase.PLAYING }
            val player = playback.player.value!!
            val first = playback.state.value.video!!.id
            compose.runOnIdle {
                assertEquals(shorts[0].id, first)
                assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
                // Shorts skip the first ten seconds; reported positions stay in whole-file time.
                assertTrue(playback.state.value.positionMs in 10_000L..14_000L)
                assertTrue(playback.state.value.durationMs > 140_000)
            }
            compose.onNodeWithTag("short:$first").assertIsDisplayed()
            compose.runOnIdle { assertFalse("The first short has nothing to preload from", playback.state.value.preloaded) }
            // While the first short plays, the next one's opening seconds are preloaded.
            compose.waitUntil(20_000) { "${shorts[1].libraryId}/${shorts[1].id}" in playback.preloadedMediaIds.value }
            // Swipe up: the next short replaces the selection on the same player, from the preloaded source.
            compose.onNodeWithTag("shorts").performTouchInput { swipeUp() }
            compose.waitUntil(20_000) {
                playback.state.value.video?.id.let { it != first && it in ids } && playback.state.value.phase == PlaybackPhase.PLAYING
            }
            val second = playback.state.value.video!!.id
            compose.runOnIdle {
                assertEquals(shorts[1].id, second)
                assertSame(player, playback.player.value)
                assertEquals(1, player.mediaItemCount)
                assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
                assertTrue(playback.state.value.positionMs in 10_000L..14_000L)
                assertTrue("Swiping to a preloaded short must use the preloaded source", playback.state.value.preloaded)
            }
            // Tap pauses, tap again resumes.
            compose.onNodeWithTag("short:$second").performClick()
            compose.waitUntil(5_000) { playback.state.value.phase == PlaybackPhase.PAUSED }
            compose.onNodeWithTag("short:$second").performClick()
            compose.waitUntil(5_000) { playback.state.value.phase == PlaybackPhase.PLAYING }
            // The short loops back to ten seconds instead of ending or counting down to another video.
            compose.runOnIdle { playback.seekTo(playback.state.value.durationMs - 1_500) }
            compose.waitUntil(5_000) { playback.state.value.positionMs > 140_000 }
            compose.waitUntil(10_000) { playback.state.value.positionMs in 10_000L..14_000L }
            compose.runOnIdle {
                assertEquals(second, playback.state.value.video!!.id)
                assertNotEquals(PlaybackPhase.ENDED, playback.state.value.phase)
                assertNull(playback.nextState.value.secondsRemaining)
            }
            // Swipe down returns to the first short, which is kept preloaded one step behind.
            compose.waitUntil(20_000) { "${shorts[0].libraryId}/${shorts[0].id}" in playback.preloadedMediaIds.value }
            compose.onNodeWithTag("shorts").performTouchInput { swipeDown() }
            compose.waitUntil(20_000) { playback.state.value.video?.id == first && playback.state.value.phase == PlaybackPhase.PLAYING }
            compose.runOnIdle { assertTrue(playback.state.value.preloaded) }
            // Back leaves Shorts for Home and stops playback.
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) { playback.state.value.video == null }
            compose.runOnIdle { assertFalse(player.isPlaying); assertEquals(0, player.mediaItemCount) }
            compose.onNodeWithTag("catalog").assertIsDisplayed()
        } finally {
            compose.runOnIdle { ViewModelProvider(compose.activity)[PlaybackViewModel::class.java].stop() }
            if (previous.isNotBlank()) runBlocking { compose.activity.settings.saveServerUrl(previous) }
        }
    }
}
