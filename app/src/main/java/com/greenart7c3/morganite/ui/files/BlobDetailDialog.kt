package com.greenart7c3.morganite.ui.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.ui.common.CopyIconButton
import com.greenart7c3.morganite.ui.common.SectionCard
import com.greenart7c3.morganite.ui.common.copyToClipboard
import com.greenart7c3.morganite.ui.common.formatShortPubkey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BlobDetailDialog(
    blob: BrowsedBlob,
    resolveUrl: (BrowsedBlob, String?) -> String?,
    observeReportCount: (String) -> Flow<Int>,
    onDelete: suspend (BrowsedBlob) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val mimeType = rememberMimeType(blob)
    var confirmDelete by remember { mutableStateOf(false) }
    val url = remember(blob, mimeType) { resolveUrl(blob, mimeType) }
    val reportCount by remember(blob.hash) { observeReportCount(blob.hash) }.collectAsStateWithLifecycle(initialValue = 0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                BlobDetailTopBar(
                    hash = blob.hash,
                    onBack = onDismiss,
                    onRequestDelete = { confirmDelete = true },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BlobPreviewCard(blob = blob, mimeType = mimeType)
                DetailQuickActionsRow(blob = blob, mimeType = mimeType, url = url)
                BlobDetailsCard(blob = blob, mimeType = mimeType, url = url, reportCount = reportCount)
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (confirmDelete) {
        DeleteBlobDialog(
            source = blob.source,
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    onDelete(blob)
                    onDismiss()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlobDetailTopBar(
    hash: String,
    onBack: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.cancel),
                )
            }
        },
        title = {
            Text(
                text = "${hash.take(14)}…",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        actions = {
            IconButton(onClick = onRequestDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.file_delete),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    )
}

@Composable
private fun BlobPreviewCard(blob: BrowsedBlob, mimeType: String?) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 180.dp, max = 460.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            when (kindOf(mimeType)) {
                BlobKind.VIDEO -> VideoPreview(blob.file)
                BlobKind.TEXT -> TextPreview(blob)
                else -> BlobThumbnail(
                    blob = blob,
                    mimeType = mimeType,
                    sizePx = PREVIEW_PX,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                )
            }
        }
    }
}

@Composable
private fun DetailQuickActionsRow(
    blob: BrowsedBlob,
    mimeType: String?,
    url: String?,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        DetailQuickAction(
            iconRes = R.drawable.ic_open_in_new,
            label = stringResource(R.string.file_open),
            onClick = { openFile(context, blob.file, mimeType) },
        )
        DetailQuickAction(
            iconRes = R.drawable.ic_share,
            label = stringResource(R.string.file_share),
            onClick = { shareFile(context, blob.file, mimeType) },
        )
        if (url != null) {
            DetailQuickAction(
                iconRes = R.drawable.ic_link,
                label = stringResource(R.string.file_copy_url),
                onClick = { copyToClipboard(context, url) },
            )
        }
        DetailQuickAction(
            iconRes = R.drawable.ic_copy,
            label = stringResource(R.string.file_copy_hash),
            onClick = { copyToClipboard(context, blob.hash) },
        )
    }
}

@Composable
private fun BlobDetailsCard(
    blob: BrowsedBlob,
    mimeType: String?,
    url: String?,
    reportCount: Int,
) {
    val context = LocalContext.current
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)

    SectionCard {
        Text(
            text = stringResource(R.string.file_details_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(10.dp))

        DetailRow(
            label = stringResource(R.string.file_type),
            value = mimeType ?: stringResource(R.string.file_type_unknown),
        )
        HorizontalDivider(color = dividerColor)
        DetailRow(
            label = stringResource(R.string.file_size),
            value = Formatter.formatFileSize(context, blob.size),
        )
        HorizontalDivider(color = dividerColor)
        DetailRow(
            label = stringResource(
                if (blob.source == BlobSource.UPLOADS) R.string.file_uploaded else R.string.file_last_used,
            ),
            value = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(blob.timestamp)),
        )
        HorizontalDivider(color = dividerColor)
        DetailRow(
            label = stringResource(R.string.file_hash),
            value = blob.hash,
            monospace = true,
            copyValue = blob.hash,
        )

        if (url != null) {
            HorizontalDivider(color = dividerColor)
            DetailRow(
                label = stringResource(R.string.file_url),
                value = url,
                monospace = true,
                copyValue = url,
            )
        }

        if (blob.source == BlobSource.UPLOADS) {
            HorizontalDivider(color = dividerColor)
            BlobOwnersSection(owners = blob.owners)
            if (reportCount > 0) {
                HorizontalDivider(color = dividerColor)
                DetailRow(
                    label = stringResource(R.string.file_reports),
                    value = reportCount.toString(),
                    valueColor = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlobOwnersSection(owners: List<String>) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.file_owners),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (owners.isEmpty()) {
            Text(
                text = "—",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (owner in owners) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.clickable { copyToClipboard(context, owner) },
                    ) {
                        Text(
                            text = formatShortPubkey(owner),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteBlobDialog(
    source: BlobSource,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.file_delete_title)) },
        text = {
            Text(
                stringResource(
                    if (source == BlobSource.UPLOADS) R.string.file_delete_upload_message else R.string.file_delete_cache_message,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.file_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun DetailQuickAction(
    iconRes: Int,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Surface(
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    monospace: Boolean = false,
    copyValue: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SelectionContainer {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (monospace) FontFamily.Monospace else null,
                    color = valueColor,
                    maxLines = if (monospace) 2 else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (copyValue != null) {
            Spacer(modifier = Modifier.width(4.dp))
            CopyIconButton(
                textToCopy = copyValue,
                contentDescription = label,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

@Composable
private fun TextPreview(blob: BrowsedBlob) {
    val text by produceState<String?>(null, blob.hash) { value = BlobPreviews.textSnippet(blob.file) }
    SelectionContainer {
        Text(
            text = text.orEmpty(),
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            textAlign = TextAlign.Start,
            modifier = Modifier.fillMaxWidth().padding(14.dp),
        )
    }
}

@Composable
private fun VideoPreview(file: File) {
    AndroidView(
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        factory = { context ->
            VideoView(context).apply {
                val controller = MediaController(context)
                controller.setAnchorView(this)
                setMediaController(controller)
                setVideoURI(Uri.fromFile(file))
                setOnPreparedListener { player -> player.seekTo(1) }
            }
        },
        onRelease = { it.stopPlayback() },
    )
}

private fun contentUri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

private fun openFile(context: Context, file: File, mimeType: String?) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(contentUri(context, file), mimeType ?: "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startChooser(context, intent)
}

private fun shareFile(context: Context, file: File, mimeType: String?) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType(mimeType ?: "application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, contentUri(context, file))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startChooser(context, intent)
}

private fun startChooser(context: Context, intent: Intent) {
    try {
        context.startActivity(Intent.createChooser(intent, null))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.file_no_app, Toast.LENGTH_SHORT).show()
    }
}
