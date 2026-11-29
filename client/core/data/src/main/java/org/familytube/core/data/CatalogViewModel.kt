package org.familytube.core.data

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.familytube.core.model.Video
import org.familytube.core.model.isShortVideo
import org.familytube.core.model.shortsStartMs

data class CatalogState(
    val serverUrl: String = "",
    val settingsLoaded: Boolean = false,
    val videos: List<Video> = emptyList(),
    val allVideos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val libraryId: String = "",
    val query: String = "",
    val category: String = "",
    val categories: List<String> = emptyList(),
    val progress: Map<String, ProgressEntity> = emptyMap(),
    /** Home order (server recommendations), with the same search/category filter as [videos]. */
    val homeVideos: List<Video> = videos,
    /** Unfiltered Home order including Shorts-only videos; used only by Shorts. */
    val rankedVideos: List<Video> = allVideos,
    /** Changes each time a new server ranking is stored; Home scrolls to the top to show it. */
    val rankingVersion: Long = 0,
)

fun filterCatalog(videos: List<Video>, query: String, category: String): List<Video> = videos.filter {
    it.title.contains(query.trim(), ignoreCase = true) && (category.isBlank() || it.category == category)
}

/**
 * Home follows the server's recommendation rank. Videos without one (offline, first launch, or past the
 * fetched ranking) follow, alternating folders in catalog order, so one newly added folder cannot fill the page.
 */
fun homeOrder(videos: List<Video>, ranks: Map<String, Int>): List<Video> {
    val (ranked, unranked) = videos.partition { it.id in ranks }
    val folders = unranked.groupBy { it.category }.values.map { ArrayDeque(it) }
    return ranked.sortedBy { ranks.getValue(it.id) } + buildList {
        while (folders.any { it.isNotEmpty() }) for (folder in folders) folder.removeFirstOrNull()?.let(::add)
    }
}

/** "More from your library" length; its first entry is also the automatic next video. */
internal const val RELATED_COUNT = 10

/** Videos watched within this window go to the end of related lists, so autoplay does not bounce between two. */
internal const val RECENTLY_WATCHED_MS = 3 * 60 * 60_000L

/**
 * Related videos for [current], different for each video: the next videos of its folder in the order they
 * were added (playlist order), alternating with the Home feed continued after [current]'s position.
 * Recently watched videos go last.
 */
fun relatedVideos(current: Video, home: List<Video>, recentlyWatched: Set<String>, count: Int = RELATED_COUNT): List<Video> {
    val folder = home.filter { it.category == current.category }
        .sortedWith(compareBy<Video>({ it.addedAtEpochMs }, { it.title }, { it.id }))
    val folderNext = folder.drop(folder.indexOfFirst { it.id == current.id } + 1).iterator()
    val position = home.indexOfFirst { it.id == current.id }
    val feedNext = (home.drop(position + 1) + home.take(position.coerceAtLeast(0))).iterator()
    val merged = LinkedHashMap<String, Video>()
    while (folderNext.hasNext() || feedNext.hasNext()) {
        if (folderNext.hasNext()) folderNext.next().let { merged.putIfAbsent(it.id, it) }
        if (feedNext.hasNext()) feedNext.next().let { merged.putIfAbsent(it.id, it) }
    }
    merged.remove(current.id)
    val (recent, fresh) = merged.values.partition { it.id in recentlyWatched }
    return (fresh + recent).take(count)
}

/** A new ranking is fetched at start, on manual refresh, and on foreground refreshes after this long. */
internal const val RERANK_AFTER_MS = 30 * 60_000L

/**
 * Shorts are videos from Shorts-only folders plus library videos under five minutes, in the given order.
 * The catalog duration decides; a duration saved by the player is used only when the catalog has none.
 */
fun shortsFeed(videos: List<Video>, progress: Map<String, ProgressEntity>): List<Video> = videos.filter {
    val catalogMs = secondsToMs(it.durationSeconds)
    it.shortsOnly || isShortVideo(if (catalogMs > 0) catalogMs else progress[it.id]?.durationMs ?: 0)
}

/**
 * Where a short starts (and loops from). Shorts-only folder videos are made as shorts and start at 0:00;
 * other library videos skip their first ten seconds (usually an intro) when long enough.
 */
fun shortsStartAt(video: Video): Long =
    if (video.shortsOnly) 0 else shortsStartMs(secondsToMs(video.durationSeconds))

/** Ordinary browsing and playback (Home, Library, search, categories, related) never show Shorts-only videos. */
fun browsable(videos: List<Video>): List<Video> = videos.filterNot { it.shortsOnly }

@HiltViewModel
class CatalogViewModel @Inject constructor(
    private val repository: CatalogRepository,
    private val settings: ServerSettingsRepository,
    private val db: LibraryDatabase,
    private val progress: ProgressRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(CatalogState())
    val state: StateFlow<CatalogState> = mutableState.asStateFlow()
    private var loadJob: Job? = null
    private var library: LibraryEntity? = null
    private var allVideos: List<Video> = emptyList()
    private var homeRanked: List<Video> = emptyList()
    private var rankedAtMs = 0L

    init {
        viewModelScope.launch {
            progress.scheduleSync()
            settings.serverUrl.collectLatest { url ->
                loadJob?.cancel()
                library = null
                allVideos = emptyList()
                homeRanked = emptyList()
                rankedAtMs = 0
                mutableState.value = CatalogState(serverUrl = url, settingsLoaded = true)
                if (url.isBlank()) return@collectLatest
                val selected = repository.libraryAt(url)
                library = selected
                mutableState.value = mutableState.value.copy(libraryId = selected.id)
                coroutineScope {
                    launch {
                        combine(repository.observe(selected), db.dao().progress(selected.id),
                            repository.observeRanks(selected)) { videos, saved, ranks -> Triple(videos, saved, ranks) }
                            .collect { (catalog, saved, ranks) ->
                                val ranked = homeOrder(catalog, ranks)
                                allVideos = browsable(catalog)
                                homeRanked = browsable(ranked)
                                val state = mutableState.value
                                mutableState.value = state.copy(videos = filterCatalog(allVideos, state.query, state.category),
                                    allVideos = allVideos,
                                    homeVideos = filterCatalog(homeRanked, state.query, state.category),
                                    rankedVideos = ranked,
                                    categories = allVideos.map { it.category }.filter { it.isNotBlank() }.distinct().sorted(),
                                    progress = saved.associateBy { it.videoId })
                            }
                    }
                    refresh()
                    awaitCancellation()
                }
            }
        }
    }

    fun setQuery(query: String) {
        val category = mutableState.value.category
        mutableState.value = mutableState.value.copy(query = query, videos = filterCatalog(allVideos, query, category),
            homeVideos = filterCatalog(homeRanked, query, category))
    }

    suspend fun related(video: Video): List<Video> {
        val now = System.currentTimeMillis()
        val recent = mutableState.value.progress.values
            .filter { now - it.updatedAtEpochMs < RECENTLY_WATCHED_MS }.mapTo(HashSet()) { it.videoId }
        return repository.related(video, recent)
    }
    fun setCategory(category: String) {
        val query = mutableState.value.query
        mutableState.value = mutableState.value.copy(category = category, videos = filterCatalog(allVideos, query, category),
            homeVideos = filterCatalog(homeRanked, query, category))
    }

    fun onForeground() {
        val selected = library ?: return
        viewModelScope.launch {
            val latest = db.dao().library(selected.id) ?: return@launch
            if (System.currentTimeMillis() - latest.refreshedAtEpochMs > 60_000 && library?.id == latest.id) refresh(rerank = false)
            progress.scheduleSync()
        }
    }

    /** [rerank] false keeps the current Home order unless it is older than [RERANK_AFTER_MS]. */
    fun refresh(rerank: Boolean = true) {
        val selected = library ?: return
        val now = System.currentTimeMillis()
        val fetchRanking = rerank || rankedAtMs == 0L || now - rankedAtMs > RERANK_AFTER_MS
        loadJob?.cancel()
        mutableState.value = mutableState.value.copy(loading = true, error = null)
        loadJob = viewModelScope.launch {
            try {
                repository.refresh(selected)
                if (library?.id == selected.id) mutableState.value = mutableState.value.copy(loading = false)
                launch {
                    try { progress.refreshHistory(selected) }
                    catch (error: Exception) { if (error is CancellationException) throw error }
                }
                if (fetchRanking) launch {
                    try {
                        val ranked = repository.refreshRecommendations(selected, settings.installationId())
                        if (library?.id == selected.id) {
                            rankedAtMs = now
                            mutableState.value = mutableState.value.copy(rankingVersion = now)
                        }
                        Log.i("FamilyTubeCatalog", "Recommendation ranking refreshed: $ranked videos")
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        Log.w("FamilyTubeCatalog", "Recommendation ranking unavailable: ${error.javaClass.simpleName}")
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (library?.id == selected.id) mutableState.value = mutableState.value.copy(loading = false,
                    error = error.localizedMessage ?: "Server unavailable")
            }
        }
    }
}
