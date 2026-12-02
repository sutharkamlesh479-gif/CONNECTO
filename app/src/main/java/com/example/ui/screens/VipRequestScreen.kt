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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.network.VipRequestResponse
import com.example.network.VipStatusResponse
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

private data class VipScopeMeta(
    val key: String,
    val title: String,
    val description: String,
)

private val VIP_SCOPES = listOf(
    VipScopeMeta("file_view", "View & Download Drives", "Browse authorized Windows drives and download files"),
    VipScopeMeta("file_modify", "Create, Rename, Move & Upload", "Upload files, create folders/files, copy, move, and rename"),
    VipScopeMeta("file_delete", "Delete Files (Recycle Bin)", "Delete files or folders to the Windows Recycle Bin"),
    VipScopeMeta("desktop_view", "Remote Desktop View", "Stream encrypted live screenshots of the Windows desktop"),
    VipScopeMeta("remote_input", "Remote Mouse & Keyboard", "Send touch/mouse clicks, scroll, and keyboard input to Windows"),
    VipScopeMeta("app_manage", "Manage Running Apps", "Inspect and gracefully close open desktop applications"),
    VipScopeMeta("activity_monitor", "PC Activity Monitor", "View open desktop windows and background processes"),
    VipScopeMeta("chrome_tabs", "Chrome Open Tabs (Opt-In)", "Inspect shared non-incognito Chrome tabs reported by Windows helper"),
    VipScopeMeta("power_control", "Main Server Power Control", "Schedule authenticated shutdown or restart via main connecto.py"),
    VipScopeMeta("vip_wake", "VIP Server Wake (:8767)", "Allow this device to start main connecto.py remotely (separate from Emergency Control)"),
    VipScopeMeta("emergency_power_control", "Emergency Control Agent (:8769)", "Separate ECDSA-signed permission for direct Lock, Sleep, Hibernate, Shutdown & Restart"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VipRequestScreen(
    connectionState: ConnectionState,
    vipPermissions: Map<String, Boolean>,
    pendingRequest: VipRequestResponse?,
    lastStatus: VipStatusResponse?,
    passphraseConfigured: Boolean,
    onRefreshPermissions: () -> Unit,
    onSubmitVipRequest: (appPassword: String, pcPassphrase: String?, scopes: List<String>, reason: String) -> Unit,
    onRevokeScopes: (List<String>) -> Unit,
    onBack: () -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    var selectedScopes by remember { mutableStateOf(setOf("file_view", "desktop_view")) }
    var showAuthModal by remember { mutableStateOf(false) }
    var appPassword by remember { mutableStateOf("") }
    var pcPassphrase by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("Remote PC administration from my Android device") }

    LaunchedEffect(isConnected) {
        if (isConnected) onRefreshPermissions()
    }

    if (showAuthModal) {
        AlertDialog(
            onDismissRequest = { showAuthModal = false },
            icon = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Authenticate VIP REQUEST") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Verify your CONNECTO app password before sending ${selectedScopes.size} permission scope(s) to your Windows PC for approval.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = appPassword,
                        onValueChange = { appPassword = it },
                        label = { Text("CONNECTO App Password *") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("vip_app_password_input"),
                    )
                    if (passphraseConfigured) {
                        OutlinedTextField(
                            value = pcPassphrase,
                            onValueChange = { pcPassphrase = it },
                            label = { Text("PC Security Password (optional)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("vip_pc_passphrase_input"),
                        )
                    }
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text("Reason shown on Windows PC") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSubmitVipRequest(
                            appPassword,
                            pcPassphrase.takeIf { it.isNotBlank() },
                            selectedScopes.toList(),
                            reason,
                        )
                        appPassword = ""
                        pcPassphrase = ""
                        showAuthModal = false
                    },
                    enabled = appPassword.isNotBlank() && selectedScopes.isNotEmpty(),
                    modifier = Modifier.testTag("vip_confirm_send_button"),
                ) {
                    Text("Send Request")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAuthModal = false }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("VIP REQUEST & Permissions") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("vip_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefreshPermissions,
                        enabled = isConnected,
                        modifier = Modifier.testTag("vip_refresh_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh VIP Permissions")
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
                    SectionHeader(
                        title = "Granular PC Authorization",
                        subtitle = "Elevated actions require explicit Windows PC approval. You can revoke any scope at any time.",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showAuthModal = true },
                            enabled = isConnected && selectedScopes.isNotEmpty() && pendingRequest == null,
                            modifier = Modifier.weight(1f).testTag("vip_request_button"),
                        ) {
                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("VIP REQUEST (${selectedScopes.size})")
                        }
                        val grantedList = vipPermissions.filterValues { it }.keys.toList()
                        if (grantedList.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { onRevokeScopes(grantedList) },
                                enabled = isConnected,
                                modifier = Modifier.testTag("vip_revoke_all_button"),
                            ) {
                                Text("Revoke All")
                            }
                        }
                    }
                }
            }

            pendingRequest?.let { req ->
                item {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Pending Windows PC Approval",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    "Scopes: ${req.scopes.joinToString()} • Approve in CONNECTO GUI/terminal on Windows.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }

            lastStatus?.takeIf { pendingRequest == null }?.let { st ->
                item {
                    val color = when (st.status) {
                        "approved" -> MaterialTheme.colorScheme.secondaryContainer
                        "rejected", "expired" -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = color,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Last VIP Request: ${st.status.uppercase()} (${st.scopes.joinToString()})",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            items(VIP_SCOPES, key = { it.key }) { scope ->
                val granted = vipPermissions[scope.key] == true
                val checked = scope.key in selectedScopes
                ConnectoCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedScopes = if (isChecked) selectedScopes + scope.key else selectedScopes - scope.key
                            },
                            modifier = Modifier.testTag("vip_checkbox_${scope.key}"),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(scope.title, style = MaterialTheme.typography.titleMedium)
                                Icon(
                                    imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Lock,
                                    contentDescription = if (granted) "Granted" else "Locked",
                                    tint = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = scope.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = if (granted) "Status: APPROVED" else "Status: Not Granted",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (granted) {
                            OutlinedButton(
                                onClick = { onRevokeScopes(listOf(scope.key)) },
                                enabled = isConnected,
                                modifier = Modifier.testTag("vip_revoke_${scope.key}"),
                            ) {
                                Text("Revoke")
                            }
                        }
                    }
                }
            }
        }
    }
}
