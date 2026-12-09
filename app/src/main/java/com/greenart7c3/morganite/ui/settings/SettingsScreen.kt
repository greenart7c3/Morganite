package com.greenart7c3.morganite.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
import com.greenart7c3.morganite.blossom.normalizePubkeyHex
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import com.greenart7c3.morganite.ui.LocalServerController
import com.greenart7c3.morganite.ui.LocalSettingsStore
import com.greenart7c3.morganite.ui.common.CopyIconButton
import com.greenart7c3.morganite.ui.common.SectionCard
import com.greenart7c3.morganite.ui.common.StatusPill
import com.greenart7c3.morganite.ui.common.copyToClipboard
import com.greenart7c3.morganite.ui.common.formatShortPubkey
import com.greenart7c3.morganite.ui.theme.LocalMorganiteColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val settingsStore = LocalSettingsStore.current
    val serverController = LocalServerController.current
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val blossomRunning by serverController.blossomRunning.collectAsStateWithLifecycle()
    val torState by serverController.torState.collectAsStateWithLifecycle()

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_settings),
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            windowInsets = WindowInsets(0.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BlossomSettingsCard(
                settings = settings,
                isRunning = blossomRunning,
                settingsStore = settingsStore,
            )

            TorSettingsCard(
                settings = settings,
                torState = torState,
                settingsStore = settingsStore,
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlossomSettingsCard(
    settings: Settings,
    isRunning: Boolean,
    settingsStore: SettingsStore,
) {
    val context = LocalContext.current
    val extended = LocalMorganiteColors.current
    val lanAddress = remember(isRunning) { localIpv4Address() }

    SectionCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_morganite),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.blossom_server),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        val portSubtitle = if (isRunning && lanAddress != null) {
            stringResource(R.string.blossom_address, "http://$lanAddress:$BLOSSOM_SERVER_PORT")
        } else {
            stringResource(R.string.blossom_port, BLOSSOM_SERVER_PORT)
        }

        SettingSwitchRow(
            title = stringResource(R.string.blossom_enabled),
            subtitle = portSubtitle,
            checked = settings.blossomEnabled,
            onCheckedChange = { settingsStore.updateBlossomEnabled(it) },
        )

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.blossom_allowed_pubkeys),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )

        Spacer(modifier = Modifier.height(8.dp))

        var pubkeyInput by remember { mutableStateOf("") }
        var invalidPubkey by remember { mutableStateOf(false) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = pubkeyInput,
                onValueChange = {
                    pubkeyInput = it
                    invalidPubkey = false
                },
                placeholder = { Text(stringResource(R.string.blossom_add_pubkey)) },
                isError = invalidPubkey,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            )
            FilledIconButton(
                onClick = {
                    val normalized = normalizePubkeyHex(pubkeyInput)
                    if (normalized == null) {
                        invalidPubkey = true
                    } else {
                        settingsStore.addAllowedPubkey(normalized)
                        pubkeyInput = ""
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.size(52.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_add),
                    contentDescription = stringResource(R.string.add),
                )
            }
        }

        if (invalidPubkey) {
            Text(
                text = stringResource(R.string.blossom_invalid_pubkey),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (settings.allowedPubkeys.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = extended.statusWarningContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_warning),
                        contentDescription = null,
                        tint = extended.statusWarning,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.blossom_no_allowed_pubkeys),
                        style = MaterialTheme.typography.bodySmall,
                        color = extended.statusWarning,
                    )
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (pubkey in settings.allowedPubkeys.sorted()) {
                    PubkeyChip(
                        pubkey = pubkey,
                        onCopy = { copyToClipboard(context, pubkey) },
                        onRemove = { settingsStore.removeAllowedPubkey(pubkey) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        var publicUrl by remember { mutableStateOf(settings.publicBaseUrl) }
        OutlinedTextField(
            value = publicUrl,
            onValueChange = {
                publicUrl = it
                settingsStore.updatePublicBaseUrl(it)
            },
            label = { Text(stringResource(R.string.blossom_public_url)) },
            placeholder = { Text(stringResource(R.string.blossom_public_url_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PubkeyChip(
    pubkey: String,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onCopy)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = formatShortPubkey(pubkey),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Icon(
                painter = painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.remove),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove)
                    .padding(2.dp),
            )
        }
    }
}

@Composable
private fun TorSettingsCard(
    settings: Settings,
    torState: TorManager.State,
    settingsStore: SettingsStore,
) {
    val extended = LocalMorganiteColors.current

    val (pillLabel, pillColor, pillBg) = when (torState) {
        is TorManager.State.Running -> Triple(
            stringResource(R.string.status_connected),
            extended.statusActive,
            extended.statusActiveContainer,
        )
        TorManager.State.Starting -> Triple(
            stringResource(R.string.status_starting),
            extended.statusWarning,
            extended.statusWarningContainer,
        )
        is TorManager.State.Error -> Triple(
            stringResource(R.string.status_error),
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer,
        )
        TorManager.State.Off -> Triple(
            stringResource(R.string.status_off),
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_shield),
                    contentDescription = null,
                    tint = extended.statusTor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.tor_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(
                text = pillLabel,
                dotColor = pillColor,
                containerColor = pillBg,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        SettingSwitchRow(
            title = stringResource(R.string.use_tor),
            subtitle = stringResource(R.string.use_tor_subtitle),
            checked = settings.useTor,
            onCheckedChange = { settingsStore.updateUseTor(it) },
        )

        Spacer(modifier = Modifier.height(10.dp))

        SettingSwitchRow(
            title = stringResource(R.string.use_tor_for_all_urls),
            subtitle = stringResource(R.string.use_tor_for_all_urls_subtitle),
            checked = settings.useTorForAllUrls,
            enabled = settings.useTor,
            onCheckedChange = { settingsStore.updateUseTorForAllUrls(it) },
        )

        Spacer(modifier = Modifier.height(10.dp))

        SettingSwitchRow(
            title = stringResource(R.string.expose_blossom_via_tor),
            subtitle = stringResource(R.string.expose_blossom_via_tor_subtitle),
            checked = settings.exposeViaTor,
            enabled = settings.blossomEnabled,
            onCheckedChange = { settingsStore.updateExposeViaTor(it) },
        )

        if (settings.exposesOnion) {
            Spacer(modifier = Modifier.height(12.dp))
            OnionBanner(torState = torState)
        }
    }
}

@Composable
private fun OnionBanner(torState: TorManager.State) {
    val extended = LocalMorganiteColors.current
    when (torState) {
        is TorManager.State.Running -> if (torState.onionHostname.isNotBlank()) {
            val onionUrl = "http://${torState.onionHostname}"
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = extended.statusTorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = onionUrl,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CopyIconButton(
                        textToCopy = onionUrl,
                        contentDescription = stringResource(R.string.file_copy_url),
                        tint = extended.statusTor,
                    )
                }
            }
        }
        is TorManager.State.Error -> Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.errorContainer,
        ) {
            Text(
                text = stringResource(R.string.tor_error, torState.message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(12.dp),
            )
        }
        TorManager.State.Starting -> Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = extended.statusWarningContainer,
        ) {
            Text(
                text = stringResource(R.string.tor_starting),
                style = MaterialTheme.typography.bodySmall,
                color = extended.statusWarning,
                modifier = Modifier.padding(12.dp),
            )
        }
        TorManager.State.Off -> Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = stringResource(R.string.tor_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
