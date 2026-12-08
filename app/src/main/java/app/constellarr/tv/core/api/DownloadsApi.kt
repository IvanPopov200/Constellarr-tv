package app.constellarr.tv.core.api

import kotlin.math.roundToLong
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class OutputFile(
    val name: String = "",
    val size: Long = 0,
    val url: String = "",
)

@Serializable
data class EpisodeRef(
    val season: Int = 0,
    val episode: Int = 0,
)

@Serializable
data class JobLink(
    val mediaType: String = "",
    val libraryId: String = "",
    val title: String = "",
    val artist: String? = null,
    val year: Int? = null,
    val poster: String? = null,
    val episodes: List<EpisodeRef> = emptyList(),
    val import: String = "pending",
)

@Serializable
data class DownloadJob(
    val id: String = "",
    val protocol: String = "usenet",
    val releaseId: String = "",
    val title: String = "",
    val status: String = "",
    val pauseReason: String? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val missingSegments: Int = 0,
    val bytesPerSecond: Long = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
    val finishedAt: String? = null,
    val error: String? = null,
    val files: List<OutputFile> = emptyList(),
    val link: JobLink? = null,
    val replaced: Boolean = false,
)

@Serializable
data class TorrentFile(
    val name: String = "",
    val size: Long = 0,
    val done: Long = 0,
    val url: String? = null,
)

@Serializable
data class TorrentProcessing(
    val state: String = "",
    val error: String? = null,
)

@Serializable
data class TorrentJob(
    val id: String = "",
    val infoHash: String = "",
    val name: String = "",
    val title: String? = null,
    val releaseId: String? = null,
    val source: String = "",
    val status: String = "",
    @SerialName("private")
    val isPrivate: Boolean = false,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val uploaded: Long = 0,
    val downloadRate: Long = 0,
    val uploadRate: Long = 0,
    val ratio: Double = 0.0,
    val peers: Int = 0,
    val seeds: Int = 0,
    val piecesDone: Int = 0,
    val piecesTotal: Int = 0,
    val etaSeconds: Long = 0,
    val seedRatioLimit: Double = 0.0,
    val seedTimeLimitMinutes: Int = 0,
    val seedRule: String = "",
    val seedingElapsedSeconds: Long = 0,
    val addedAt: String = "",
    val updatedAt: String = "",
    val completedAt: String? = null,
    val error: String? = null,
    val files: List<TorrentFile> = emptyList(),
    val processing: TorrentProcessing? = null,
    val link: JobLink? = null,
)

@Serializable
data class TorrentPeer(
    val address: String = "",
    val client: String? = null,
    val direction: String = "",
    val progress: Double = 0.0,
)

@Serializable
data class TorrentDetail(
    val job: TorrentJob,
    val peers: List<TorrentPeer> = emptyList(),
    val extracted: List<TorrentFile> = emptyList(),
)

@Serializable
data class TransferPolicyConfig(
    val paused: Boolean = false,
)

@Serializable
data class TransferPolicyEffective(
    val paused: Boolean = false,
    val reason: String = "",
    val limitBytesPerSecond: Long = 0,
    val nextChange: String? = null,
    val held: Boolean = false,
)

@Serializable
data class TransferPolicy(
    val config: TransferPolicyConfig = TransferPolicyConfig(),
    val effective: TransferPolicyEffective = TransferPolicyEffective(),
)

@Serializable
data class DownloadStorage(
    val directory: String = "",
    val freeBytes: Long = 0,
    val totalBytes: Long = 0,
    val usedBytes: Long = 0,
    val reserveBytes: Long = 0,
    val retentionHours: Int = 0,
    val hold: String? = null,
)

@Serializable
data class RemoveTorrentResult(
    val id: String = "",
    val filesRemoved: Boolean = false,
)

@Serializable
private data class TorrentListEnvelope(
    val jobs: List<TorrentJob> = emptyList(),
)

private fun doneBytesForPercent(total: Long, percent: Double): Long =
    ((total.toDouble() * percent) / 100.0).roundToLong().coerceIn(0L, total)

// Returns null when the transfer is unknown or has no size yet so callers can trigger a full reload.
fun patchDownloadJobs(jobs: List<DownloadJob>, progress: TransferProgress): List<DownloadJob>? {
    val index = jobs.indexOfFirst { it.id == progress.id }
    if (index < 0 || jobs[index].bytesTotal <= 0L) return null
    val current = jobs[index]
    val updated = current.copy(
        bytesDone = doneBytesForPercent(current.bytesTotal, progress.percent),
        bytesPerSecond = progress.bytesPerSecond,
    )
    return jobs.toMutableList().apply { this[index] = updated }
}

fun patchTorrentJobs(torrents: List<TorrentJob>, progress: TransferProgress): List<TorrentJob>? {
    val index = torrents.indexOfFirst { it.id == progress.id }
    if (index < 0 || torrents[index].bytesTotal <= 0L) return null
    val current = torrents[index]
    val updated = current.copy(
        bytesDone = doneBytesForPercent(current.bytesTotal, progress.percent),
        downloadRate = progress.bytesPerSecond,
        etaSeconds = progress.remainingSeconds,
    )
    return torrents.toMutableList().apply { this[index] = updated }
}

object DownloadsApi {
    const val HISTORY_LIMIT = 25

    private fun jobPath(id: String): String = "/downloads/${encodeUriComponent(id)}"
    private fun torrentPath(id: String): String = "/torrents/${encodeUriComponent(id)}"

    suspend fun listDownloads(client: ApiClient, limit: Int = HISTORY_LIMIT): List<DownloadJob> =
        client.get<List<DownloadJob>?>("/downloads", query = mapOf("protocol" to "usenet", "limit" to limit))
            .orEmpty()

    // Joins library JobLink from /downloads?protocol=torrent because /torrents omits it.
    suspend fun listTorrents(client: ApiClient): List<TorrentJob> = coroutineScope {
        val torrentsDeferred = async {
            client.get<TorrentListEnvelope>("/torrents").jobs
        }
        val grabbedDeferred = async {
            client.get<List<DownloadJob>?>("/downloads", query = mapOf("protocol" to "torrent", "limit" to 100))
                .orEmpty()
        }
        val jobs = torrentsDeferred.await()
        val links = grabbedDeferred.await()
            .mapNotNull { item -> item.link?.let { item.id to it } }
            .toMap()
        jobs.map { item -> links[item.id]?.let { item.copy(link = it) } ?: item }
    }

    suspend fun getTorrent(client: ApiClient, id: String): TorrentDetail =
        client.get(torrentPath(id))

    suspend fun getPolicy(client: ApiClient): TransferPolicy =
        client.get("/downloads/policy")

    suspend fun getStorage(client: ApiClient): DownloadStorage =
        client.get("/downloads/storage")

    suspend fun pauseAll(client: ApiClient): TransferPolicy =
        client.post("/downloads/pause")

    suspend fun resumeAll(client: ApiClient): TransferPolicy =
        client.post("/downloads/resume")

    suspend fun pauseDownload(client: ApiClient, id: String): DownloadJob =
        client.post("${jobPath(id)}/pause")

    suspend fun resumeDownload(client: ApiClient, id: String): DownloadJob =
        client.post("${jobPath(id)}/resume")

    suspend fun retryDownload(client: ApiClient, id: String): DownloadJob =
        client.post("${jobPath(id)}/retry")

    suspend fun cancelDownload(client: ApiClient, id: String): DownloadJob =
        client.post("${jobPath(id)}/cancel")

    suspend fun pauseTorrent(client: ApiClient, id: String): TorrentJob =
        client.post("${torrentPath(id)}/pause")

    suspend fun resumeTorrent(client: ApiClient, id: String): TorrentJob =
        client.post("${torrentPath(id)}/resume")

    suspend fun cancelTorrent(client: ApiClient, id: String): TorrentJob =
        client.post("${torrentPath(id)}/cancel")

    suspend fun removeTorrent(client: ApiClient, id: String, deleteFiles: Boolean): RemoveTorrentResult =
        client.delete(torrentPath(id), query = mapOf("files" to deleteFiles))
}
