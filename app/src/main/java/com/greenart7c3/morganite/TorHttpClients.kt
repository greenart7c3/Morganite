package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.tor.TorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

private const val TOR_CONNECT_TIMEOUT_MS = 60_000L
private const val TOR_READ_TIMEOUT_MS = 60_000L
private const val TOR_CALL_TIMEOUT_MS = 5 * 60_000L
private const val TOR_BOOTSTRAP_TIMEOUT_MS = 60_000L
private const val FAIL_CLOSED_SOCKS_PORT = 1

internal class TorHttpClients(
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
) {
    @Volatile
    private var rootClient = OkHttpClient.Builder().build()

    @Volatile
    private var torClient = OkHttpClient.Builder().build()

    private val torStartMutex = Mutex()
    private var clientsBuiltFor: Pair<Pair<Boolean, Boolean>, Int>? = null

    init {
        updateClients()
        observeSocksPortChanges()
        observeTorSettingTransitions()
    }

    fun relayClient(): OkHttpClient = if (settingsStore.settings.value.useTor) torClient else rootClient

    fun blobFetchClient(useTor: Boolean): OkHttpClient {
        val base = if (useTor) torClient else rootClient
        return base.newBuilder().addNetworkInterceptor(PrivateAddressGuard).build()
    }

    fun startTorIfNeeded() {
        val settings = settingsStore.settings.value
        if (settings.needsTor) {
            TorManager.start(settings.exposesOnion)
        }
        updateClients()
    }

    fun stopTorIfRunning() {
        if (TorManager.state.value != TorManager.State.Off) {
            TorManager.stop()
        }
    }

    suspend fun ensureTorReady() {
        if (TorManager.state.value !is TorManager.State.Running) {
            awaitTorBootstrapUnderLock()
        }
        updateClients()
    }

    @Synchronized
    fun updateClients() {
        val settings = settingsStore.settings.value
        val socksPort = TorManager.socksPort.value
        val config = (settings.useTor to settings.useTorForAllUrls) to socksPort
        if (config == clientsBuiltFor) return
        clientsBuiltFor = config
        MorganiteLog.d(Morganite.TAG, "Updating clients. useTor: ${settings.useTor}, socksPort: $socksPort")

        val oldRootClient = rootClient
        val oldTorClient = torClient
        rebuildClients(settings.useTor, settings.useTorForAllUrls, socksPort)
        releaseReplacedClientsAsync(oldRootClient, oldTorClient)
    }

    private fun observeSocksPortChanges() {
        scope.launch {
            TorManager.socksPort.collect { updateClients() }
        }
    }

    private fun observeTorSettingTransitions() {
        scope.launch {
            var previousTor: Pair<Boolean, Boolean>? = null
            settingsStore.settings.collect { settings ->
                val currentTor = settings.needsTor to settings.exposesOnion
                if (currentTor != previousTor) {
                    applyTorSettingTransition(settings.needsTor, settings.exposesOnion)
                }
                previousTor = currentTor
                updateClients()
            }
        }
    }

    private fun applyTorSettingTransition(needsTor: Boolean, exposesOnion: Boolean) {
        if (needsTor) {
            MorganiteLog.d(Morganite.TAG, "Tor needed (onion service: $exposesOnion), starting built-in Tor")
            TorManager.start(exposesOnion)
        } else if (TorManager.state.value != TorManager.State.Off) {
            MorganiteLog.d(Morganite.TAG, "Tor disabled in settings, stopping built-in Tor")
            TorManager.stop()
        }
    }

    private suspend fun awaitTorBootstrapUnderLock() {
        torStartMutex.withLock {
            if (TorManager.state.value is TorManager.State.Running) return@withLock
            TorManager.start(settingsStore.settings.value.exposesOnion)
            val outcome = withTimeoutOrNull(TOR_BOOTSTRAP_TIMEOUT_MS) {
                TorManager.state.first { it is TorManager.State.Running || it is TorManager.State.Error }
            }
            if (outcome is TorManager.State.Error) {
                MorganiteLog.w(Morganite.TAG, "Built-in Tor failed to start: ${outcome.message}")
            } else if (outcome == null) {
                MorganiteLog.w(Morganite.TAG, "Tor did not become ready within ${TOR_BOOTSTRAP_TIMEOUT_MS}ms")
            }
        }
    }

    private fun rebuildClients(useTor: Boolean, useTorForAllUrls: Boolean, socksPort: Int) {
        val port = if (socksPort > 0) socksPort else FAIL_CLOSED_SOCKS_PORT
        val torProxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

        if (useTor) {
            torClient = OkHttpClient.Builder()
                .proxy(torProxy)
                .connectTimeout(TOR_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(TOR_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(TOR_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()

            rootClient = if (useTorForAllUrls) {
                MorganiteLog.d(Morganite.TAG, "Routing all traffic through Tor proxy")
                torClient
            } else {
                OkHttpClient.Builder().build()
            }
        } else {
            rootClient = OkHttpClient.Builder().build()
            torClient = rootClient
        }
    }

    private fun releaseReplacedClientsAsync(oldRootClient: OkHttpClient, oldTorClient: OkHttpClient) {
        val clientsToRelease = setOf(oldRootClient, oldTorClient)
            .filter { it !== rootClient && it !== torClient }
        if (clientsToRelease.isEmpty()) return
        scope.launch {
            for (old in clientsToRelease) {
                old.connectionPool.evictAll()
                old.dispatcher.executorService.shutdown()
            }
        }
    }
}
