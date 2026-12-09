package com.greenart7c3.morganite.logs

import android.util.Log
import com.greenart7c3.morganite.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object MorganiteLog {
    @Volatile
    private var logDao: LogDao? = null

    @Volatile
    private var scope: CoroutineScope? = null

    fun install(database: LogDatabase, appScope: CoroutineScope) {
        logDao = database.logDao()
        scope = appScope
    }

    fun d(tag: String, message: String) = log("D", tag, message, null)

    fun i(tag: String, message: String) = log("I", tag, message, null)

    fun w(tag: String, message: String, throwable: Throwable? = null) = log("W", tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) = log("E", tag, message, throwable)

    private fun log(level: String, tag: String, message: String, throwable: Throwable?) {
        if (BuildConfig.DEBUG) {
            when (level) {
                "E" -> Log.e(tag, message, throwable)
                "W" -> Log.w(tag, message, throwable)
                "I" -> Log.i(tag, message)
                else -> Log.d(tag, message)
            }
        }

        val dao = logDao ?: return
        val appScope = scope ?: return
        val fullMessage = if (throwable != null) {
            "$message\n${Log.getStackTraceString(throwable)}"
        } else {
            message
        }

        appScope.launch {
            try {
                dao.insert(
                    LogEntry(
                        timestamp = System.currentTimeMillis(),
                        level = level,
                        tag = tag,
                        message = fullMessage,
                    ),
                )
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.e(tag, "Failed to persist log entry", e)
            }
        }
    }
}
