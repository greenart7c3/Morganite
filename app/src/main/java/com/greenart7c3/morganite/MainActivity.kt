package com.greenart7c3.morganite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
import com.greenart7c3.morganite.blossom.normalizePubkeyHex
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import com.greenart7c3.morganite.ui.files.FilesScreen
import com.greenart7c3.morganite.ui.theme.MorganiteTheme
import kotlinx.coroutines.launch
import java.text.DecimalFormat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MorganiteTheme {
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                    onResult = { _: Boolean ->

                    }
                )

                LaunchedEffect(Unit) {
                    permissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
                }

                // No navigation library: the file browser is the only other screen.
                var showFiles by rememberSaveable { mutableStateOf(false) }
                if (showFiles) {
                    BackHandler { showFiles = false }
                    FilesScreen(onBack = { showFiles = false })
                    return@MorganiteTheme
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    val isRunning by Morganite.instance.httpServer.isRunning.collectAsStateWithLifecycle()
                    val portInUse by Morganite.instance.httpServer.portInUse.collectAsStateWithLifecycle()
                    val blossomRunning by Morganite.instance.blossomServer.isRunning.collectAsStateWithLifecycle()
                    val blossomPortInUse by Morganite.instance.blossomServer.portInUse.collectAsStateWithLifecycle()
                    val settings by Morganite.instance.settingsManager.settings.collectAsStateWithLifecycle()
                    val logStream by Morganite.instance.logs.collectAsStateWithLifecycle()

                    // The dialogs live outside the LazyColumn on purpose: items of a
                    // LazyColumn are disposed once scrolled away, which would close a
                    // dialog that is part of the (scrolled-off) controls item.
                    var showClearDialog by remember { mutableStateOf(false) }

                    val lazyListState = rememberLazyListState()
                    // The controls are the first list item, the divider the second.
                    LaunchedEffect(logStream.size) {
                        if (logStream.isNotEmpty()) {
                            lazyListState.scrollToItem(logStream.size + 1)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(16.dp),
                    ) {
                        LazyColumn(state = lazyListState) {
                            item {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CacheSection(
                                        onClearStorage = { showClearDialog = true },
                                        onBrowseFiles = { showFiles = true },
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    ServerControls(
                                        isRunning = isRunning || blossomRunning,
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    BlossomSection(
                                        settings = settings,
                                        isRunning = blossomRunning,
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    TorSection(settings = settings)
                                    Spacer(modifier = Modifier.height(16.dp))
                                    HorizontalDivider()
                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                            }

                            items(logStream) { line ->
                                Text(
                                    text = line,
                                    fontSize = 12.sp,
                                    lineHeight = 14.sp,
                                )
                            }
                        }
                    }

                    if (showClearDialog) {
                        ClearStorageDialog(onDismiss = { showClearDialog = false })
                    }
                    if (portInUse) {
                        PortInUseDialog(
                            port = SERVER_PORT,
                            onDismiss = { Morganite.instance.httpServer.dismissPortInUseError() },
                        )
                    }
                    if (blossomPortInUse) {
                        PortInUseDialog(
                            port = BLOSSOM_SERVER_PORT,
                            onDismiss = { Morganite.instance.blossomServer.dismissPortInUseError() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheSection(onClearStorage: () -> Unit, onBrowseFiles: () -> Unit) {
    val storageSize by Morganite.instance.httpServer.fileStore.size.collectAsStateWithLifecycle()
    Text(stringResource(R.string.storage_used_mb, DecimalFormat("#.###").format(storageSize / (1024.0 * 1024.0))))

    Spacer(modifier = Modifier.height(8.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ElevatedButton(
            onClick = onBrowseFiles,
            content = { Text(stringResource(R.string.browse_files)) },
        )
        ElevatedButton(
            onClick = onClearStorage,
            content = { Text(stringResource(R.string.clear_storage)) },
        )
    }
}

@Composable
private fun ClearStorageDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clear_storage_confirmation_title)) },
        text = { Text(stringResource(R.string.clear_storage_confirmation_message)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    Morganite.instance.scope.launch {
                        Morganite.instance.httpServer.fileStore.clear()
                    }
                },
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Starts or stops both servers: the cache on [SERVER_PORT] and Blossom on [BLOSSOM_SERVER_PORT]. */
@Composable
private fun ServerControls(isRunning: Boolean) {
    if (isRunning) {
        ElevatedButton(
            onClick = {
                Morganite.instance.scope.launch {
                    Morganite.instance.blossomServer.stop()
                    Morganite.instance.httpServer.stop()
                }
            },
            content = { Text(stringResource(R.string.stop)) },
        )
    } else {
        ElevatedButton(
            onClick = {
                Morganite.instance.scope.launch {
                    Morganite.instance.httpServer.start()
                    if (Morganite.instance.settingsManager.settings.value.blossomEnabled) {
                        Morganite.instance.blossomServer.start()
                    }
                }
            },
            content = { Text(stringResource(R.string.start)) },
        )
    }
}

@Composable
private fun PortInUseDialog(port: Int, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.port_in_use_title)) },
        text = { Text(stringResource(R.string.port_in_use_message, port)) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun BlossomSection(
    settings: Settings,
    isRunning: Boolean,
) {
    val uploadsSize by Morganite.instance.uploadStore.size.collectAsStateWithLifecycle()
    val address = remember(isRunning) { localIpv4Address() }

    Text(
        text = stringResource(R.string.blossom_server),
        fontSize = 18.sp,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(R.string.blossom_enabled))
        Switch(
            checked = settings.blossomEnabled,
            onCheckedChange = { Morganite.instance.settingsManager.updateBlossomEnabled(it) },
        )
    }

    Text(
        text = if (isRunning && address != null) {
            stringResource(R.string.blossom_address, "http://$address:$BLOSSOM_SERVER_PORT")
        } else {
            stringResource(R.string.blossom_port, BLOSSOM_SERVER_PORT)
        },
        fontSize = 12.sp,
    )
    Text(
        text = stringResource(
            R.string.blossom_uploads_used,
            DecimalFormat("#.###").format(uploadsSize / (1024.0 * 1024.0)),
        ),
        fontSize = 12.sp,
    )

    Spacer(modifier = Modifier.height(8.dp))
    Text(stringResource(R.string.blossom_allowed_pubkeys))

    var pubkeyInput by remember { mutableStateOf("") }
    var invalidPubkey by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = pubkeyInput,
            onValueChange = {
                pubkeyInput = it
                invalidPubkey = false
            },
            label = { Text(stringResource(R.string.blossom_add_pubkey)) },
            isError = invalidPubkey,
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                val normalized = normalizePubkeyHex(pubkeyInput)
                if (normalized == null) {
                    invalidPubkey = true
                } else {
                    Morganite.instance.settingsManager.addAllowedPubkey(normalized)
                    pubkeyInput = ""
                }
            },
        ) {
            Text(stringResource(R.string.add))
        }
    }

    if (invalidPubkey) {
        Text(
            text = stringResource(R.string.blossom_invalid_pubkey),
            fontSize = 12.sp,
        )
    }

    if (settings.allowedPubkeys.isEmpty()) {
        Text(
            text = stringResource(R.string.blossom_no_allowed_pubkeys),
            fontSize = 12.sp,
        )
    }

    for (pubkey in settings.allowedPubkeys) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = pubkey,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { Morganite.instance.settingsManager.removeAllowedPubkey(pubkey) },
            ) {
                Text(stringResource(R.string.remove))
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    var publicUrl by remember { mutableStateOf(settings.publicBaseUrl) }
    OutlinedTextField(
        value = publicUrl,
        onValueChange = {
            publicUrl = it
            Morganite.instance.settingsManager.updatePublicBaseUrl(it)
        },
        label = { Text(stringResource(R.string.blossom_public_url)) },
        placeholder = { Text(stringResource(R.string.blossom_public_url_hint)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TorSection(settings: Settings) {
    val useTor = settings.useTor
    val useTorForAllUrls = settings.useTorForAllUrls
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(R.string.use_tor))
        Switch(
            checked = useTor,
            onCheckedChange = { Morganite.instance.settingsManager.updateUseTor(it) },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(R.string.use_tor_for_all_urls))
        Switch(
            enabled = useTor,
            checked = useTorForAllUrls,
            onCheckedChange = { Morganite.instance.settingsManager.updateUseTorForAllUrls(it) },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.expose_blossom_via_tor),
            modifier = Modifier.weight(1f),
        )
        Switch(
            enabled = settings.blossomEnabled,
            checked = settings.exposeViaTor,
            onCheckedChange = { Morganite.instance.settingsManager.updateExposeViaTor(it) },
        )
    }

    if (settings.exposesOnion) {
        OnionAddress()
    }
}

/** The Blossom server's .onion address, or what the built-in Tor is doing until it has one. */
@Composable
private fun OnionAddress() {
    val torState by TorManager.state.collectAsStateWithLifecycle()
    when (val state = torState) {
        is TorManager.State.Running -> SelectionContainer {
            Text(
                text = stringResource(R.string.onion_address, "http://${state.onionHostname}"),
                fontSize = 12.sp,
            )
        }
        is TorManager.State.Error -> Text(
            text = stringResource(R.string.tor_error, state.message),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.error,
        )
        TorManager.State.Starting -> Text(stringResource(R.string.tor_starting), fontSize = 12.sp)
        TorManager.State.Off -> Text(stringResource(R.string.tor_off), fontSize = 12.sp)
    }
}
