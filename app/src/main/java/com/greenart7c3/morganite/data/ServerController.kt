package com.greenart7c3.morganite.data

import com.greenart7c3.morganite.CustomHttpServer
import com.greenart7c3.morganite.blossom.BlossomServer
import com.greenart7c3.morganite.blossom.UploadStore
import com.greenart7c3.morganite.tor.TorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

interface ServerController {
    val cacheRunning: StateFlow<Boolean>
    val blossomRunning: StateFlow<Boolean>
    val cachePortInUse: StateFlow<Boolean>
    val blossomPortInUse: StateFlow<Boolean>
    val cacheSize: StateFlow<Long>
    val uploadsSize: StateFlow<Long>
    val torState: StateFlow<TorManager.State>

    fun startServers()
    fun stopServers()
    fun dismissCachePortInUse()
    fun dismissBlossomPortInUse()
    fun clearCache()
}

class AppServerController(
    private val httpServer: CustomHttpServer,
    private val blossomServer: BlossomServer,
    private val uploadStore: UploadStore,
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    private val onCacheCleared: (Set<String>) -> Unit = {},
) : ServerController {
    override val cacheRunning: StateFlow<Boolean> = httpServer.isRunning
    override val blossomRunning: StateFlow<Boolean> = blossomServer.isRunning
    override val cachePortInUse: StateFlow<Boolean> = httpServer.portInUse
    override val blossomPortInUse: StateFlow<Boolean> = blossomServer.portInUse
    override val cacheSize: StateFlow<Long> = httpServer.fileStore.size
    override val uploadsSize: StateFlow<Long> = uploadStore.size
    override val torState: StateFlow<TorManager.State> = TorManager.state

    override fun startServers() {
        scope.launch {
            httpServer.start()
            if (settingsStore.settings.value.blossomEnabled) {
                blossomServer.start()
            }
        }
    }

    override fun stopServers() {
        scope.launch {
            blossomServer.stop()
            httpServer.stop()
        }
    }

    override fun dismissCachePortInUse() {
        httpServer.dismissPortInUseError()
    }

    override fun dismissBlossomPortInUse() {
        blossomServer.dismissPortInUseError()
    }

    override fun clearCache() {
        scope.launch {
            httpServer.fileStore.clear()
            val uploadHashes = uploadStore.list().mapTo(HashSet()) { it.hash }
            onCacheCleared(uploadHashes)
        }
    }
}
