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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.network.EmergencyAgentState
import com.example.network.EmergencyStatusResponse
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyControlScreen(
    connectionState: ConnectionState,
    emergencyState: EmergencyAgentState,
    emergencyStatus: EmergencyStatusResponse?,
    emergencyMessage: String,
    relayEmergencyOnline: Boolean,
    vipPermissions: Map<String, Boolean>,
    defaultHost: String,
    onRefreshStatus: (String?) -> Unit,
    onSendEmergencyAction: (action: String, delaySeconds: Int, manualHost: String?) -> Unit,
    onOpenVipRequest: () -> Unit,
    onBack: () -> Unit,
) {
    var hostInput by remember(defaultHost) { mutableStateOf(defaultHost) }
    var selectedDelaySec by remember { mutableIntStateOf(15) }
    var pendingDestructiveAction by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        onRefreshStatus(hostInput.ifBlank { null })
    }

    pendingDestructiveAction?.let { action ->
        val title = if (action == "shutdown") "Confirm Emergency Shut Down" else "Confirm Emergency Restart"
        AlertDialog(
            onDismissRequest = { pendingDestructiveAction = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(title) },
            text = {
                Text(
                    "Action '$action' will be signed with your Android ECDSA P-256 key and sent directly to the independent Emergency Control Agent (delay: ${selectedDelaySec}s).\n\nUnsaved work on your Windows PC may be lost, and shutdown stops remote wake until hardware boot.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSendEmergencyAction(action, selectedDelaySec, hostInput.ifBlank { null })
                        pendingDestructiveAction = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_emergency_destructive_button"),
                ) {
                    Text("Execute ${action.replaceFirstChar { it.uppercase() }}")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDestructiveAction = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Emergency Control Agent") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("emergency_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onRefreshStatus(hostInput.ifBlank { null }) },
                        modifier = Modifier.testTag("emergency_refresh_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Emergency Agent")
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
                    SectionHeader(
                        title = "Independent Power & Lock Agent",
                        subtitle = "Operates independently even when the main CONNECTO server is stopped or crashed",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AgentStatusPill(
                            label = "Agent State",
                            value = emergencyState.name.replace("EMERGENCY_", "").replace("_", " "),
                            active = emergencyState != EmergencyAgentState.EMERGENCY_AGENT_OFFLINE &&
                                emergencyState != EmergencyAgentState.EMERGENCY_ACTION_FAILED,
                            modifier = Modifier.weight(1f),
                        )
                        AgentStatusPill(
                            label = "Main Server",
                            value = if (connectionState == ConnectionState.CONNECTED) "ONLINE" else connectionState.name,
                            active = connectionState == ConnectionState.CONNECTED,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AgentStatusPill(
                            label = "Relay Agent",
                            value = if (relayEmergencyOnline || emergencyStatus?.relayConnected == true) "CONNECTED" else "IDLE",
                            active = relayEmergencyOnline || emergencyStatus?.relayConnected == true,
                            modifier = Modifier.weight(1f),
                        )
                        AgentStatusPill(
                            label = "Permission",
                            value = if (vipPermissions["emergency_power_control"] == true) "GRANTED" else "CHECK PC",
                            active = vipPermissions["emergency_power_control"] == true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = emergencyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (emergencyStatus?.simulatedNonWindows == true) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Non-Windows Host (${emergencyStatus.osPlatform}): OS destructive commands are safely simulated.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }

            if (connectionState == ConnectionState.CONNECTED && vipPermissions["emergency_power_control"] != true) {
                item {
                    ConnectoCard {
                        SectionHeader(
                            title = "Emergency Permission Needed",
                            subtitle = "Enable 'emergency_power_control' via VIP Request or the Windows PC GUI for this device.",
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = onOpenVipRequest, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.Security, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open VIP Request")
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Target Windows Host",
                        subtitle = "Optional LAN IP override if contacting agent directly without active session",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = hostInput,
                            onValueChange = { hostInput = it },
                            label = { Text("PC LAN IP (optional)") },
                            placeholder = { Text("192.168.43.100") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("emergency_host_input"),
                        )
                        OutlinedButton(
                            onClick = { onRefreshStatus(hostInput.ifBlank { null }) },
                            modifier = Modifier.height(52.dp).testTag("emergency_probe_button"),
                        ) {
                            Text("Probe")
                        }
                    }
                }
            }

            emergencyStatus?.pendingAction?.let { pending ->
                if (emergencyStatus.remainingSeconds > 0) {
                    item {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${pending.uppercase()} IN ${emergencyStatus.remainingSeconds}s",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Text(
                                        "Tap Cancel immediately to abort pending power transition.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                                Button(
                                    onClick = { onSendEmergencyAction("cancel", 0, hostInput.ifBlank { null }) },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.testTag("emergency_cancel_button"),
                                ) {
                                    Icon(Icons.Rounded.Cancel, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Cancel")
                                }
                            }
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Immediate Safe Actions",
                        subtitle = "Signed ECDSA requests — executes immediately without waiting for main server",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onSendEmergencyAction("lock", 0, hostInput.ifBlank { null }) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_lock_button"),
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Lock PC")
                        }
                        OutlinedButton(
                            onClick = { onSendEmergencyAction("sleep", 0, hostInput.ifBlank { null }) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_sleep_button"),
                        ) {
                            Icon(Icons.Rounded.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sleep")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onSendEmergencyAction("hibernate", 0, hostInput.ifBlank { null }) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_hibernate_button"),
                        ) {
                            Text("Hibernate")
                        }
                        OutlinedButton(
                            onClick = { onSendEmergencyAction("cancel", 0, hostInput.ifBlank { null }) },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_cancel_inline_button"),
                        ) {
                            Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel Pending")
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Destructive Power Actions",
                        subtitle = "Requires confirmation dialog; respects selected countdown delay",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 15, 30, 60).forEach { sec ->
                            FilterChip(
                                selected = selectedDelaySec == sec,
                                onClick = { selectedDelaySec = sec },
                                label = { Text("${sec}s") },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { pendingDestructiveAction = "shutdown" },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_shutdown_button"),
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shut Down")
                        }
                        OutlinedButton(
                            onClick = { pendingDestructiveAction = "restart" },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("emergency_restart_button"),
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Restart")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentStatusPill(
    label: String,
    value: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}
