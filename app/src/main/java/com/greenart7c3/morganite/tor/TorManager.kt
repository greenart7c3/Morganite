package com.greenart7c3.morganite.tor

import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
import com.greenart7c3.morganite.logs.MorganiteLog
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Built-in Tor, backed by Arti (Tor in Rust) running in-process through
 * [ArtiNative]. Ported from Citrine's TorManager: a SOCKS5 proxy for outgoing
 * fetches and, when enabled, an onion service exposing the Blossom server.
 *
 * Start/stop calls are serialized: each lifecycle job waits for the previous
 * one, so the native client never sees overlapping start/stop sequences.
 */
object TorManager {
    private const val BOOTSTRAP_POLL_MS = 500L
    private const val SOCKS_BIND_ATTEMPTS = 5

    /** Port the .onion address serves the Blossom server on (plain http://<address>.onion). */
    const val ONION_VIRTUAL_PORT = 80

    // Arti generates the identity key right after startOnionService, so the
    // hostname normally shows up with the first poll. The deadline only
    // matters if the keystore write fails or the launch silently stalls.
    private const val ONION_HOSTNAME_TIMEOUT_MS = 90_000L

    // Toggling the setting or restarting the server within this window reuses
    // the bootstrapped client instead of paying a 15-30s directory download.
    private const val DESTROY_AFTER_STOP_DELAY_MS = 10_000L

    /** Directory used by the previous tor-android (C tor) TorService. */
    private const val LEGACY_TOR_SERVICE_DIR = "TorService"

    sealed interface State {
        data object Off : State
        data object Starting : State
        /** Ready for traffic; [onionHostname] is the Blossom server's .onion address, blank when not exposed. */
        data class Running(val onionHostname: String) : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _socksPort = MutableStateFlow(0)

    /** Port of the authenticated SOCKS5 listener, or 0 while there is none. */
    val socksPort: StateFlow<Int> = _socksPort.asStateFlow()

    @Volatile
    private var installedFilesDir: File? = null

    @Volatile
    private var installedDataDir: File? = null

    @Volatile
    private var installedScope: CoroutineScope? = null

    fun install(filesDir: File, dataDir: File, scope: CoroutineScope) {
        installedFilesDir = filesDir
        installedDataDir = dataDir
        installedScope = scope
    }

    private val filesDir: File
        get() = checkNotNull(installedFilesDir) { "TorManager.install() has not been called" }

    private val dataDir: File
        get() = checkNotNull(installedDataDir) { "TorManager.install() has not been called" }

    private val appScope: CoroutineScope
        get() = checkNotNull(installedScope) { "TorManager.install() has not been called" }

    @Volatile
    private var startedOrStartingJob: Job? = null

    @Volatile
    private var lastChainedLifecycleJob: Job? = null

    @Volatile
    private var pendingDestroy: Job? = null

    private val socksListenerLock = Any()

    @Volatile
    private var nativeLibraryLoaded = false

    @Volatile
    private var exposeOnion = false

    /**
     * Starts Tor, with the Blossom server's onion service when [exposeOnion] is true.
     * A no-op while Tor is already starting or running with the same [exposeOnion];
     * otherwise (re)starts it.
     */
    fun start(exposeOnion: Boolean) {
        synchronized(this) {
            val current = _state.value
            val alreadyUp = current == State.Starting || current is State.Running
            if (alreadyUp && startedOrStartingJob != null && this.exposeOnion == exposeOnion) return
            this.exposeOnion = exposeOnion
            _state.value = State.Starting
            pendingDestroy?.cancel()
            pendingDestroy = null
            startedOrStartingJob?.cancel()
            val previous = lastChainedLifecycleJob
            val newJob = appScope.launch(Dispatchers.IO) {
                previous?.join()
                run()
            }
            startedOrStartingJob = newJob
            lastChainedLifecycleJob = newJob
        }
    }

    /**
     * Stops the SOCKS listener and puts the Arti client to sleep so it stops sending
     * channel padding and running periodic background tasks.
     *
     * When [destroyClient] is true the underlying `TorClient` is destroyed immediately;
     * otherwise it is destroyed after [DESTROY_AFTER_STOP_DELAY_MS] unless [start] is
     * called again first.
     */
    fun stop(destroyClient: Boolean = false) {
        synchronized(this) {
            pendingDestroy?.cancel()
            pendingDestroy = null
            startedOrStartingJob?.cancel()
            startedOrStartingJob = null
            _state.value = State.Off
            releaseSocksPort()
            if (!nativeLibraryLoaded) return
            val previous = lastChainedLifecycleJob
            val stopJob = appScope.launch(Dispatchers.IO) {
                previous?.join()
                try {
                    synchronized(socksListenerLock) {
                        ArtiNative.stopSocksProxy()
                        releaseSocksPort()
                    }
                    ArtiNative.stopOnionService()
                    if (destroyClient) {
                        ArtiNative.destroy()
                        MorganiteLog.i(Morganite.TAG, "Built-in Tor stopped and destroyed")
                    } else {
                        ArtiNative.setDormant(1)
                        MorganiteLog.i(Morganite.TAG, "Built-in Tor stopped (dormant)")
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    MorganiteLog.e(Morganite.TAG, "Error stopping built-in Tor", e)
                }
            }
            lastChainedLifecycleJob = stopJob
            if (!destroyClient) {
                pendingDestroy = appScope.launch(Dispatchers.IO) {
                    val self = coroutineContext[Job]
                    delay(DESTROY_AFTER_STOP_DELAY_MS)
                    stopJob.join()
                    synchronized(this@TorManager) {
                        val startOrStopArrivedWhileWaiting =
                            !isActive || startedOrStartingJob != null || pendingDestroy !== self
                        if (startOrStopArrivedWhileWaiting) return@launch
                        pendingDestroy = null
                        val prev = lastChainedLifecycleJob
                        lastChainedLifecycleJob = appScope.launch(Dispatchers.IO) {
                            prev?.join()
                            try {
                                ArtiNative.destroy()
                                MorganiteLog.i(Morganite.TAG, "Built-in Tor client destroyed after idle stop")
                            } catch (e: Throwable) {
                                if (e is CancellationException) throw e
                                MorganiteLog.e(Morganite.TAG, "Error destroying idle built-in Tor client", e)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun run() {
        try {
            startTor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable: a missing/broken native library surfaces as an Error
            // (UnsatisfiedLinkError, ExceptionInInitializerError).
            MorganiteLog.e(Morganite.TAG, "Failed to start built-in Tor", e)
            fail(e.message)
        }
    }

    private suspend fun startTor() {
        if (!initializeArti()) return

        val port = bindSocksProxy() ?: return
        MorganiteLog.i(Morganite.TAG, "Built-in Tor SOCKS proxy on port $port")

        val exposeOnion = exposeOnion
        if (exposeOnion) {
            val result = ArtiNative.startOnionService(ONION_VIRTUAL_PORT, BLOSSOM_SERVER_PORT)
            if (result != 0) {
                fail("onion service start failed ($result)")
                return
            }
        } else {
            ArtiNative.stopOnionService()
        }

        // The SOCKS listener accepts connections right away (each one waits for
        // its circuit), but report Running only once Arti can carry traffic and,
        // for the onion service, once its address is readable from the keystore.
        val startContext = currentCoroutineContext()
        val hostname = if (exposeOnion) {
            withTimeoutOrNull(ONION_HOSTNAME_TIMEOUT_MS) { awaitReady(exposeOnion = true) } ?: run {
                fail("onion address unavailable")
                return
            }
        } else {
            awaitReady(exposeOnion = false)
        }
        // Under the lock stop() takes, so a stop that already set Off is not overwritten.
        synchronized(this) {
            if (startContext.isActive) _state.value = State.Running(hostname)
        }
        if (hostname.isNotBlank()) {
            MorganiteLog.i(Morganite.TAG, "Blossom server reachable at http://$hostname")
        }
    }

    /** Polls until Arti can carry traffic (and, when [exposeOnion], the .onion address exists); returns it. */
    private suspend fun awaitReady(exposeOnion: Boolean): String {
        var lastLoggedPercent = -1
        var bootstrapped = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (ArtiNative.isBootstrapped() == 1) {
                if (!bootstrapped) {
                    bootstrapped = true
                    MorganiteLog.i(Morganite.TAG, "Built-in Tor bootstrapped")
                }
                if (!exposeOnion) return ""
                ArtiNative.getOnionHostname().takeIf { it.isNotBlank() }?.let { return it }
            } else {
                val percent = ArtiNative.bootstrapProgressPermille() / 10
                if (percent >= lastLoggedPercent + 10) {
                    lastLoggedPercent = percent
                    MorganiteLog.d(Morganite.TAG, "Built-in Tor bootstrapping: $percent%")
                }
            }
            delay(BOOTSTRAP_POLL_MS)
        }
    }

    private suspend fun initializeArti(): Boolean {
        ArtiNative.setLogCallback { line -> MorganiteLog.d(Morganite.TAG, line) }
        nativeLibraryLoaded = true
        currentCoroutineContext().ensureActive()
        MorganiteLog.i(Morganite.TAG, "Starting built-in Tor: ${ArtiNative.getVersion()}")

        deleteLegacyTorServiceData()
        val dataDir = File(filesDir, "arti").apply { mkdirs() }
        val result = ArtiNative.initialize(dataDir.absolutePath)
        if (result != 0) {
            fail("Arti failed to initialize ($result)")
            return false
        }
        currentCoroutineContext().ensureActive()
        // Wake a client a previous stop() left dormant.
        ArtiNative.setDormant(0)
        return true
    }

    private suspend fun bindSocksProxy(): Int? {
        val startContext = currentCoroutineContext()
        repeat(SOCKS_BIND_ATTEMPTS) {
            val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
            val (username, password) = TorSocksAuthenticator.newCredentials()
            val bound = synchronized(socksListenerLock) {
                if (!startContext.isActive) return null
                val result = ArtiNative.startSocksProxy(port, username, password)
                if (result != 0) {
                    MorganiteLog.e(Morganite.TAG, "Failed to bind the Tor SOCKS proxy on port $port ($result)")
                    false
                } else {
                    // Credentials first, so no dial reaches the port before the
                    // authenticator can answer for it.
                    TorSocksAuthenticator.install()
                    TorSocksAuthenticator.set(port, username, password)
                    _socksPort.value = port
                    true
                }
            }
            if (bound) return port
        }
        if (startContext.isActive) {
            fail("Could not open the Tor SOCKS port")
        }
        return null
    }

    private fun releaseSocksPort() {
        _socksPort.value = 0
        TorSocksAuthenticator.clear()
    }

    private fun fail(message: String?) {
        _state.value = State.Error(message ?: "tor error")
        releaseSocksPort()
    }

    /** Removes what tor-android's C tor left behind; Arti does not reuse it. */
    private fun deleteLegacyTorServiceData() {
        val dir = File(dataDir, "app_$LEGACY_TOR_SERVICE_DIR")
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
                .onSuccess { MorganiteLog.i(Morganite.TAG, "Removed legacy tor-android data") }
        }
    }
}
