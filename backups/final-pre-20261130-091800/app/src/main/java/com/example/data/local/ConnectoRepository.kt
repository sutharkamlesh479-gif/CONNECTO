package com.example.data.local

import kotlinx.coroutines.flow.Flow

class ConnectoRepository(private val dao: ConnectoDao) {
    val pairedDevices: Flow<List<PairedDeviceEntity>> = dao.observePairedDevices()
    val transferHistory: Flow<List<TransferHistoryEntity>> = dao.observeTransferHistory()
    val connectionHistory: Flow<List<ConnectionHistoryEntity>> = dao.observeConnectionHistory()
    val diagnosticLogs: Flow<List<DiagnosticLogEntity>> = dao.observeDiagnosticLogs()
    val commandHistory: Flow<List<CommandHistoryEntity>> = dao.observeCommandHistory()

    suspend fun getPairedDevice(serverKey: String): PairedDeviceEntity? =
        dao.getPairedDevice(serverKey)

    suspend fun savePairedDevice(device: PairedDeviceEntity) =
        dao.upsertPairedDevice(device)

    suspend fun removePairedDevice(serverKey: String) =
        dao.deletePairedDevice(serverKey)

    suspend fun saveTransfer(entry: TransferHistoryEntity) =
        dao.upsertTransferHistory(entry)

    suspend fun clearTransfers() = dao.clearTransferHistory()

    suspend fun logConnection(
        serverName: String,
        host: String,
        port: Int,
        mode: String,
        event: String,
        details: String,
    ) {
        dao.insertConnectionHistory(
            ConnectionHistoryEntity(
                serverName = serverName,
                host = host,
                port = port,
                connectionMode = mode,
                event = event,
                details = details,
                timestamp = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun clearConnections() = dao.clearConnectionHistory()

    suspend fun logDiagnostic(level: String, tag: String, message: String) {
        dao.insertDiagnosticLog(
            DiagnosticLogEntity(
                level = level,
                tag = tag,
                message = message,
                timestamp = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun clearDiagnostics() = dao.clearDiagnosticLogs()

    suspend fun logCommand(
        commandId: String,
        label: String,
        status: String,
        exitCode: Int,
        outputPreview: String,
        durationMs: Long,
    ) {
        dao.insertCommandHistory(
            CommandHistoryEntity(
                commandId = commandId,
                label = label,
                status = status,
                exitCode = exitCode,
                outputPreview = outputPreview.take(800),
                durationMs = durationMs,
                timestamp = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun clearCommands() = dao.clearCommandHistory()
}
