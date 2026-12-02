package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        PairedDeviceEntity::class,
        TransferHistoryEntity::class,
        ConnectionHistoryEntity::class,
        DiagnosticLogEntity::class,
        CommandHistoryEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class ConnectoDatabase : RoomDatabase() {
    abstract fun connectoDao(): ConnectoDao

    companion object {
        @Volatile
        private var instance: ConnectoDatabase? = null

        fun getInstance(context: Context): ConnectoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ConnectoDatabase::class.java,
                    "connecto.db",
                ).build().also { instance = it }
            }
    }
}
