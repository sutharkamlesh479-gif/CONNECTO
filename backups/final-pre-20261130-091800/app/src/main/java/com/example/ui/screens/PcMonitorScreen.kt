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
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.network.TelemetrySnapshot
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@Composable
fun PcMonitorScreen(
    connectionState: ConnectionState,
    telemetry: TelemetrySnapshot?,
) {
    var processQuery by remember { mutableStateOf("") }

    if (connectionState != ConnectionState.CONNECTED || telemetry == null) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SectionHeader(title = "PC Monitor", subtitle = "Real-time Windows hardware telemetry")
            }
            item {
                ConnectoCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Computer,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (connectionState == ConnectionState.CONNECTED) {
                                "Waiting for first telemetry frame from connecto.py..."
                            } else {
                                "Connect to your Windows PC to monitor CPU, RAM, disk partitions, battery, network throughput, and running processes."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    val filteredProcesses = remember(telemetry.processes, processQuery) {
        if (processQuery.isBlank()) telemetry.processes
        else telemetry.processes.filter { it.name.contains(processQuery.trim(), ignoreCase = true) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionHeader(
                title = "PC Monitor",
                subtitle = "${telemetry.hostname} • ${telemetry.localIp}",
            )
        }

        // System Overview Card
        item {
            ConnectoCard {
                Text("System Identity", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Text(telemetry.osVersion, style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    InfoMiniChip(
                        "Network Up",
                        FormatUtils.formatSpeed(telemetry.network.upBytesPerSec),
                        Modifier.weight(1f),
                    )
                    InfoMiniChip(
                        "Network Down",
                        FormatUtils.formatSpeed(telemetry.network.downBytesPerSec),
                        Modifier.weight(1f),
                    )
                }
            }
        }

        // CPU & RAM
        item {
            ConnectoCard {
                Text("Compute & Memory", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(10.dp))
                MetricBarRow("Total CPU (${telemetry.cpuCores.size} logical cores)", telemetry.cpuPercent)
                Spacer(modifier = Modifier.height(10.dp))
                MetricBarRow(
                    "RAM (${FormatUtils.formatBytes(telemetry.ramUsedBytes)} / ${FormatUtils.formatBytes(telemetry.ramTotalBytes)})",
                    telemetry.ramPercent,
                )
            }
        }

        // Battery Card
        telemetry.battery?.let { bat ->
            item {
                ConnectoCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (bat.plugged) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                            contentDescription = "Battery status",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (bat.plugged) "Battery Charging" else "On Battery",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (bat.secsLeft > 0) "${bat.secsLeft / 60} min remaining" else "Power status active",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("${bat.percent.toInt()}%", style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }

        // Disks
        if (telemetry.disks.isNotEmpty()) {
            item {
                ConnectoCard {
                    Text("Storage Volumes", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    telemetry.disks.forEach { disk ->
                        MetricBarRow(
                            "${disk.mount} (${FormatUtils.formatBytes(disk.usedBytes)} / ${FormatUtils.formatBytes(disk.totalBytes)})",
                            disk.percent,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }

        // Processes
        item {
            SectionHeader(
                title = "Running Processes",
                subtitle = "Top active processes by memory",
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = processQuery,
                onValueChange = { processQuery = it },
                label = { Text("Filter processes") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("process_search_input"),
            )
        }

        items(filteredProcesses, key = { it.pid }) { proc ->
            ConnectoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(proc.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "PID ${proc.pid} • ${proc.status}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${proc.memoryMb} MB", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "CPU ${proc.cpuPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoMiniChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
    }
}
