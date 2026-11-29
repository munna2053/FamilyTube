package org.familytube.core.data

import javax.inject.Inject
import javax.inject.Singleton
import androidx.room.withTransaction
import java.util.UUID
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.familytube.core.model.Video
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET

@Serializable
data class VideoDto(
    val id: String,
    val title: String,
    val category: String = "",
    @SerialName("duration") val durationSeconds: Double = 0.0,
    val streamUrl: String,
    val thumbnailUrl: String? = null,
    val addedAt: Long = 0,
    /** Absent from older servers, which have no Shorts-only folders. */
    val shortsOnly: Boolean = false,
)

@Singleton
class CatalogRepository @Inject constructor(private val db: LibraryDatabase, private val api: FamilyApiFactory) {
    suspend fun libraryAt(serverUrl: String): LibraryEntity {
        val url = normalizeServerUrl(serverUrl).toHttpUrl().toString().trimEnd('/')
        db.dao().insertLibrary(LibraryEntity(UUID.randomUUID().toString(), url))
        return checkNotNull(db.dao().libraryAt(url))
    }

    /** Server recommendation rank by video ID; unranked videos are absent. */
    fun observeRanks(library: LibraryEntity) = db.dao().observeRanks(library.id).map { rows ->
        rows.associate { it.id to it.recommendationOrder }
    }

    fun observe(library: LibraryEntity) = db.dao().videos(library.id).map { entries ->
        entries.map { it.toVideo(library.serverUrl) }
    }

    suspend fun refresh(library: LibraryEntity) {
        val origin = library.serverUrl.toHttpUrl()
        val videos = api.at(library.serverUrl).videos().mapNotNull { it.toVideoAt(origin) }
        db.withTransaction {
            // Keep the current ranking so Home does not fall back to another order until it is replaced.
            val ranks = db.dao().ranks(library.id).associate { it.id to it.recommendationOrder }
            db.dao().deleteVideos(library.id)
            db.dao().insertVideos(videos.map { VideoEntity(library.id, it.id, it.title, it.category,
                it.durationSeconds, it.streamUrl, it.thumbnailUrl, it.addedAtEpochMs,
                recommendationOrder = ranks[it.id] ?: Int.MAX_VALUE, shortsOnly = it.shortsOnly) })
            db.dao().refreshed(library.id, System.currentTimeMillis())
        }
    }

    /** Reads the whole ranking snapshot page by page, then replaces the stored ranks in one transaction. */
    suspend fun refreshRecommendations(library: LibraryEntity, deviceId: String): Int {
        val server = api.at(library.serverUrl)
        val ids = try {
            // Compact ranking: IDs only, normally one request for the whole library.
            collectRanking { offset, session ->
                server.recommendations(deviceId, limit = MAX_RANKED_VIDEOS, offset = offset, session = session, ids = 1)
            }
        } catch (error: HttpException) {
            // Older servers reject the larger page; read full pages instead.
            if (error.code() != 400) throw error
            collectRanking { offset, session -> server.recommendations(deviceId, offset = offset, session = session) }
        }
        db.withTransaction {
            db.dao().clearRanks(library.id)
            ids.forEachIndexed { rank, id -> db.dao().rank(library.id, id, rank) }
        }
        return ids.size
    }

    /** Works from the stored catalog and ranking, so it needs no server access. */
    suspend fun related(video: Video, recentlyWatched: Set<String> = emptySet()): List<Video> {
        // Shorts-only videos never appear in related lists or as the automatic next video.
        val entries = db.dao().recommendationCandidates(video.libraryId).filterNot { it.shortsOnly }
        val ranks = entries.filter { it.recommendationOrder != Int.MAX_VALUE }.associate { it.id to it.recommendationOrder }
        return relatedVideos(video, homeOrder(entries.map { it.toVideo(video.serverUrl) }, ranks), recentlyWatched)
    }
}

/** Follows one ranking snapshot's pages in order; later pages reuse the first page's session. */
internal suspend fun collectRanking(maxVideos: Int = MAX_RANKED_VIDEOS,
    fetch: suspend (offset: Int, session: String?) -> RecommendationsResponse): List<String> {
    val ids = LinkedHashSet<String>()
    var page = fetch(0, null)
    val session = page.sessionId
    while (true) {
        page.items.forEach { ids += it.id }
        val next = page.nextOffset ?: break
        if (session == null || ids.size >= maxVideos || next <= 0) break
        page = fetch(next, session)
    }
    return ids.take(maxVideos)
}

/** Never use a stream or artwork URL pointing away from the parent's configured server. */
fun VideoDto.toVideoAt(origin: HttpUrl): Video? {
    val stream = streamUrl.toHttpUrlOrNull()?.takeIf { it.sameOrigin(origin) } ?: return null
    val artwork = thumbnailUrl?.toHttpUrlOrNull()?.takeIf { it.sameOrigin(origin) }
    return Video(
        id = id,
        title = title,
        category = category,
        durationSeconds = durationSeconds.takeIf { it.isFinite() && it > 0 } ?: 0.0,
        streamUrl = stream.toString(),
        thumbnailUrl = artwork?.toString(),
        serverUrl = origin.toString().trimEnd('/'),
        addedAtEpochMs = addedAt.coerceAtLeast(0),
        shortsOnly = shortsOnly,
    )
}

private fun HttpUrl.sameOrigin(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port &&
        username.isEmpty() && password.isEmpty()
