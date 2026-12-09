package com.greenart7c3.morganite

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.greenart7c3.morganite.blossom.BlossomDatabase
import com.greenart7c3.morganite.blossom.BlossomServer
import com.greenart7c3.morganite.blossom.UploadStore
import com.greenart7c3.morganite.logs.LogCleanupWorker
import com.greenart7c3.morganite.logs.LogDatabase
import com.greenart7c3.morganite.logs.LogEntry
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.models.SettingsManager
import com.greenart7c3.morganite.service.AndroidFileStore
import com.greenart7c3.morganite.service.HttpServerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class Morganite : Application() {
    lateinit var httpServer: CustomHttpServer
    lateinit var blossomServer: BlossomServer
    lateinit var uploadStore: UploadStore
    lateinit var blossomDatabase: BlossomDatabase
    lateinit var settingsManager: SettingsManager
    lateinit var logDatabase: LogDatabase
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /**
     * Last [LOG_VIEWER_LIMIT] log entries from the local database, oldest first so
     * the UI can auto-scroll to the most recent entry and filter by log level.
     */
    val logEntries: StateFlow<List<LogEntry>> by lazy {
        logDatabase.logDao().recent(LOG_VIEWER_LIMIT).map { entries ->
            entries.asReversed()
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    /**
     * Last [LOG_VIEWER_LIMIT] formatted log lines from the local database, oldest first.
     */
    val logs: StateFlow<List<String>> by lazy {
        logEntries.map { entries ->
            entries.map { it.format() }
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    fun formatLogEntry(entry: LogEntry): String = entry.format()

    override fun onCreate() {
        super.onCreate()

        instance = this
        logDatabase = LogDatabase.getInstance(this)

        MorganiteLog.d(TAG, "onCreate")

        settingsManager = SettingsManager(this)
        scheduleLogCleanup()
        startService()
        uploadStore = UploadStore(this)
        blossomDatabase = BlossomDatabase.getInstance(this)
        httpServer = CustomHttpServer(AndroidFileStore(this), settingsManager)
        blossomServer = BlossomServer(uploadStore, httpServer, blossomDatabase, settingsManager)
        scope.launch {
            httpServer.start()
            if (settingsManager.settings.value.blossomEnabled) {
                blossomServer.start()
            }
        }
        // Toggling the Blossom server in the UI starts/stops it without touching
        // the cache. The first emission is skipped: app startup already decided
        // above, and the cache may not be up yet at that point.
        scope.launch {
            settingsManager.settings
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

    private fun scheduleLogCleanup() {
        val request = PeriodicWorkRequestBuilder<LogCleanupWorker>(1, TimeUnit.HOURS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            LogCleanupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private fun LogEntry.format(): String =
        "${timeFormat.format(Date(timestamp))} $level/$tag: $message"

    fun startService() {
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
        const val LOG_VIEWER_LIMIT = 500

        lateinit var instance: Morganite
            private set
    }
}
