package com.greenart7c3.morganite.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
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

private data class SettingsActions(
    val onBlossomEnabledChange: (Boolean) -> Unit,
    val onAddPubkey: (String) -> Boolean,
    val onRemovePubkey: (String) -> Unit,
    val onPublicBaseUrlChange: (String) -> Unit,
    val onUseTorChange: (Boolean) -> Unit,
    val onUseTorForAllUrlsChange: (Boolean) -> Unit,
    val onExposeViaTorChange: (Boolean) -> Unit,
)

@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(LocalSettingsStore.current, LocalServerController.current),
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) {
        SettingsActions(
            onBlossomEnabledChange = viewModel::setBlossomEnabled,
            onAddPubkey = viewModel::addAllowedPubkey,
            onRemovePubkey = viewModel::removeAllowedPubkey,
            onPublicBaseUrlChange = viewModel::setPublicBaseUrl,
            onUseTorChange = viewModel::setUseTor,
            onUseTorForAllUrlsChange = viewModel::setUseTorForAllUrls,
            onExposeViaTorChange = viewModel::setExposeViaTor,
        )
    }

    SettingsContent(
        state = state,
        actions = actions,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsContent(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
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
                settings = state.settings,
                isRunning = state.blossomRunning,
                lanAddress = state.lanAddress,
                actions = actions,
            )

            TorSettingsCard(
                settings = state.settings,
                torState = state.torState,
                actions = actions,
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun BlossomSettingsCard(
    settings: Settings,
    isRunning: Boolean,
    lanAddress: String?,
    actions: SettingsActions,
) {
    val portSubtitle = if (isRunning && lanAddress != null) {
        stringResource(R.string.blossom_address, "http://$lanAddress:$BLOSSOM_SERVER_PORT")
    } else {
        stringResource(R.string.blossom_port, BLOSSOM_SERVER_PORT)
    }

    SectionCard {
        BlossomCardHeader()
        Spacer(modifier = Modifier.height(12.dp))
        SettingSwitchRow(
            title = stringResource(R.string.blossom_enabled),
            subtitle = portSubtitle,
            checked = settings.blossomEnabled,
            onCheckedChange = actions.onBlossomEnabledChange,
        )
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Spacer(modifier = Modifier.height(14.dp))
        AllowedPubkeysSection(
            allowedPubkeys = settings.allowedPubkeys,
            onAddPubkey = actions.onAddPubkey,
            onRemovePubkey = actions.onRemovePubkey,
        )
        Spacer(modifier = Modifier.height(16.dp))
        PublicBaseUrlField(
            initialUrl = settings.publicBaseUrl,
            onUrlChange = actions.onPublicBaseUrlChange,
        )
    }
}

@Composable
private fun BlossomCardHeader() {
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
}

@Composable
private fun ColumnScope.AllowedPubkeysSection(
    allowedPubkeys: Set<String>,
    onAddPubkey: (String) -> Boolean,
    onRemovePubkey: (String) -> Unit,
) {
    var pubkeyInput by remember { mutableStateOf("") }
    var invalidPubkey by remember { mutableStateOf(false) }

    Text(
        text = stringResource(R.string.blossom_allowed_pubkeys),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(modifier = Modifier.height(8.dp))
    PubkeyInputRow(
        value = pubkeyInput,
        isError = invalidPubkey,
        onValueChange = {
            pubkeyInput = it
            invalidPubkey = false
        },
        onSubmit = {
            if (onAddPubkey(pubkeyInput)) {
                pubkeyInput = ""
            } else {
                invalidPubkey = true
            }
        },
    )
    if (invalidPubkey) {
        Text(
            text = stringResource(R.string.blossom_invalid_pubkey),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    Spacer(modifier = Modifier.height(10.dp))
    if (allowedPubkeys.isEmpty()) {
        NoAllowedPubkeysNotice()
    } else {
        AllowedPubkeysChips(
            pubkeys = allowedPubkeys,
            onRemove = onRemovePubkey,
        )
    }
}

@Composable
private fun PubkeyInputRow(
    value: String,
    isError: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(stringResource(R.string.blossom_add_pubkey)) },
            isError = isError,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        )
        FilledIconButton(
            onClick = onSubmit,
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
}

@Composable
private fun NoAllowedPubkeysNotice() {
    val extended = LocalMorganiteColors.current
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AllowedPubkeysChips(
    pubkeys: Set<String>,
    onRemove: (String) -> Unit,
) {
    val context = LocalContext.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (pubkey in pubkeys.sorted()) {
            PubkeyChip(
                pubkey = pubkey,
                onCopy = { copyToClipboard(context, pubkey) },
                onRemove = { onRemove(pubkey) },
            )
        }
    }
}

@Composable
private fun PublicBaseUrlField(
    initialUrl: String,
    onUrlChange: (String) -> Unit,
) {
    var publicUrl by remember { mutableStateOf(initialUrl) }
    OutlinedTextField(
        value = publicUrl,
        onValueChange = {
            publicUrl = it
            onUrlChange(it)
        },
        label = { Text(stringResource(R.string.blossom_public_url)) },
        placeholder = { Text(stringResource(R.string.blossom_public_url_hint)) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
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
    actions: SettingsActions,
) {
    SectionCard {
        TorSettingsHeader(torState = torState)
        Spacer(modifier = Modifier.height(12.dp))
        SettingSwitchRow(
            title = stringResource(R.string.use_tor),
            subtitle = stringResource(R.string.use_tor_subtitle),
            checked = settings.useTor,
            onCheckedChange = actions.onUseTorChange,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingSwitchRow(
            title = stringResource(R.string.use_tor_for_all_urls),
            subtitle = stringResource(R.string.use_tor_for_all_urls_subtitle),
            checked = settings.useTorForAllUrls,
            enabled = settings.useTor,
            onCheckedChange = actions.onUseTorForAllUrlsChange,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingSwitchRow(
            title = stringResource(R.string.expose_blossom_via_tor),
            subtitle = stringResource(R.string.expose_blossom_via_tor_subtitle),
            checked = settings.exposeViaTor,
            enabled = settings.blossomEnabled,
            onCheckedChange = actions.onExposeViaTorChange,
        )
        if (settings.exposesOnion) {
            Spacer(modifier = Modifier.height(12.dp))
            OnionBanner(torState = torState)
        }
    }
}

@Composable
private fun TorSettingsHeader(torState: TorManager.State) {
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
}

@Composable
private fun OnionBanner(torState: TorManager.State) {
    val extended = LocalMorganiteColors.current
    when (torState) {
        is TorManager.State.Running -> if (torState.onionHostname.isNotBlank()) {
            OnionRunningBanner(onionUrl = "http://${torState.onionHostname}")
        }
        is TorManager.State.Error -> OnionMessageBanner(
            message = stringResource(R.string.tor_error, torState.message),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            textColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        TorManager.State.Starting -> OnionMessageBanner(
            message = stringResource(R.string.tor_starting),
            containerColor = extended.statusWarningContainer,
            textColor = extended.statusWarning,
        )
        TorManager.State.Off -> OnionMessageBanner(
            message = stringResource(R.string.tor_off),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OnionRunningBanner(onionUrl: String) {
    val extended = LocalMorganiteColors.current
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

@Composable
private fun OnionMessageBanner(
    message: String,
    containerColor: Color,
    textColor: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            modifier = Modifier.padding(12.dp),
        )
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
