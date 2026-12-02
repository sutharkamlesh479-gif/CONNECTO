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
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.TransferHistoryEntity
import com.example.network.ActiveTransfer
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(
    activeTransfers: List<ActiveTransfer>,
    transferHistory: List<TransferHistoryEntity>,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Transfers") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("transfers_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (transferHistory.isNotEmpty()) {
                        IconButton(
                            onClick = onClearHistory,
                            modifier = Modifier.testTag("transfers_clear_history_button"),
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear transfer history")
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
                SectionHeader(
                    title = "Active Queue (${activeTransfers.size})",
                    subtitle = "Chunked TLS transfers with pause, resume, cancel, and SHA-256 verification",
                )
            }

            if (activeTransfers.isEmpty()) {
                item {
                    ConnectoCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "No active uploads or downloads right now.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(activeTransfers, key = { it.transferId }) { tr ->
                    val progress = if (tr.totalBytes > 0) {
                        (tr.bytesTransferred.toFloat() / tr.totalBytes).coerceIn(0f, 1f)
                    } else 0f
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tr.fileName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${if (tr.direction == "PHONE_TO_PC") "Phone -> PC" else "PC -> Phone"} • ${FormatUtils.formatBytes(tr.bytesTransferred)} / ${FormatUtils.formatBytes(tr.totalBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    buildString {
                                        append(tr.status)
                                        if (tr.speedBytesPerSec > 0) append(" • ${FormatUtils.formatSpeed(tr.speedBytesPerSec)}")
                                        if (tr.verified) append(" • SHA-256 OK")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (tr.verified) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                )
                                tr.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (tr.verified) {
                                Icon(Icons.Rounded.Verified, contentDescription = "Verified", tint = MaterialTheme.colorScheme.secondary)
                            } else if (tr.status == "IN_PROGRESS" || tr.status == "PAUSED") {
                                Row {
                                    IconButton(
                                        onClick = {
                                            if (tr.status == "PAUSED") onResumeTransfer(tr.transferId)
                                            else onPauseTransfer(tr.transferId)
                                        },
                                    ) {
                                        Icon(
                                            if (tr.status == "PAUSED") Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                            contentDescription = if (tr.status == "PAUSED") "Resume" else "Pause",
                                        )
                                    }
                                    IconButton(onClick = { onCancelTransfer(tr.transferId) }) {
                                        Icon(Icons.Rounded.Cancel, contentDescription = "Cancel")
                                    }
                                }
                            }
                        }
                        if (tr.status != "COMPLETED" && tr.status != "CANCELLED" && tr.status != "ERROR") {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                SectionHeader(title = "Completed History (${transferHistory.size})")
            }

            if (transferHistory.isEmpty()) {
                item {
                    ConnectoCard {
                        Text(
                            "Completed uploads and downloads appear here with their SHA-256 integrity status.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(transferHistory, key = { it.transferId }) { item ->
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.fileName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${if (item.direction == "PHONE_TO_PC") "Phone -> PC" else "PC -> Phone"} • ${FormatUtils.formatBytes(item.totalBytes)} • ${item.status}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    FormatUtils.formatTimestamp(item.timestamp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (item.verified) {
                                Icon(Icons.Rounded.Verified, contentDescription = "SHA-256 verified", tint = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }
        }
    }
}
