package app.constellarr.tv.player

import android.content.Context
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.videolan.libvlc.LibVLC

// libVLC draws subtitles through fontconfig, which scans every system font the first time it runs.
// On a slow TV that takes about a minute, and a player started meanwhile shows nothing until it ends.
// So the scan runs in the background from app start; once the cache exists this only checks it.
object VlcFontCache {
    private val started = AtomicBoolean(false)
    private val readyState = MutableStateFlow(false)

    // False while the scan runs. Start no player before this turns true.
    val ready: StateFlow<Boolean> = readyState.asStateFlow()

    fun warmUp(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        thread(name = "vlc-font-cache", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            } catch (_: Throwable) {
                // Ignored outside Android runtime (e.g. JVM unit tests).
            }
            try {
                val libVlc = LibVLC(appContext, arrayListOf())
                try {
                    libVlc.buildFontCache()
                } finally {
                    libVlc.release()
                }
            } catch (_: Throwable) {
                // Playback works without a prepared cache: libVLC then scans when the first player starts.
            } finally {
                readyState.value = true
            }
        }
    }
}
