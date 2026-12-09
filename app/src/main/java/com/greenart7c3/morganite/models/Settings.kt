package com.greenart7c3.morganite.models

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import com.greenart7c3.morganite.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class Settings(
    val useTor: Boolean = false,
    val useTorForAllUrls: Boolean = false,
    /** Whether the Blossom server (uploads) runs next to the local cache. */
    val blossomEnabled: Boolean = true,
    /** Hex pubkeys allowed to upload to the Blossom server. */
    val allowedPubkeys: Set<String> = emptySet(),
    /** Public URL of this server, used in returned blob descriptors when set. */
    val publicBaseUrl: String = "",
    /** Whether the Blossom server is also reachable through a Tor onion service. */
    val exposeViaTor: Boolean = false,
) {
    /** The onion service runs only while the Blossom server it points at is enabled. */
    val exposesOnion: Boolean get() = exposeViaTor && blossomEnabled

    /** Whether the built-in Tor has to run: for outgoing fetches or for the onion service. */
    val needsTor: Boolean get() = useTor || exposesOnion
}

class SettingsManager(context: Context) : SettingsStore {
    private val sharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(
        Settings(
            useTor = sharedPreferences.getBoolean("useTor", false),
            useTorForAllUrls = sharedPreferences.getBoolean("useTorForAllUrls", false),
            blossomEnabled = sharedPreferences.getBoolean("blossomEnabled", true),
            allowedPubkeys = sharedPreferences.getStringSet("allowedPubkeys", emptySet())?.toSet() ?: emptySet(),
            publicBaseUrl = sharedPreferences.getString("publicBaseUrl", "") ?: "",
            exposeViaTor = sharedPreferences.getBoolean("exposeViaTor", false),
        ),
    )
    override val settings = _settings.asStateFlow()

    override fun updateUseTor(useTor: Boolean) {
        sharedPreferences.edit { putBoolean("useTor", useTor) }
        _settings.value = _settings.value.copy(useTor = useTor)
    }

    override fun updateUseTorForAllUrls(useTorForAllUrls: Boolean) {
        sharedPreferences.edit { putBoolean("useTorForAllUrls", useTorForAllUrls) }
        _settings.value = _settings.value.copy(useTorForAllUrls = useTorForAllUrls)
    }

    override fun updateBlossomEnabled(enabled: Boolean) {
        sharedPreferences.edit { putBoolean("blossomEnabled", enabled) }
        _settings.value = _settings.value.copy(blossomEnabled = enabled)
    }

    override fun addAllowedPubkey(pubkey: String) {
        val allowed = _settings.value.allowedPubkeys + pubkey
        sharedPreferences.edit { putStringSet("allowedPubkeys", allowed) }
        _settings.value = _settings.value.copy(allowedPubkeys = allowed)
    }

    override fun removeAllowedPubkey(pubkey: String) {
        val allowed = _settings.value.allowedPubkeys - pubkey
        sharedPreferences.edit { putStringSet("allowedPubkeys", allowed) }
        _settings.value = _settings.value.copy(allowedPubkeys = allowed)
    }

    override fun updatePublicBaseUrl(url: String) {
        sharedPreferences.edit { putString("publicBaseUrl", url) }
        _settings.value = _settings.value.copy(publicBaseUrl = url)
    }

    override fun updateExposeViaTor(expose: Boolean) {
        sharedPreferences.edit { putBoolean("exposeViaTor", expose) }
        _settings.value = _settings.value.copy(exposeViaTor = expose)
    }
}
