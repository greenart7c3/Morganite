package com.greenart7c3.morganite.ui.logs

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.greenart7c3.morganite.data.LogRepository
import com.greenart7c3.morganite.logs.LogEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LogLevelFilter { ALL, INFO, WARN, ERROR }

@Immutable
data class LogsUiState(
    val entries: List<LogEntry> = emptyList(),
    val filteredEntries: List<LogEntry> = emptyList(),
    val filter: LogLevelFilter = LogLevelFilter.ALL,
)

class LogsViewModel(
    private val logRepository: LogRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val selectedFilter = MutableStateFlow(LogLevelFilter.ALL)

    val state: StateFlow<LogsUiState> = combine(
        logRepository.entries,
        selectedFilter,
    ) { entries, filter ->
        LogsUiState(
            entries = entries,
            filteredEntries = filterEntries(entries, filter),
            filter = filter,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = LogsUiState(
            entries = logRepository.entries.value,
            filteredEntries = logRepository.entries.value,
        ),
    )

    fun setFilter(filter: LogLevelFilter) {
        selectedFilter.value = filter
    }

    fun formatFilteredEntries(): String = state.value.filteredEntries.joinToString("\n") {
        logRepository.formatEntry(it)
    }

    fun clearLogs() {
        viewModelScope.launch(ioDispatcher) {
            logRepository.clear()
        }
    }

    companion object {
        fun filterEntries(entries: List<LogEntry>, filter: LogLevelFilter): List<LogEntry> = when (filter) {
            LogLevelFilter.ALL -> entries
            LogLevelFilter.INFO -> entries.filter { it.level == "I" }
            LogLevelFilter.WARN -> entries.filter { it.level == "W" }
            LogLevelFilter.ERROR -> entries.filter { it.level == "E" }
        }

        fun factory(logRepository: LogRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { LogsViewModel(logRepository) }
        }
    }
}
