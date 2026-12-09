package com.greenart7c3.morganite.data

import com.greenart7c3.morganite.models.Settings
import kotlinx.coroutines.flow.StateFlow

interface SettingsStore {
    val settings: StateFlow<Settings>
    fun updateUseTor(useTor: Boolean)
    fun updateUseTorForAllUrls(useTorForAllUrls: Boolean)
    fun updateBlossomEnabled(enabled: Boolean)
    fun addAllowedPubkey(pubkey: String)
    fun removeAllowedPubkey(pubkey: String)
    fun updatePublicBaseUrl(url: String)
    fun updateExposeViaTor(expose: Boolean)
}
