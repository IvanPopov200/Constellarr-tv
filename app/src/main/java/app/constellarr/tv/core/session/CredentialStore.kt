package app.constellarr.tv.core.session

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.constellarr.tv.core.api.ApiJson
import app.constellarr.tv.core.api.normalizeServerUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

interface CredentialStore {
    suspend fun load(): SavedConnection?
    suspend fun save(connection: SavedConnection)
    suspend fun clear()
}

@Suppress("DEPRECATION")
class EncryptedCredentialStore(
    context: Context,
    private val fileName: String = DEFAULT_PREFS_NAME,
    private val retryDelayMs: Long = 500L,
    private val maxDeleteAttempts: Int = 3,
) : CredentialStore {
    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            fileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override suspend fun load(): SavedConnection? = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_CONNECTION, null) ?: return@withContext null
        val saved = try {
            ApiJson.decodeFromString(SavedConnection.serializer(), raw)
        } catch (_: Exception) {
            return@withContext null
        }
        val normalized = normalizeServerUrl(saved.serverUrl)
            .getOrElse { throw SavedAddressRefusedException(saved.serverUrl) }
        if (saved.token.isBlank()) return@withContext null
        saved.copy(serverUrl = normalized)
    }

    override suspend fun save(connection: SavedConnection) {
        withContext(Dispatchers.IO) {
            val encoded = ApiJson.encodeToString(SavedConnection.serializer(), connection)
            val committed = prefs.edit().putString(KEY_CONNECTION, encoded).commit()
            if (!committed) {
                throw IllegalStateException("Failed to persist connection to encrypted storage.")
            }
        }
    }

    override suspend fun clear() {
        var lastError: Throwable? = null
        for (attempt in 1..maxDeleteAttempts) {
            try {
                withContext(Dispatchers.IO) {
                    val committed = prefs.edit().remove(KEY_CONNECTION).commit()
                    if (!committed) {
                        throw IllegalStateException("Failed to remove connection from encrypted storage.")
                    }
                }
                return
            } catch (t: Throwable) {
                lastError = t
                if (attempt < maxDeleteAttempts) {
                    delay(retryDelayMs)
                }
            }
        }
        throw lastError ?: IllegalStateException("Failed to remove connection from encrypted storage.")
    }

    companion object {
        private const val DEFAULT_PREFS_NAME = "constellarr_tv_credentials"
        private const val KEY_CONNECTION = "constellarr.connection"
    }
}
