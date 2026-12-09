package com.greenart7c3.morganite.ui.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.greenart7c3.morganite.data.ServerController
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

@Immutable
data class HomeUiState(
    val cacheRunning: Boolean = false,
    val blossomRunning: Boolean = false,
    val settings: Settings = Settings(),
    val cacheSize: Long = 0L,
    val uploadsSize: Long = 0L,
    val torState: TorManager.State = TorManager.State.Off,
    val lanAddress: String? = null,
) {
    val anyRunning: Boolean get() = cacheRunning || blossomRunning
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val serverController: ServerController,
    settingsStore: SettingsStore,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    resolveLanAddress: () -> String? = ::localIpv4Address,
) : ViewModel() {
    private val lanAddress = combine(
        serverController.cacheRunning,
        serverController.blossomRunning,
    ) { cacheRunning, blossomRunning ->
        cacheRunning || blossomRunning
    }
        .distinctUntilChanged()
        .mapLatest { withContext(ioDispatcher) { resolveLanAddress() } }

    private val serverStatus = combine(
        serverController.cacheRunning,
        serverController.blossomRunning,
        serverController.torState,
    ) { cacheRunning, blossomRunning, torState ->
        Triple(cacheRunning, blossomRunning, torState)
    }

    private val storageSizes = combine(
        serverController.cacheSize,
        serverController.uploadsSize,
    ) { cacheSize, uploadsSize ->
        cacheSize to uploadsSize
    }

    val state: StateFlow<HomeUiState> = combine(
        serverStatus,
        storageSizes,
        settingsStore.settings,
        lanAddress,
    ) { (cacheRunning, blossomRunning, torState), (cacheSize, uploadsSize), settings, lan ->
        HomeUiState(
            cacheRunning = cacheRunning,
            blossomRunning = blossomRunning,
            settings = settings,
            cacheSize = cacheSize,
            uploadsSize = uploadsSize,
            torState = torState,
            lanAddress = lan,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = HomeUiState(
            cacheRunning = serverController.cacheRunning.value,
            blossomRunning = serverController.blossomRunning.value,
            settings = settingsStore.settings.value,
            cacheSize = serverController.cacheSize.value,
            uploadsSize = serverController.uploadsSize.value,
            torState = serverController.torState.value,
        ),
    )

    fun toggleServices() {
        if (serverController.cacheRunning.value || serverController.blossomRunning.value) {
            serverController.stopServers()
        } else {
            serverController.startServers()
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            serverController: ServerController,
            settingsStore: SettingsStore,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(serverController, settingsStore) }
        }
    }
}
