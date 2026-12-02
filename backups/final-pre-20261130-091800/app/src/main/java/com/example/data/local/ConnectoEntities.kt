package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(
    @PrimaryKey val serverKey: String,
    val serverName: String,
    val host: String,
    val port: Int,
    val certSha256: String,
    val pairedAt: Long,
    val lastConnectedAt: Long,
    val connectionMode: String,
    val windowsVersion: String = "",
)

@Entity(tableName = "transfer_history")
data class TransferHistoryEntity(
    @PrimaryKey val transferId: String,
    val fileName: String,
    val direction: String, // PHONE_TO_PC | PC_TO_PHONE
    val totalBytes: Long,
    val transferredBytes: Long,
    val sha256: String,
    val verified: Boolean,
    val status: String, // COMPLETED | FAILED | CANCELLED
    val speedBytesPerSec: Long,
    val timestamp: Long,
    val targetInfo: String = "",
)

@Entity(tableName = "connection_history")
data class ConnectionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val serverName: String,
    val host: String,
    val port: Int,
    val connectionMode: String,
    val event: String, // CONNECTED | DISCONNECTED | RECONNECTED | PAIR_APPROVED | ERROR
    val details: String,
    val timestamp: Long,
)

@Entity(tableName = "diagnostic_logs")
data class DiagnosticLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val level: String, // INFO | WARN | ERROR
    val tag: String,
    val message: String,
    val timestamp: Long,
)

@Entity(tableName = "command_history")
data class CommandHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val commandId: String,
    val label: String,
    val status: String,
    val exitCode: Int,
    val outputPreview: String,
    val durationMs: Long,
    val timestamp: Long,
)
