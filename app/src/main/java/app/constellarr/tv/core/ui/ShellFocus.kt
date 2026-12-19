package app.constellarr.tv.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.flow.first

/**
 * How the tab bar and the screen under it share focus. Moving along the tab bar opens each tab's
 * screen under it without taking focus away from the bar; Down then enters the screen at the
 * place it registered with [ShellContentEntry].
 */
@Stable
class ShellFocus {
    var barHasFocus by mutableStateOf(false)
        internal set

    /**
     * The viewer put focus in the bar (moved up into it, or along it). The bar also takes focus by
     * default when the app opens, before any screen is ready; screens do not wait for that.
     */
    var viewerInBar by mutableStateOf(false)
        internal set

    /** Where Down from the tab bar lands on a screen the viewer has not been in yet. */
    var entry: FocusRequester? = null
        internal set
}

val LocalShellFocus = staticCompositionLocalOf<ShellFocus?> { null }

/** Registers where focus lands when the viewer comes down from the tab bar into this screen. */
@Composable
fun ShellContentEntry(requester: FocusRequester?) {
    val shell = LocalShellFocus.current ?: return
    DisposableEffect(shell, requester) {
        shell.entry = requester
        onDispose {
            if (shell.entry === requester) shell.entry = null
        }
    }
}

/**
 * Suspends while the viewer is in the tab bar. A screen that opens under the bar waits here before
 * taking focus, so moving along the bar is never interrupted.
 */
suspend fun ShellFocus?.awaitContentTurn() {
    if (this == null) return
    snapshotFlow { barHasFocus && viewerInBar }.first { !it }
}
