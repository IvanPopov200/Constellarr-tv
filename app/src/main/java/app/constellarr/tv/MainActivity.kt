package app.constellarr.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import app.constellarr.tv.core.session.EncryptedCredentialStore
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.theme.ConstellarrTvTheme
import app.constellarr.tv.feature.onboarding.TvPreferences
import app.constellarr.tv.navigation.ConstellarrTvRoot
import app.constellarr.tv.player.VlcFontCache

class MainActivity : ComponentActivity() {
    private lateinit var sessionManager: SessionManager
    private lateinit var tvPreferences: TvPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VlcFontCache.warmUp(applicationContext)
        tvPreferences = TvPreferences(applicationContext)
        sessionManager = SessionManager(
            store = EncryptedCredentialStore(applicationContext),
            scope = lifecycleScope,
        )

        setContent {
            ConstellarrTvTheme {
                var audioPassthrough by remember { mutableStateOf(tvPreferences.audioPassthrough) }
                ConstellarrTvRoot(
                    sessionManager = sessionManager,
                    audioPassthrough = audioPassthrough,
                    onAudioPassthroughChange = { enabled ->
                        audioPassthrough = enabled
                        tvPreferences.audioPassthrough = enabled
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        sessionManager.onForeground()
    }

    override fun onStop() {
        sessionManager.onBackground()
        super.onStop()
    }
}
