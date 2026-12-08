package app.constellarr.tv.core.session

import kotlinx.serialization.Serializable

// minted is true for tokens created via device sign-in or pairing, so sign-out may revoke them.
@Serializable
data class SavedConnection(
    val serverUrl: String,
    val token: String,
    val minted: Boolean = false,
) {
    override fun toString(): String = "SavedConnection(serverUrl=$serverUrl, minted=$minted)"
}

class SavedAddressRefusedException(val serverUrl: String) : Exception(
    "The saved server address, $serverUrl, cannot be used as written, so the app did not contact it. Connect again with your server's address.",
)

enum class TokenSignOutStatus {
    Revoked,
    Unrevoked,
    Kept,
}

data class SignOutResult(
    val tokenStatus: TokenSignOutStatus,
    val forgotten: Boolean,
)

data class SignOutNotice(
    val title: String,
    val message: String,
)

fun signOutNotice(result: SignOutResult): SignOutNotice? {
    val notes = buildList {
        if (!result.forgotten) {
            add("This device could not delete its saved connection, so it may be signed in again the next time the app opens.")
        }
        if (result.tokenStatus == TokenSignOutStatus.Unrevoked) {
            add("Revocation could not be confirmed: the server did not answer, so this device's token may still work. Revoke it in the web app under Settings -> Connect a phone.")
        }
        if (!result.forgotten && result.tokenStatus == TokenSignOutStatus.Kept) {
            add("The pasted token was not revoked; revoke it in the web app if nothing else needs it.")
        }
    }
    if (notes.isEmpty()) return null
    val title = if (result.forgotten) "Signed out on this device" else "Sign-out may not last"
    return SignOutNotice(title = title, message = notes.joinToString(" "))
}
