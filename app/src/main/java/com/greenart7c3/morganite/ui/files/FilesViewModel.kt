package com.greenart7c3.morganite.ui.files

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.greenart7c3.morganite.data.BlobRepository
import com.greenart7c3.morganite.data.BrowsedBlob
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class FileTypeFilter { ALL, IMAGES, VIDEO, AUDIO, OTHER }

enum class FileSortOrder { NEWEST, LARGEST }

class FilesViewModel(
    private val blobRepository: BlobRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val forgetPreview: (String) -> Unit = BlobPreviews::forget,
) : ViewModel() {
    val uploads: StateFlow<List<BrowsedBlob>?> = blobRepository.observeUploads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    val cache: StateFlow<List<BrowsedBlob>?> = blobRepository.observeCache()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun observeReportCount(hash: String): Flow<Int> = blobRepository.observeReportCount(hash)

    fun urlFor(blob: BrowsedBlob, mimeType: String?): String? = blobRepository.urlFor(blob, mimeType)

    fun detectMimeType(file: File): String = blobRepository.detectMimeType(file)

    fun deleteBlob(blob: BrowsedBlob) {
        viewModelScope.launch(ioDispatcher) {
            blobRepository.deleteBlob(blob)
            forgetPreview(blob.hash)
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun filterAndSort(
            blobs: List<BrowsedBlob>,
            filter: FileTypeFilter,
            sortOrder: FileSortOrder,
            searchQuery: String,
            mimeFor: (BrowsedBlob) -> String?,
        ): List<BrowsedBlob> {
            val query = searchQuery.trim().lowercase()
            val filtered = if (filter == FileTypeFilter.ALL && query.isEmpty()) {
                blobs
            } else {
                blobs.filter { blob ->
                    val mime = mimeFor(blob)
                    matchesKind(mime, filter) && matchesQuery(blob, mime, query)
                }
            }
            return when (sortOrder) {
                FileSortOrder.NEWEST -> sortDescendingIfNeeded(filtered) { it.timestamp }
                FileSortOrder.LARGEST -> sortDescendingIfNeeded(filtered) { it.size }
            }
        }

        private inline fun sortDescendingIfNeeded(
            blobs: List<BrowsedBlob>,
            crossinline selector: (BrowsedBlob) -> Long,
        ): List<BrowsedBlob> {
            for (i in 1 until blobs.size) {
                if (selector(blobs[i - 1]) < selector(blobs[i])) {
                    return blobs.sortedByDescending(selector)
                }
            }
            return blobs
        }

        private fun matchesKind(mime: String?, filter: FileTypeFilter): Boolean = when (filter) {
            FileTypeFilter.ALL -> true
            FileTypeFilter.IMAGES -> kindOf(mime) == BlobKind.IMAGE
            FileTypeFilter.VIDEO -> kindOf(mime) == BlobKind.VIDEO
            FileTypeFilter.AUDIO -> kindOf(mime) == BlobKind.AUDIO
            FileTypeFilter.OTHER -> {
                val kind = kindOf(mime)
                kind == BlobKind.TEXT || kind == BlobKind.OTHER
            }
        }

        private fun matchesQuery(blob: BrowsedBlob, mime: String?, query: String): Boolean = query.isEmpty() ||
            blob.hash.contains(query, ignoreCase = true) ||
            (mime?.contains(query, ignoreCase = true) == true) ||
            blob.owners.any { it.contains(query, ignoreCase = true) }

        fun factory(blobRepository: BlobRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { FilesViewModel(blobRepository) }
        }
    }
}
