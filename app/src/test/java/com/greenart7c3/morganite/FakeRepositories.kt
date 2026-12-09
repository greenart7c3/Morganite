package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.BlobRepository
import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.data.LogRepository
import com.greenart7c3.morganite.data.ServerController
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.LogEntry
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import java.io.File

internal class FakeSettingsStore(initial: Settings = Settings()) : SettingsStore {
    private val _settings = MutableStateFlow(initial)
    override val settings: StateFlow<Settings> = _settings.asStateFlow()

    override fun updateUseTor(useTor: Boolean) {
        _settings.value = _settings.value.copy(useTor = useTor)
    }

    override fun updateUseTorForAllUrls(useTorForAllUrls: Boolean) {
        _settings.value = _settings.value.copy(useTorForAllUrls = useTorForAllUrls)
    }

    override fun updateBlossomEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(blossomEnabled = enabled)
    }

    override fun addAllowedPubkey(pubkey: String) {
        _settings.value = _settings.value.copy(allowedPubkeys = _settings.value.allowedPubkeys + pubkey)
    }

    override fun removeAllowedPubkey(pubkey: String) {
        _settings.value = _settings.value.copy(allowedPubkeys = _settings.value.allowedPubkeys - pubkey)
    }

    override fun updatePublicBaseUrl(url: String) {
        _settings.value = _settings.value.copy(publicBaseUrl = url)
    }

    override fun updateExposeViaTor(expose: Boolean) {
        _settings.value = _settings.value.copy(exposeViaTor = expose)
    }
}

internal class FakeServerController : ServerController {
    override val cacheRunning = MutableStateFlow(false)
    override val blossomRunning = MutableStateFlow(false)
    override val cachePortInUse = MutableStateFlow(false)
    override val blossomPortInUse = MutableStateFlow(false)
    override val cacheSize = MutableStateFlow(0L)
    override val uploadsSize = MutableStateFlow(0L)
    override val torState = MutableStateFlow<TorManager.State>(TorManager.State.Off)

    var startCalls = 0
    var stopCalls = 0

    override fun startServers() {
        startCalls++
        cacheRunning.value = true
        blossomRunning.value = true
    }

    override fun stopServers() {
        stopCalls++
        cacheRunning.value = false
        blossomRunning.value = false
    }

    override fun dismissCachePortInUse() {
        cachePortInUse.value = false
    }

    override fun dismissBlossomPortInUse() {
        blossomPortInUse.value = false
    }

    override fun clearCache() {
        cacheSize.value = 0L
    }
}

internal class FakeLogRepository(initial: List<LogEntry> = emptyList()) : LogRepository {
    override val entries = MutableStateFlow(initial)
    var clearCalls = 0

    override fun formatEntry(entry: LogEntry): String = "${entry.level}/${entry.tag}: ${entry.message}"

    override suspend fun clear() {
        clearCalls++
        entries.value = emptyList()
    }
}

internal class FakeBlobRepository(
    uploads: List<BrowsedBlob> = emptyList(),
    cache: List<BrowsedBlob> = emptyList(),
) : BlobRepository {
    val uploadsFlow = MutableStateFlow(uploads)
    val cacheFlow = MutableStateFlow(cache)
    val deleted = mutableListOf<BrowsedBlob>()

    override fun observeUploads(): Flow<List<BrowsedBlob>> = uploadsFlow

    override fun observeCache(): Flow<List<BrowsedBlob>> = cacheFlow

    override fun observeReportCount(hash: String): Flow<Int> = flowOf(0)

    override suspend fun deleteBlob(blob: BrowsedBlob) {
        deleted += blob
        when (blob.source) {
            BlobSource.UPLOADS -> uploadsFlow.value = uploadsFlow.value.filterNot { it.hash == blob.hash }
            BlobSource.CACHE -> cacheFlow.value = cacheFlow.value.filterNot { it.hash == blob.hash }
        }
    }

    override fun urlFor(blob: BrowsedBlob, mimeType: String?): String? = when (blob.source) {
        BlobSource.UPLOADS -> mimeType?.let { "http://192.168.1.2:24243/${blob.hash}.bin" }
        BlobSource.CACHE -> "http://localhost:$SERVER_PORT/${blob.hash}"
    }

    override fun detectMimeType(file: File): String = "application/octet-stream"
}
