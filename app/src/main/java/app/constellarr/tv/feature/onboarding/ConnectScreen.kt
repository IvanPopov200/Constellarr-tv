package app.constellarr.tv.feature.onboarding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.AuthApi
import app.constellarr.tv.core.api.AuthStatus
import app.constellarr.tv.core.api.SignInMethod
import app.constellarr.tv.core.api.deviceDisplayName
import app.constellarr.tv.core.api.normalizePairingCode
import app.constellarr.tv.core.api.normalizeServerUrl
import app.constellarr.tv.core.api.parsePastedToken
import app.constellarr.tv.core.api.sendsInTheClear
import app.constellarr.tv.core.session.SavedConnection
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ConstellarrBrandMark
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.tvDpadTextNavigation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class CheckedServer(
    val serverUrl: String,
    val status: AuthStatus,
)

private data class PendingCleartextSubmit(
    val serverUrl: String,
    val method: ConnectMethod,
    val pastedConnection: SavedConnection?,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    sessionManager: SessionManager,
    savedProblem: String?,
) {
    val firstFieldFocus = remember { FocusRequester() }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { TvPreferences(context) }

    var address by remember { mutableStateOf(prefs.lastServerUrl) }
    var server by remember { mutableStateOf<CheckedServer?>(null) }
    var selectedMethod by remember { mutableStateOf(ConnectMethod.Code) }
    var username by remember { mutableStateOf("") }
    val passwordState = rememberTextFieldState()
    var code by remember { mutableStateOf("") }
    val tokenState = rememberTextFieldState()
    var addressError by remember { mutableStateOf<String?>(null) }
    var signInError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var pendingCleartext by remember { mutableStateOf<PendingCleartextSubmit?>(null) }

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
        busy = false
    }

    fun clearTypedSecrets(clearUsername: Boolean = false) {
        if (clearUsername) {
            username = ""
        }
        passwordState.clearText()
        code = ""
        tokenState.clearText()
        signInError = null
        pendingCleartext = null
    }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
        }
    }

    LaunchedEffect(passwordState.text, tokenState.text) {
        signInError = null
    }

    fun checkServer(rawAddress: String) {
        val normalized = normalizeServerUrl(rawAddress).getOrElse { err ->
            addressError = err.message ?: "Enter a valid server address."
            return
        }
        cancelActiveJob()
        addressError = null
        signInError = null
        busy = true
        lateinit var launched: Job
        launched = scope.launch {
            try {
                val status = AuthApi.status(ApiClient(normalized))
                prefs.lastServerUrl = normalized
                address = normalized
                server = CheckedServer(serverUrl = normalized, status = status)
                selectedMethod = resolveConnectMethod(selectedMethod, status.jellyfin)
                clearTypedSecrets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                server = null
                addressError = describeAddressProblem(e)
            } finally {
                if (activeJob === launched) {
                    activeJob = null
                    busy = false
                }
            }
        }
        activeJob = launched
    }

    fun executeSubmit(
        serverUrl: String,
        method: ConnectMethod,
        pastedConnection: SavedConnection?,
    ) {
        cancelActiveJob()
        signInError = null
        busy = true
        val submittedName = username.trim()
        val submittedPassword = passwordState.text.toString()
        val submittedCode = normalizePairingCode(code)
        val submittedToken = tokenState.text.toString()
        val device = deviceDisplayName(Build.MODEL)

        lateinit var launched: Job
        launched = scope.launch {
            try {
                val connection = when (method) {
                    ConnectMethod.Code -> {
                        val access = AuthApi.pair(
                            client = ApiClient(serverUrl),
                            code = submittedCode,
                            device = device,
                        )
                        SavedConnection(serverUrl = serverUrl, token = access.token, minted = true)
                    }
                    ConnectMethod.Local, ConnectMethod.Jellyfin -> {
                        val access = AuthApi.signIn(
                            client = ApiClient(serverUrl),
                            name = submittedName,
                            password = submittedPassword,
                            method = if (method == ConnectMethod.Jellyfin) SignInMethod.Jellyfin else SignInMethod.Local,
                            device = device,
                        )
                        SavedConnection(serverUrl = serverUrl, token = access.token, minted = true)
                    }
                    ConnectMethod.Token -> {
                        pastedConnection ?: parsePastedToken(submittedToken, serverUrl).getOrThrow()
                    }
                }
                prefs.lastServerUrl = connection.serverUrl
                sessionManager.connect(connection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                signInError = describeSignInProblem(e, method)
            } finally {
                if (activeJob === launched) {
                    activeJob = null
                    busy = false
                }
            }
        }
        activeJob = launched
    }

    fun requestSubmit(checked: CheckedServer, method: ConnectMethod) {
        if (busy) return
        val currentPassword = passwordState.text.toString()
        val currentToken = tokenState.text.toString()
        if (!isConnectFormReady(method, username, currentPassword, code, currentToken)) return

        val pasted = if (method == ConnectMethod.Token) {
            parsePastedToken(currentToken, checked.serverUrl).getOrElse { err ->
                signInError = err.message ?: "Enter an API token or paste setup text."
                return
            }
        } else {
            null
        }

        val targetUrl = pasted?.serverUrl ?: checked.serverUrl
        signInError = null
        if (sendsInTheClear(targetUrl)) {
            pendingCleartext = PendingCleartextSubmit(
                serverUrl = targetUrl,
                method = method,
                pastedConnection = pasted,
            )
        } else {
            executeSubmit(targetUrl, method, pasted)
        }
    }

    val cardShape = RoundedCornerShape(ConstellarrRadius.Xxl)
    val serverRowShape = RoundedCornerShape(ConstellarrRadius.Lg)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background)
            .background(
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = 0.05f),
                    0.45f to Color.Transparent,
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(ConstellarrColors.Card)
                    .border(1.dp, ConstellarrColors.Border, cardShape)
                    .padding(ConstellarrSpace.Xxl),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(ConstellarrRadius.Md))
                            .background(ConstellarrColors.Raised)
                            .border(1.dp, ConstellarrColors.BorderStrong, RoundedCornerShape(ConstellarrRadius.Md)),
                        contentAlignment = Alignment.Center,
                    ) {
                        ConstellarrBrandMark(
                            modifier = Modifier.size(22.dp),
                            color = ConstellarrColors.Foreground,
                        )
                    }
                    Text(
                        text = "Constellarr",
                        style = ConstellarrType.Heading.copy(color = ConstellarrColors.Foreground),
                    )
                }

                if (!savedProblem.isNullOrBlank()) {
                    TvCallout(
                        title = "Signed out",
                        message = savedProblem,
                        tone = StatusTone.Signal,
                    )
                }

                val currentServer = server
                // Every step opens with focus on its first field, so the remote works straight away.
                val stepKey = if (currentServer == null) "address" else "sign-in"
                LaunchedEffect(stepKey) {
                    withFrameNanos { }
                    try {
                        firstFieldFocus.requestFocus()
                    } catch (_: IllegalStateException) {
                        // This step has no field (for example "finish setup in the web app").
                    }
                }
                if (currentServer == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xs)) {
                        Text(
                            text = "Connect to Constellarr",
                            style = ConstellarrType.PageTitle,
                        )
                        Text(
                            text = "Enter the address of your Constellarr server, the one you open in a browser.",
                            style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                        )
                    }

                    TvOnboardingTextField(
                        value = address,
                        onValueChange = { next ->
                            cancelActiveJob()
                            address = next
                            addressError = null
                        },
                        label = "Server address",
                        placeholder = "http://192.168.1.10:8080",
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                        onImeAction = { checkServer(address) },
                        isError = addressError != null,
                        // An empty address needs typing; a remembered one only needs Continue, so the
                        // on-screen keyboard does not pop up for nothing.
                        focusRequester = if (address.isBlank()) firstFieldFocus else null,
                    )

                    if (!addressError.isNullOrBlank()) {
                        TvCallout(
                            title = "Could not reach server",
                            message = addressError,
                            tone = StatusTone.Destructive,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TvPrimaryButton(
                            modifier = if (address.isNotBlank()) Modifier.focusRequester(firstFieldFocus) else Modifier,
                            label = "Continue",
                            busy = busy,
                            enabled = address.isNotBlank() && !busy,
                            onClick = { checkServer(address) },
                        )
                    }
                } else {
                    val methods = remember(currentServer.status.jellyfin) {
                        availableConnectMethods(currentServer.status.jellyfin)
                    }
                    val method = resolveConnectMethod(selectedMethod, currentServer.status.jellyfin)

                    Text(
                        text = "Sign in",
                        style = ConstellarrType.PageTitle,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(serverRowShape)
                            .background(ConstellarrColors.Inset)
                            .border(1.dp, ConstellarrColors.Border, serverRowShape)
                            .padding(horizontal = ConstellarrSpace.Lg, vertical = ConstellarrSpace.Md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = ConstellarrSpace.Md),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Server",
                                style = ConstellarrType.Caption,
                            )
                            Text(
                                text = currentServer.serverUrl,
                                style = ConstellarrType.Label.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TvSecondaryButton(
                            label = "Change server",
                            enabled = !busy,
                            onClick = {
                                cancelActiveJob()
                                server = null
                                clearTypedSecrets(clearUsername = true)
                            },
                        )
                    }

                    if (currentServer.status.setupRequired) {
                        TvCallout(
                            title = "Finish setup in the web app",
                            message = "This server has no accounts yet. Open its address in a browser, create the administrator account, then check again.",
                            tone = StatusTone.Signal,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TvPrimaryButton(
                                label = "Check again",
                                busy = busy,
                                enabled = !busy,
                                onClick = { checkServer(currentServer.serverUrl) },
                            )
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                        ) {
                            methods.forEach { option ->
                                TvFilterChip(
                                    label = option.label,
                                    selected = option == method,
                                    // Step two opens on the chosen sign-in method, not inside a text field.
                                    modifier = if (option == method) Modifier.focusRequester(firstFieldFocus) else Modifier,
                                    onClick = {
                                        if (option != method) {
                                            cancelActiveJob()
                                            selectedMethod = option
                                            clearTypedSecrets()
                                        }
                                    },
                                )
                            }
                        }

                        when (method) {
                            ConnectMethod.Code -> {
                                Text(
                                    text = "In Constellarr web, open Settings → Connect a phone and enter the code.",
                                    style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                                )
                                TvOnboardingTextField(
                                    value = code,
                                    onValueChange = { next ->
                                        code = next
                                        signInError = null
                                    },
                                    label = "Pairing code",
                                    placeholder = "ABCD-1234",
                                    capitalization = KeyboardCapitalization.Characters,
                                    imeAction = ImeAction.Go,
                                    onImeAction = { requestSubmit(currentServer, method) },
                                )
                            }
                            ConnectMethod.Local, ConnectMethod.Jellyfin -> {
                                TvOnboardingTextField(
                                    value = username,
                                    onValueChange = { next ->
                                        username = next
                                        signInError = null
                                    },
                                    label = "Account name",
                                    imeAction = ImeAction.Next,
                                    onImeAction = { focusManager.moveFocus(FocusDirection.Down) },
                                )
                                TvOnboardingSecretField(
                                    state = passwordState,
                                    label = if (method == ConnectMethod.Jellyfin) "Password (if set)" else "Password",
                                    imeAction = ImeAction.Go,
                                    onImeAction = { requestSubmit(currentServer, method) },
                                )
                            }
                            ConnectMethod.Token -> {
                                Text(
                                    text = "Paste an API token or setup text copied from Settings in the web app. For playback, use a pairing code or account.",
                                    style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                                )
                                TvOnboardingSecretField(
                                    state = tokenState,
                                    label = "Token or setup text",
                                    placeholder = "ctlr_…",
                                    imeAction = ImeAction.Go,
                                    onImeAction = { requestSubmit(currentServer, method) },
                                )
                            }
                        }

                        if (!signInError.isNullOrBlank()) {
                            TvCallout(
                                title = "Could not sign in",
                                message = signInError,
                                tone = StatusTone.Destructive,
                            )
                        }

                        val ready = isConnectFormReady(
                            method = method,
                            username = username,
                            password = passwordState.text.toString(),
                            code = code,
                            token = tokenState.text.toString(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TvPrimaryButton(
                                label = method.submitLabel,
                                busy = busy,
                                enabled = ready && !busy,
                                onClick = { requestSubmit(currentServer, method) },
                            )
                        }
                    }
                }
            }
        }
    }

    val cleartext = pendingCleartext
    if (cleartext != null) {
        TvConfirmDialog(
            title = "Not encrypted",
            message = cleartextWarningMessage(cleartext.serverUrl, cleartext.method),
            confirmLabel = "Send anyway",
            cancelLabel = "Cancel",
            destructive = true,
            onConfirm = {
                pendingCleartext = null
                executeSubmit(cleartext.serverUrl, cleartext.method, cleartext.pastedConnection)
            },
            onDismiss = { pendingCleartext = null },
        )
    }
}

@Composable
private fun onboardingTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = ConstellarrColors.Card,
    unfocusedContainerColor = ConstellarrColors.Card,
    disabledContainerColor = ConstellarrColors.Inset,
    errorContainerColor = ConstellarrColors.Card,
    focusedBorderColor = Color.White,
    unfocusedBorderColor = ConstellarrColors.BorderStrong,
    errorBorderColor = ConstellarrColors.Destructive,
    focusedTextColor = ConstellarrColors.Foreground,
    unfocusedTextColor = ConstellarrColors.Foreground,
    cursorColor = ConstellarrColors.Foreground,
    focusedLabelColor = Color.White,
    unfocusedLabelColor = ConstellarrColors.MutedForeground,
    errorLabelColor = ConstellarrColors.Destructive,
    focusedPlaceholderColor = ConstellarrColors.FaintForeground,
    unfocusedPlaceholderColor = ConstellarrColors.FaintForeground,
)

@Composable
private fun TvOnboardingTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    imeAction: ImeAction = ImeAction.Done,
    isError: Boolean = false,
    onImeAction: () -> Unit = {},
    focusRequester: FocusRequester? = null,
) {
    val fieldShape = RoundedCornerShape(ConstellarrRadius.Md)
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .tvDpadTextNavigation(focusManager),
        singleLine = true,
        isError = isError,
        textStyle = ConstellarrType.Body,
        label = {
            Text(
                text = label,
                style = ConstellarrType.Label,
            )
        },
        placeholder = placeholder?.let { hint ->
            {
                Text(
                    text = hint,
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.FaintForeground),
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            capitalization = capitalization,
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(
            onGo = { onImeAction() },
            onNext = { onImeAction() },
            onDone = { onImeAction() },
        ),
        shape = fieldShape,
        colors = onboardingTextFieldColors(),
    )
}

@Composable
private fun TvOnboardingSecretField(
    state: TextFieldState,
    label: String,
    placeholder: String? = null,
    imeAction: ImeAction = ImeAction.Go,
    onImeAction: () -> Unit = {},
    focusRequester: FocusRequester? = null,
) {
    val fieldShape = RoundedCornerShape(ConstellarrRadius.Md)
    val focusManager = LocalFocusManager.current
    OutlinedSecureTextField(
        state = state,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .tvDpadTextNavigation(focusManager),
        textStyle = ConstellarrType.Body,
        label = {
            Text(
                text = label,
                style = ConstellarrType.Label,
            )
        },
        placeholder = placeholder?.let { hint ->
            {
                Text(
                    text = hint,
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.FaintForeground),
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = imeAction,
        ),
        onKeyboardAction = { onImeAction() },
        shape = fieldShape,
        colors = onboardingTextFieldColors(),
    )
}
