package app.constellarr.tv.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.constellarr.tv.core.api.*
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun Release.canGrab() = decision.allowed || overridable == true

@Composable
internal fun ReleasePicker(client: ApiClient, id: String, label: String, target: TvTarget?, close: () -> Unit) {
    var result by remember { mutableStateOf<SearchResults<Release>?>(null) }
    var selected by remember { mutableStateOf<Release?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(client, id, target, attempt) {
        error = null
        result = null
        try {
            result = if (target == null) MoviesApi.searchReleases(client, id)
                else TvApi.searchReleases(client, id, target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            error = e.message
        }
    }
    Dialog(onDismissRequest = { if (!busy && selected == null) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(ConstellarrColors.Background).padding(36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvSecondaryButton(if (done) "Done" else "Back", close, enabled = !busy)
                if (result != null && !done || error != null && selected == null) {
                    TvSecondaryButton("Search again", { attempt++ }, enabled = !busy)
                }
            }
            Text(label, style = ConstellarrType.Heading, maxLines = 1)
            val found = result
            when {
                done -> Text("Download queued. Follow its progress in Downloads.")
                found == null -> Text(error ?: "Searching for releases…")
                else -> {
                    if (found.failures.isNotEmpty()) Text("Some sources failed: " + found.failures.joinToString { it.indexer })
                    if (found.releases.isEmpty()) Text("No releases found.")
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(found.releases) { release ->
                            val detail = release.decision.details
                            val facts = listOfNotNull(release.protocol, release.source, detail.quality, detail.hdr,
                                detail.audio, formatBytes(release.size), release.seeders?.let { "$it seeders" },
                                if (release.pack == true) "Pack" else null).filter { it.isNotBlank() }
                            Column(Modifier.fillMaxWidth().background(ConstellarrColors.Card).padding(14.dp)) {
                                Text(release.title, style = ConstellarrType.Body)
                                Text(facts.joinToString(" · "), color = ConstellarrColors.MutedForeground)
                                if (!release.decision.allowed) Text(release.decision.reasons.joinToString(), color = ConstellarrColors.Signal)
                                TvSecondaryButton(when {
                                    release.decision.allowed -> "Select"
                                    release.canGrab() -> "Review override"
                                    else -> "Unavailable"
                                }, { selected = release }, enabled = release.canGrab() && !busy)
                            }
                        }
                    }
                }
            }
        }
    }
    selected?.let { release ->
        val override = !release.decision.allowed
        TvConfirmDialog(
            title = if (override) "Override the release decision?" else "Start download?",
            message = "Download ${release.title} (${formatBytes(release.size)}) for $label?" +
                if (override) " " + release.decision.reasons.joinToString() else "",
            confirmLabel = if (override) "Override and download" else "Download",
            destructive = override, busy = busy, error = error,
            onDismiss = { selected = null; error = null },
            onConfirm = {
                if (!busy && release.canGrab()) {
                    busy = true
                    scope.launch {
                        try {
                            if (target == null) MoviesApi.grabRelease(client, id, release)
                            else TvApi.grabRelease(client, id, target, release)
                            done = true
                            selected = null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ApiError) {
                            error = e.message
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )
    }
}
