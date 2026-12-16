package app.constellarr.tv.core.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

object Permissions {
    const val LIBRARY_READ = "library.read"
    const val LIBRARY_WRITE = "library.write"
    const val DOWNLOADS_READ = "downloads.read"
    const val DOWNLOADS_WRITE = "downloads.write"
    const val REQUESTS_READ = "requests.read"
    const val REQUESTS_WRITE = "requests.write"
    const val REQUESTS_APPROVE = "requests.approve"
    const val SUBTITLES_READ = "subtitles.read"
    const val SUBTITLES_WRITE = "subtitles.write"
    const val SETTINGS_READ = "settings.read"
    const val SETTINGS_WRITE = "settings.write"
    const val USERS_MANAGE = "users.manage"
    const val MIGRATION_MANAGE = "migration.manage"
    const val BACKUPS_MANAGE = "backups.manage"
    const val MONITORING_READ = "monitoring.read"
}

@Serializable
data class AuthUser(
    val id: String = "",
    val name: String = "",
    val active: Boolean = true,
    val roles: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val createdAt: String = "",
    val lastLoginAt: String? = null,
    val jellyfinId: String = "",
    val jellyfinRemoved: Boolean = false,
    val hasPassword: Boolean = false,
)

@Serializable
data class AuthStatus(
    val setupRequired: Boolean,
    val jellyfin: Boolean = false,
)

enum class SignInMethod(val wireValue: String) {
    Local("local"),
    Jellyfin("jellyfin"),
}

@Serializable
data class DeviceAccess(
    val user: AuthUser,
    val token: String,
    val id: String = "",
) {
    override fun toString(): String = "DeviceAccess(user=${user.name}, id=$id)"
}

@Serializable
private data class DeviceSignInBody(
    val name: String,
    val password: String,
    val method: String,
    val device: String,
)

@Serializable
private data class DevicePairBody(
    val code: String,
    val device: String,
)

object AuthApi {
    private fun notConstellarr(): ApiError =
        ApiError(ApiErrorKind.NotFound, "This address answers, but not as a Constellarr server.", 404)

    suspend fun status(client: ApiClient): AuthStatus {
        val raw = try {
            client.get<JsonElement>("/auth/status")
        } catch (error: ApiError) {
            if (error.kind == ApiErrorKind.NotFound || error.kind == ApiErrorKind.Unauthorized) {
                throw notConstellarr()
            }
            throw error
        }
        val obj = raw as? JsonObject ?: throw notConstellarr()
        val setupRequired = obj["setupRequired"]?.jsonPrimitive?.booleanOrNull ?: throw notConstellarr()
        val jellyfin = obj["jellyfin"]?.jsonPrimitive?.booleanOrNull == true
        return AuthStatus(setupRequired = setupRequired, jellyfin = jellyfin)
    }

    suspend fun me(client: ApiClient): AuthUser = client.get("/auth/me")

    suspend fun signIn(
        client: ApiClient,
        name: String,
        password: String,
        method: SignInMethod,
        device: String,
    ): DeviceAccess = client.post(
        path = "/auth/devices",
        body = DeviceSignInBody(
            name = name,
            password = password,
            method = method.wireValue,
            device = device,
        ),
    )

    suspend fun pair(
        client: ApiClient,
        code: String,
        device: String,
    ): DeviceAccess = client.post(
        path = "/auth/devices/pair",
        body = DevicePairBody(code = code, device = device),
    )

    suspend fun revokeDevice(client: ApiClient) {
        client.delete<Unit>("/auth/devices/current")
    }
}
