package app.constellarr.tv.feature.onboarding

import android.content.SharedPreferences
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.JELLYFIN_CLEARTEXT_MESSAGE
import app.constellarr.tv.core.ui.StatusTone
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateTest {

    @Test
    fun availableMethodsDefaultsToPairingCodeAndRespectsJellyfinFlag() {
        val withoutJellyfin = availableConnectMethods(jellyfinEnabled = false)
        assertEquals(
            listOf(ConnectMethod.Code, ConnectMethod.Local, ConnectMethod.Token),
            withoutJellyfin,
        )

        val withJellyfin = availableConnectMethods(jellyfinEnabled = true)
        assertEquals(
            listOf(ConnectMethod.Code, ConnectMethod.Local, ConnectMethod.Jellyfin, ConnectMethod.Token),
            withJellyfin,
        )
    }

    @Test
    fun resolveConnectMethodFallsBackWhenJellyfinDisabled() {
        assertEquals(ConnectMethod.Jellyfin, resolveConnectMethod(ConnectMethod.Jellyfin, jellyfinEnabled = true))
        assertEquals(ConnectMethod.Code, resolveConnectMethod(ConnectMethod.Jellyfin, jellyfinEnabled = false))
        assertEquals(ConnectMethod.Local, resolveConnectMethod(ConnectMethod.Local, jellyfinEnabled = false))
    }

    @Test
    fun isConnectFormReadyValidatesEachMethod() {
        assertFalse(isConnectFormReady(ConnectMethod.Code, "", "", "  - ", ""))
        assertTrue(isConnectFormReady(ConnectMethod.Code, "", "", "ab-12", ""))

        assertFalse(isConnectFormReady(ConnectMethod.Local, "alice", "", "", ""))
        assertFalse(isConnectFormReady(ConnectMethod.Local, "   ", "secret", "", ""))
        assertTrue(isConnectFormReady(ConnectMethod.Local, "alice", "secret", "", ""))

        assertFalse(isConnectFormReady(ConnectMethod.Jellyfin, "", "secret", "", ""))
        assertTrue(isConnectFormReady(ConnectMethod.Jellyfin, "jfuser", "secret", "", ""))

        assertFalse(isConnectFormReady(ConnectMethod.Token, "", "", "", "   "))
        assertTrue(isConnectFormReady(ConnectMethod.Token, "", "", "", "ctlr_abc"))
    }

    @Test
    fun cleartextWarningNamesServerAndSecretKind() {
        val codeWarning = cleartextWarningMessage("http://media.example.com", ConnectMethod.Code)
        assertTrue(codeWarning.contains("http://media.example.com"))
        assertTrue(codeWarning.contains("pairing code"))

        val passwordWarning = cleartextWarningMessage("http://media.example.com", ConnectMethod.Local)
        assertTrue(passwordWarning.contains("password"))

        val tokenWarning = cleartextWarningMessage("http://media.example.com", ConnectMethod.Token)
        assertTrue(tokenWarning.contains("token"))
    }

    @Test
    fun describeAddressProblemMapsApiErrors() {
        val net = ApiError(ApiErrorKind.Network, "failed")
        assertTrue(describeAddressProblem(net).contains("could not be reached"))

        val redirect = ApiError(ApiErrorKind.Redirected, "This server address forwards to https://a.example.")
        assertEquals(redirect.message, describeAddressProblem(redirect))

        val notFound = ApiError(ApiErrorKind.NotFound, "404")
        assertTrue(describeAddressProblem(notFound).contains("not as Constellarr"))

        val rateLimited = ApiError(ApiErrorKind.RateLimited, "429")
        assertTrue(describeAddressProblem(rateLimited).contains("refusing requests"))

        val serverErr = ApiError(ApiErrorKind.Server, "database unavailable")
        assertEquals(
            "The server could not answer: Database unavailable. Try again in a moment.",
            describeAddressProblem(serverErr),
        )
    }

    @Test
    fun describeSignInProblemMapsMethodSpecificCases() {
        val jellyfinCleartext = ApiError(
            kind = ApiErrorKind.Invalid,
            message = "cleartext",
            status = 409,
            bodyJson = buildJsonObject { put("code", "jellyfin_cleartext") },
        )
        assertEquals(
            JELLYFIN_CLEARTEXT_MESSAGE,
            describeSignInProblem(jellyfinCleartext, ConnectMethod.Jellyfin),
        )

        val invalidCode = ApiError(ApiErrorKind.Invalid, "invalid code", status = 400)
        assertTrue(describeSignInProblem(invalidCode, ConnectMethod.Code).contains("Connect a phone"))

        val invalidLocal = ApiError(ApiErrorKind.Invalid, "bad credentials", status = 400)
        assertTrue(describeSignInProblem(invalidLocal, ConnectMethod.Local).contains("name or password"))

        val unauthorizedToken = ApiError(ApiErrorKind.Unauthorized, "unauthorized", status = 401)
        assertTrue(describeSignInProblem(unauthorizedToken, ConnectMethod.Token).contains("did not accept that token"))

        val rateLimited = ApiError(ApiErrorKind.RateLimited, "too many", status = 429)
        assertTrue(describeSignInProblem(rateLimited, ConnectMethod.Local).contains("Too many attempts"))
    }

    @Test
    fun liveStreamStatusReflectsSseConnection() {
        val connected = liveStreamStatus(sseConnected = true)
        assertEquals("Connected", connected.label)
        assertEquals(StatusTone.Success, connected.tone)
        assertTrue(connected.live)

        val polling = liveStreamStatus(sseConnected = false)
        assertEquals("Polling fallback", polling.label)
        assertEquals(StatusTone.Signal, polling.tone)
        assertFalse(polling.live)
    }

    @Test
    fun formatRoleLabelNormalizesSeparatorsAndCase() {
        assertEquals("Admin", formatRoleLabel("admin"))
        assertEquals("Library Manager", formatRoleLabel("library_manager"))
        assertEquals("Media Requester", formatRoleLabel("media-requester"))
        assertEquals("", formatRoleLabel("   "))
    }

    @Test
    fun tvPreferencesDefaultsAndPersistsValues() {
        val prefs = TvPreferences(InMemorySharedPreferences())
        assertFalse(prefs.audioPassthrough)
        assertEquals("", prefs.lastServerUrl)

        prefs.audioPassthrough = true
        prefs.lastServerUrl = "  http://192.168.1.10:8080  "

        assertTrue(prefs.audioPassthrough)
        assertEquals("http://192.168.1.10:8080", prefs.lastServerUrl)
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val map = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clear = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = null
        }

        override fun clear(): SharedPreferences.Editor = apply { clear = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clear) map.clear()
            for ((k, v) in pending) {
                if (v == null) map.remove(k) else map[k] = v
            }
        }
    }
}
