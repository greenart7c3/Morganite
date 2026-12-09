package com.greenart7c3.morganite.data

import com.greenart7c3.morganite.logs.LogDatabase
import com.greenart7c3.morganite.logs.LogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

interface LogRepository {
    val entries: StateFlow<List<LogEntry>>
    fun formatEntry(entry: LogEntry): String
    suspend fun clear()
}

class AppLogRepository(
    private val logDatabase: LogDatabase,
    scope: CoroutineScope,
    viewerLimit: Int = DEFAULT_VIEWER_LIMIT,
) : LogRepository {
    private val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)

    override val entries: StateFlow<List<LogEntry>> = logDatabase.logDao()
        .recent(viewerLimit)
        .map { it.asReversed() }
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    override fun formatEntry(entry: LogEntry): String {
        val formattedTime = Instant.ofEpochMilli(entry.timestamp)
            .atZone(ZoneId.systemDefault())
            .format(timeFormatter)
        return "$formattedTime ${entry.level}/${entry.tag}: ${entry.message}"
    }

    override suspend fun clear() {
        logDatabase.logDao().deleteAll()
    }

    companion object {
        const val DEFAULT_VIEWER_LIMIT = 500
        private const val STOP_TIMEOUT_MS = 5_000L
    }
}
