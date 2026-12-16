package app.constellarr.tv.feature.onboarding

import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.JELLYFIN_CLEARTEXT_MESSAGE
import app.constellarr.tv.core.api.isJellyfinCleartext
import app.constellarr.tv.core.api.normalizePairingCode
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import java.util.Locale

enum class ConnectMethod(
    val label: String,
    val submitLabel: String,
    val secretName: String,
) {
    Code(label = "Pairing code", submitLabel = "Pair this TV", secretName = "pairing code"),
    Local(label = "Account", submitLabel = "Sign in", secretName = "password"),
    Jellyfin(label = "Account", submitLabel = "Sign in", secretName = "password"),
    Token(label = "Token", submitLabel = "Connect", secretName = "token"),
}

fun availableConnectMethods(jellyfinEnabled: Boolean): List<ConnectMethod> = buildList {
    add(ConnectMethod.Code)
    add(if (jellyfinEnabled) ConnectMethod.Jellyfin else ConnectMethod.Local)
    add(ConnectMethod.Token)
}

fun resolveConnectMethod(current: ConnectMethod, jellyfinEnabled: Boolean): ConnectMethod {
    val available = availableConnectMethods(jellyfinEnabled)
    return if (current in available) current else available.first()
}

fun isConnectFormReady(
    method: ConnectMethod,
    username: String,
    password: String,
    code: String,
    token: String,
): Boolean = when (method) {
    ConnectMethod.Code -> normalizePairingCode(code).isNotEmpty()
    ConnectMethod.Local -> username.isNotBlank() && password.isNotEmpty()
    ConnectMethod.Jellyfin -> username.isNotBlank()
    ConnectMethod.Token -> token.isNotBlank()
}

fun cleartextWarningMessage(serverUrl: String, method: ConnectMethod): String =
    "$serverUrl uses http:// and is not on your home network or tailnet, so your ${method.secretName} " +
        "and everything after it would cross the internet unencrypted, where others could read or change it. " +
        "Use an https:// address if the server has one."

private fun toSentence(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return "Try again."
    val capitalized = trimmed.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
    }
    return if (capitalized.last() in charArrayOf('.', '!', '?')) capitalized else "$capitalized."
}

fun describeAddressProblem(error: Throwable): String {
    if (error !is ApiError) return "Something went wrong. Try again."
    return when (error.kind) {
        ApiErrorKind.Network ->
            "Constellarr could not be reached at this address. Check the address and that this TV is on the same network or VPN as the server."
        ApiErrorKind.Redirected -> error.message
        ApiErrorKind.NotFound ->
            "This address answers, but not as Constellarr. Check the port and any base path, such as /constellarr."
        ApiErrorKind.RateLimited ->
            "The server is refusing requests for now. Wait a few minutes, then try again."
        else -> "The server could not answer: ${toSentence(error.message)} Try again in a moment."
    }
}

fun describeSignInProblem(error: Throwable, method: ConnectMethod): String {
    if (error !is ApiError) return "Something went wrong. Try again."
    if (method == ConnectMethod.Jellyfin && isJellyfinCleartext(error)) {
        return JELLYFIN_CLEARTEXT_MESSAGE
    }
    return when (error.kind) {
        ApiErrorKind.Network, ApiErrorKind.NotFound, ApiErrorKind.Redirected ->
            describeAddressProblem(error)
        ApiErrorKind.RateLimited ->
            "Too many attempts. Wait a few minutes, then try again."
        ApiErrorKind.Unauthorized ->
            if (method == ConnectMethod.Token) {
                "The server did not accept that token. Create a new one in the web app, or sign in instead."
            } else {
                toSentence(error.message)
            }
        ApiErrorKind.Invalid -> when (method) {
            ConnectMethod.Local -> "The name or password is incorrect. Check both and try again."
            ConnectMethod.Code ->
                "That code has expired, was already used, or was mistyped. Show a new code in the web app under Settings → Connect a phone."
            ConnectMethod.Jellyfin, ConnectMethod.Token -> toSentence(error.message)
        }
        else -> toSentence(error.message)
    }
}

fun liveStreamStatus(sseConnected: Boolean): StatusModel = if (sseConnected) {
    StatusModel(label = "Connected", tone = StatusTone.Success, live = true)
} else {
    StatusModel(label = "Polling fallback", tone = StatusTone.Signal, live = false)
}

fun formatRoleLabel(role: String): String {
    val cleaned = role.trim().replace('_', ' ').replace('-', ' ')
    if (cleaned.isEmpty()) return ""
    return cleaned.split(Regex("\\s+")).joinToString(" ") { part ->
        part.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
    }
}
