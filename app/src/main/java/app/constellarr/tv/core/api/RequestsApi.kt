package app.constellarr.tv.core.api

import java.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class ApprovalState(
    val profileId: String? = null,
    val rootId: String? = null,
    val monitored: Boolean = true,
    val monitorMode: String? = null,
)

@Serializable
data class DeliveryState(
    val phase: String = "",
    val available: Boolean = false,
    val progress: Double? = null,
    val done: Int? = null,
    val total: Int? = null,
    val message: String? = null,
    val attempts: Int? = null,
    val approval: ApprovalState? = null,
)

@Serializable
data class MediaRequest(
    val id: String = "",
    val userId: String = "",
    val userName: String = "",
    val mediaType: String = "movie",
    val provider: String = "",
    val providerId: String = "",
    val title: String = "",
    val year: Int = 0,
    val poster: String = "",
    val status: String = "pending",
    val message: String = "",
    val decisionNote: String = "",
    val decidedBy: String = "",
    val decidedByName: String = "",
    val decidedAt: String? = null,
    val libraryId: String = "",
    val delivery: DeliveryState = DeliveryState(),
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class RequestEvent(
    val id: Long = 0,
    val actor: String = "",
    val actorName: String = "",
    val action: String = "",
    val fromStatus: String = "",
    val toStatus: String = "",
    val message: String = "",
    val createdAt: String = "",
)

@Serializable
data class RequestComment(
    val id: Long = 0,
    val userId: String = "",
    val userName: String = "",
    val body: String = "",
    val createdAt: String = "",
)

@Serializable
data class RequestListResponse(
    val requests: List<MediaRequest> = emptyList(),
    val canApprove: Boolean = false,
    val permissions: DiscoveryPermissions = DiscoveryPermissions(),
)

@Serializable
data class RequestDetailResponse(
    val request: MediaRequest,
    val comments: List<RequestComment> = emptyList(),
    val events: List<RequestEvent> = emptyList(),
    val canApprove: Boolean = false,
    val permissions: DiscoveryPermissions = DiscoveryPermissions(),
)

data class ApproveInput(
    val profileId: String? = null,
    val rootId: String? = null,
    val monitored: Boolean? = null,
    val monitorMode: String? = null,
    val note: String? = null,
)

data class RequestFilter(
    val status: String? = null,
    val type: String? = null,
    val q: String? = null,
    val limit: Int? = null,
)

@Serializable
private data class RejectRequestBody(
    val reason: String,
)

@Serializable
private data class CommentRequestBody(
    val body: String,
)

object RequestsApi {
    private fun requestPath(id: String, action: String = ""): String =
        if (action.isEmpty()) "/requests/${encodeUriComponent(id)}" else "/requests/${encodeUriComponent(id)}/$action"

    private fun parseTimestampMillis(raw: String): Long =
        runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)

    suspend fun listRequests(
        client: ApiClient,
        filter: RequestFilter = RequestFilter(),
    ): RequestListResponse = client.get(
        path = "/requests",
        query = mapOf(
            "status" to filter.status,
            "type" to filter.type,
            "q" to filter.q,
            "limit" to filter.limit,
        ),
    )

    suspend fun listRequestsIn(
        client: ApiClient,
        statuses: List<String>,
    ): RequestListResponse = coroutineScope {
        if (statuses.isEmpty()) return@coroutineScope RequestListResponse()
        val lists = statuses.map { status ->
            async { listRequests(client, RequestFilter(status = status, limit = 200)) }
        }.awaitAll()
        val first = lists.first()
        val merged = lists.flatMap { it.requests }
            .sortedByDescending { parseTimestampMillis(it.createdAt) }
        first.copy(requests = merged)
    }

    suspend fun getRequest(client: ApiClient, id: String): RequestDetailResponse =
        client.get(requestPath(id))

    // Guard against stale approval choices when another approver or retry modified them.
    suspend fun approveRequest(
        client: ApiClient,
        id: String,
        input: ApproveInput = ApproveInput(),
        described: ApprovalState? = null,
    ): MediaRequest {
        val saved = getRequest(client, id).request.delivery.approval
        if (saved != described) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = "The saved choices changed. Check them, then approve again.",
                status = 409,
            )
        }
        val payload: JsonObject = buildJsonObject {
            input.profileId?.let { put("profileId", it) }
            input.rootId?.let { put("rootId", it) }
            input.monitored?.let { put("monitored", it) }
            input.monitorMode?.let { put("monitorMode", it) }
            input.note?.let { put("note", it) }
        }
        return client.post(path = requestPath(id, "approve"), body = payload)
    }

    suspend fun rejectRequest(client: ApiClient, id: String, reason: String): MediaRequest =
        client.post(
            path = requestPath(id, "reject"),
            body = RejectRequestBody(reason = reason.trim()),
        )

    suspend fun cancelRequest(client: ApiClient, id: String): MediaRequest =
        client.post(path = requestPath(id, "cancel"))

    suspend fun commentOnRequest(client: ApiClient, id: String, body: String): RequestComment =
        client.post(
            path = requestPath(id, "comments"),
            body = CommentRequestBody(body = body.trim()),
        )

    fun latestRequestFor(
        requests: List<MediaRequest>,
        userId: String?,
        mediaType: String,
        imdbId: String?,
    ): MediaRequest? {
        if (userId.isNullOrEmpty() || imdbId.isNullOrEmpty()) return null
        return requests
            .filter {
                it.userId == userId &&
                    it.mediaType == mediaType &&
                    it.providerId.equals(imdbId, ignoreCase = true)
            }
            .maxByOrNull { parseTimestampMillis(it.createdAt) }
    }
}
