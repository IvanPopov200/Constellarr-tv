package app.constellarr.tv.core.session

import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.AuthApi
import app.constellarr.tv.core.api.AuthUser
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.defaultOkHttpClient
import app.constellarr.tv.core.api.streamEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient

sealed interface SessionState {
    data object Loading : SessionState
    data class SignedOut(val savedProblem: String? = null) : SessionState
    data class SignedIn(
        val connection: SavedConnection,
        val user: AuthUser?,
        val unreachable: Boolean,
        val api: ApiClient,
    ) : SessionState
}

typealias EventStreamer = suspend (
    client: ApiClient,
    onOpen: () -> Unit,
    onEvent: suspend (ServerEvent) -> Unit,
    idleTimeoutMs: Long,
) -> Unit

class SessionManager(
    private val store: CredentialStore,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val sseIdleTimeoutMs: Long = 50_000L,
    private val recheckTimeoutMs: Long = 15_000L,
    private val revokeTimeoutMs: Long = 5_000L,
    private val sseInitialBackoffMs: Long = 2_000L,
    private val sseMaxBackoffMs: Long = 30_000L,
    private val eventStreamer: EventStreamer = ::streamEvents,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    private val _sseConnected = MutableStateFlow(false)
    val sseConnected: StateFlow<Boolean> = _sseConnected.asStateFlow()

    private val mutationMutex = Mutex()
    private val checkLock = Any()

    @Volatile
    private var isForeground: Boolean = true
    private var sseJob: Job? = null
    private val sseGeneration = AtomicLong(0L)
    private var recheckJob: Job? = null
    private var recheckTarget: SavedConnection? = null
    private var recheckAgain: Boolean = false

    val initialLoadJob: Job

    init {
        initialLoadJob = scope.launch { loadInitial() }
    }

    fun can(permission: String): Boolean {
        val signedIn = _state.value as? SessionState.SignedIn ?: return false
        return signedIn.user?.permissions?.contains(permission) == true
    }

    private fun createApiClient(connection: SavedConnection): ApiClient = ApiClient(
        serverUrl = connection.serverUrl,
        token = connection.token,
        httpClient = httpClient,
        onAuthFailure = { status ->
            if (status == 401 || status == 403) {
                recheckAuth()
            }
        },
    )

    private suspend fun loadInitial() {
        val loaded = try {
            mutationMutex.withLock { store.load() }
        } catch (e: SavedAddressRefusedException) {
            _state.value = SessionState.SignedOut(savedProblem = e.message)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _state.value = SessionState.SignedOut(
                savedProblem = "Could not read the saved connection. Connect again.",
            )
            return
        }

        if (loaded == null) {
            if (_state.value is SessionState.Loading) {
                _state.value = SessionState.SignedOut()
            }
            return
        }

        val api = createApiClient(loaded)
        _state.value = SessionState.SignedIn(
            connection = loaded,
            user = null,
            unreachable = false,
            api = api,
        )
        recheckAuth()
        if (isForeground) {
            startSseFor(loaded, api)
        }
    }

    suspend fun connect(saved: SavedConnection) {
        val verifyClient = ApiClient(
            serverUrl = saved.serverUrl,
            token = saved.token,
            httpClient = httpClient,
        )
        val user = AuthApi.me(verifyClient)

        mutationMutex.withLock {
            store.save(saved)
            cancelRecheck()
            stopSse()
            val api = createApiClient(saved)
            _state.value = SessionState.SignedIn(
                connection = saved,
                user = user,
                unreachable = false,
                api = api,
            )
            if (isForeground) {
                startSseFor(saved, api)
            }
        }
    }

    suspend fun signOut(): SignOutResult {
        val current = _state.value as? SessionState.SignedIn
            ?: return SignOutResult(tokenStatus = TokenSignOutStatus.Revoked, forgotten = true)

        val connection = current.connection
        val revokeClient = current.api.withoutAuthCallback()

        cancelRecheck()
        stopSse()
        _state.value = SessionState.SignedOut(savedProblem = null)

        val revokeDeferred = if (connection.minted) {
            scope.async {
                val revoked = withTimeoutOrNull(revokeTimeoutMs) {
                    try {
                        AuthApi.revokeDevice(revokeClient)
                        true
                    } catch (e: ApiError) {
                        // A token the server already rejects is effectively revoked.
                        e.kind == ApiErrorKind.Unauthorized
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        false
                    }
                } ?: false
                if (revoked) TokenSignOutStatus.Revoked else TokenSignOutStatus.Unrevoked
            }
        } else {
            null
        }

        val forgotten = clearStoreIfSignedOut()
        val tokenStatus = revokeDeferred?.await() ?: TokenSignOutStatus.Kept
        return SignOutResult(tokenStatus = tokenStatus, forgotten = forgotten)
    }

    fun recheckAuth() {
        val current = _state.value as? SessionState.SignedIn ?: return
        val targetConnection = current.connection
        val checkClient = current.api.withoutAuthCallback()

        synchronized(checkLock) {
            if (recheckJob?.isActive == true && recheckTarget == targetConnection) {
                recheckAgain = true
                return
            }
            recheckJob?.cancel()
            recheckTarget = targetConnection
            recheckAgain = false

            if (current.unreachable) {
                updateIfSameConnection(targetConnection) { it.copy(unreachable = false) }
            }

            recheckJob = scope.launch {
                try {
                    val user = withTimeout(recheckTimeoutMs) {
                        AuthApi.me(checkClient)
                    }
                    updateIfSameConnection(targetConnection) {
                        it.copy(user = user, unreachable = false)
                    }
                } catch (e: ApiError) {
                    if (e.kind == ApiErrorKind.Unauthorized) {
                        forgetConnection(targetConnection)
                    } else {
                        updateIfSameConnection(targetConnection) { it.copy(unreachable = true) }
                    }
                } catch (_: TimeoutCancellationException) {
                    updateIfSameConnection(targetConnection) { it.copy(unreachable = true) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    updateIfSameConnection(targetConnection) { it.copy(unreachable = true) }
                } finally {
                    val runAgain = synchronized(checkLock) {
                        val again = recheckAgain && recheckTarget == targetConnection
                        recheckAgain = false
                        recheckJob = null
                        recheckTarget = null
                        again
                    }
                    if (runAgain && (_state.value as? SessionState.SignedIn)?.connection == targetConnection) {
                        recheckAuth()
                    }
                }
            }
        }
    }

    fun onForeground() {
        isForeground = true
        val current = _state.value as? SessionState.SignedIn ?: return
        if (sseJob?.isActive != true) {
            startSseFor(current.connection, current.api)
        }
        if (current.user == null || current.unreachable) {
            recheckAuth()
        }
    }

    fun onBackground() {
        isForeground = false
        stopSse()
    }

    private fun updateIfSameConnection(
        connection: SavedConnection,
        transform: (SessionState.SignedIn) -> SessionState.SignedIn,
    ) {
        val current = _state.value as? SessionState.SignedIn ?: return
        if (current.connection == connection) {
            _state.value = transform(current)
        }
    }

    private suspend fun forgetConnection(connection: SavedConnection) {
        val current = _state.value as? SessionState.SignedIn ?: return
        if (current.connection != connection) return
        stopSse()
        _state.value = SessionState.SignedOut(savedProblem = null)
        clearStoreIfSignedOut()
    }

    private suspend fun clearStoreIfSignedOut(): Boolean = try {
        mutationMutex.withLock {
            if (_state.value is SessionState.SignedOut) {
                store.clear()
            }
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

    private fun cancelRecheck() {
        synchronized(checkLock) {
            recheckAgain = false
            recheckTarget = null
            recheckJob?.cancel()
            recheckJob = null
        }
    }

    private fun stopSse() {
        sseGeneration.incrementAndGet()
        sseJob?.cancel()
        sseJob = null
        _sseConnected.value = false
    }

    private fun startSseFor(connection: SavedConnection, api: ApiClient) {
        stopSse()
        val generation = sseGeneration.incrementAndGet()
        val streamClient = api.withoutAuthCallback()
        sseJob = scope.launch {
            var attempt = 0
            while (
                isActive &&
                isForeground &&
                sseGeneration.get() == generation &&
                (_state.value as? SessionState.SignedIn)?.connection == connection
            ) {
                try {
                    eventStreamer(
                        streamClient,
                        {
                            attempt = 0
                            if (sseGeneration.get() == generation) {
                                _sseConnected.value = true
                            }
                        },
                        { event ->
                            if (sseGeneration.get() != generation) return@eventStreamer
                            _events.tryEmit(event)
                            if (event is ServerEvent.AccountChanged || event is ServerEvent.SignedOut) {
                                recheckAuth()
                            }
                        },
                        sseIdleTimeoutMs,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiError) {
                    if (e.kind == ApiErrorKind.Unauthorized && sseGeneration.get() == generation) {
                        recheckAuth()
                    }
                } catch (_: Throwable) {
                    // Treated as transient disconnect; loop backs off and retries.
                } finally {
                    if (sseGeneration.get() == generation) {
                        _sseConnected.value = false
                    }
                }

                if (
                    !isActive ||
                    !isForeground ||
                    sseGeneration.get() != generation ||
                    (_state.value as? SessionState.SignedIn)?.connection != connection
                ) {
                    break
                }
                val shift = attempt.coerceAtMost(10)
                val waitMs = minOf(sseMaxBackoffMs, sseInitialBackoffMs * (1L shl shift))
                attempt++
                delay(waitMs)
            }
        }
    }
}
