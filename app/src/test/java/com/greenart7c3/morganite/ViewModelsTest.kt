package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.logs.LogEntry
import com.greenart7c3.morganite.tor.TorManager
import com.greenart7c3.morganite.ui.files.FileSortOrder
import com.greenart7c3.morganite.ui.files.FileTypeFilter
import com.greenart7c3.morganite.ui.files.FilesViewModel
import com.greenart7c3.morganite.ui.home.HomeViewModel
import com.greenart7c3.morganite.ui.logs.LogLevelFilter
import com.greenart7c3.morganite.ui.logs.LogsViewModel
import com.greenart7c3.morganite.ui.settings.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun homeViewModelTogglesServersAndTracksStatus() {
        val controller = FakeServerController()
        val settings = FakeSettingsStore()
        val viewModel = HomeViewModel(controller, settings) { "192.168.1.50" }

        assertFalse(viewModel.state.value.anyRunning)
        assertEquals("192.168.1.50", viewModel.state.value.lanAddress)

        viewModel.toggleServices()
        assertEquals(1, controller.startCalls)
        assertTrue(viewModel.state.value.anyRunning)

        viewModel.toggleServices()
        assertEquals(1, controller.stopCalls)
        assertFalse(viewModel.state.value.anyRunning)

        controller.torState.value = TorManager.State.Running("example.onion")
        assertEquals(TorManager.State.Running("example.onion"), viewModel.state.value.torState)
    }

    @Test
    fun settingsViewModelValidatesPubkeysAndUpdatesSettings() {
        val controller = FakeServerController()
        val settings = FakeSettingsStore()
        val viewModel = SettingsViewModel(settings, controller) { "10.0.0.2" }

        assertFalse(viewModel.addAllowedPubkey("not-a-key"))
        assertTrue(viewModel.state.value.settings.allowedPubkeys.isEmpty())

        val upperHex = "A".repeat(64)
        assertTrue(viewModel.addAllowedPubkey(upperHex))
        assertEquals(setOf("a".repeat(64)), viewModel.state.value.settings.allowedPubkeys)

        viewModel.removeAllowedPubkey("a".repeat(64))
        assertTrue(viewModel.state.value.settings.allowedPubkeys.isEmpty())

        viewModel.setBlossomEnabled(false)
        viewModel.setUseTor(true)
        viewModel.setUseTorForAllUrls(true)
        viewModel.setExposeViaTor(true)
        viewModel.setPublicBaseUrl("https://blossom.example.com")

        val updated = viewModel.state.value.settings
        assertFalse(updated.blossomEnabled)
        assertTrue(updated.useTor)
        assertTrue(updated.useTorForAllUrls)
        assertTrue(updated.exposeViaTor)
        assertFalse(updated.exposesOnion)
        assertEquals("https://blossom.example.com", updated.publicBaseUrl)
    }

    @Test
    fun logsViewModelFiltersFormatsAndClears() = runTest {
        val entries = listOf(
            LogEntry(id = 1, timestamp = 1_000, level = "I", tag = "Morganite", message = "started"),
            LogEntry(id = 2, timestamp = 2_000, level = "W", tag = "Morganite", message = "slow"),
            LogEntry(id = 3, timestamp = 3_000, level = "E", tag = "Blossom", message = "failed"),
        )
        val repository = FakeLogRepository(entries)
        val viewModel = LogsViewModel(repository, ioDispatcher = dispatcher)

        assertEquals(3, viewModel.state.value.filteredEntries.size)

        viewModel.setFilter(LogLevelFilter.ERROR)
        assertEquals(listOf(entries[2]), viewModel.state.value.filteredEntries)
        assertEquals("E/Blossom: failed", viewModel.formatFilteredEntries())

        viewModel.setFilter(LogLevelFilter.WARN)
        assertEquals(listOf(entries[1]), viewModel.state.value.filteredEntries)

        viewModel.setFilter(LogLevelFilter.INFO)
        assertEquals(listOf(entries[0]), viewModel.state.value.filteredEntries)

        viewModel.clearLogs()
        assertEquals(1, repository.clearCalls)
    }

    @Test
    fun filesViewModelFiltersSortsAndDeletesBlobs() = runTest {
        val image = BrowsedBlob(
            hash = "1".repeat(64),
            file = File("a"),
            size = 100,
            timestamp = 2_000,
            recordedType = "image/png",
            owners = listOf("alice"),
            source = BlobSource.UPLOADS,
        )
        val video = BrowsedBlob(
            hash = "2".repeat(64),
            file = File("b"),
            size = 500,
            timestamp = 1_000,
            recordedType = "video/mp4",
            owners = listOf("bob"),
            source = BlobSource.UPLOADS,
        )
        val all = listOf(image, video)

        val largestFirst = FilesViewModel.filterAndSort(all, FileTypeFilter.ALL, FileSortOrder.LARGEST, "") { it.recordedType }
        assertEquals(listOf(video, image), largestFirst)

        val imagesOnly = FilesViewModel.filterAndSort(all, FileTypeFilter.IMAGES, FileSortOrder.NEWEST, "") { it.recordedType }
        assertEquals(listOf(image), imagesOnly)

        val ownerMatch = FilesViewModel.filterAndSort(all, FileTypeFilter.ALL, FileSortOrder.NEWEST, "bob") { it.recordedType }
        assertEquals(listOf(video), ownerMatch)

        val repository = FakeBlobRepository(uploads = all)
        val forgotten = mutableListOf<String>()
        val viewModel = FilesViewModel(repository, ioDispatcher = dispatcher, forgetPreview = forgotten::add)
        assertEquals("http://192.168.1.2:24243/${image.hash}.bin", viewModel.urlFor(image, "image/png"))
        viewModel.deleteBlob(image)
        assertEquals(listOf(image), repository.deleted)
        assertEquals(listOf(image.hash), forgotten)
    }
}
