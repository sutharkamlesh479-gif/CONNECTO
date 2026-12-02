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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.network.ActiveSessionInfo
import com.example.network.ActivityOverviewResponse
import com.example.network.ChromeTabsResponse
import com.example.network.ConnectionState
import com.example.network.PowerStatusResponse
import com.example.network.RunningAppDto
import com.example.network.SecurityStatusResponse
import com.example.network.TelemetrySnapshot
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectionStatusBadge
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotePcControlScreen(
    connectionState: ConnectionState,
    sessionInfo: ActiveSessionInfo,
    telemetry: TelemetrySnapshot?,
    localDeviceName: String,
    runningApps: List<RunningAppDto>,
    runningAppsLoading: Boolean,
    powerStatus: PowerStatusResponse?,
    securityStatus: SecurityStatusResponse?,
    vipPermissions: Map<String, Boolean> = emptyMap(),
    activityOverview: ActivityOverviewResponse? = null,
    chromeTabs: ChromeTabsResponse? = null,
    activityLoading: Boolean = false,
    initialTab: String = "Dashboard",
    onRefreshDashboard: () -> Unit,
    onRefreshApps: () -> Unit,
    onRefreshActivity: () -> Unit = onRefreshApps,
    onRefreshChromeTabs: () -> Unit = {},
    onSetChromeTabsConfig: (enabled: Boolean, includeIncognito: Boolean) -> Unit = { _, _ -> },
    onCloseApp: (RunningAppDto) -> Unit,
    onSchedulePowerAction: (String, Int) -> Unit,
    onSchedulePowerActionWithAuth: (appPassword: String, pcPassphrase: String?, action: String, delaySeconds: Int) -> Unit = { _, _, action, delay ->
        onSchedulePowerAction(action, delay)
    },
    onCancelPowerAction: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVipRequest: () -> Unit = {},
    onOpenEmergencyControl: () -> Unit = {},
    onBack: () -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    val normalizedInitial = if (initialTab == "Apps") "Activity" else initialTab
    var selectedTab by remember(normalizedInitial) { mutableStateOf(normalizedInitial) }
    var selectedDelaySec by remember { mutableIntStateOf(30) }
    var appToClose by remember { mutableStateOf<RunningAppDto?>(null) }
    var pendingPowerConfirm by remember { mutableStateOf<String?>(null) }
    var powerAppPassword by remember { mutableStateOf("") }
    var powerPcPassphrase by remember { mutableStateOf("") }

    LaunchedEffect(isConnected, selectedTab) {
        if (isConnected && selectedTab == "Activity") {
            onRefreshActivity()
            onRefreshChromeTabs()
        } else if (isConnected && selectedTab == "Dashboard") {
            onRefreshDashboard()
        }
    }

    appToClose?.let { app ->
        AlertDialog(
            onDismissRequest = { appToClose = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Close ${app.appName}?") },
            text = {
                Text(
                    "CONNECTO will send a graceful close request (WM_CLOSE) to '${app.processName}' (PID ${app.pid}). Any unsaved work inside that application could be lost. Windows system, security, and CONNECTO processes are protected.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCloseApp(app)
                        appToClose = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_close_app_button"),
                ) { Text("Close App") }
            },
            dismissButton = {
                OutlinedButton(onClick = { appToClose = null }) { Text("Cancel") }
            },
        )
    }

    pendingPowerConfirm?.let { action ->
        val pcName = sessionInfo.serverName.ifBlank { telemetry?.hostname ?: "Windows PC" }
        val verb = if (action == "shutdown") "Shut Down" else "Restart"
        AlertDialog(
            onDismissRequest = {
                pendingPowerConfirm = null
                powerAppPassword = ""
                powerPcPassphrase = ""
            },
            icon = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("$verb $pcName?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Target PC: $pcName\nMode: ${sessionInfo.connectionMode}\nDelay: $selectedDelaySec seconds\n\nEnter your CONNECTO app password to confirm.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = powerAppPassword,
                        onValueChange = { powerAppPassword = it },
                        label = { Text("CONNECTO App Password *") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("power_app_password_input"),
                    )
                    if (securityStatus?.passphraseConfigured == true) {
                        OutlinedTextField(
                            value = powerPcPassphrase,
                            onValueChange = { powerPcPassphrase = it },
                            label = { Text("PC Security Password (if required)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("power_pc_passphrase_input"),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSchedulePowerActionWithAuth(
                            powerAppPassword,
                            powerPcPassphrase.takeIf { it.isNotBlank() },
                            action,
                            selectedDelaySec,
                        )
                        powerAppPassword = ""
                        powerPcPassphrase = ""
                        pendingPowerConfirm = null
                    },
                    enabled = powerAppPassword.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_power_action_button"),
                ) { Text("Confirm $verb") }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        pendingPowerConfirm = null
                        powerAppPassword = ""
                        powerPcPassphrase = ""
                    },
                ) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Remote PC Control") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("remote_control_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefreshDashboard,
                        enabled = isConnected,
                        modifier = Modifier.testTag("remote_dashboard_refresh"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Dashboard")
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("Dashboard", "Activity", "Power").forEach { tab ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            label = { Text(tab) },
                            modifier = Modifier.testTag("remote_tab_${tab.lowercase()}"),
                        )
                    }
                }
            }

            if (powerStatus?.pendingAction != null && powerStatus.remainingSeconds > 0) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${powerStatus.pendingAction.uppercase()} IN ${powerStatus.remainingSeconds}s",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    "Target PC: ${powerStatus.targetPc}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            Button(
                                onClick = onCancelPowerAction,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.testTag("cancel_power_button"),
                            ) {
                                Icon(Icons.Rounded.Cancel, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Cancel")
                            }
                        }
                    }
                }
            }

            if (!isConnected) {
                item {
                    ConnectoCard {
                        Text("PC Offline / Disconnected", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Connect over Wi-Fi Hotspot, Local Wi-Fi, or Remote Relay to inspect PC health, manage running applications, or send authenticated power commands.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else when (selectedTab) {
                "Dashboard" -> {
                    item {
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
                                        Text(
                                            sessionInfo.serverName.ifBlank { telemetry?.hostname ?: "Windows PC" },
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            "${sessionInfo.connectionMode} • ${if (sessionInfo.isRemoteRelay) "Relay Tunnel" else sessionInfo.host}",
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
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("Connected Device: $localDeviceName", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Server Status: Active (${if (sessionInfo.isRemoteRelay) "Cloud Relay WSS" else "Direct TLS + WSS"})",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "Security Password: ${if (securityStatus?.passphraseConfigured == true) "Configured (PBKDF2)" else "Not configured yet"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(onClick = onOpenSettings) {
                                Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Security & Relay Settings")
                            }
                        }
                    }

                    telemetry?.let { snap ->
                        item {
                            ConnectoCard {
                                SectionHeader(
                                    title = "System Telemetry",
                                    subtitle = "${snap.osVersion} • Uptime ${FormatUtils.formatUptime(snap.uptimeSeconds)}",
                                )
                                if (snap.cpuName.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(snap.cpuName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                MetricBarRow("CPU Usage", snap.cpuPercent)
                                Spacer(modifier = Modifier.height(8.dp))
                                MetricBarRow(
                                    "RAM (${FormatUtils.formatBytes(snap.ramUsedBytes)} / ${FormatUtils.formatBytes(snap.ramTotalBytes)})",
                                    snap.ramPercent,
                                )
                                snap.disks.forEach { disk ->
                                    Spacer(modifier = Modifier.height(8.dp))
                                    MetricBarRow("Disk ${disk.mount} (${FormatUtils.formatBytes(disk.freeBytes)} free)", disk.percent)
                                }
                                snap.battery?.let { bat ->
                                    Spacer(modifier = Modifier.height(8.dp))
                                    val batText = buildString {
                                        append(if (bat.plugged) "Battery (Charging)" else "Battery")
                                        if (bat.health.isNotBlank()) append(" • ${bat.health}")
                                    }
                                    MetricBarRow(batText, bat.percent)
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    "Network: Down ${FormatUtils.formatSpeed(snap.network.downBytesPerSec)} • Up ${FormatUtils.formatSpeed(snap.network.upBytesPerSec)}",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }

                "Activity" -> {
                    item {
                        ConnectoCard {
                            SectionHeader(
                                title = "PC Activity Monitor",
                                subtitle = "Open desktop windows, background processes, and opt-in Chrome tabs",
                                trailing = {
                                    IconButton(
                                        onClick = {
                                            onRefreshActivity()
                                            onRefreshChromeTabs()
                                        },
                                        modifier = Modifier.testTag("refresh_apps_button"),
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Activity")
                                    }
                                },
                            )
                            if (runningAppsLoading || activityLoading) {
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }

                    val windows = (activityOverview?.openWindows ?: emptyList())
                        .distinctBy { "${it.pid}:${it.windowTitle}:${it.processName}" }
                    item {
                        SectionHeader(
                            title = "Open Desktop Windows (${windows.size})",
                            subtitle = "Visible applications currently on your Windows desktop",
                        )
                    }
                    if (windows.isEmpty()) {
                        item {
                            ConnectoCard {
                                Text("No visible desktop windows reported.", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else {
                        items(windows, key = { "win_${it.pid}_${it.windowTitle}_${it.processName}" }) { win ->
                            val asApp = RunningAppDto(
                                pid = win.pid,
                                appName = win.appName,
                                processName = win.processName,
                                cpuPercent = win.cpuPercent,
                                memoryMb = win.memoryMb,
                                status = win.stateLabel,
                                canClose = win.canClose,
                            )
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
                                        Icon(Icons.Rounded.Web, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Column {
                                            Text(
                                                win.windowTitle.ifBlank { win.appName },
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                "${win.appName} (${win.processName}) • PID ${win.pid} • ${win.stateLabel.ifBlank { if (win.isMinimized) "Minimized" else "Open" }}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                "CPU ${win.cpuPercent}% • RAM ${win.memoryMb} MB",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                    if (win.canClose) {
                                        OutlinedButton(
                                            onClick = { appToClose = asApp },
                                            modifier = Modifier.testTag("close_win_${win.pid}"),
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Close")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val bgApps = (activityOverview?.backgroundApps?.takeIf { it.isNotEmpty() } ?: runningApps)
                        .distinctBy { it.pid }
                    item {
                        SectionHeader(
                            title = "Background Applications (${bgApps.size})",
                            subtitle = "Graceful close only (Windows system & CONNECTO processes protected)",
                        )
                    }
                    if (bgApps.isEmpty() && !runningAppsLoading && !activityLoading) {
                        item {
                            ConnectoCard {
                                Text("No closeable background applications reported.", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else {
                        items(bgApps, key = { "bg_${it.pid}" }) { app ->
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
                                        Icon(Icons.Rounded.Apps, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                        Column {
                                            Text(app.appName, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                "${app.processName} (PID ${app.pid}) • ${app.status}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                "CPU ${app.cpuPercent}% • RAM ${app.memoryMb} MB",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { appToClose = app },
                                        modifier = Modifier.testTag("close_app_${app.pid}"),
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Close")
                                    }
                                }
                            }
                        }
                    }

                    item {
                        val chromeEnabled = chromeTabs?.enabled ?: (activityOverview?.chromeTabsEnabled == true)
                        ConnectoCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Chrome Open Tabs (Opt-In)", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        chromeTabs?.statusMessage?.ifBlank {
                                            if (chromeEnabled) "Listening for Chrome helper updates (incognito excluded by default)" else "Disabled for privacy"
                                        } ?: if (chromeEnabled) "Enabled" else "Disabled",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = chromeEnabled,
                                    onCheckedChange = { onSetChromeTabsConfig(it, false) },
                                    modifier = Modifier.testTag("chrome_tabs_switch"),
                                )
                            }
                        }
                    }

                    val tabsList = (chromeTabs?.tabs ?: emptyList()).distinctBy { "${it.windowId}:${it.tabId}:${it.url}" }
                    if (tabsList.isNotEmpty()) {
                        items(tabsList, key = { "tab_${it.windowId}_${it.tabId}_${it.url}" }) { tab ->
                            ConnectoCard {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(tab.title.ifBlank { tab.url }, style = MaterialTheme.typography.titleSmall)
                                        Text(tab.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }

                "Power" -> {
                    if (vipPermissions["power_control"] != true) {
                        item {
                            ConnectoCard {
                                SectionHeader(
                                    title = "VIP Permission Required",
                                    subtitle = "Grant 'power_control' in VIP Request before scheduling remote shutdown or restart.",
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Button(onClick = onOpenVipRequest, modifier = Modifier.fillMaxWidth()) {
                                    Text("Open VIP Request")
                                }
                            }
                        }
                    }
                    item {
                        ConnectoCard {
                            SectionHeader(
                                title = "Remote Power Control",
                                subtitle = "Target PC: ${sessionInfo.serverName.ifBlank { "Windows PC" }} (${sessionInfo.connectionMode})",
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("Countdown delay before execution:", style = MaterialTheme.typography.labelMedium)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(15, 30, 60, 120).forEach { sec ->
                                    FilterChip(
                                        selected = selectedDelaySec == sec,
                                        onClick = { selectedDelaySec = sec },
                                        label = { Text("${sec}s") },
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { pendingPowerConfirm = "shutdown" },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("power_shutdown_button"),
                                ) {
                                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Shut Down")
                                }
                                OutlinedButton(
                                    onClick = { pendingPowerConfirm = "restart" },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("power_restart_button"),
                                ) {
                                    Icon(Icons.Rounded.RestartAlt, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Restart")
                                }
                            }
                        }
                    }
                    item {
                        ConnectoCard {
                            SectionHeader(
                                title = "Independent Emergency Control",
                                subtitle = "Need to lock, sleep, or restart even if main connecto.py is unresponsive?",
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onOpenEmergencyControl,
                                modifier = Modifier.fillMaxWidth().testTag("power_open_emergency_button"),
                            ) {
                                Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Emergency Control Agent")
                            }
                        }
                    }
                }
            }
        }
    }
}
