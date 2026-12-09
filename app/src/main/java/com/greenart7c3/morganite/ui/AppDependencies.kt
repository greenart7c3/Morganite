package com.greenart7c3.morganite.ui

import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.data.BlobRepository
import com.greenart7c3.morganite.data.LogRepository
import com.greenart7c3.morganite.data.ServerController
import com.greenart7c3.morganite.data.SettingsStore

val LocalSettingsStore = staticCompositionLocalOf<SettingsStore> { error("No SettingsStore provided") }
val LocalLogRepository = staticCompositionLocalOf<LogRepository> { error("No LogRepository provided") }
val LocalServerController = staticCompositionLocalOf<ServerController> { error("No ServerController provided") }
val LocalBlobRepository = staticCompositionLocalOf<BlobRepository> { error("No BlobRepository provided") }

fun appDependencies(morganite: Morganite): Array<ProvidedValue<*>> = arrayOf(
    LocalSettingsStore provides morganite.settingsStore,
    LocalLogRepository provides morganite.logRepository,
    LocalServerController provides morganite.serverController,
    LocalBlobRepository provides morganite.blobRepository,
)
