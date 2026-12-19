package app.constellarr.tv.feature.explore

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.ui.MarqueeConfirmSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** "Request The Bear (all seasons, including future seasons)?" */
internal fun requestScopeLabel(card: ExploreCard, seasons: List<Int>): String = when {
    card.mediaType != "tv" -> card.title
    seasons.isEmpty() -> "${card.title} (all seasons, including future seasons)"
    seasons.size == 1 -> "${card.title} (season ${seasons.first()})"
    else -> "${card.title} (seasons ${seasons.sorted().joinToString()})"
}

/**
 * Confirms a request before it is sent. Nothing reaches the server until the viewer confirms,
 * and a failure stays on the sheet so they can retry or cancel.
 */
@Composable
internal fun ExploreRequestSheet(
    signedIn: SessionState.SignedIn,
    card: ExploreCard,
    onRequested: (ExploreCard) -> Unit,
    onDismiss: () -> Unit,
    seasons: List<Int> = emptyList(),
    manual: Boolean = false,
    extra: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(card) { mutableStateOf(false) }
    var error by remember(card) { mutableStateOf<String?>(null) }
    MarqueeConfirmSheet(
        title = if (manual) "Choose a release for ${card.title}?" else "Request ${requestScopeLabel(card, seasons)}?",
        message = if (manual) {
            "Constellarr adds this title for manual selection. No download starts until you confirm a release."
        } else {
            "Your request goes to an administrator for approval. When it is ready, it shows up in your library."
        },
        confirmLabel = if (manual) "Continue" else "Request",
        busy = busy,
        error = error,
        extra = extra,
        onDismiss = onDismiss,
        onConfirm = {
            if (!busy) {
                busy = true
                error = null
                scope.launch {
                    try {
                        val updated = DiscoveryApi.acquire(signedIn.api, card, manual, seasons)
                        onRequested(updated)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = describeApiError(e)
                    } finally {
                        busy = false
                    }
                }
            }
        },
    )
}
