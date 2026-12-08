package app.constellarr.tv.feature.onboarding

import android.content.Context
import android.content.SharedPreferences

// Stores non-sensitive TV preferences only; credentials live in EncryptedSharedPreferences.
class TvPreferences(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    var audioPassthrough: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_PASSTHROUGH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUDIO_PASSTHROUGH, value).apply()
        }

    var lastServerUrl: String
        get() = prefs.getString(KEY_LAST_SERVER_URL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_LAST_SERVER_URL, value.trim()).apply()
        }

    companion object {
        private const val PREFS_NAME = "constellarr_tv_prefs"
        private const val KEY_AUDIO_PASSTHROUGH = "audio_passthrough"
        private const val KEY_LAST_SERVER_URL = "last_server_url"
    }
}
