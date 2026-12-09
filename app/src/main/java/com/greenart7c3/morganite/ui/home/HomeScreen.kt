package com.greenart7c3.morganite.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.R
import com.greenart7c3.morganite.SERVER_PORT
import com.greenart7c3.morganite.blossom.BLOSSOM_SERVER_PORT
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.models.Settings
import com.greenart7c3.morganite.tor.TorManager
import com.greenart7c3.morganite.ui.common.CopyableAddressRow
import com.greenart7c3.morganite.ui.common.SectionCard
import com.greenart7c3.morganite.ui.common.StatusPill
import com.greenart7c3.morganite.ui.common.formatBytes
import com.greenart7c3.morganite.ui.theme.LocalMorganiteColors
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    onBrowseFiles: () -> Unit,
    onClearStorage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cacheRunning by Morganite.instance.httpServer.isRunning.collectAsStateWithLifecycle()
    val blossomRunning by Morganite.instance.blossomServer.isRunning.collectAsStateWithLifecycle()
    val settings by Morganite.instance.settingsManager.settings.collectAsStateWithLifecycle()
    val cacheSize by Morganite.instance.httpServer.fileStore.size.collectAsStateWithLifecycle()
    val uploadsSize by Morganite.instance.uploadStore.size.collectAsStateWithLifecycle()
    val torState by TorManager.state.collectAsStateWithLifecycle()

    val anyRunning = cacheRunning || blossomRunning
    val lanAddress = remember(blossomRunning, cacheRunning) { localIpv4Address() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        HomeHeader(isRunning = anyRunning)

        ServicesHeroCard(
            anyRunning = anyRunning,
            cacheRunning = cacheRunning,
            blossomRunning = blossomRunning,
            blossomEnabled = settings.blossomEnabled,
            torState = torState,
        )

        QuickAccessCard(
            settings = settings,
            blossomRunning = blossomRunning,
            lanAddress = lanAddress,
            torState = torState,
        )

        StorageCard(
            uploadsSize = uploadsSize,
            cacheSize = cacheSize,
            onBrowseFiles = onBrowseFiles,
            onClearStorage = onClearStorage,
        )

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun HomeHeader(isRunning: Boolean) {
    val extended = LocalMorganiteColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_morganite),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        StatusPill(
            text = stringResource(if (isRunning) R.string.status_running else R.string.status_stopped),
            dotColor = if (isRunning) extended.statusActive else MaterialTheme.colorScheme.onSurfaceVariant,
            containerColor = if (isRunning) {
                extended.statusActiveContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        )
    }
}

@Composable
private fun ServicesHeroCard(
    anyRunning: Boolean,
    cacheRunning: Boolean,
    blossomRunning: Boolean,
    blossomEnabled: Boolean,
    torState: TorManager.State,
) {
    val extended = LocalMorganiteColors.current
    val heroBg = if (anyRunning) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    SectionCard(containerColor = heroBg) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(if (anyRunning) R.string.services_active else R.string.services_stopped),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(
                        if (anyRunning) R.string.services_running_subtitle else R.string.services_stopped_subtitle,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            Button(
                onClick = {
                    Morganite.instance.scope.launch {
                        if (anyRunning) {
                            Morganite.instance.blossomServer.stop()
                            Morganite.instance.httpServer.stop()
                        } else {
                            Morganite.instance.httpServer.start()
                            if (Morganite.instance.settingsManager.settings.value.blossomEnabled) {
                                Morganite.instance.blossomServer.start()
                            }
                        }
                    }
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Icon(
                    painter = painterResource(if (anyRunning) R.drawable.ic_stop else R.drawable.ic_play),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(if (anyRunning) R.string.stop else R.string.start),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ServiceStatusRow(
                name = stringResource(R.string.local_cache),
                detail = ":$SERVER_PORT",
                statusLabel = stringResource(if (cacheRunning) R.string.status_active else R.string.status_stopped),
                statusColor = if (cacheRunning) extended.statusActive else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val blossomStatusLabel = when {
                !blossomEnabled -> stringResource(R.string.status_disabled)
                blossomRunning -> stringResource(R.string.status_active)
                else -> stringResource(R.string.status_stopped)
            }
            ServiceStatusRow(
                name = stringResource(R.string.blossom_server),
                detail = ":$BLOSSOM_SERVER_PORT",
                statusLabel = blossomStatusLabel,
                statusColor = if (blossomEnabled && blossomRunning) {
                    extended.statusActive
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            val (torLabel, torColor) = when (torState) {
                is TorManager.State.Running -> stringResource(R.string.status_connected) to extended.statusTor
                TorManager.State.Starting -> stringResource(R.string.status_starting) to extended.statusWarning
                is TorManager.State.Error -> stringResource(R.string.status_error) to MaterialTheme.colorScheme.error
                TorManager.State.Off -> stringResource(R.string.status_off) to MaterialTheme.colorScheme.onSurfaceVariant
            }
            ServiceStatusRow(
                name = stringResource(R.string.built_in_tor),
                detail = "Arti",
                statusLabel = torLabel,
                statusColor = torColor,
            )
        }
    }
}

@Composable
private fun ServiceStatusRow(
    name: String,
    detail: String,
    statusLabel: String,
    statusColor: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.65f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1.2f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.8f),
                maxLines = 1,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun QuickAccessCard(
    settings: Settings,
    blossomRunning: Boolean,
    lanAddress: String?,
    torState: TorManager.State,
) {
    val extended = LocalMorganiteColors.current
    SectionCard {
        Text(
            text = stringResource(R.string.quick_access),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (settings.blossomEnabled) {
                val blossomUrl = when {
                    blossomRunning && lanAddress != null -> "http://$lanAddress:$BLOSSOM_SERVER_PORT"
                    else -> "http://localhost:$BLOSSOM_SERVER_PORT"
                }
                CopyableAddressRow(
                    label = stringResource(R.string.endpoint_lan_blossom),
                    address = blossomUrl,
                )
            }

            val publicUrl = settings.publicBaseUrl.trim()
            if (settings.blossomEnabled && publicUrl.isNotEmpty()) {
                CopyableAddressRow(
                    label = stringResource(R.string.endpoint_public_url),
                    address = publicUrl,
                )
            }

            if (settings.exposesOnion) {
                when (torState) {
                    is TorManager.State.Running -> if (torState.onionHostname.isNotBlank()) {
                        CopyableAddressRow(
                            label = stringResource(R.string.endpoint_tor_onion),
                            address = "http://${torState.onionHostname}",
                            leadingIconRes = R.drawable.ic_shield,
                            leadingIconTint = extended.statusTor,
                            containerColor = extended.statusTorContainer.copy(alpha = 0.55f),
                        )
                    }
                    TorManager.State.Starting -> OnionStatusNotice(
                        text = stringResource(R.string.tor_starting),
                        color = extended.statusWarning,
                    )
                    is TorManager.State.Error -> OnionStatusNotice(
                        text = stringResource(R.string.tor_error, torState.message),
                        color = MaterialTheme.colorScheme.error,
                    )
                    TorManager.State.Off -> OnionStatusNotice(
                        text = stringResource(R.string.tor_off),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            CopyableAddressRow(
                label = stringResource(R.string.local_cache),
                address = "http://localhost:$SERVER_PORT",
            )
        }
    }
}

@Composable
private fun OnionStatusNotice(text: String, color: Color) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_shield),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
    }
}

@Composable
private fun StorageCard(
    uploadsSize: Long,
    cacheSize: Long,
    onBrowseFiles: () -> Unit,
    onClearStorage: () -> Unit,
) {
    val context = LocalContext.current
    val extended = LocalMorganiteColors.current
    val totalSize = uploadsSize + cacheSize

    SectionCard {
        Text(
            text = stringResource(R.string.storage_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(6.dp))

        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = formatBytes(context, totalSize),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.storage_total_used),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        StorageSegmentedBar(
            uploadsSize = uploadsSize,
            cacheSize = cacheSize,
            uploadsColor = extended.uploadsBar,
            cacheColor = extended.cacheBar,
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StorageLegendItem(
                color = extended.uploadsBar,
                label = stringResource(
                    R.string.storage_legend_uploads,
                    formatBytes(context, uploadsSize),
                ),
            )
            StorageLegendItem(
                color = extended.cacheBar,
                label = stringResource(
                    R.string.storage_legend_cache,
                    formatBytes(context, cacheSize),
                ),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onBrowseFiles,
                modifier = Modifier.weight(1f),
                shape = CircleShape,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_nav_files),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.browse_files),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onClearStorage,
                modifier = Modifier.weight(1f),
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_cleaning_services),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.clear_cache),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StorageSegmentedBar(
    uploadsSize: Long,
    cacheSize: Long,
    uploadsColor: Color,
    cacheColor: Color,
) {
    val total = uploadsSize + cacheSize
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (total > 0L) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val uploadsWeight = (uploadsSize.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                val cacheWeight = (cacheSize.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                if (uploadsWeight > 0f) {
                    Box(
                        modifier = Modifier
                            .weight(uploadsWeight.coerceAtLeast(0.03f))
                            .fillMaxHeight()
                            .background(uploadsColor),
                    )
                }
                if (cacheWeight > 0f) {
                    Box(
                        modifier = Modifier
                            .weight(cacheWeight.coerceAtLeast(0.03f))
                            .fillMaxHeight()
                            .background(cacheColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendItem(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
