package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.network.BluetoothPeer
import com.example.network.DEFAULT_SERVER_PORT
import com.example.network.DiscoveredServer
import com.example.network.WakeUiState
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@Composable
fun ConnectScreen(
    discoveredServers: List<DiscoveredServer>,
    isScanning: Boolean,
    localIps: List<String>,
    bondedBtDevices: List<BluetoothPeer>,
    discoveredBtDevices: List<BluetoothPeer>,
    isBtScanning: Boolean,
    btStatusMessage: String,
    btPingResult: String?,
    btPermissionsGranted: Boolean,
    btRequiredPermissions: Array<String>,
    savedRelayUrl: String,
    savedRelayId: String,
    wakeUiState: WakeUiState = WakeUiState.SERVER_OFFLINE,
    wakeStatusMessage: String = "",
    relayWakeOnline: Boolean = false,
    onProbeWake: (String?) -> Unit = {},
    onTriggerWake: (String?) -> Unit = {},
    onStartDiscovery: () -> Unit,
    onSelectServer: (DiscoveredServer, String) -> Unit,
    onManualConnect: (String, String, String?, String) -> Unit,
    onPassphraseLocalConnect: (String, String, String, String) -> Unit,
    onRemoteRelayConnect: (String, String, String) -> Unit,
    onQrScanned: (String, String) -> Unit,
    onStartBtScan: () -> Unit,
    onRefreshBt: () -> Unit,
    onPairBt: (String) -> Unit,
    onTestBtSpp: (String) -> Unit,
) {
    var selectedMode by remember { mutableStateOf("Wi-Fi Hotspot") }
    var manualIp by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(DEFAULT_SERVER_PORT.toString()) }
    var pairingPin by remember { mutableStateOf("") }
    var localPassword by remember { mutableStateOf("") }

    var relayUrlInput by remember(savedRelayUrl) { mutableStateOf(savedRelayUrl) }
    var relayIdInput by remember(savedRelayId) { mutableStateOf(savedRelayId) }
    var relayPasswordInput by remember { mutableStateOf("") }

    var showQrScanner by remember { mutableStateOf(false) }

    val btPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        if (results.values.all { it }) {
            onRefreshBt()
            onStartBtScan()
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            onQrScanned = { raw ->
                showQrScanner = false
                onQrScanned(raw, selectedMode)
            },
            onDismiss = { showQrScanner = false },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeader(
                title = "Connect Windows PC",
                subtitle = "Phone IP: ${localIps.joinToString().ifBlank { "Detecting..." }}",
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Wi-Fi Hotspot", "Local Wi-Fi", "Remote (Relay)", "Bluetooth").forEach { mode ->
                    FilterChip(
                        selected = selectedMode == mode,
                        onClick = { selectedMode = mode },
                        label = { Text(mode) },
                        modifier = Modifier.testTag("mode_chip_${mode.lowercase().replace(" ", "_").replace("(", "").replace(")", "")}"),
                    )
                }
            }
        }

        if (selectedMode == "Remote (Relay)") {
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Remote Access (Any Network)",
                        subtitle = "Encrypted outbound WSS tunnel — zero open Windows ports required",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            Text(
                                text = "Your Windows PC connects outbound to your Relay Server. Authenticate with your personal Security Password (PBKDF2 + challenge-response).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = relayUrlInput,
                        onValueChange = { relayUrlInput = it },
                        label = { Text("Relay Server URL") },
                        placeholder = { Text("wss://relay.yourdomain.com") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remote_relay_url_input"),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = relayIdInput,
                        onValueChange = { relayIdInput = it },
                        label = { Text("PC Relay ID") },
                        placeholder = { Text("my-windows-laptop") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remote_relay_id_input"),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = relayPasswordInput,
                        onValueChange = { relayPasswordInput = it },
                        label = { Text("Security Password") },
                        placeholder = { Text("Required for first login or password auth") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remote_password_input"),
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = { onRemoteRelayConnect(relayUrlInput, relayIdInput, relayPasswordInput) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("remote_connect_button"),
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Connect Remotely via Relay")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onProbeWake(null) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Check Wake Agent")
                        }
                        if (wakeUiState == WakeUiState.VIP_WAKE_AVAILABLE || relayWakeOnline) {
                            Button(
                                onClick = { onTriggerWake(null) },
                                modifier = Modifier.weight(1f).testTag("relay_wake_connecto_button"),
                            ) {
                                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("WAKE PC")
                            }
                        }
                    }
                    if (wakeStatusMessage.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(wakeStatusMessage, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else if (selectedMode != "Bluetooth") {
            // QR & Wireless Discovery Card
            item {
                ConnectoCard {
                    SectionHeader(
                        title = if (selectedMode == "Wi-Fi Hotspot") "Mobile Hotspot Discovery" else "Local Wi-Fi Discovery",
                        subtitle = "Run CONNECTO START.bat or python connecto.py on your laptop, then scan or discover.",
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onStartDiscovery,
                            enabled = !isScanning,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("scan_servers_button"),
                        ) {
                            if (isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.Rounded.Radar, contentDescription = null)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (isScanning) "Scanning..." else "Discover PC")
                        }
                        OutlinedButton(
                            onClick = { showQrScanner = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_qr_scanner_button"),
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Scan QR")
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan QR")
                        }
                    }
                }
            }

            // Discovered Servers List
            if (discoveredServers.isNotEmpty()) {
                items(discoveredServers, key = { "${it.host}:${it.port}" }) { server ->
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    Icons.Rounded.LaptopWindows,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column {
                                    Text(server.serverName, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${server.host}:${server.port} • ${server.discoverySource}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (server.certSha256.isNotBlank()) {
                                        Text(
                                            "TLS: ${FormatUtils.shortFingerprint(server.certSha256)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                            Button(
                                onClick = { onSelectServer(server, selectedMode) },
                                modifier = Modifier.testTag("pair_discovered_${server.host}"),
                            ) {
                                Text("Pair")
                            }
                        }
                    }
                }
            } else {
                item {
                    ConnectoCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Rounded.WifiTethering,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "No laptops discovered yet. Tap 'Discover PC', scan the QR code, or enter your laptop's IP address below.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Manual IP Connection Card (Pairing PIN or Security Password)
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Manual IP Connection",
                        subtitle = "Use the IPv4 address shown in connecto.py (e.g. 192.168.43.x or 192.168.137.1)",
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = manualIp,
                            onValueChange = { manualIp = it },
                            label = { Text("Laptop IP Address") },
                            placeholder = { Text("192.168.43.100") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier
                                .weight(2f)
                                .testTag("manual_ip_input"),
                        )
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("manual_port_input"),
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pairingPin,
                        onValueChange = { pairingPin = it },
                        label = { Text("6-Digit Pairing PIN (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_pin_input"),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { onManualConnect(manualIp, manualPort, pairingPin, selectedMode) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("manual_connect_button"),
                    ) {
                        Text("Verify TLS & Request Pairing")
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    OutlinedTextField(
                        value = localPassword,
                        onValueChange = { localPassword = it },
                        label = { Text("Or Security Password (PBKDF2)") },
                        placeholder = { Text("If configured on PC") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onPassphraseLocalConnect(manualIp, manualPort, localPassword, selectedMode) },
                        enabled = manualIp.isNotBlank() && localPassword.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("manual_password_connect_button"),
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Connect with Security Password")
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onProbeWake(manualIp.ifBlank { null }) },
                            modifier = Modifier.weight(1f).testTag("probe_wake_lan_button"),
                        ) {
                            Text("Check Wake Agent")
                        }
                        if (wakeUiState == WakeUiState.VIP_WAKE_AVAILABLE || wakeUiState == WakeUiState.WAKE_AGENT_AVAILABLE) {
                            Button(
                                onClick = { onTriggerWake(manualIp.ifBlank { null }) },
                                modifier = Modifier.weight(1f).testTag("lan_wake_connecto_button"),
                            ) {
                                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("WAKE CONNECTO")
                            }
                        }
                    }
                    if (wakeStatusMessage.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(wakeStatusMessage, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            // Honest Bluetooth Discovery, Pairing & SPP Control Section
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Bluetooth Control & Discovery",
                        subtitle = "Distinct from Wi-Fi data transport",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = "Bluetooth Classic supports device discovery, system pairing, and lightweight RFCOMM SPP status pings. High-speed file transfers, workspace browsing, and live PC telemetry always require Wi-Fi Hotspot, Local Wi-Fi, or Remote Relay.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Status: $btStatusMessage",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (!btPingResult.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = btPingResult,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (!btPermissionsGranted) {
                                    btPermLauncher.launch(btRequiredPermissions)
                                } else {
                                    onStartBtScan()
                                }
                            },
                            enabled = !isBtScanning,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("bluetooth_scan_button"),
                        ) {
                            Icon(Icons.Rounded.BluetoothSearching, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (isBtScanning) "Scanning..." else "Scan Nearby")
                        }
                        OutlinedButton(
                            onClick = {
                                if (!btPermissionsGranted) {
                                    btPermLauncher.launch(btRequiredPermissions)
                                } else {
                                    onRefreshBt()
                                }
                            },
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text("Paired List")
                        }
                    }
                }
            }

            if (bondedBtDevices.isNotEmpty()) {
                item {
                    SectionHeader(title = "Paired Bluetooth Devices")
                }
                items(bondedBtDevices, key = { "bonded_${it.address}" }) { peer ->
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text(peer.name, style = MaterialTheme.typography.titleMedium)
                                    Text(peer.address, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            OutlinedButton(onClick = { onTestBtSpp(peer.address) }) {
                                Text("SPP Ping")
                            }
                        }
                    }
                }
            }

            if (discoveredBtDevices.isNotEmpty()) {
                item {
                    SectionHeader(title = "Discovered Nearby")
                }
                items(discoveredBtDevices, key = { "disc_${it.address}" }) { peer ->
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.name, style = MaterialTheme.typography.titleMedium)
                                Text(peer.address, style = MaterialTheme.typography.labelSmall)
                            }
                            Button(onClick = { onPairBt(peer.address) }) {
                                Text(if (peer.bonded) "Paired" else "Pair")
                            }
                        }
                    }
                }
            }
        }
    }
}
