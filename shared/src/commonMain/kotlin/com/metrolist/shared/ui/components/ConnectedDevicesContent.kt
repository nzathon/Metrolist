@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.shared.cast.CastConnectionStatus
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.cast.CastWebLyricsFontScale
import com.metrolist.shared.cast.CastWebLyricsTheme
import com.metrolist.shared.cast.GoogleCastMode
import com.metrolist.shared.cast.LOCAL_WEB_CAST_DEVICE_ID
import com.metrolist.shared.cast.isTvReceiver
import com.metrolist.shared.deviceconnect.DcSyncState
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.deviceconnect.DeviceConnectPlaybackStatus
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.app_name
import com.metrolist.shared.generated.resources.available_devices
import com.metrolist.shared.generated.resources.cast_local_web_player
import com.metrolist.shared.generated.resources.cast_local_web_player_card_description
import com.metrolist.shared.generated.resources.cast_local_web_player_card_title
import com.metrolist.shared.generated.resources.cast_local_web_player_qr_hint
import com.metrolist.shared.generated.resources.cast_local_web_player_subtitle
import com.metrolist.shared.generated.resources.cast_tv_receiver_installer_title
import com.metrolist.shared.generated.resources.cast_tv_receiver_subtitle
import com.metrolist.shared.generated.resources.cast_mode_audio_only
import com.metrolist.shared.generated.resources.cast_mode_lyrics_video
import com.metrolist.shared.generated.resources.cast_mode_web_lyrics
import com.metrolist.shared.generated.resources.cast_option_lyrics_suffix
import com.metrolist.shared.generated.resources.cast_option_web_lyrics_suffix
import com.metrolist.shared.generated.resources.cast_web_lyrics_companion_description
import com.metrolist.shared.generated.resources.cast_web_lyrics_companion_title
import com.metrolist.shared.generated.resources.cast_web_lyrics_copied
import com.metrolist.shared.generated.resources.cast_web_lyrics_copy_link
import com.metrolist.shared.generated.resources.cast_web_lyrics_qr_hint
import com.metrolist.shared.generated.resources.cast_web_lyrics_share_link
import com.metrolist.shared.generated.resources.cast_web_lyrics_font_extra_large
import com.metrolist.shared.generated.resources.cast_web_lyrics_font_large
import com.metrolist.shared.generated.resources.cast_web_lyrics_font_normal
import com.metrolist.shared.generated.resources.cast_web_lyrics_font_size
import com.metrolist.shared.generated.resources.cast_web_lyrics_font_small
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme_full
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme_minimal
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme_pure_black
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme_split
import com.metrolist.shared.generated.resources.cast_web_lyrics_theme_vinyl
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.connected_devices
import com.metrolist.shared.generated.resources.device_connect_default_device
import com.metrolist.shared.generated.resources.device_connect_default_device_description
import com.metrolist.shared.generated.resources.device_connect_enable
import com.metrolist.shared.generated.resources.device_connect_grant_permission
import com.metrolist.shared.generated.resources.device_connect_pair_hint
import com.metrolist.shared.generated.resources.disconnect_cast
import com.metrolist.shared.generated.resources.listen_together_connected
import com.metrolist.shared.generated.resources.no_compatible_devices
import com.metrolist.shared.generated.resources.no_device_connected
import com.metrolist.shared.generated.resources.no_device_found
import com.metrolist.shared.generated.resources.no_other_devices_nearby
import com.metrolist.shared.generated.resources.none
import com.metrolist.shared.generated.resources.scrobble_connecting
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.DropdownMenu
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.utils.setText
import com.metrolist.shared.ui.utils.toPolygonShape
import com.metrolist.shared.ui.utils.verticalScrollWithDrag
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun ConnectedDevicesContent(
    devices: List<CastDevice>,
    castState: CastState,
    onDeviceClick: (CastDevice) -> Unit,
    onDisconnectCast: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    deviceState: DeviceConnectManager.State? = null,
    syncState: DcSyncState = DcSyncState(),
    onEnableDeviceConnect: (() -> Unit)? = null,
    onTransferTo: (String) -> Unit = {},
    permissionRequired: Boolean = false,
    onOpenIntegrations: (() -> Unit)? = null,
    closeButtonModifier: Modifier = Modifier,
    showCastLyricsOption: Boolean = false,
    onShareWebLyricsUrl: ((String) -> Unit)? = null,
    onInstallTvReceiver: (() -> Unit)? = null,
) {
    val localWebPlayerLabel = stringResource(Res.string.cast_local_web_player)
    val localWebPlayerSubtitle = stringResource(Res.string.cast_local_web_player_subtitle)
    val activeCast = castState.device.takeIf { Settings.shared.castEnabled && castState.status != CastConnectionStatus.DISCONNECTED }
    val discoveredCast = devices.filter { Settings.shared.castEnabled && it.id != activeCast?.id }
    val availableCast =
        if (Settings.shared.castEnabled && showCastLyricsOption && activeCast?.id != LOCAL_WEB_CAST_DEVICE_ID) {
            discoveredCast +
                CastDevice(
                    id = LOCAL_WEB_CAST_DEVICE_ID,
                    name = localWebPlayerLabel,
                    protocol = CastProtocol.LOCAL_WEB,
                    host = "0.0.0.0",
                    port = 57643,
                )
        } else {
            discoveredCast
        }
    val peers = deviceState?.peers.orEmpty().filter { it.state == DeviceConnectManager.PeerState.CONNECTED }
    val activePeer = peers.firstOrNull { it.id == syncState.targetId && it.id != deviceState?.localDeviceId }
    val availablePeers = peers.filterNot { it.id == activePeer?.id }
    val empty = activeCast == null && activePeer == null && availableCast.isEmpty() && availablePeers.isEmpty()
    val connectingLabel = stringResource(Res.string.scrobble_connecting)
    val audioOnlyLabel = stringResource(Res.string.cast_mode_audio_only)
    val lyricsVideoLabel = stringResource(Res.string.cast_mode_lyrics_video)
    val webLyricsLabel = stringResource(Res.string.cast_mode_web_lyrics)
    Column(
        modifier.fillMaxWidth().verticalScrollWithDrag(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(
                    Res.string.connected_devices,
                ),
                style = MaterialTheme.typography.headlineSmall,
                modifier =
                    Modifier.weight(1f).semantics {
                        heading()
                    },
            )
            FilledTonalIconButton(onClick = onClose, modifier = closeButtonModifier, shapes = IconButtonDefaults.shapes()) {
                Icon(MetrolistIcons.Outlined.Close, stringResource(Res.string.close))
            }
        }
        castState.error
            ?.takeIf {
                Settings.shared.castEnabled
            }?.let { error ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(error.stringResource),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        if (empty) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DeviceEmblem(large = true)
                Text(
                    stringResource(Res.string.no_device_found),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(Res.string.no_compatible_devices),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            DeviceSectionTitle(stringResource(Res.string.listen_together_connected))
            if (activeCast == null && activePeer == null) {
                EmptyDeviceSection(stringResource(Res.string.no_device_connected))
            } else {
                val count = (if (activeCast != null) 1 else 0) + (if (activePeer != null) 1 else 0)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    activeCast?.let { device ->
                        val baseProtocol = protocolName(device.protocol)
                        val connectedSubtitle =
                            when {
                                castState.status == CastConnectionStatus.CONNECTING -> connectingLabel
                                device.isTvReceiver -> stringResource(Res.string.cast_tv_receiver_subtitle, device.host)
                                showCastLyricsOption && device.protocol == CastProtocol.GOOGLE_CAST -> {
                                    val modeLabel =
                                        when (Settings.shared.castGoogleCastMode) {
                                            GoogleCastMode.AUDIO_ONLY -> audioOnlyLabel
                                            GoogleCastMode.LYRICS_VIDEO -> lyricsVideoLabel
                                            GoogleCastMode.WEB_LYRICS -> webLyricsLabel
                                        }
                                    "$baseProtocol · $modeLabel"
                                }
                                else -> baseProtocol
                            }
                        ConnectedDeviceRow(
                            name = device.name,
                            subtitle = connectedSubtitle,
                            icon = MetrolistIcons.Outlined.Cast,
                            index = 0,
                            count = count,
                            onClick = onDisconnectCast,
                            connected = true,
                            connecting = castState.status == CastConnectionStatus.CONNECTING,
                        )
                    }
                    activePeer?.let { peer ->
                        ConnectedDeviceRow(
                            name = peer.name,
                            subtitle = stringResource(Res.string.app_name),
                            icon = MetrolistIcons.Outlined.Devices,
                            index = count - 1,
                            count = count,
                            connected = true,
                            onClick = { deviceState?.localDeviceId?.let(onTransferTo) },
                        )
                    }
                }
                val companionUrl =
                    castState.webLyricsUrl?.takeIf {
                        activeCast != null &&
                            castState.status == CastConnectionStatus.CONNECTED &&
                            castState.isConnected
                    }
                if (companionUrl != null) {
                    WebLyricsCastControlsCard(
                        companionUrl = companionUrl,
                        isLocalWebPlayer = activeCast?.protocol == CastProtocol.LOCAL_WEB,
                        onShareUrl = onShareWebLyricsUrl,
                    )
                }
            }
            DeviceSectionTitle(stringResource(Res.string.available_devices))
            if (availableCast.isEmpty() && availablePeers.isEmpty()) {
                Text(
                    stringResource(Res.string.no_other_devices_nearby),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            } else {
                val castRows = mutableListOf<CastOptionRow>()
                for (device in availableCast) {
                    val protocolLabel = protocolName(device.protocol)
                    if (showCastLyricsOption && device.protocol == CastProtocol.GOOGLE_CAST) {
                        castRows.add(
                            CastOptionRow(
                                device.name,
                                "$protocolLabel · $audioOnlyLabel",
                                device,
                                mode = GoogleCastMode.AUDIO_ONLY,
                            ),
                        )
                        castRows.add(
                            CastOptionRow(
                                stringResource(Res.string.cast_option_lyrics_suffix, device.name),
                                "$protocolLabel · $lyricsVideoLabel",
                                device,
                                mode = GoogleCastMode.LYRICS_VIDEO,
                            ),
                        )
                        castRows.add(
                            CastOptionRow(
                                stringResource(Res.string.cast_option_web_lyrics_suffix, device.name),
                                "$protocolLabel · $webLyricsLabel",
                                device,
                                mode = GoogleCastMode.WEB_LYRICS,
                            ),
                        )
                    } else if (device.protocol == CastProtocol.LOCAL_WEB && device.isTvReceiver) {
                        castRows.add(
                            CastOptionRow(
                                device.name,
                                stringResource(Res.string.cast_tv_receiver_subtitle, device.host),
                                device,
                                mode = null,
                            ),
                        )
                    } else if (device.protocol == CastProtocol.LOCAL_WEB) {
                        castRows.add(CastOptionRow(localWebPlayerLabel, localWebPlayerSubtitle, device, mode = null))
                    } else {
                        castRows.add(CastOptionRow(device.name, protocolLabel, device, mode = null))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val count = castRows.size + availablePeers.size
                    castRows.forEachIndexed { index, row ->
                        ConnectedDeviceRow(
                            row.title,
                            row.subtitle,
                            MetrolistIcons.Outlined.Cast,
                            index,
                            count,
                            enabled = castState.status != CastConnectionStatus.CONNECTING,
                            onClick = {
                                row.mode?.let { Settings.shared.castGoogleCastMode = it }
                                onDeviceClick(row.device)
                            },
                        )
                    }
                    availablePeers.forEachIndexed { index, peer ->
                        ConnectedDeviceRow(
                            peer.name,
                            stringResource(Res.string.app_name),
                            MetrolistIcons.Outlined.Devices,
                            index + castRows.size,
                            count,
                            enabled = !castState.isConnected && castState.status != CastConnectionStatus.CONNECTING,
                            onClick = { onTransferTo(peer.id) },
                        )
                    }
                }
            }
        }
        if (Settings.shared.castEnabled && onInstallTvReceiver != null) {
            FilledTonalButton(
                onClick = onInstallTvReceiver,
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.cast_tv_receiver_installer_title))
            }
        }
        if (syncState.error != null || syncState.controllerIds.isNotEmpty()) DeviceConnectPlaybackStatus(syncState)
        if (deviceState != null) {
            val pairedDevices = deviceState.pairedDevices
            if (pairedDevices.isNotEmpty()) {
                var defaultDeviceId by Settings.shared::deviceConnectDefaultDeviceId
                var showDefaults by remember { mutableStateOf(false) }
                DeviceSectionTitle(stringResource(Res.string.device_connect_default_device))
                Text(
                    stringResource(Res.string.device_connect_default_device_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box {
                    TextButton(onClick = { showDefaults = true }, shapes = ButtonDefaults.shapes()) {
                        Text(pairedDevices.firstOrNull { it.deviceId == defaultDeviceId }?.deviceName ?: stringResource(Res.string.none))
                    }
                    DropdownMenu(expanded = showDefaults, onDismissRequest = { showDefaults = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.none)) },
                            onClick = {
                                defaultDeviceId = ""
                                showDefaults = false
                            },
                        )
                        pairedDevices.forEach { device ->
                            DropdownMenuItem(
                                text = { Text(device.deviceName) },
                                onClick = {
                                    defaultDeviceId = device.deviceId
                                    showDefaults = false
                                },
                            )
                        }
                    }
                }
            }
            if (!deviceState.enabled && onEnableDeviceConnect != null) {
                Button(onClick = onEnableDeviceConnect, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                    Text(
                        stringResource(
                            if (permissionRequired) Res.string.device_connect_grant_permission else Res.string.device_connect_enable,
                        ),
                    )
                }
            }
            Text(
                stringResource(Res.string.device_connect_pair_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (onOpenIntegrations != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(onOpenIntegrations?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier)
                        .padding(vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DeviceSectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier.semantics {
                heading()
            },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DeviceEmblem(large: Boolean = false) {
    Box(
        Modifier
            .size(
                if (large) 136.dp else 56.dp,
            ).background(MaterialTheme.colorScheme.secondaryContainer, MaterialShapes.Cookie7Sided.toPolygonShape()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            MetrolistIcons.Outlined.Devices,
            null,
            Modifier.size(if (large) 40.dp else 20.dp),
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun EmptyDeviceSection(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceEmblem()
        Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun ConnectedDeviceRow(
    name: String,
    subtitle: String,
    icon: ImageVector,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    connected: Boolean = false,
    connecting: Boolean = false,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape =
            RoundedCornerShape(
                topStart = if (index == 0) 20.dp else 5.dp,
                topEnd = if (index == 0) 20.dp else 5.dp,
                bottomStart = if (index == count - 1) 20.dp else 5.dp,
                bottomEnd = if (index == count - 1) 20.dp else 5.dp,
            ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (connecting) LoadingIndicator(Modifier.size(20.dp))
            if (connected) {
                IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) {
                    Icon(MetrolistIcons.Outlined.Close, stringResource(Res.string.disconnect_cast))
                }
            }
        }
    }
}

private data class CastOptionRow(
    val title: String,
    val subtitle: String,
    val device: CastDevice,
    val mode: GoogleCastMode?,
)

@Composable
private fun WebLyricsCastControlsCard(
    companionUrl: String,
    isLocalWebPlayer: Boolean,
    onShareUrl: ((String) -> Unit)?,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(companionUrl) { mutableStateOf(false) }
    val selectedTheme = Settings.shared.castWebLyricsTheme
    val selectedFontScale = Settings.shared.castWebLyricsFontScale

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    MetrolistIcons.Outlined.Palette,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(Res.string.cast_web_lyrics_theme),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CastWebLyricsTheme.entries.forEach { theme ->
                    val label =
                        stringResource(
                            when (theme) {
                                CastWebLyricsTheme.SPLIT -> Res.string.cast_web_lyrics_theme_split
                                CastWebLyricsTheme.FULL_LYRICS -> Res.string.cast_web_lyrics_theme_full
                                CastWebLyricsTheme.MINIMAL -> Res.string.cast_web_lyrics_theme_minimal
                                CastWebLyricsTheme.VINYL -> Res.string.cast_web_lyrics_theme_vinyl
                                CastWebLyricsTheme.PURE_BLACK -> Res.string.cast_web_lyrics_theme_pure_black
                            },
                        )
                    ExpressiveFilterChip(
                        selected = selectedTheme == theme,
                        onClick = { Settings.shared.castWebLyricsTheme = theme },
                        label = { Text(label) },
                    )
                }
            }
            Text(
                text = stringResource(Res.string.cast_web_lyrics_font_size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CastWebLyricsFontScale.entries.forEach { scale ->
                    val label =
                        stringResource(
                            when (scale) {
                                CastWebLyricsFontScale.SMALL -> Res.string.cast_web_lyrics_font_small
                                CastWebLyricsFontScale.NORMAL -> Res.string.cast_web_lyrics_font_normal
                                CastWebLyricsFontScale.LARGE -> Res.string.cast_web_lyrics_font_large
                                CastWebLyricsFontScale.EXTRA_LARGE -> Res.string.cast_web_lyrics_font_extra_large
                            },
                        )
                    ExpressiveFilterChip(
                        selected = selectedFontScale == scale,
                        onClick = { Settings.shared.castWebLyricsFontScale = scale },
                        label = { Text(label) },
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text =
                    stringResource(
                        if (isLocalWebPlayer) Res.string.cast_local_web_player_card_title else Res.string.cast_web_lyrics_companion_title,
                    ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    stringResource(
                        if (isLocalWebPlayer) {
                            Res.string.cast_local_web_player_card_description
                        } else {
                            Res.string.cast_web_lyrics_companion_description
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QrCodeImage(
                    content = companionUrl,
                    qrSize = 156.dp,
                )
                Text(
                    text =
                        stringResource(
                            if (isLocalWebPlayer) Res.string.cast_local_web_player_qr_hint else Res.string.cast_web_lyrics_qr_hint,
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = companionUrl,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            clipboard.setText(companionUrl)
                            copied = true
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Icon(
                        MetrolistIcons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = stringResource(if (copied) Res.string.cast_web_lyrics_copied else Res.string.cast_web_lyrics_copy_link),
                        maxLines = 1,
                    )
                }
                if (onShareUrl != null) {
                    Button(
                        onClick = { onShareUrl(companionUrl) },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Icon(
                            MetrolistIcons.Outlined.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = stringResource(Res.string.cast_web_lyrics_share_link),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
