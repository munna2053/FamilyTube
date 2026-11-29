package org.familytube.core.data

import org.familytube.core.model.*
import org.junit.Assert.*
import org.junit.Test

class ProgressContractTest {
    @Test fun convertsFractionalSecondsAndKeepsRetryIdentity() {
        val snapshot = WatchSnapshot("library", "video", "session-uuid", 7, 42_500, 240_000, 18_250, 1_790_000_000_123)
        val dto = snapshot.toDto()
        assertEquals(42.5, dto.position, 0.0)
        assertEquals(18.25, dto.watchedSeconds, 0.0)
        assertEquals(snapshot.updatedAtEpochMs, dto.updatedAt)
        assertEquals(42_500, secondsToMs(dto.position))
        assertEquals(dto, snapshot.toDto())
        assertEquals(0, secondsToMs(Double.NaN))
        assertEquals(0, secondsToMs(-3.0))
    }
    @Test fun nearEndRestartsAndUnknownDurationDoesNotImplyCompletion() {
        assertEquals(50_000, resumePositionMs(50_000, 0))
        assertEquals(0, resumePositionMs(570_000, 600_000))
        assertEquals(0, resumePositionMs(1_191_000, 1_200_000))
        assertEquals(480_000, resumePositionMs(480_000, 600_000))
        assertEquals(0, resumePositionMs(-3, 600_000))
    }
    @Test fun videosShorterThanFiveMinutesAlwaysStartFromBeginning() {
        assertEquals(0, resumePositionMs(80_000, 100_000))
        assertEquals(0, resumePositionMs(120_000, 299_999))
        assertEquals(120_000, resumePositionMs(120_000, 300_000))
    }
    @Test fun pendingLocalSnapshotsWinAndOlderHistoryCannotRollBackProgress() {
        val local = ProgressEntity("library", "video", 90_000, 240_000, 200)
        val old = local.copy(positionMs = 10_000, updatedAtEpochMs = 100)
        val new = local.copy(positionMs = 95_000, updatedAtEpochMs = 300)
        assertFalse(shouldMergeHistory(local, old, false))
        assertFalse(shouldMergeHistory(local, new, true))
        assertTrue(shouldMergeHistory(local, new, false))
    }
    @Test fun shortsUseCatalogDurationThenSavedDurationAndKeepCatalogOrder() {
        fun video(id: String, seconds: Double) = Video(id, id, "Songs", seconds, "url", null)
        val videos = listOf(video("long", 600.0), video("short-b", 90.0), video("edge", 300.0),
            video("unknown-played", 0.0), video("unknown", 0.0), video("short-a", 299.5))
        // Catalog duration wins over a conflicting saved duration; saved duration only fills an unknown one.
        val progress = mapOf("unknown-played" to ProgressEntity("library", "unknown-played", 0, 120_000, 1),
            "long" to ProgressEntity("library", "long", 0, 60_000, 1))
        assertEquals(listOf("short-b", "unknown-played", "short-a"), shortsFeed(videos, progress).map { it.id })
        assertTrue(shortsFeed(listOf(video("nan", Double.NaN)), emptyMap()).isEmpty())
    }
    @Test fun shortsStartAtTenSecondsOnlyWhenTheVideoIsLongEnough() {
        assertEquals(10_000, shortsStartMs(150_000))
        assertEquals(10_000, shortsStartMs(20_001))
        assertEquals(0, shortsStartMs(20_000))
        assertEquals(0, shortsStartMs(0))
    }
    @Test fun homeFollowsServerRankThenAlternatesFoldersForUnrankedVideos() {
        fun video(id: String, folder: String) = Video(id, id, folder, 60.0, "url", null)
        // Catalog order is newest first, so a whole newly added folder sits at the top.
        val catalog = listOf(video("n1", "New"), video("n2", "New"), video("n3", "New"),
            video("a1", "A"), video("b1", "B"), video("a2", "A"))
        assertEquals(listOf("a1", "n2", "b1", "n1", "a2", "n3"),
            homeOrder(catalog, mapOf("a1" to 0, "n2" to 1, "b1" to 2, "removed" to 3)).map { it.id })
        // Without any ranking (offline or first launch), folders alternate instead of the newest folder leading.
        assertEquals(listOf("n1", "a1", "b1", "n2", "a2", "n3"), homeOrder(catalog, emptyMap()).map { it.id })
    }
    @Test fun rankingFollowsEveryPageOfOneSessionAndIsBounded() = kotlinx.coroutines.runBlocking {
        val calls = mutableListOf<Pair<Int, String?>>()
        val pages = mapOf(0 to RecommendationsResponse(listOf(RankedItem("a"), RankedItem("b")), "s1", 2),
            2 to RecommendationsResponse(listOf(RankedItem("c"), RankedItem("a")), "s1", 4),
            4 to RecommendationsResponse(listOf(RankedItem("d")), "s1", null))
        assertEquals(listOf("a", "b", "c", "d"), collectRanking { offset, session -> calls += offset to session; pages.getValue(offset) })
        assertEquals(listOf(0 to null, 2 to "s1", 4 to "s1"), calls)
        assertEquals(listOf("a", "b", "c"), collectRanking(maxVideos = 3) { offset, _ -> pages.getValue(offset) })
        // A server that returns no session cannot be paged safely: keep the first page only.
        assertEquals(listOf("x"), collectRanking { _, _ -> RecommendationsResponse(listOf(RankedItem("x")), null, 1) })
    }
    @Test fun relatedDiffersPerVideoFollowsFolderOrderAndPutsRecentlyWatchedLast() {
        fun video(id: String, folder: String, added: Long) = Video(id, id, folder, 60.0, "url", null, addedAtEpochMs = added)
        // Home order (ranked); folder A was added as a1, a2, a3 (playlist order).
        val home = listOf(video("b1", "B", 1), video("a2", "A", 20), video("c1", "C", 1), video("a1", "A", 10),
            video("b2", "B", 2), video("a3", "A", 30), video("c2", "C", 2))
        // Next in folder first, alternating with the Home feed continued after the current video.
        assertEquals(listOf("a2", "b2", "a3", "c2", "b1", "c1"), relatedVideos(home[3], home, emptySet()).map { it.id })
        assertEquals(listOf("a3", "c1", "a1", "b2", "c2", "b1"), relatedVideos(home[1], home, emptySet()).map { it.id })
        // A recently watched video moves to the end, so autoplay cannot bounce straight back to it.
        assertEquals(listOf("b2", "a3", "c2", "b1", "c1", "a2"), relatedVideos(home[3], home, setOf("a2")).map { it.id })
        assertEquals(3, relatedVideos(home[3], home, emptySet(), count = 3).size)
        assertFalse(relatedVideos(home[0], home, emptySet()).any { it.id == "b1" })
    }
    @Test fun shortsOnlyVideosJoinShortsAtAnyLengthAndStayOutOfBrowsing() {
        val long = Video("long", "Long", "Songs", 600.0, "url", null)
        val short = Video("short", "Short", "Songs", 90.0, "url", null)
        val folderLong = Video("folder-long", "Disney short", "shorts-disney", 420.0, "url", null, shortsOnly = true)
        val folderUnknown = Video("folder-unknown", "Clip", "shorts-disney", 0.0, "url", null, shortsOnly = true)
        val catalog = listOf(long, short, folderLong, folderUnknown)
        assertEquals(listOf("short", "folder-long", "folder-unknown"), shortsFeed(catalog, emptyMap()).map { it.id })
        assertEquals(listOf("long", "short"), browsable(catalog).map { it.id })
    }
    @Test fun shortsOnlyFlagIsReadFromNewServersAndDefaultsToOrdinaryForOlderOnes() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val origin = okhttp3.HttpUrl.Builder().scheme("http").host("192.168.1.2").port(8000).build()
        val base = """{"id":"a","title":"A","streamUrl":"http://192.168.1.2:8000/media/a"""
        val marked = json.decodeFromString<VideoDto>(base + """","shortsOnly":true}""").toVideoAt(origin)!!
        val older = json.decodeFromString<VideoDto>(base + """"}""").toVideoAt(origin)!!
        assertTrue(marked.shortsOnly)
        assertFalse(older.shortsOnly)
    }
    @Test fun shortsFolderVideosStartAtZeroOthersSkipTheirIntro() {
        assertEquals(0, shortsStartAt(Video("f", "Folder short", "shorts-disney", 180.0, "url", null, shortsOnly = true)))
        assertEquals(10_000, shortsStartAt(Video("s", "Short song", "Songs", 180.0, "url", null)))
        assertEquals(0, shortsStartAt(Video("t", "Tiny", "Songs", 15.0, "url", null)))
    }
    @Test fun searchAndCategoryUseOnlyLocalTitles() {
        val videos = listOf(Video("1", "Song Alpha", "Songs", 0.0, "url", null),
            Video("2", "Story Beta", "Stories", 0.0, "url", null))
        assertEquals(listOf(videos[0]), filterCatalog(videos, " ALPHA ", ""))
        assertTrue(filterCatalog(videos, "alpha", "Stories").isEmpty())
        assertEquals(listOf(videos[1]), filterCatalog(videos, "", "Stories"))
    }
}
