package com.example

import android.app.Application
import com.example.data.local.ConnectoDatabase
import com.example.data.local.ConnectoRepository
import com.example.data.local.SecureCredentialStore
import com.example.data.local.SettingsDataStore
import com.example.network.BluetoothController
import com.example.network.ConnectoNetworkClient
import com.example.network.DiscoveryManager

class ConnectoApplication : Application() {
    val database by lazy { ConnectoDatabase.getInstance(this) }
    val repository by lazy { ConnectoRepository(database.connectoDao()) }
    val credentialStore by lazy { SecureCredentialStore(this) }
    val settingsDataStore by lazy { SettingsDataStore(this) }
    val networkClient by lazy { ConnectoNetworkClient(this) }
    val discoveryManager by lazy { DiscoveryManager(this) }
    val bluetoothController by lazy { BluetoothController(this) }
}
