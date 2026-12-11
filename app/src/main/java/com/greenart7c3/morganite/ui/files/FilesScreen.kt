package com.greenart7c3.morganite.ui.files

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.ui.LocalBlobRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val SUMMARY_ITEM_KEY = "__summary__"
private const val CONTENT_TYPE_SUMMARY = "summary"
private const val CONTENT_TYPE_BLOB = "blob"
private const val TEXT_THUMBNAIL_MAX_CHARS = 300
private const val MIME_BATCH_INTERVAL_NS = 150_000_000L

private val CellShape = RoundedCornerShape(14.dp)
private val BadgeShape = RoundedCornerShape(6.dp)
private val BadgeBackground = Color.Black.copy(alpha = 0.65f)

@Composable
fun FilesScreen(
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: FilesViewModel = viewModel(
        factory = FilesViewModel.factory(LocalBlobRepository.current),
    ),
) {
    val uploads by viewModel.uploads.collectAsStateWithLifecycle()
    val cache by viewModel.cache.collectAsStateWithLifecycle()

    FilesContent(
        uploads = uploads,
        cache = cache,
        detectMimeType = viewModel::detectMimeType,
        resolveUrl = viewModel::urlFor,
        observeReportCount = viewModel::observeReportCount,
        onDelete = viewModel::deleteBlob,
        onClearCache = onClearCache,
        modifier = modifier,
    )
}

@Composable
private fun FilesContent(
    uploads: List<BrowsedBlob>?,
    cache: List<BrowsedBlob>?,
    detectMimeType: (File) -> String,
    resolveUrl: (BrowsedBlob, String?) -> String?,
    observeReportCount: (String) -> kotlinx.coroutines.flow.Flow<Int>,
    onDelete: (BrowsedBlob) -> Unit,
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    var tab by rememberSaveable { mutableStateOf(BlobSource.UPLOADS) }
    var selectedHash by rememberSaveable { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(FileTypeFilter.ALL) }
    var sortOrder by rememberSaveable { mutableStateOf(FileSortOrder.NEWEST) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val activeBlobs = if (tab == BlobSource.UPLOADS) uploads else cache
    val needsMime = filter != FileTypeFilter.ALL || searchQuery.isNotBlank()
    val resolvedMimes = rememberResolvedMimeTypes(activeBlobs, needsMime, detectMimeType)
    val filteredBlobs = remember(activeBlobs, filter, sortOrder, searchQuery, resolvedMimes) {
        activeBlobs?.let { list ->
            FilesViewModel.filterAndSort(list, filter, sortOrder, searchQuery) { blob ->
                blob.recordedType?.takeIf { it.isNotBlank() }
                    ?: resolvedMimes[blob.hash]
                    ?: BlobPreviews.cachedMimeType(blob.hash)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        FilesTopBar(
            showSearch = showSearch,
            sortOrder = sortOrder,
            onToggleSearch = {
                showSearch = !showSearch
                if (!showSearch) searchQuery = ""
            },
            onSelectSortOrder = { sortOrder = it },
        )
        if (showSearch) {
            FilesSearchBar(query = searchQuery, onQueryChange = { searchQuery = it })
        }
        FilesTabRow(selectedTab = tab, uploadsCount = uploads?.size, cacheCount = cache?.size, onSelectTab = { tab = it })
        FilesFilterRow(selected = filter, onSelect = { filter = it })
        BlobGrid(
            blobs = filteredBlobs,
            context = context,
            emptyText = emptyStateMessage(tab, needsMime),
            showClearCache = tab == BlobSource.CACHE && !cache.isNullOrEmpty(),
            detectMimeType = detectMimeType,
            onClearCache = onClearCache,
            onOpen = { selectedHash = it.hash },
        )
        val openHash = selectedHash
        if (openHash != null) {
            SelectedBlobDetail(
                selectedHash = openHash,
                blobs = activeBlobs.orEmpty(),
                detectMimeType = detectMimeType,
                resolveUrl = resolveUrl,
                observeReportCount = observeReportCount,
                onDelete = onDelete,
                onDismiss = { selectedHash = null },
            )
        }
    }
}

@Composable
private fun rememberResolvedMimeTypes(
    activeBlobs: List<BrowsedBlob>?,
    needsMime: Boolean,
    detectMimeType: (File) -> String,
): Map<String, String> {
    val currentDetectMimeType by rememberUpdatedState(detectMimeType)
    var resolvedMimes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    if (needsMime && !activeBlobs.isNullOrEmpty()) {
        LaunchedEffect(activeBlobs) {
            resolveMissingMimeTypes(
                blobs = activeBlobs,
                existing = resolvedMimes,
                detectMimeType = currentDetectMimeType,
                onBatch = { resolvedMimes = it },
            )
        }
    }
    return if (needsMime) resolvedMimes else emptyMap()
}

private suspend fun resolveMissingMimeTypes(
    blobs: List<BrowsedBlob>,
    existing: Map<String, String>,
    detectMimeType: (File) -> String,
    onBatch: (Map<String, String>) -> Unit,
) {
    val activeHashes = blobs.mapTo(HashSet(blobs.size)) { it.hash }
    val batch = HashMap<String, String>(blobs.size)
    existing.forEach { (hash, mime) ->
        if (hash in activeHashes) batch[hash] = mime
    }
    val missing = blobs.filter { it.recordedType.isNullOrBlank() && !batch.containsKey(it.hash) }
    if (missing.isEmpty()) {
        if (batch.size != existing.size) onBatch(batch)
        return
    }
    var dirty = false
    withContext(Dispatchers.IO) {
        var lastEmit = System.nanoTime()
        for (blob in missing) {
            ensureActive()
            batch[blob.hash] = BlobPreviews.mimeType(blob.hash, blob.file, null, detectMimeType)
            dirty = true
            val now = System.nanoTime()
            if (now - lastEmit >= MIME_BATCH_INTERVAL_NS) {
                val snapshot = HashMap(batch)
                withContext(Dispatchers.Main.immediate) { onBatch(snapshot) }
                lastEmit = now
                dirty = false
            }
        }
    }
    if (dirty) {
        onBatch(HashMap(batch))
    }
}

@Composable
private fun SelectedBlobDetail(
    selectedHash: String,
    blobs: List<BrowsedBlob>,
    detectMimeType: (File) -> String,
    resolveUrl: (BrowsedBlob, String?) -> String?,
    observeReportCount: (String) -> kotlinx.coroutines.flow.Flow<Int>,
    onDelete: (BrowsedBlob) -> Unit,
    onDismiss: () -> Unit,
) {
    val selected = remember(selectedHash, blobs) {
        blobs.firstOrNull { it.hash == selectedHash }
    } ?: return
    BlobDetailDialog(
        blob = selected,
        detectMimeType = detectMimeType,
        resolveUrl = resolveUrl,
        observeReportCount = observeReportCount,
        onDelete = onDelete,
        onDismiss = onDismiss,
    )
}

@Composable
private fun emptyStateMessage(tab: BlobSource, isFiltered: Boolean): String = when {
    isFiltered -> stringResource(R.string.files_empty_filtered)
    tab == BlobSource.UPLOADS -> stringResource(R.string.files_empty_uploads)
    else -> stringResource(R.string.files_empty_cache)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilesTopBar(
    showSearch: Boolean,
    sortOrder: FileSortOrder,
    onToggleSearch: () -> Unit,
    onSelectSortOrder: (FileSortOrder) -> Unit,
) {
    var showSortMenu by remember { mutableStateOf(false) }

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
            IconButton(onClick = onToggleSearch) {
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
                FilesSortMenu(
                    expanded = showSortMenu,
                    sortOrder = sortOrder,
                    onSelect = {
                        onSelectSortOrder(it)
                        showSortMenu = false
                    },
                    onDismiss = { showSortMenu = false },
                )
            }
        },
    )
}

@Composable
private fun FilesSortMenu(
    expanded: Boolean,
    sortOrder: FileSortOrder,
    onSelect: (FileSortOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        SortMenuItem(
            label = stringResource(R.string.files_sort_newest),
            selected = sortOrder == FileSortOrder.NEWEST,
            onClick = { onSelect(FileSortOrder.NEWEST) },
        )
        SortMenuItem(
            label = stringResource(R.string.files_sort_largest),
            selected = sortOrder == FileSortOrder.LARGEST,
            onClick = { onSelect(FileSortOrder.LARGEST) },
        )
    }
}

@Composable
private fun SortMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        trailingIcon = if (selected) {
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
        onClick = onClick,
    )
}

@Composable
private fun FilesSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(stringResource(R.string.files_search_hint)) },
        singleLine = true,
        shape = CellShape,
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_search),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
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

@Composable
private fun FilesTabRow(
    selectedTab: BlobSource,
    uploadsCount: Int?,
    cacheCount: Int?,
    onSelectTab: (BlobSource) -> Unit,
) {
    val uploadsLabel = uploadsCount?.let {
        "${stringResource(R.string.files_tab_uploads)} ($it)"
    } ?: stringResource(R.string.files_tab_uploads)
    val cacheLabel = cacheCount?.let {
        "${stringResource(R.string.files_tab_cache)} ($it)"
    } ?: stringResource(R.string.files_tab_cache)

    PrimaryTabRow(
        selectedTabIndex = selectedTab.ordinal,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Tab(
            selected = selectedTab == BlobSource.UPLOADS,
            onClick = { onSelectTab(BlobSource.UPLOADS) },
            text = { Text(uploadsLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        Tab(
            selected = selectedTab == BlobSource.CACHE,
            onClick = { onSelectTab(BlobSource.CACHE) },
            text = { Text(cacheLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    }
}

@Composable
private fun FilesFilterRow(
    selected: FileTypeFilter,
    onSelect: (FileTypeFilter) -> Unit,
) {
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
private fun BlobGrid(
    blobs: List<BrowsedBlob>?,
    context: Context,
    emptyText: String,
    showClearCache: Boolean,
    detectMimeType: (File) -> String,
    onClearCache: () -> Unit,
    onOpen: (BrowsedBlob) -> Unit,
) {
    if (blobs == null) return
    val totalSizeFormatted = remember(blobs, context) {
        if (blobs.isEmpty()) "" else Formatter.formatShortFileSize(context, blobs.sumOf { it.size })
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 104.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        item(
            key = SUMMARY_ITEM_KEY,
            span = { GridItemSpan(maxLineSpan) },
            contentType = CONTENT_TYPE_SUMMARY,
        ) {
            BlobGridSummaryRow(
                count = blobs.size,
                totalSizeFormatted = totalSizeFormatted,
                emptyText = emptyText,
                showClearCache = showClearCache,
                onClearCache = onClearCache,
            )
        }
        items(
            items = blobs,
            key = { it.hash },
            contentType = { CONTENT_TYPE_BLOB },
        ) { blob ->
            BlobCell(
                blob = blob,
                context = context,
                detectMimeType = detectMimeType,
                onOpen = onOpen,
            )
        }
    }
}

@Composable
private fun BlobGridSummaryRow(
    count: Int,
    totalSizeFormatted: String,
    emptyText: String,
    showClearCache: Boolean,
    onClearCache: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (count == 0) {
                emptyText
            } else {
                pluralStringResource(R.plurals.files_summary, count, count, totalSizeFormatted)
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

@Composable
private fun BlobCell(
    blob: BrowsedBlob,
    context: Context,
    detectMimeType: (File) -> String,
    onOpen: (BrowsedBlob) -> Unit,
) {
    val shortHash = remember(blob.hash) { "${blob.hash.take(9)}…" }
    val formattedSize = remember(blob.size, context) {
        Formatter.formatShortFileSize(context, blob.size)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CellShape)
            .clickable { onOpen(blob) },
    ) {
        BlobCellThumbnail(
            blob = blob,
            detectMimeType = detectMimeType,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        Column(modifier = Modifier.padding(horizontal = 2.dp, vertical = 5.dp)) {
            Text(
                text = shortHash,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formattedSize,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BlobCellThumbnail(
    blob: BrowsedBlob,
    detectMimeType: (File) -> String,
    modifier: Modifier = Modifier,
) {
    val currentDetectMimeType by rememberUpdatedState(detectMimeType)
    val recorded = blob.recordedType?.takeIf { it.isNotBlank() }
    var preview by remember(blob.hash, recorded) {
        mutableStateOf(
            CellPreview(
                mimeType = recorded ?: BlobPreviews.cachedMimeType(blob.hash),
                bitmap = BlobPreviews.cachedThumbnail(blob.hash, PreviewSize.THUMBNAIL),
            ),
        )
    }
    val mimeType = preview.mimeType
    val bitmap = preview.bitmap
    val kind = kindOf(mimeType)
    if (mimeType == null || needsPreviewLoad(blob.hash, kind, bitmap, PreviewSize.THUMBNAIL)) {
        LaunchedEffect(blob.hash, recorded) {
            preview = BlobPreviews.loadCellPreview(
                hash = blob.hash,
                file = blob.file,
                recorded = recorded,
                detectMimeType = currentDetectMimeType,
            )
        }
    }
    ThumbnailSurface(
        blob = blob,
        mimeType = mimeType,
        kind = kind,
        bitmap = bitmap,
        size = PreviewSize.THUMBNAIL,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .clip(CellShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CellShape),
    )
}

@Composable
internal fun rememberMimeType(
    blob: BrowsedBlob,
    detectMimeType: (File) -> String,
): String? {
    val currentDetectMimeType by rememberUpdatedState(detectMimeType)
    val recorded = blob.recordedType?.takeIf { it.isNotBlank() }
    var mimeType by remember(blob.hash, recorded) {
        mutableStateOf(recorded ?: BlobPreviews.cachedMimeType(blob.hash))
    }
    if (mimeType == null) {
        LaunchedEffect(blob.hash, recorded) {
            mimeType = BlobPreviews.mimeType(blob.hash, blob.file, recorded, currentDetectMimeType)
        }
    }
    return mimeType
}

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

private fun shouldShowKindBadge(kind: BlobKind, hasImage: Boolean): Boolean {
    val isMedia = kind == BlobKind.VIDEO || kind == BlobKind.AUDIO
    return isMedia || (!hasImage && kind == BlobKind.TEXT)
}

private fun needsPreviewLoad(
    hash: String,
    kind: BlobKind,
    bitmap: ImageBitmap?,
    size: PreviewSize,
): Boolean = bitmap == null && hasVisualPreview(kind) && !BlobPreviews.isThumbnailFailed(hash, size)

@Composable
internal fun BlobThumbnail(
    blob: BrowsedBlob,
    mimeType: String?,
    size: PreviewSize,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var bitmap by remember(blob.hash, size) {
        mutableStateOf(BlobPreviews.cachedThumbnail(blob.hash, size))
    }
    val kind = kindOf(mimeType)
    if (mimeType != null && needsPreviewLoad(blob.hash, kind, bitmap, size)) {
        LaunchedEffect(blob.hash, mimeType, size) {
            bitmap = BlobPreviews.thumbnail(blob.hash, blob.file, mimeType, size)
        }
    }
    ThumbnailSurface(
        blob = blob,
        mimeType = mimeType,
        kind = kind,
        bitmap = bitmap,
        size = size,
        contentScale = contentScale,
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
private fun ThumbnailSurface(
    blob: BrowsedBlob,
    mimeType: String?,
    kind: BlobKind,
    bitmap: ImageBitmap?,
    size: PreviewSize,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            val imageModifier = if (contentScale == ContentScale.Fit) {
                Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1))
            } else {
                Modifier.fillMaxSize()
            }
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = contentScale,
                modifier = imageModifier,
            )
        } else if (mimeType != null) {
            ThumbnailFallback(blob = blob, kind = kind, mimeType = mimeType, size = size)
        }
        if (shouldShowKindBadge(kind, bitmap != null)) {
            ThumbnailKindBadge(
                kind = kind,
                label = typeLabel(mimeType),
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
            )
        }
    }
}

@Composable
private fun ThumbnailFallback(
    blob: BrowsedBlob,
    kind: BlobKind,
    mimeType: String?,
    size: PreviewSize,
) {
    if (kind == BlobKind.TEXT && size == PreviewSize.THUMBNAIL) {
        TextThumbnail(blob)
        return
    }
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

@Composable
private fun ThumbnailKindBadge(
    kind: BlobKind,
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(BadgeBackground, BadgeShape)
            .padding(horizontal = 5.dp, vertical = 2.dp),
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
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
        )
    }
}

@Composable
internal fun rememberTextSnippet(blob: BrowsedBlob, maxChars: Int): String? {
    var snippet by remember(blob.hash, maxChars) { mutableStateOf<String?>(null) }
    LaunchedEffect(blob.hash, maxChars) {
        snippet = BlobPreviews.textSnippet(blob.file, maxChars)
    }
    return snippet
}

@Composable
private fun TextThumbnail(blob: BrowsedBlob) {
    val snippet = rememberTextSnippet(blob, TEXT_THUMBNAIL_MAX_CHARS)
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
