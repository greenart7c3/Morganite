package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.data.LogItem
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
import kotlinx.coroutines.launch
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
    fun homeViewModelTogglesServersAndResolvesLanOnlyOnRunningTransitions() = runTest {
        val controller = FakeServerController()
        val settings = FakeSettingsStore()
        var lanLookups = 0
        val viewModel = HomeViewModel(controller, settings, ioDispatcher = dispatcher) {
            lanLookups++
            "192.168.1.50"
        }

        assertEquals(0, lanLookups)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect {}
        }

        assertFalse(viewModel.state.value.anyRunning)
        assertEquals("192.168.1.50", viewModel.state.value.lanAddress)
        assertEquals(1, lanLookups)

        controller.cacheSize.value = 1024L
        controller.uploadsSize.value = 2048L
        controller.torState.value = TorManager.State.Running("example.onion")
        assertEquals(1, lanLookups)
        assertEquals(TorManager.State.Running("example.onion"), viewModel.state.value.torState)

        viewModel.toggleServices()
        assertEquals(1, controller.startCalls)
        assertTrue(viewModel.state.value.anyRunning)
        assertEquals(2, lanLookups)

        viewModel.toggleServices()
        assertEquals(1, controller.stopCalls)
        assertFalse(viewModel.state.value.anyRunning)
        assertEquals(3, lanLookups)
    }

    @Test
    fun settingsViewModelValidatesPubkeysAndAvoidsLanLookupOnEdits() = runTest {
        val controller = FakeServerController()
        val settings = FakeSettingsStore()
        var lanLookups = 0
        val viewModel = SettingsViewModel(settings, controller, ioDispatcher = dispatcher) {
            lanLookups++
            "10.0.0.2"
        }

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect {}
        }
        assertEquals("10.0.0.2", viewModel.state.value.lanAddress)
        assertEquals(1, lanLookups)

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
        assertEquals(1, lanLookups)

        val updated = viewModel.state.value.settings
        assertFalse(updated.blossomEnabled)
        assertTrue(updated.useTor)
        assertTrue(updated.useTorForAllUrls)
        assertTrue(updated.exposeViaTor)
        assertFalse(updated.exposesOnion)
        assertEquals("https://blossom.example.com", updated.publicBaseUrl)

        controller.blossomRunning.value = true
        assertEquals(2, lanLookups)
    }

    @Test
    fun logsViewModelFiltersFormatsAndClears() = runTest {
        val entries = listOf(
            LogItem(id = 1, timestamp = 1_000, level = "I", tag = "Morganite", message = "started"),
            LogItem(id = 2, timestamp = 2_000, level = "W", tag = "Morganite", message = "slow"),
            LogItem(id = 3, timestamp = 3_000, level = "E", tag = "Blossom", message = "failed"),
        )
        val repository = FakeLogRepository(entries)
        val viewModel = LogsViewModel(repository, ioDispatcher = dispatcher)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect {}
        }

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
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uploads.collect {}
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.cache.collect {}
        }
        assertEquals(all, viewModel.uploads.value)
        assertEquals(emptyList<BrowsedBlob>(), viewModel.cache.value)
        assertEquals("http://192.168.1.2:24243/${image.hash}.bin", viewModel.urlFor(image, "image/png"))
        viewModel.deleteBlob(image)
        assertEquals(listOf(image), repository.deleted)
        assertEquals(listOf(image.hash), forgotten)
        assertEquals(listOf(video), viewModel.uploads.value)
    }
}
