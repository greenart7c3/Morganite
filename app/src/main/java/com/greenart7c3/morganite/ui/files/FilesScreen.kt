package com.greenart7c3.morganite.ui.files

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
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
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.SERVER_PORT
import com.greenart7c3.morganite.blossom.UploadEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Which store a blob is in. */
enum class BlobSource { UPLOADS, CACHE }

/** One file shown in the browser. */
data class BrowsedBlob(
    val hash: String,
    val file: File,
    val size: Long,
    /** Upload time for uploads, last access for cached blobs (epoch millis). */
    val timestamp: Long,
    /** The type recorded at upload time; null for cached blobs, which are sniffed. */
    val recordedType: String?,
    val owners: List<String>,
    val source: BlobSource,
)

private const val THUMBNAIL_PX = 320
private const val PREVIEW_PX = 1440

private fun uploadsFlow(): Flow<List<BrowsedBlob>> {
    val app = Morganite.instance
    // The size changes whenever a file is stored or removed; the rows whenever an
    // owner is. Either one re-lists the directory.
    return combine(app.blossomDatabase.uploadDao().observeAll(), app.uploadStore.size) { rows, _ -> rows }
        .map { rows ->
            val byHash: Map<String, List<UploadEntity>> = rows.groupBy { it.sha256 }
            app.uploadStore.list().map { stored ->
                val owners = byHash[stored.hash].orEmpty()
                BrowsedBlob(
                    hash = stored.hash,
                    file = stored.file,
                    size = stored.size,
                    timestamp = owners.minOfOrNull { it.uploaded }?.let { it * 1000 } ?: stored.lastModified,
                    recordedType = owners.firstOrNull()?.type,
                    owners = owners.map { it.pubkey },
                    source = BlobSource.UPLOADS,
                )
            }.sortedByDescending { it.timestamp }
        }
        .flowOn(Dispatchers.IO)
}

private fun cacheFlow(): Flow<List<BrowsedBlob>> {
    val store = Morganite.instance.httpServer.fileStore
    return store.size
        .map {
            store.list().map { stored ->
                BrowsedBlob(
                    hash = stored.hash,
                    file = stored.file,
                    size = stored.size,
                    timestamp = stored.lastModified,
                    recordedType = null,
                    owners = emptyList(),
                    source = BlobSource.CACHE,
                )
            }
        }
        .flowOn(Dispatchers.IO)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(onBack: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(BlobSource.UPLOADS) }
    var selectedHash by rememberSaveable { mutableStateOf<String?>(null) }

    val uploads by remember { uploadsFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val cache by remember { cacheFlow() }.collectAsStateWithLifecycle(initialValue = null)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.files_title)) },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("←", fontSize = 22.sp)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                Tab(
                    selected = tab == BlobSource.UPLOADS,
                    onClick = { tab = BlobSource.UPLOADS },
                    text = { Text(stringResource(R.string.files_tab_uploads)) },
                )
                Tab(
                    selected = tab == BlobSource.CACHE,
                    onClick = { tab = BlobSource.CACHE },
                    text = { Text(stringResource(R.string.files_tab_cache)) },
                )
            }

            val blobs = if (tab == BlobSource.UPLOADS) uploads else cache
            BlobGrid(
                blobs = blobs,
                emptyText = stringResource(
                    if (tab == BlobSource.UPLOADS) R.string.files_empty_uploads else R.string.files_empty_cache,
                ),
                onOpen = { selectedHash = it.hash },
            )

            val selected = selectedHash?.let { hash -> (uploads.orEmpty() + cache.orEmpty()).firstOrNull { it.hash == hash && it.source == tab } }
            if (selected != null) {
                BlobDetailDialog(blob = selected, onDismiss = { selectedHash = null })
            }
        }
    }
}

@Composable
private fun BlobGrid(
    blobs: List<BrowsedBlob>?,
    emptyText: String,
    onOpen: (BrowsedBlob) -> Unit,
) {
    if (blobs == null) return
    val context = LocalContext.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 112.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                text = if (blobs.isEmpty()) {
                    emptyText
                } else {
                    pluralStringResource(
                        R.plurals.files_summary,
                        blobs.size,
                        blobs.size,
                        Formatter.formatShortFileSize(context, blobs.sumOf { it.size }),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        items(blobs, key = { it.hash }) { blob ->
            BlobCell(blob = blob, onClick = { onOpen(blob) })
        }
    }
}

@Composable
private fun BlobCell(blob: BrowsedBlob, onClick: () -> Unit) {
    val context = LocalContext.current
    val mimeType = rememberMimeType(blob)
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        BlobThumbnail(
            blob = blob,
            mimeType = mimeType,
            sizePx = THUMBNAIL_PX,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                text = blob.hash.take(12),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = Formatter.formatShortFileSize(context, blob.size),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun rememberMimeType(blob: BrowsedBlob): String? {
    val mimeType by produceState(blob.recordedType ?: BlobPreviews.cachedMimeType(blob.hash), blob.hash, blob.recordedType) {
        if (value == null) value = BlobPreviews.mimeType(blob.hash, blob.file, blob.recordedType)
    }
    return mimeType
}

/** A short label for a MIME type, such as "PNG" or "MP4". */
private fun typeLabel(mimeType: String?): String {
    val type = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return "?"
    KNOWN_LABELS[type]?.let { return it }
    val subtype = type.substringAfter('/').substringAfterLast('.').substringAfterLast('-').substringBefore('+')
    return subtype.takeIf { it.isNotBlank() }?.uppercase()?.take(6) ?: "?"
}

private val KNOWN_LABELS = mapOf(
    "application/octet-stream" to "BIN",
    "text/plain" to "TXT",
    "audio/mpeg" to "MP3",
    "audio/x-wav" to "WAV",
    "image/jpeg" to "JPG",
    "image/svg+xml" to "SVG",
    "video/quicktime" to "MOV",
    "application/x-matroska" to "MKV",
)

@Composable
private fun BlobThumbnail(
    blob: BrowsedBlob,
    mimeType: String?,
    sizePx: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val bitmap by produceState(BlobPreviews.cachedThumbnail(blob.hash, sizePx), blob.hash, mimeType, sizePx) {
        if (value == null && mimeType != null) {
            value = BlobPreviews.thumbnail(blob.hash, blob.file, mimeType, sizePx)
        }
    }
    val kind = kindOf(mimeType)
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = contentScale,
                // A fitted preview takes the picture's own shape instead of a fixed box.
                modifier = if (contentScale == ContentScale.Fit) {
                    Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1))
                } else {
                    Modifier.fillMaxSize()
                },
            )
        } else if (kind == BlobKind.TEXT && sizePx == THUMBNAIL_PX) {
            TextThumbnail(blob)
        } else {
            Text(
                text = when (kind) {
                    BlobKind.AUDIO -> "♪"
                    BlobKind.VIDEO -> "▶"
                    else -> typeLabel(mimeType)
                },
                style = if (kind == BlobKind.AUDIO || kind == BlobKind.VIDEO) {
                    MaterialTheme.typography.displaySmall
                } else {
                    MaterialTheme.typography.titleLarge
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (kind == BlobKind.VIDEO || kind == BlobKind.AUDIO || (image == null && kind == BlobKind.TEXT)) {
            Surface(
                color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f),
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
            ) {
                Text(
                    text = (if (kind == BlobKind.VIDEO) "▶ " else if (kind == BlobKind.AUDIO) "♪ " else "") + typeLabel(mimeType),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun TextThumbnail(blob: BrowsedBlob) {
    val snippet by produceState<String?>(null, blob.hash) { value = BlobPreviews.textSnippet(blob.file, 300) }
    Text(
        text = snippet.orEmpty(),
        fontFamily = FontFamily.Monospace,
        fontSize = 8.sp,
        lineHeight = 9.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        overflow = TextOverflow.Clip,
        modifier = Modifier.fillMaxSize().padding(6.dp),
    )
}

@Composable
private fun BlobDetailDialog(blob: BrowsedBlob, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mimeType = rememberMimeType(blob)
    val kind = kindOf(mimeType)
    var confirmDelete by remember { mutableStateOf(false) }
    val url = remember(blob.hash, mimeType) {
        when (blob.source) {
            BlobSource.UPLOADS -> mimeType?.let { Morganite.instance.blossomServer.urlFor(blob.hash, it) }
            BlobSource.CACHE -> "http://localhost:$SERVER_PORT/${blob.hash}"
        }
    }
    val reportCount by remember(blob.hash) {
        Morganite.instance.blossomDatabase.uploadDao().observeReportCount(blob.hash)
    }.collectAsStateWithLifecycle(initialValue = 0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("←", fontSize = 22.sp) }
                    Text(
                        text = blob.hash.take(16) + "…",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 520.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    when (kind) {
                        BlobKind.VIDEO -> VideoPreview(blob.file)
                        BlobKind.TEXT -> TextPreview(blob)
                        else -> BlobThumbnail(
                            blob = blob,
                            mimeType = mimeType,
                            sizePx = PREVIEW_PX,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Column(modifier = Modifier.padding(16.dp)) {
                    InfoRow(stringResource(R.string.file_type), mimeType ?: stringResource(R.string.file_type_unknown))
                    InfoRow(
                        stringResource(R.string.file_size),
                        Formatter.formatFileSize(context, blob.size),
                    )
                    InfoRow(
                        stringResource(if (blob.source == BlobSource.UPLOADS) R.string.file_uploaded else R.string.file_last_used),
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(blob.timestamp)),
                    )
                    InfoRow(stringResource(R.string.file_hash), blob.hash, monospace = true)
                    if (url != null) InfoRow(stringResource(R.string.file_url), url, monospace = true)
                    if (blob.source == BlobSource.UPLOADS) {
                        InfoRow(
                            stringResource(R.string.file_owners),
                            blob.owners.joinToString("\n").ifEmpty { "—" },
                            monospace = true,
                        )
                        if (reportCount > 0) {
                            InfoRow(stringResource(R.string.file_reports), reportCount.toString())
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { openFile(context, blob.file, mimeType) }) {
                        Text(stringResource(R.string.file_open))
                    }
                    OutlinedButton(onClick = { shareFile(context, blob.file, mimeType) }) {
                        Text(stringResource(R.string.file_share))
                    }
                    if (url != null) {
                        OutlinedButton(onClick = { copyToClipboard(context, url) }) {
                            Text(stringResource(R.string.file_copy_url))
                        }
                    }
                    OutlinedButton(onClick = { copyToClipboard(context, blob.hash) }) {
                        Text(stringResource(R.string.file_copy_hash))
                    }
                    OutlinedButton(onClick = { confirmDelete = true }) {
                        Text(stringResource(R.string.file_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.file_delete_title)) },
            text = {
                Text(
                    stringResource(
                        if (blob.source == BlobSource.UPLOADS) R.string.file_delete_upload_message else R.string.file_delete_cache_message,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            withContext(Dispatchers.IO) { deleteBlob(blob) }
                            onDismiss()
                        }
                    },
                ) {
                    Text(stringResource(R.string.file_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, monospace: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (monospace) FontFamily.Monospace else null,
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
            modifier = Modifier.fillMaxWidth().padding(12.dp),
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
                // Show the first frame instead of a black box until play is pressed.
                setOnPreparedListener { player -> player.seekTo(1) }
            }
        },
        onRelease = { it.stopPlayback() },
    )
}

private suspend fun deleteBlob(blob: BrowsedBlob) {
    val app = Morganite.instance
    when (blob.source) {
        BlobSource.UPLOADS -> {
            // Rows first: a listing never names a blob whose file is already gone.
            app.blossomDatabase.uploadDao().deleteBlob(blob.hash)
            app.uploadStore.delete(blob.hash)
        }
        BlobSource.CACHE -> app.httpServer.fileStore.delete(blob.hash)
    }
    BlobPreviews.forget(blob.hash)
}

private fun contentUri(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.files", file)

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

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(text, text))
    Toast.makeText(context, R.string.file_copied, Toast.LENGTH_SHORT).show()
}
