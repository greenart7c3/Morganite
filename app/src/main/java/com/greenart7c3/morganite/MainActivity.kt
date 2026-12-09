package com.greenart7c3.morganite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
import com.greenart7c3.morganite.ui.LocalServerController
import com.greenart7c3.morganite.ui.appDependencies
import com.greenart7c3.morganite.ui.common.ClearStorageDialog
import com.greenart7c3.morganite.ui.common.PortInUseDialog
import com.greenart7c3.morganite.ui.files.FilesScreen
import com.greenart7c3.morganite.ui.home.HomeScreen
import com.greenart7c3.morganite.ui.logs.LogsScreen
import com.greenart7c3.morganite.ui.settings.SettingsScreen
import com.greenart7c3.morganite.ui.theme.MorganiteTheme

private enum class AppTab(
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int,
    @param:DrawableRes val selectedIconRes: Int,
) {
    HOME(R.string.nav_home, R.drawable.ic_nav_home, R.drawable.ic_nav_home_filled),
    FILES(R.string.nav_files, R.drawable.ic_nav_files, R.drawable.ic_nav_files_filled),
    SETTINGS(R.string.nav_settings, R.drawable.ic_nav_settings, R.drawable.ic_nav_settings_filled),
    LOGS(R.string.nav_logs, R.drawable.ic_nav_logs, R.drawable.ic_nav_logs_filled),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(*appDependencies(morganite)) {
                MorganiteTheme {
                    MorganiteApp()
                }
            }
        }
    }
}

@Composable
private fun MorganiteApp() {
    RequestNotificationPermissionEffect()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    var showClearDialog by remember { mutableStateOf(false) }

    val serverController = LocalServerController.current
    val portInUse by serverController.cachePortInUse.collectAsStateWithLifecycle()
    val blossomPortInUse by serverController.blossomPortInUse.collectAsStateWithLifecycle()

    if (currentTab != AppTab.HOME) {
        BackHandler { currentTab = AppTab.HOME }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            MorganiteNavigationBar(
                currentTab = currentTab,
                onSelectTab = { currentTab = it },
            )
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        when (currentTab) {
            AppTab.HOME -> HomeScreen(
                onBrowseFiles = { currentTab = AppTab.FILES },
                onClearStorage = { showClearDialog = true },
                modifier = contentModifier,
            )
            AppTab.FILES -> FilesScreen(
                onClearCache = { showClearDialog = true },
                modifier = contentModifier,
            )
            AppTab.SETTINGS -> SettingsScreen(modifier = contentModifier)
            AppTab.LOGS -> LogsScreen(modifier = contentModifier)
        }
    }

    MorganiteAppDialogs(
        showClearDialog = showClearDialog,
        portInUse = portInUse,
        blossomPortInUse = blossomPortInUse,
        onConfirmClear = serverController::clearCache,
        onDismissClear = { showClearDialog = false },
        onDismissCachePortInUse = serverController::dismissCachePortInUse,
        onDismissBlossomPortInUse = serverController::dismissBlossomPortInUse,
    )
}

@Composable
private fun RequestNotificationPermissionEffect() {
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { _: Boolean -> },
    )
    LaunchedEffect(Unit) {
        permissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
    }
}

@Composable
private fun MorganiteNavigationBar(
    currentTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        AppTab.entries.forEach { tab ->
            val selected = tab == currentTab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        painter = painterResource(if (selected) tab.selectedIconRes else tab.iconRes),
                        contentDescription = stringResource(tab.labelRes),
                        modifier = Modifier.size(22.dp),
                    )
                },
                label = {
                    Text(
                        text = stringResource(tab.labelRes),
                        maxLines = 1,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun MorganiteAppDialogs(
    showClearDialog: Boolean,
    portInUse: Boolean,
    blossomPortInUse: Boolean,
    onConfirmClear: () -> Unit,
    onDismissClear: () -> Unit,
    onDismissCachePortInUse: () -> Unit,
    onDismissBlossomPortInUse: () -> Unit,
) {
    if (showClearDialog) {
        ClearStorageDialog(
            onConfirm = onConfirmClear,
            onDismiss = onDismissClear,
        )
    }
    if (portInUse) {
        PortInUseDialog(
            port = SERVER_PORT,
            onDismiss = onDismissCachePortInUse,
        )
    }
    if (blossomPortInUse) {
        PortInUseDialog(
            port = BLOSSOM_SERVER_PORT,
            onDismiss = onDismissBlossomPortInUse,
        )
    }
}
