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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.network.CommandExecResult
import com.example.network.CommandSpec
import com.example.network.ConnectionState
import com.example.network.WorkspaceScript
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@Composable
fun CommandCenterScreen(
    connectionState: ConnectionState,
    clipboardPermitted: Boolean,
    incomingClipboard: String,
    commands: List<CommandSpec>,
    scripts: List<WorkspaceScript>,
    lastResult: CommandExecResult?,
    isExecuting: Boolean,
    onToggleClipboardPermission: (Boolean) -> Unit,
    onSendClipboardToPc: () -> Unit,
    onPullClipboardFromPc: () -> Unit,
    onSendTextToPc: (String) -> Unit,
    onRefreshCommands: () -> Unit,
    onExecuteCommand: (String, String?) -> Unit,
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    var messageInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeader(
                title = "Command Center",
                subtitle = "Clipboard sharing, text relay & authorized PC operations",
                trailing = {
                    IconButton(
                        onClick = onRefreshCommands,
                        enabled = isConnected,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Commands")
                    }
                },
            )
        }

        // Send Text & Clipboard Card
        item {
            ConnectoCard {
                Text("Clipboard & Quick Text", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Allow Clipboard Sharing", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Explicit user permission required before reading or overwriting clipboard.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = clipboardPermitted,
                        onCheckedChange = onToggleClipboardPermission,
                        modifier = Modifier.testTag("clipboard_permission_switch"),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onSendClipboardToPc,
                        enabled = isConnected && clipboardPermitted,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("send_clipboard_button"),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Phone -> PC")
                    }
                    OutlinedButton(
                        onClick = onPullClipboardFromPc,
                        enabled = isConnected && clipboardPermitted,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("pull_clipboard_button"),
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("PC -> Phone")
                    }
                }
                if (incomingClipboard.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = "Latest PC Clipboard: ${incomingClipboard.take(180)}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = messageInput,
                    onValueChange = { messageInput = it },
                    label = { Text("Send text snippet to Windows PC") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("send_text_input"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        onSendTextToPc(messageInput)
                        messageInput = ""
                    },
                    enabled = isConnected && messageInput.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("send_text_button"),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Deliver Text to PC")
                }
            }
        }

        // Execution Output Console
        if (isExecuting || lastResult != null) {
            item {
                ConnectoCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Execution Console", style = MaterialTheme.typography.titleMedium)
                        if (isExecuting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else if (lastResult != null) {
                            Text(
                                "${lastResult.status.uppercase()} (exit ${lastResult.exitCode}, ${lastResult.durationMs}ms)",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (lastResult.exitCode == 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    lastResult?.let { res ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = (res.stdout.ifBlank { res.stderr }).ifBlank { "(No output)" },
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }

        // Authorized Workspace Python Scripts
        item {
            SectionHeader(
                title = "Authorized Workspace Python Scripts",
                subtitle = "Scripts inside windows/workspace/ (require laptop-side y/N approval)",
            )
        }
        if (scripts.isEmpty()) {
            item {
                ConnectoCard {
                    Text(
                        if (isConnected) "No .py scripts found in windows/workspace/." else "Connect to your Windows PC to view workspace scripts.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(scripts, key = { it.name }) { script ->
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
                            Icon(Icons.Rounded.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text(script.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Requires laptop approval • ${script.size} bytes",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Button(
                            onClick = { onExecuteCommand("run_workspace_script", script.name) },
                            enabled = isConnected && !isExecuting,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Run")
                        }
                    }
                }
            }
        }

        // Allowlisted PC Operations
        item {
            SectionHeader(
                title = "Predefined Allowlisted Commands",
                subtitle = "Zero arbitrary shell execution; sensitive actions prompt on laptop",
            )
        }
        items(commands, key = { it.id }) { cmd ->
            ConnectoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(cmd.name, style = MaterialTheme.typography.titleMedium)
                            if (cmd.sensitive) {
                                Icon(
                                    Icons.Rounded.Shield,
                                    contentDescription = "Requires laptop approval",
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            cmd.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { onExecuteCommand(cmd.id, null) },
                        enabled = isConnected && !isExecuting,
                        modifier = Modifier.testTag("run_cmd_${cmd.id}"),
                    ) {
                        Text("Run")
                    }
                }
            }
        }
    }
}
