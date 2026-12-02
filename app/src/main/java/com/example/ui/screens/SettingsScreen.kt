package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.example.data.local.ConnectoSettings
import com.example.data.local.ThemeMode
import com.example.network.ActiveSessionInfo
import com.example.network.AuthBenchmarkResponse
import com.example.network.CONNECTO_PROTOCOL_VERSION
import com.example.network.ConnectionState
import com.example.network.DiagnosticsSummaryResponse
import com.example.network.SecurityStatusResponse
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: ConnectoSettings,
    connectionState: ConnectionState,
    sessionInfo: ActiveSessionInfo,
    securityStatus: SecurityStatusResponse?,
    localDeviceId: String,
    deviceKeyFingerprint: String = "",
    diagnosticsSummary: DiagnosticsSummaryResponse? = null,
    authBenchmark: AuthBenchmarkResponse? = null,
    benchmarkRunning: Boolean = false,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAutoReconnect: (Boolean) -> Unit,
    onSetBiometricUnlock: (Boolean) -> Unit = {},
    onSetDesktopQuality: (String) -> Unit = {},
    onChangeMasterPassword: (current: String, next: String, confirm: String) -> Unit = { _, _, _ -> },
    onLockApp: () -> Unit = {},
    onSetClipboardPermitted: (Boolean) -> Unit,
    onSetPcNotifications: (Boolean) -> Unit,
    onSetHotspotProbe: (Boolean) -> Unit,
    onSetChunkSizeKb: (Int) -> Unit,
    onSetDeviceName: (String) -> Unit,
    onSetAgentPorts: (wakePort: Int, emergencyPort: Int) -> Unit = { _, _ -> },
    onRefreshDiagnostics: () -> Unit = {},
    onRunAuthBenchmark: () -> Unit = {},
    onUpdatePcPassphrase: (String, String?) -> Unit,
    onUpdateRelayConfig: (Boolean, String, String, String) -> Unit,
    onBack: () -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    var deviceNameDraft by remember(settings.customDeviceName) { mutableStateOf(settings.customDeviceName) }

    var currentMasterPw by remember { mutableStateOf("") }
    var newMasterPw by remember { mutableStateOf("") }
    var confirmMasterPw by remember { mutableStateOf("") }

    var currentPass by remember { mutableStateOf("") }
    var newPass by remember { mutableStateOf("") }

    var relayEnabledDraft by remember(settings.remoteRelayEnabled) { mutableStateOf(settings.remoteRelayEnabled) }
    var relayUrlDraft by remember(settings.remoteRelayUrl) { mutableStateOf(settings.remoteRelayUrl) }
    var relayIdDraft by remember(settings.remoteRelayId) { mutableStateOf(settings.remoteRelayId) }
    var relaySecretDraft by remember { mutableStateOf("") }
    var wakePortDraft by remember(settings.wakePort) { mutableStateOf(settings.wakePort.toString()) }
    var emergencyPortDraft by remember(settings.emergencyPort) { mutableStateOf(settings.emergencyPort.toString()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                ConnectoCard {
                    Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onSetThemeMode(mode) },
                                label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) },
                            )
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    Text("Device Identity", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = deviceNameDraft,
                        onValueChange = {
                            deviceNameDraft = it
                            onSetDeviceName(it)
                        },
                        label = { Text("Display Name Shown on Laptop") },
                        placeholder = { Text("Default Android Model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Device ID: $localDeviceId", style = MaterialTheme.typography.labelSmall)
                    if (deviceKeyFingerprint.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "ECDSA Key Fingerprint: ${FormatUtils.shortFingerprint(deviceKeyFingerprint)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
            }

            // V3 App Lock, Biometrics & Master Password
            item {
                ConnectoCard {
                    Text("CONNECTO App Lock & Biometrics", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    SettingSwitchRow(
                        title = "Biometric Unlock",
                        subtitle = "Allow device fingerprint / face authentication on launch",
                        checked = settings.biometricUnlockEnabled,
                        onCheckedChange = onSetBiometricUnlock,
                    )
                    OutlinedButton(
                        onClick = onLockApp,
                        modifier = Modifier.fillMaxWidth().testTag("settings_lock_app_button"),
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null)
                        Text("  Lock CONNECTO Now")
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Change CONNECTO App Password", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = currentMasterPw,
                        onValueChange = { currentMasterPw = it },
                        label = { Text("Current App Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = newMasterPw,
                        onValueChange = { newMasterPw = it },
                        label = { Text("New App Password (min 8 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = confirmMasterPw,
                        onValueChange = { confirmMasterPw = it },
                        label = { Text("Confirm New App Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            onChangeMasterPassword(currentMasterPw, newMasterPw, confirmMasterPw)
                            currentMasterPw = ""
                            newMasterPw = ""
                            confirmMasterPw = ""
                        },
                        enabled = currentMasterPw.isNotBlank() && newMasterPw.length >= 8 && newMasterPw == confirmMasterPw,
                        modifier = Modifier.fillMaxWidth().testTag("settings_change_app_pw_button"),
                    ) {
                        Text("Update App Password")
                    }
                }
            }

            // V2 Personal Security Password
            item {
                ConnectoCard {
                    Text("Personal Security Password", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        if (securityStatus?.passphraseConfigured == true) {
                            "Status: Configured on PC (salted PBKDF2-HMAC-SHA256)"
                        } else {
                            "Status: Not set yet (required for password or remote login)"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    if (securityStatus?.passphraseConfigured == true) {
                        OutlinedTextField(
                            value = currentPass,
                            onValueChange = { currentPass = it },
                            label = { Text("Current Security Password") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    OutlinedTextField(
                        value = newPass,
                        onValueChange = { newPass = it },
                        label = { Text("New Security Password (min 6 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_new_passphrase_input"),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            onUpdatePcPassphrase(newPass, currentPass.ifBlank { null })
                            currentPass = ""
                            newPass = ""
                        },
                        enabled = isConnected && newPass.length >= 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("save_passphrase_button"),
                    ) {
                        Text(if (isConnected) "Save Security Password on PC" else "Connect to PC First")
                    }
                }
            }

            // V2 Optional Cloud Relay Tunnel Configuration
            item {
                ConnectoCard {
                    Text("Remote Access Relay Tunnel", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Connect from any network via your self-hosted relay_server.py (outbound WSS, zero open PC ports).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingSwitchRow(
                        title = "Enable Remote Relay",
                        subtitle = if (securityStatus?.relayConnected == true) "PC tunnel connected" else "Saved locally & pushed when PC is online",
                        checked = relayEnabledDraft,
                        onCheckedChange = { relayEnabledDraft = it },
                    )
                    OutlinedTextField(
                        value = relayUrlDraft,
                        onValueChange = { relayUrlDraft = it },
                        label = { Text("Relay URL (e.g. wss://relay.domain.com)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = relayIdDraft,
                        onValueChange = { relayIdDraft = it },
                        label = { Text("PC Relay ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = relaySecretDraft,
                        onValueChange = { relaySecretDraft = it },
                        label = { Text("Relay Server Secret (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onUpdateRelayConfig(relayEnabledDraft, relayUrlDraft, relayIdDraft, relaySecretDraft) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("save_relay_config_button"),
                    ) {
                        Text("Save Relay Configuration")
                    }
                }
            }

            item {
                ConnectoCard {
                    Text("Connection & Security", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingSwitchRow(
                        title = "Automatic Reconnection",
                        subtitle = "Recover encrypted WebSocket link after temporary drops",
                        checked = settings.autoReconnect,
                        onCheckedChange = onSetAutoReconnect,
                    )
                    SettingSwitchRow(
                        title = "Hotspot Subnet Probe",
                        subtitle = "Probe gateway & hotspot peers when UDP broadcast is filtered",
                        checked = settings.hotspotGatewayProbe,
                        onCheckedChange = onSetHotspotProbe,
                    )
                    SettingSwitchRow(
                        title = "Clipboard Sharing Permission",
                        subtitle = "Allow explicit phone-to-PC and PC-to-phone clipboard sync",
                        checked = settings.clipboardSyncPermitted,
                        onCheckedChange = onSetClipboardPermitted,
                    )
                    SettingSwitchRow(
                        title = "PC Notification Alerts",
                        subtitle = "Display foreground alerts pushed from connecto.py",
                        checked = settings.pcNotificationsEnabled,
                        onCheckedChange = onSetPcNotifications,
                    )
                }
            }

            item {
                ConnectoCard {
                    Text("Remote Desktop Default Quality", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("low", "medium", "high").forEach { q ->
                            FilterChip(
                                selected = settings.desktopQuality == q,
                                onClick = { onSetDesktopQuality(q) },
                                label = { Text(q.replaceFirstChar { it.uppercase() }) },
                            )
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    Text("Transfer Chunk Size", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(256, 512, 1024).forEach { kb ->
                            FilterChip(
                                selected = settings.chunkSizeKb == kb,
                                onClick = { onSetChunkSizeKb(kb) },
                                label = { Text("${kb} KB") },
                            )
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    Text("Independent Agent Ports (LAN)", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = wakePortDraft,
                            onValueChange = { wakePortDraft = it },
                            label = { Text("Wake Port") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("settings_wake_port_input"),
                        )
                        OutlinedTextField(
                            value = emergencyPortDraft,
                            onValueChange = { emergencyPortDraft = it },
                            label = { Text("Emergency Port") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("settings_emergency_port_input"),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val wp = wakePortDraft.trim().toIntOrNull() ?: 8767
                            val ep = emergencyPortDraft.trim().toIntOrNull() ?: 8769
                            onSetAgentPorts(wp, ep)
                        },
                        modifier = Modifier.fillMaxWidth().testTag("settings_save_agent_ports_button"),
                    ) {
                        Text("Save Agent Ports")
                    }
                }
            }

            item {
                ConnectoCard {
                    Text("Diagnostics & Auth KDF Benchmark", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Protocol: CONNECTO/$CONNECTO_PROTOCOL_VERSION (TLS + SHA-256 Pinning + ECDSA P-256)", style = MaterialTheme.typography.bodyMedium)
                    Text("Default Upload Folder: /workspace/${settings.defaultUploadDestination}", style = MaterialTheme.typography.labelSmall)
                    Text("State: ${connectionState.name}", style = MaterialTheme.typography.labelSmall)
                    if (sessionInfo.host.isNotBlank()) {
                        Text("Endpoint: ${sessionInfo.host}:${sessionInfo.port} (${sessionInfo.connectionMode})", style = MaterialTheme.typography.labelSmall)
                        if (sessionInfo.certSha256.isNotBlank()) {
                            Text("Pinned FP: ${FormatUtils.shortFingerprint(sessionInfo.certSha256)}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    diagnosticsSummary?.let { diag ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "PC ${diag.serverName} (${diag.primaryIp}) • KDF: ${diag.kdfConfigured} • Ports: ${diag.port}/${diag.wakePort}/${diag.emergencyPort}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    authBenchmark?.let { bench ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Benchmark (${bench.kdf}): create ${bench.createMs}ms • verify ${bench.verifyMs}ms • verified=${bench.verified}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (isConnected) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onRefreshDiagnostics,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Refresh Info")
                            }
                            Button(
                                onClick = onRunAuthBenchmark,
                                enabled = !benchmarkRunning,
                                modifier = Modifier.weight(1f).testTag("settings_run_benchmark_button"),
                            ) {
                                Text(if (benchmarkRunning) "Running..." else "KDF Benchmark")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
