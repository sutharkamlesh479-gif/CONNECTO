package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConnectoDao {
    @Query("SELECT * FROM paired_devices ORDER BY lastConnectedAt DESC")
    fun observePairedDevices(): Flow<List<PairedDeviceEntity>>

    @Query("SELECT * FROM paired_devices WHERE serverKey = :serverKey LIMIT 1")
    suspend fun getPairedDevice(serverKey: String): PairedDeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPairedDevice(device: PairedDeviceEntity)

    @Query("DELETE FROM paired_devices WHERE serverKey = :serverKey")
    suspend fun deletePairedDevice(serverKey: String)

    @Query("SELECT * FROM transfer_history ORDER BY timestamp DESC LIMIT 200")
    fun observeTransferHistory(): Flow<List<TransferHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransferHistory(entry: TransferHistoryEntity)

    @Query("DELETE FROM transfer_history")
    suspend fun clearTransferHistory()

    @Query("SELECT * FROM connection_history ORDER BY timestamp DESC LIMIT 150")
    fun observeConnectionHistory(): Flow<List<ConnectionHistoryEntity>>

    @Insert
    suspend fun insertConnectionHistory(entry: ConnectionHistoryEntity)

    @Query("DELETE FROM connection_history")
    suspend fun clearConnectionHistory()

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestamp DESC LIMIT 300")
    fun observeDiagnosticLogs(): Flow<List<DiagnosticLogEntity>>

    @Insert
    suspend fun insertDiagnosticLog(entry: DiagnosticLogEntity)

    @Query("DELETE FROM diagnostic_logs")
    suspend fun clearDiagnosticLogs()

    @Query("SELECT * FROM command_history ORDER BY timestamp DESC LIMIT 150")
    fun observeCommandHistory(): Flow<List<CommandHistoryEntity>>

    @Insert
    suspend fun insertCommandHistory(entry: CommandHistoryEntity)

    @Query("DELETE FROM command_history")
    suspend fun clearCommandHistory()
}
