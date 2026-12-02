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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.PairedDeviceEntity
import com.example.network.ActiveSessionInfo
import com.example.network.ActiveTransfer
import com.example.network.ConnectionState
import com.example.network.PcNotificationItem
import com.example.network.TelemetrySnapshot
import com.example.network.WakeUiState
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectionStatusBadge
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@Composable
fun HomeScreen(
    connectionState: ConnectionState,
    statusBanner: String,
    sessionInfo: ActiveSessionInfo,
    telemetry: TelemetrySnapshot?,
    pairedDevices: List<PairedDeviceEntity>,
    activeTransfers: List<ActiveTransfer>,
    notifications: List<PcNotificationItem>,
    wakeUiState: WakeUiState = WakeUiState.SERVER_OFFLINE,
    wakeStatusMessage: String = "",
    onConnectToggle: () -> Unit,
    onProbeWake: () -> Unit = {},
    onTriggerWake: () -> Unit = {},
    onOpenConnect: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenRemoteDesktop: () -> Unit = {},
    onOpenSharePhone: () -> Unit = {},
    onOpenEmergencyControl: () -> Unit = {},
    onOpenApps: () -> Unit = {},
    onOpenPower: () -> Unit = {},
    onOpenVipRequest: () -> Unit = {},
    onOpenTransfers: () -> Unit = {},
    onOpenMonitor: () -> Unit,
    onOpenCommands: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRemoteControl: () -> Unit,
    onOpenDrawer: () -> Unit = {},
    onSyncClipboard: () -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    val isBusy = connectionState == ConnectionState.CONNECTING ||
        connectionState == ConnectionState.PAIRING ||
        connectionState == ConnectionState.RECONNECTING
    val targetDeviceName = when {
        sessionInfo.serverName.isNotBlank() -> sessionInfo.serverName
        pairedDevices.isNotEmpty() -> pairedDevices.first().serverName
        else -> "No Laptop Paired"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenDrawer,
                        modifier = Modifier.testTag("home_drawer_button"),
                    ) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Open Navigation Menu")
                    }
                    Column {
                        Text(
                            text = "CONNECTO",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Wireless Phone to Windows Bridge",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onOpenDevices,
                        modifier = Modifier.testTag("home_devices_button"),
                    ) {
                        Icon(Icons.Rounded.Devices, contentDescription = "Device Manager")
                    }
                    IconButton(
                        onClick = onOpenHistory,
                        modifier = Modifier.testTag("home_history_button"),
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = "History & Logs")
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("home_settings_button"),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                }
            }
        }

        // Primary Connection Hero Card
        item {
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
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LaptopWindows,
                                contentDescription = "Windows PC",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                        Column {
                            Text(
                                text = targetDeviceName,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = statusBanner,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ConnectionStatusBadge(
                        state = connectionState,
                        isRemoteRelay = sessionInfo.isRemoteRelay,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TelemetryPill(
                        label = "Transport",
                        value = if (isConnected) sessionInfo.connectionMode else (pairedDevices.firstOrNull()?.connectionMode ?: "Wi-Fi / Hotspot"),
                        modifier = Modifier.weight(1f),
                    )
                    TelemetryPill(
                        label = "Latency / Link",
                        value = when {
                            isConnected && sessionInfo.latencyMs > 0 -> "${sessionInfo.latencyMs} ms • TLS"
                            isConnected -> "TLS Active"
                            else -> "Idle"
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (telemetry != null && isConnected) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TelemetryPill(
                            label = "Down Speed",
                            value = FormatUtils.formatSpeed(telemetry.network.downBytesPerSec),
                            modifier = Modifier.weight(1f),
                        )
                        TelemetryPill(
                            label = "Up Speed",
                            value = FormatUtils.formatSpeed(telemetry.network.upBytesPerSec),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onConnectToggle,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("home_connect_button"),
                        colors = if (isConnected || isBusy) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            when {
                                isConnected -> "DISCONNECT"
                                isBusy -> "CANCEL LINK"
                                pairedDevices.isNotEmpty() -> "CONNECT"
                                else -> "PAIR LAPTOP"
                            },
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenConnect,
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("home_scan_qr_button"),
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Scan QR or Discover")
                    }
                }

                if (!isConnected && pairedDevices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onProbeWake,
                            modifier = Modifier.weight(1f).testTag("home_probe_wake_button"),
                        ) {
                            Text("Check Wake Agent")
                        }
                        if (wakeUiState == WakeUiState.VIP_WAKE_AVAILABLE || wakeUiState == WakeUiState.WAKE_AGENT_AVAILABLE) {
                            Button(
                                onClick = onTriggerWake,
                                modifier = Modifier.weight(1f).testTag("home_wake_connecto_button"),
                            ) {
                                Text("WAKE CONNECTO")
                            }
                        }
                    }
                    if (wakeStatusMessage.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            wakeStatusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Quick Actions Grid (all 9 V3 sections directly reachable)
        item {
            SectionHeader(title = "PC Control & Quick Actions", subtitle = "Direct wireless workflows")
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.UploadFile,
                    label = "File Manager",
                    onClick = onOpenFiles,
                    testTag = "quick_send_files",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.DesktopWindows,
                    label = "Remote Desktop",
                    onClick = onOpenRemoteDesktop,
                    testTag = "quick_remote_desktop",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.Apps,
                    label = "Applications",
                    onClick = onOpenApps,
                    testTag = "quick_apps",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.PowerSettingsNew,
                    label = "Power Control",
                    onClick = onOpenPower,
                    testTag = "quick_power",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.Security,
                    label = "VIP Request",
                    onClick = onOpenVipRequest,
                    testTag = "quick_vip_request",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.SwapVert,
                    label = "Transfers",
                    onClick = onOpenTransfers,
                    testTag = "quick_transfers",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.Memory,
                    label = "PC Monitor",
                    onClick = onOpenMonitor,
                    testTag = "quick_pc_monitor",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.ContentPaste,
                    label = "Sync Clipboard",
                    onClick = onSyncClipboard,
                    testTag = "quick_sync_clipboard",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.Terminal,
                    label = "Commands",
                    onClick = onOpenCommands,
                    testTag = "quick_commands",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.Tune,
                    label = "PC Control Hub",
                    onClick = onOpenRemoteControl,
                    testTag = "quick_remote_control",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                QuickActionTile(
                    icon = Icons.Rounded.Cast,
                    label = "Share Phone",
                    onClick = onOpenSharePhone,
                    testTag = "quick_share_phone",
                    modifier = Modifier.weight(1f),
                )
                QuickActionTile(
                    icon = Icons.Rounded.WarningAmber,
                    label = "Emergency",
                    onClick = onOpenEmergencyControl,
                    testTag = "quick_emergency",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Live PC Snapshot if connected
        if (isConnected && telemetry != null) {
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Live PC Health",
                        subtitle = "${telemetry.hostname} • ${telemetry.localIp} • Uptime ${FormatUtils.formatUptime(telemetry.uptimeSeconds)}",
                    )
                    if (telemetry.cpuName.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            telemetry.cpuName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    MetricBarRow("CPU Load", telemetry.cpuPercent)
                    Spacer(modifier = Modifier.height(8.dp))
                    MetricBarRow("RAM (${FormatUtils.formatBytes(telemetry.ramUsedBytes)} / ${FormatUtils.formatBytes(telemetry.ramTotalBytes)})", telemetry.ramPercent)
                    telemetry.disks.forEach { disk ->
                        Spacer(modifier = Modifier.height(8.dp))
                        MetricBarRow("Drive ${disk.mount} (${FormatUtils.formatBytes(disk.freeBytes)} free)", disk.percent)
                    }
                    telemetry.battery?.let { bat ->
                        Spacer(modifier = Modifier.height(8.dp))
                        val batLabel = buildString {
                            append(if (bat.plugged) "Battery (Charging)" else "Battery")
                            if (bat.health.isNotBlank()) append(" • ${bat.health}")
                        }
                        MetricBarRow(batLabel, bat.percent)
                    }
                }
            }
        }

        // Active Transfers Preview
        if (activeTransfers.isNotEmpty()) {
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Recent Transfers",
                        trailing = {
                            FilledTonalButton(onClick = onOpenFiles) { Text("View All") }
                        },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    activeTransfers.take(2).forEach { tr ->
                        val progress = if (tr.totalBytes > 0) {
                            (tr.bytesTransferred.toFloat() / tr.totalBytes).coerceIn(0f, 1f)
                        } else 0f
                        Text(
                            text = "${tr.fileName} • ${tr.status}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // PC Notifications Feed
        item {
            ConnectoCard {
                SectionHeader(
                    title = "PC Notifications",
                    subtitle = if (notifications.isEmpty()) "No alerts received yet" else "${notifications.size} recent alerts",
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (notifications.isEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Computer,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "System alerts, transfer confirmations, and messages from connecto.py appear here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    notifications.take(3).forEach { notif ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(notif.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                notif.body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .height(56.dp)
            .testTag(testTag),
        shape = MaterialTheme.shapes.medium,
    ) {
        Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun MetricBarRow(label: String, percent: Double) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text("${percent.toInt()}%", style = MaterialTheme.typography.labelMedium)
        }
        LinearProgressIndicator(
            progress = { (percent / 100.0).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp),
        )
    }
}
