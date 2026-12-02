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
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.CommandHistoryEntity
import com.example.data.local.ConnectionHistoryEntity
import com.example.data.local.DiagnosticLogEntity
import com.example.data.local.TransferHistoryEntity
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    transfers: List<TransferHistoryEntity>,
    connections: List<ConnectionHistoryEntity>,
    commands: List<CommandHistoryEntity>,
    diagnostics: List<DiagnosticLogEntity>,
    onClearTransfers: () -> Unit,
    onClearConnections: () -> Unit,
    onClearCommands: () -> Unit,
    onClearDiagnostics: () -> Unit,
    onBack: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Transfers", "Connections", "Commands", "Diagnostics")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("History & Logs") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("history_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            when (selectedTab) {
                                0 -> onClearTransfers()
                                1 -> onClearConnections()
                                2 -> onClearCommands()
                                3 -> onClearDiagnostics()
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear current history tab")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(title) },
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (selectedTab) {
                    0 -> {
                        if (transfers.isEmpty()) {
                            item { EmptyHistoryCard("No file transfers recorded yet.") }
                        } else {
                            items(transfers, key = { it.transferId }) { tr ->
                                ConnectoCard {
                                    Text(tr.fileName, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${if (tr.direction == "PHONE_TO_PC") "Phone -> PC" else "PC -> Phone"} • ${FormatUtils.formatBytes(tr.totalBytes)} • ${tr.status}",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        "${FormatUtils.formatTimestamp(tr.timestamp)}${if (tr.verified) " • SHA-256 Verified" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    1 -> {
                        if (connections.isEmpty()) {
                            item { EmptyHistoryCard("No connection events recorded yet.") }
                        } else {
                            items(connections, key = { it.id }) { item ->
                                ConnectoCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(item.serverName, style = MaterialTheme.typography.titleMedium)
                                        Text(item.event, style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text("${item.host}:${item.port} (${item.connectionMode})", style = MaterialTheme.typography.bodyMedium)
                                    Text(item.details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(FormatUtils.formatTimestamp(item.timestamp), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    2 -> {
                        if (commands.isEmpty()) {
                            item { EmptyHistoryCard("No remote operations recorded yet.") }
                        } else {
                            items(commands, key = { it.id }) { cmd ->
                                ConnectoCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(cmd.label, style = MaterialTheme.typography.titleMedium)
                                        Text("exit ${cmd.exitCode} (${cmd.durationMs}ms)", style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (cmd.outputPreview.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(cmd.outputPreview.take(240), style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(FormatUtils.formatTimestamp(cmd.timestamp), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    3 -> {
                        if (diagnostics.isEmpty()) {
                            item { EmptyHistoryCard("No diagnostic logs recorded yet.") }
                        } else {
                            items(diagnostics, key = { it.id }) { log ->
                                ConnectoCard {
                                    Text("[${log.level}] ${log.tag}", style = MaterialTheme.typography.labelMedium)
                                    Text(log.message, style = MaterialTheme.typography.bodyMedium)
                                    Text(FormatUtils.formatTimestamp(log.timestamp), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHistoryCard(message: String) {
    ConnectoCard {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
