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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.PairedDeviceEntity
import com.example.network.ActiveSessionInfo
import com.example.network.ConnectionState
import com.example.network.TrustedDeviceDto
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceManagerScreen(
    pairedDevices: List<PairedDeviceEntity>,
    remoteTrustedDevices: List<TrustedDeviceDto>,
    connectionState: ConnectionState,
    activeSession: ActiveSessionInfo,
    localDeviceId: String,
    onConnectDevice: (PairedDeviceEntity) -> Unit,
    onForgetDevice: (PairedDeviceEntity) -> Unit,
    onRefreshRemoteDevices: () -> Unit,
    onRevokeRemoteDevice: (String) -> Unit,
    onSetDeviceWakeAllowed: (deviceId: String, allowed: Boolean) -> Unit = { _, _ -> },
    onSetDeviceEmergencyAllowed: (deviceId: String, allowed: Boolean) -> Unit = { _, _ -> },
    onGoToConnect: () -> Unit,
    onBack: () -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    LaunchedEffect(isConnected) {
        if (isConnected) onRefreshRemoteDevices()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trusted Devices") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("devices_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (isConnected) {
                        IconButton(onClick = onRefreshRemoteDevices) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh PC Devices")
                        }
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ConnectoCard {
                    Text("This Android Device ID", style = MaterialTheme.typography.labelSmall)
                    Text(localDeviceId, style = MaterialTheme.typography.labelMedium)
                }
            }

            item {
                SectionHeader(title = "Saved Windows PCs", subtitle = "Local & Remote profiles stored on this phone")
            }

            if (pairedDevices.isEmpty()) {
                item {
                    ConnectoCard {
                        Text("No Paired Windows PCs", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Pair your Windows 11 laptop via Wi-Fi Hotspot, QR code, manual IP, or Remote Relay to manage saved credentials here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = onGoToConnect) {
                            Text("Pair a Laptop")
                        }
                    }
                }
            } else {
                items(pairedDevices, key = { it.serverKey }) { dev ->
                    val isCurrent = isConnected && activeSession.serverKey == dev.serverKey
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
                                Icon(Icons.Rounded.LaptopWindows, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text(dev.serverName, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${dev.host}:${dev.port} • ${dev.connectionMode}",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    Text(
                                        "Last connected: ${FormatUtils.formatTimestamp(dev.lastConnectedAt)}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "TLS FP: ${FormatUtils.shortFingerprint(dev.certSha256)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                            IconButton(onClick = { onForgetDevice(dev) }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Forget device",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        if (!isCurrent) {
                            Button(
                                onClick = { onConnectDevice(dev) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Connect")
                            }
                        } else {
                            OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                                Text("Currently Connected")
                            }
                        }
                    }
                }
            }

            if (isConnected && remoteTrustedDevices.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    SectionHeader(
                        title = "Authorized Clients on ${activeSession.serverName}",
                        subtitle = "Revoke access for lost or unwanted phones immediately",
                    )
                }
                items(remoteTrustedDevices, key = { "pc_${it.deviceId}" }) { remoteDev ->
                    val isSelf = remoteDev.deviceId == localDeviceId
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
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                Column {
                                    Text(
                                        remoteDev.deviceName + if (isSelf) " (This Phone)" else "",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        "${remoteDev.connectionType} • ${if (remoteDev.online) "Online" else "Offline"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (remoteDev.online) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "Last seen: ${FormatUtils.formatTimestamp(remoteDev.lastSeen)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (remoteDev.keyFingerprint.isNotBlank()) {
                                        Text(
                                            "Key FP: ${FormatUtils.shortFingerprint(remoteDev.keyFingerprint)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                            if (!isSelf) {
                                Button(
                                    onClick = { onRevokeRemoteDevice(remoteDev.deviceId) },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.testTag("revoke_device_${remoteDev.deviceId}"),
                                ) {
                                    Icon(Icons.Rounded.Block, contentDescription = "Revoke")
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Allow VIP Wake (:8767)", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = remoteDev.vipWakeAllowed,
                                onCheckedChange = { onSetDeviceWakeAllowed(remoteDev.deviceId, it) },
                                modifier = Modifier.testTag("wake_toggle_${remoteDev.deviceId}"),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Allow Emergency Control (:8769)", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = remoteDev.emergencyControlAllowed,
                                onCheckedChange = { onSetDeviceEmergencyAllowed(remoteDev.deviceId, it) },
                                modifier = Modifier.testTag("emergency_toggle_${remoteDev.deviceId}"),
                            )
                        }
                    }
                }
            }
        }
    }
}
