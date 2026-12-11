package com.greenart7c3.morganite

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.greenart7c3.morganite.blossom.BlossomDatabase
import com.greenart7c3.morganite.blossom.BlossomServer
import com.greenart7c3.morganite.blossom.UploadStore
import com.greenart7c3.morganite.data.AppBlobRepository
import com.greenart7c3.morganite.data.AppLogRepository
import com.greenart7c3.morganite.data.AppServerController
import com.greenart7c3.morganite.data.BlobRepository
import com.greenart7c3.morganite.data.LogRepository
import com.greenart7c3.morganite.data.ServerController
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.LogCleanupWorker
import com.greenart7c3.morganite.logs.LogDatabase
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.models.SettingsManager
import com.greenart7c3.morganite.service.AndroidFileStore
import com.greenart7c3.morganite.service.AndroidPortInUseNotifier
import com.greenart7c3.morganite.service.HttpServerService
import com.greenart7c3.morganite.tor.TorManager
import com.greenart7c3.morganite.ui.files.BlobPreviews
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

val Context.morganite: Morganite
    get() = applicationContext as Morganite

class Morganite : Application() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        MorganiteLog.e(TAG, "Uncaught coroutine error", throwable)
    }
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + exceptionHandler)
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var logRepository: LogRepository
        private set
    lateinit var serverController: ServerController
        private set
    lateinit var blobRepository: BlobRepository
        private set

    override fun onCreate() {
        super.onCreate()

        val logDatabase = LogDatabase.getInstance(this)
        MorganiteLog.install(logDatabase, scope)
        TorManager.install(filesDir, dataDir, scope)
        BlobPreviews.install(cacheDir, scope)
        MorganiteLog.d(TAG, "onCreate")

        val settingsManager = SettingsManager(this)
        settingsStore = settingsManager
        logRepository = AppLogRepository(logDatabase, scope)

        LogCleanupWorker.schedule(this)
        startForegroundServerService()

        val fileStore = AndroidFileStore(this)
        val uploadStore = UploadStore(this)
        val blossomDatabase = BlossomDatabase.getInstance(this)
        val portInUseNotifier = AndroidPortInUseNotifier(this)
        val httpServer = CustomHttpServer(fileStore, settingsManager, scope, portInUseNotifier)
        val blossomServer = BlossomServer(uploadStore, httpServer, blossomDatabase, settingsManager, portInUseNotifier)

        serverController = AppServerController(
            httpServer = httpServer,
            blossomServer = blossomServer,
            uploadStore = uploadStore,
            settingsStore = settingsManager,
            scope = scope,
            onCacheCleared = BlobPreviews::retainOnly,
        )
        blobRepository = AppBlobRepository(blossomDatabase, uploadStore, fileStore, blossomServer::urlFor)

        serverController.startServers()
        observeBlossomEnabledToggle(httpServer, blossomServer, settingsManager)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BlobPreviews.trimMemory(level)
    }

    private fun observeBlossomEnabledToggle(
        httpServer: CustomHttpServer,
        blossomServer: BlossomServer,
        settingsStore: SettingsStore,
    ) {
        scope.launch {
            settingsStore.settings
                .map { it.blossomEnabled }
                .distinctUntilChanged()
                .drop(1)
                .collect { enabled ->
                    if (enabled) {
                        if (httpServer.isRunning.value) blossomServer.start()
                    } else {
                        blossomServer.stop()
                    }
                }
        }
    }

    private fun startForegroundServerService() {
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, HttpServerService::class.java),
            )
        } catch (e: Exception) {
            MorganiteLog.e(TAG, "Failed to start HttpServerService", e)
        }
    }

    companion object {
        const val TAG = "Morganite"
    }
}
