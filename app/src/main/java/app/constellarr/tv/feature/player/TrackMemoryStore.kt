package app.constellarr.tv.feature.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.constellarr.tv.core.api.ApiJson

/** Keeps [TrackMemory] on this TV. It holds track choices only, nothing about the account. */
class TrackMemoryStore(private val prefs: SharedPreferences) {
    @Volatile
    private var cached: TrackMemory? = null

    fun current(): TrackMemory = cached ?: load().also { cached = it }

    fun update(change: (TrackMemory) -> TrackMemory) {
        synchronized(this) {
            val next = change(current())
            cached = next
            prefs.edit { putString(KEY, ApiJson.encodeToString(TrackMemory.serializer(), next)) }
        }
    }

    private fun load(): TrackMemory {
        val raw = prefs.getString(KEY, null) ?: return TrackMemory()
        return runCatching { ApiJson.decodeFromString(TrackMemory.serializer(), raw) }.getOrDefault(TrackMemory())
    }

    companion object {
        private const val PREFS_NAME = "constellarr_tv_tracks"
        private const val KEY = "track_memory"

        @Volatile
        private var instance: TrackMemoryStore? = null

        fun get(context: Context): TrackMemoryStore = instance ?: synchronized(this) {
            instance ?: TrackMemoryStore(
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
