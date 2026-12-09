package com.greenart7c3.morganite.ui.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.greenart7c3.morganite.blossom.normalizePubkeyHex
import com.greenart7c3.morganite.data.ServerController
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

@Immutable
data class SettingsUiState(
    val settings: Settings = Settings(),
    val blossomRunning: Boolean = false,
    val torState: TorManager.State = TorManager.State.Off,
    val lanAddress: String? = null,
)

class SettingsViewModel(
    private val settingsStore: SettingsStore,
    serverController: ServerController,
    resolveLanAddress: () -> String? = ::localIpv4Address,
) : ViewModel() {
    val state: StateFlow<SettingsUiState> = combine(
        settingsStore.settings,
        serverController.blossomRunning,
        serverController.torState,
    ) { settings, blossomRunning, torState ->
        SettingsUiState(
            settings = settings,
            blossomRunning = blossomRunning,
            torState = torState,
            lanAddress = resolveLanAddress(),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SettingsUiState(
            settings = settingsStore.settings.value,
            blossomRunning = serverController.blossomRunning.value,
            torState = serverController.torState.value,
            lanAddress = resolveLanAddress(),
        ),
    )

    fun setBlossomEnabled(enabled: Boolean) {
        settingsStore.updateBlossomEnabled(enabled)
    }

    fun addAllowedPubkey(input: String): Boolean {
        val normalized = normalizePubkeyHex(input) ?: return false
        settingsStore.addAllowedPubkey(normalized)
        return true
    }

    fun removeAllowedPubkey(pubkey: String) {
        settingsStore.removeAllowedPubkey(pubkey)
    }

    fun setPublicBaseUrl(url: String) {
        settingsStore.updatePublicBaseUrl(url)
    }

    fun setUseTor(enabled: Boolean) {
        settingsStore.updateUseTor(enabled)
    }

    fun setUseTorForAllUrls(enabled: Boolean) {
        settingsStore.updateUseTorForAllUrls(enabled)
    }

    fun setExposeViaTor(enabled: Boolean) {
        settingsStore.updateExposeViaTor(enabled)
    }

    companion object {
        fun factory(
            settingsStore: SettingsStore,
            serverController: ServerController,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(settingsStore, serverController) }
        }
    }
}
