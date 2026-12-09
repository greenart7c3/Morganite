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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import com.greenart7c3.morganite.ui.common.CopyIconButton
import com.greenart7c3.morganite.ui.common.SectionCard
import com.greenart7c3.morganite.ui.common.copyToClipboard
import com.greenart7c3.morganite.ui.common.formatShortPubkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Which store a blob is in. */
enum class BlobSource { UPLOADS, CACHE }

/** Filter chip selection on the Files screen. */
private enum class FileTypeFilter { ALL, IMAGES, VIDEO, AUDIO, OTHER }

/** Sort order on the Files screen. */
private enum class FileSortOrder { NEWEST, LARGEST }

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
fun FilesScreen(
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(BlobSource.UPLOADS) }
    var selectedHash by rememberSaveable { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(FileTypeFilter.ALL) }
    var sortOrder by rememberSaveable { mutableStateOf(FileSortOrder.NEWEST) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSortMenu by remember { mutableStateOf(false) }

    val uploads by remember { uploadsFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val cache by remember { cacheFlow() }.collectAsStateWithLifecycle(initialValue = null)

    val activeBlobs = if (tab == BlobSource.UPLOADS) uploads else cache
    val resolvedMimes = remember { mutableStateMapOf<String, String>() }

    // Resolve MIME types for blobs without a recorded type when filtering or searching.
    LaunchedEffect(activeBlobs, filter, searchQuery) {
        val list = activeBlobs ?: return@LaunchedEffect
        if (filter == FileTypeFilter.ALL && searchQuery.isBlank()) return@LaunchedEffect
        for (blob in list) {
            if (blob.recordedType != null || resolvedMimes.containsKey(blob.hash)) continue
            val cached = BlobPreviews.cachedMimeType(blob.hash)
            if (cached != null) {
                resolvedMimes[blob.hash] = cached
            } else {
                resolvedMimes[blob.hash] = BlobPreviews.mimeType(blob.hash, blob.file, null)
            }
        }
    }

    val filteredBlobs = remember(activeBlobs, filter, sortOrder, searchQuery, resolvedMimes.toMap()) {
        val list = activeBlobs ?: return@remember null
        val q = searchQuery.trim().lowercase()
        list.asSequence()
            .filter { blob ->
                val mime = blob.recordedType ?: resolvedMimes[blob.hash] ?: BlobPreviews.cachedMimeType(blob.hash)
                val matchesKind = when (filter) {
                    FileTypeFilter.ALL -> true
                    FileTypeFilter.IMAGES -> kindOf(mime) == BlobKind.IMAGE
                    FileTypeFilter.VIDEO -> kindOf(mime) == BlobKind.VIDEO
                    FileTypeFilter.AUDIO -> kindOf(mime) == BlobKind.AUDIO
                    FileTypeFilter.OTHER -> {
                        val k = kindOf(mime)
                        k == BlobKind.TEXT || k == BlobKind.OTHER
                    }
                }
                val matchesQuery = q.isEmpty() ||
                    blob.hash.contains(q, ignoreCase = true) ||
                    (mime?.contains(q, ignoreCase = true) == true) ||
                    blob.owners.any { it.contains(q, ignoreCase = true) }
                matchesKind && matchesQuery
            }
            .let { seq ->
                when (sortOrder) {
                    FileSortOrder.NEWEST -> seq.sortedByDescending { it.timestamp }
                    FileSortOrder.LARGEST -> seq.sortedByDescending { it.size }
                }
            }
            .toList()
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.files_title),
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            windowInsets = WindowInsets(0.dp),
            actions = {
                IconButton(
                    onClick = {
                        showSearch = !showSearch
                        if (!showSearch) searchQuery = ""
                    },
                ) {
                    Icon(
                        painter = painterResource(if (showSearch) R.drawable.ic_close else R.drawable.ic_search),
                        contentDescription = stringResource(R.string.files_search_hint),
                    )
                }
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sort),
                            contentDescription = stringResource(R.string.files_sort),
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.files_sort_newest)) },
                            trailingIcon = if (sortOrder == FileSortOrder.NEWEST) {
                                {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                sortOrder = FileSortOrder.NEWEST
                                showSortMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.files_sort_largest)) },
                            trailingIcon = if (sortOrder == FileSortOrder.LARGEST) {
                                {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                sortOrder = FileSortOrder.LARGEST
                                showSortMenu = false
                            },
                        )
                    }
                }
            },
        )

        if (showSearch) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(stringResource(R.string.files_search_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.cancel),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        PrimaryTabRow(
            selectedTabIndex = tab.ordinal,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            val uploadsLabel = uploads?.let {
                "${stringResource(R.string.files_tab_uploads)} (${it.size})"
            } ?: stringResource(R.string.files_tab_uploads)
            val cacheLabel = cache?.let {
                "${stringResource(R.string.files_tab_cache)} (${it.size})"
            } ?: stringResource(R.string.files_tab_cache)

            Tab(
                selected = tab == BlobSource.UPLOADS,
                onClick = { tab = BlobSource.UPLOADS },
                text = { Text(uploadsLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
            Tab(
                selected = tab == BlobSource.CACHE,
                onClick = { tab = BlobSource.CACHE },
                text = { Text(cacheLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FileTypeFilter.entries.forEach { option ->
                val labelRes = when (option) {
                    FileTypeFilter.ALL -> R.string.files_filter_all
                    FileTypeFilter.IMAGES -> R.string.files_filter_images
                    FileTypeFilter.VIDEO -> R.string.files_filter_video
                    FileTypeFilter.AUDIO -> R.string.files_filter_audio
                    FileTypeFilter.OTHER -> R.string.files_filter_other
                }
                FilterChip(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text(stringResource(labelRes)) },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                )
            }
        }

        val isFiltered = filter != FileTypeFilter.ALL || searchQuery.isNotBlank()
        val emptyText = when {
            isFiltered -> stringResource(R.string.files_empty_filtered)
            tab == BlobSource.UPLOADS -> stringResource(R.string.files_empty_uploads)
            else -> stringResource(R.string.files_empty_cache)
        }

        BlobGrid(
            blobs = filteredBlobs,
            emptyText = emptyText,
            showClearCache = tab == BlobSource.CACHE && !cache.isNullOrEmpty(),
            onClearCache = onClearCache,
            onOpen = { selectedHash = it.hash },
        )

        val selected = selectedHash?.let { hash ->
            (uploads.orEmpty() + cache.orEmpty()).firstOrNull { it.hash == hash && it.source == tab }
        }
        if (selected != null) {
            BlobDetailDialog(blob = selected, onDismiss = { selectedHash = null })
        }
    }
}

@Composable
private fun BlobGrid(
    blobs: List<BrowsedBlob>?,
    emptyText: String,
    showClearCache: Boolean,
    onClearCache: () -> Unit,
    onOpen: (BrowsedBlob) -> Unit,
) {
    if (blobs == null) return
    val context = LocalContext.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 104.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (showClearCache) {
                    TextButton(
                        onClick = onClearCache,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.clear_cache),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            BlobThumbnail(
                blob = blob,
                mimeType = mimeType,
                sizePx = THUMBNAIL_PX,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Column(modifier = Modifier.padding(horizontal = 2.dp, vertical = 5.dp)) {
            Text(
                text = "${blob.hash.take(9)}…",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = Formatter.formatShortFileSize(context, blob.size),
                style = MaterialTheme.typography.labelSmall,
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
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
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
            when (kind) {
                BlobKind.AUDIO -> Icon(
                    painter = painterResource(R.drawable.ic_music_note),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
                BlobKind.VIDEO -> Icon(
                    painter = painterResource(R.drawable.ic_play),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
                else -> Text(
                    text = typeLabel(mimeType),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (kind == BlobKind.VIDEO || kind == BlobKind.AUDIO || (image == null && kind == BlobKind.TEXT)) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                contentColor = Color.White,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (kind == BlobKind.VIDEO || kind == BlobKind.AUDIO) {
                        Icon(
                            painter = painterResource(
                                if (kind == BlobKind.VIDEO) R.drawable.ic_play else R.drawable.ic_music_note,
                            ),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(10.dp),
                        )
                    }
                    Text(
                        text = typeLabel(mimeType),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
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
        lineHeight = 10.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        overflow = TextOverflow.Clip,
        modifier = Modifier.fillMaxSize().padding(8.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_back),
                                contentDescription = stringResource(R.string.cancel),
                            )
                        }
                    },
                    title = {
                        Text(
                            text = "${blob.hash.take(14)}…",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = stringResource(R.string.file_delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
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
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 460.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        when (kind) {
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

                // Quick Actions Row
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

                // Details Card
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
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    DetailRow(
                        label = stringResource(R.string.file_size),
                        value = Formatter.formatFileSize(context, blob.size),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    DetailRow(
                        label = stringResource(
                            if (blob.source == BlobSource.UPLOADS) R.string.file_uploaded else R.string.file_last_used,
                        ),
                        value = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                            .format(Date(blob.timestamp)),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    DetailRow(
                        label = stringResource(R.string.file_hash),
                        value = blob.hash,
                        monospace = true,
                        copyValue = blob.hash,
                    )

                    if (url != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        DetailRow(
                            label = stringResource(R.string.file_url),
                            value = url,
                            monospace = true,
                            copyValue = url,
                        )
                    }

                    if (blob.source == BlobSource.UPLOADS) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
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
                            if (blob.owners.isEmpty()) {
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
                                    for (owner in blob.owners) {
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

                        if (reportCount > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            DetailRow(
                                label = stringResource(R.string.file_reports),
                                value = reportCount.toString(),
                                valueColor = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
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
