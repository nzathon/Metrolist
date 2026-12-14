@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.component

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.android.cast.TvReceiverAdbInstaller
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.LOCAL_WEB_CAST_DEVICE_ID
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.launch
import java.net.SocketTimeoutException

@Composable
fun TvReceiverAdbDialog(
    discoveredDevices: List<CastDevice>,
    onDismiss: () -> Unit,
    onInstalled: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val candidateDevices =
        remember(discoveredDevices) {
            discoveredDevices
                .filter { it.id != LOCAL_WEB_CAST_DEVICE_ID && it.host.isNotBlank() && it.host != "0.0.0.0" }
                .distinctBy { it.host }
        }
    var hostInput by remember {
        mutableStateOf(
            Settings.shared.castTvReceiverHost.ifBlank {
                candidateDevices.firstOrNull()?.host.orEmpty()
            },
        )
    }
    var portInput by remember {
        mutableStateOf(Settings.shared.castTvReceiverPort.takeIf { it in 1..65_535 }?.toString() ?: "5555")
    }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var successText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val configuredHost = Settings.shared.castTvReceiverHost.trim()
    val configuredName = Settings.shared.castTvReceiverName.trim()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Install TV Receiver (ADB)") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text =
                        "Installs the headless Metrolist WebView receiver directly to your Android TV over Wi-Fi ADB. " +
                            "No TV launcher icon is added. Enable USB Debugging in TV Developer Options and accept " +
                            "\"Always allow\" on the TV screen when prompted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (candidateDevices.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        candidateDevices.forEach { device ->
                            FilterChip(
                                selected = hostInput.trim() == device.host,
                                onClick = { hostInput = device.host },
                                enabled = !busy,
                                label = { Text("${device.name} (${device.host})") },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = hostInput,
                    onValueChange = { hostInput = it },
                    label = { Text("TV IP address") },
                    placeholder = { Text("192.168.1.2") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it.filter(Char::isDigit) },
                    label = { Text("ADB port") },
                    placeholder = { Text("5555") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (configuredHost.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Saved TV: ${configuredName.ifBlank { "Android TV" }} ($configuredHost)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                if (busy && statusText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = statusText.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                successText?.let { message ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                errorText?.let { message ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        enabled = !busy && hostInput.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                        onClick = {
                            val port = portInput.toIntOrNull() ?: TvReceiverAdbInstaller.DEFAULT_ADB_PORT
                            busy = true
                            errorText = null
                            successText = null
                            statusText = "Testing ADB connection..."
                            scope.launch {
                                TvReceiverAdbInstaller
                                    .testConnection(context, hostInput, port) { statusText = it }
                                    .onSuccess { model ->
                                        successText = "Connected to $model (${hostInput.trim()}:$port)."
                                    }.onFailure { err ->
                                        errorText = formatAdbFailure(err)
                                    }
                                statusText = null
                                busy = false
                            }
                        },
                    ) {
                        Text("Test ADB")
                    }

                    if (configuredHost.isNotEmpty()) {
                        TextButton(
                            enabled = !busy && hostInput.isNotBlank(),
                            shapes = ButtonDefaults.shapes(),
                            onClick = {
                                val port = portInput.toIntOrNull() ?: TvReceiverAdbInstaller.DEFAULT_ADB_PORT
                                busy = true
                                errorText = null
                                successText = null
                                statusText = "Removing TV Receiver..."
                                scope.launch {
                                    TvReceiverAdbInstaller
                                        .uninstallReceiver(context, hostInput, port) { statusText = it }
                                        .onSuccess {
                                            successText = "Uninstalled TV Receiver from ${hostInput.trim()}."
                                        }.onFailure { err ->
                                            errorText = formatAdbFailure(err)
                                        }
                                    statusText = null
                                    busy = false
                                }
                            },
                        ) {
                            Text("Uninstall")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && hostInput.isNotBlank(),
                shapes = ButtonDefaults.shapes(),
                onClick = {
                    val port = portInput.toIntOrNull() ?: TvReceiverAdbInstaller.DEFAULT_ADB_PORT
                    busy = true
                    errorText = null
                    successText = null
                    statusText = "Starting installation..."
                    scope.launch {
                        TvReceiverAdbInstaller
                            .installBundledReceiver(context, hostInput, port) { statusText = it }
                            .onSuccess { outcome ->
                                val overlayNote =
                                    if (outcome.overlayGranted) {
                                        "Auto-open permission granted."
                                    } else {
                                        "Installed (auto-open permission may need manual grant on this TV)."
                                    }
                                successText =
                                    "Installed on ${outcome.tvModel} (${outcome.host}). $overlayNote " +
                                    "You can now select it in the Cast sheet."
                                onInstalled()
                            }.onFailure { err ->
                                errorText = formatAdbFailure(err)
                            }
                        statusText = null
                        busy = false
                    }
                },
            ) {
                if (busy) {
                    LoadingIndicator(modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text("Install on TV")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text("Close")
            }
        },
    )
}

private fun formatAdbFailure(error: Throwable): String {
    val msg = error.message.orEmpty()
    return when {
        error is SocketTimeoutException || msg.contains("timed out", ignoreCase = true) ->
            "Timed out waiting for TV response. Make sure the TV is awake on the same Wi-Fi and accept any " +
                "\"Allow USB debugging?\" prompt on your TV."
        msg.contains("Connection refused", ignoreCase = true) || msg.contains("ECONNREFUSED", ignoreCase = true) ->
            "Connection refused on port. Ensure USB / Network Debugging is enabled in TV Developer Options."
        else -> msg.ifBlank { error::class.simpleName ?: "ADB error" }
    }
}
