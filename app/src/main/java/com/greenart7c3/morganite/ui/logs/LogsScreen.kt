package com.greenart7c3.morganite.ui.logs

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.logs.LogEntry
import com.greenart7c3.morganite.ui.LocalLogRepository
import com.greenart7c3.morganite.ui.theme.LocalMorganiteColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    modifier: Modifier = Modifier,
    viewModel: LogsViewModel = viewModel(
        factory = LogsViewModel.factory(LocalLogRepository.current),
    ),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    LogsContent(
        state = state,
        onFilterChange = viewModel::setFilter,
        onShare = {
            val intent = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, viewModel.formatFilteredEntries())
            context.startActivity(Intent.createChooser(intent, null))
        },
        onClearLogs = viewModel::clearLogs,
        modifier = modifier,
    )
}

@Composable
private fun LogsContent(
    state: LogsUiState,
    onFilterChange: (LogLevelFilter) -> Unit,
    onShare: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var followLogs by rememberSaveable { mutableStateOf(true) }
    var showClearDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val isAtBottom by remember {
        derivedStateOf { isListAtBottom(listState) }
    }

    LaunchedEffect(state.filteredEntries.size, followLogs) {
        if (followLogs && state.filteredEntries.isNotEmpty()) {
            listState.scrollToItem(state.filteredEntries.lastIndex)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        LogsTopBar(
            followLogs = followLogs,
            canShare = state.filteredEntries.isNotEmpty(),
            canClear = state.entries.isNotEmpty(),
            onToggleFollow = { followLogs = !followLogs },
            onShare = onShare,
            onRequestClear = { showClearDialog = true },
        )

        LogsFilterRow(
            selected = state.filter,
            onSelect = onFilterChange,
        )

        LogsTerminalCard(
            entries = state.filteredEntries,
            listState = listState,
            showJumpToLatest = state.filteredEntries.isNotEmpty() && !isAtBottom,
            onJumpToLatest = {
                followLogs = true
                scope.launch {
                    listState.animateScrollToItem(state.filteredEntries.lastIndex)
                }
            },
        )
    }

    if (showClearDialog) {
        ClearLogsDialog(
            onConfirm = {
                showClearDialog = false
                onClearLogs()
            },
            onDismiss = { showClearDialog = false },
        )
    }
}

private fun isListAtBottom(listState: LazyListState): Boolean {
    val total = listState.layoutInfo.totalItemsCount
    if (total == 0) return true
    val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    return lastVisible >= total - 2
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogsTopBar(
    followLogs: Boolean,
    canShare: Boolean,
    canClear: Boolean,
    onToggleFollow: () -> Unit,
    onShare: () -> Unit,
    onRequestClear: () -> Unit,
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.nav_logs),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
        windowInsets = WindowInsets(0.dp),
        actions = {
            IconButton(onClick = onToggleFollow) {
                Icon(
                    painter = painterResource(if (followLogs) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = stringResource(
                        if (followLogs) R.string.logs_pause else R.string.logs_resume,
                    ),
                    tint = if (followLogs) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            IconButton(enabled = canShare, onClick = onShare) {
                Icon(
                    painter = painterResource(R.drawable.ic_share),
                    contentDescription = stringResource(R.string.logs_share),
                )
            }
            IconButton(enabled = canClear, onClick = onRequestClear) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.logs_clear),
                )
            }
        },
    )
}

@Composable
private fun LogsFilterRow(
    selected: LogLevelFilter,
    onSelect: (LogLevelFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LogLevelFilter.entries.forEach { option ->
            val labelRes = when (option) {
                LogLevelFilter.ALL -> R.string.logs_filter_all
                LogLevelFilter.INFO -> R.string.logs_filter_info
                LogLevelFilter.WARN -> R.string.logs_filter_warn
                LogLevelFilter.ERROR -> R.string.logs_filter_error
            }
            FilterChip(
                selected = selected == option,
                onClick = { onSelect(option) },
                label = { Text(stringResource(labelRes)) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        }
    }
}

@Composable
private fun LogsTerminalCard(
    entries: List<LogEntry>,
    listState: LazyListState,
    showJumpToLatest: Boolean,
    onJumpToLatest: () -> Unit,
) {
    val extended = LocalMorganiteColors.current
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        shape = RoundedCornerShape(18.dp),
        color = extended.terminalBackground,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (entries.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.logs_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            LogRow(
                                entry = entry,
                                timeText = timeFormat.format(Date(entry.timestamp)),
                            )
                        }
                    }
                }
            }

            if (showJumpToLatest) {
                JumpToLatestFab(
                    onClick = onJumpToLatest,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun JumpToLatestFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SmallFloatingActionButton(
        onClick = onClick,
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_down),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.logs_latest),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ClearLogsDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.logs_clear_title)) },
        text = { Text(stringResource(R.string.logs_clear_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.confirm),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun LogRow(
    entry: LogEntry,
    timeText: String,
) {
    val extended = LocalMorganiteColors.current
    val levelColor = when (entry.level) {
        "E" -> extended.logError
        "W" -> extended.logWarn
        "I" -> extended.logInfo
        else -> extended.logDebug
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = timeText,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = levelColor.copy(alpha = 0.2f),
                ) {
                    Text(
                        text = entry.level,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = levelColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                Text(
                    text = entry.tag,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = levelColor,
                )
            }
            Text(
                text = entry.message,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
