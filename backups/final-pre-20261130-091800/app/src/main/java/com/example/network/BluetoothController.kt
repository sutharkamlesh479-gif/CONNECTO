package com.example.network

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID

data class BluetoothPeer(
    val name: String,
    val address: String,
    val bonded: Boolean,
)

class BluetoothController(private val context: Context) {
    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val _bondedDevices = MutableStateFlow<List<BluetoothPeer>>(emptyList())
    val bondedDevices: StateFlow<List<BluetoothPeer>> = _bondedDevices.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<BluetoothPeer>>(emptyList())
    val discoveredDevices: StateFlow<List<BluetoothPeer>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _statusMessage = MutableStateFlow("Ready")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private var receiverRegistered = false

    fun isBluetoothAvailable(): Boolean = adapter != null
    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedDevices() {
        val bt = adapter
        if (bt == null) {
            _statusMessage.value = "Bluetooth adapter unavailable on this device."
            return
        }
        if (!hasPermissions()) {
            _statusMessage.value = "Bluetooth permission required to inspect paired devices."
            return
        }
        val list = bt.bondedDevices.orEmpty().map { dev ->
            BluetoothPeer(
                name = dev.name ?: "Unknown Device",
                address = dev.address,
                bonded = true,
            )
        }.sortedBy { it.name.lowercase() }
        _bondedDevices.value = list
    }

    private val discoveryReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                    if (device != null && hasPermissions()) {
                        val peer = BluetoothPeer(
                            name = device.name ?: "Unnamed (${device.address})",
                            address = device.address,
                            bonded = device.bondState == BluetoothDevice.BOND_BONDED,
                        )
                        val cur = _discoveredDevices.value.toMutableList()
                        if (cur.none { it.address == peer.address }) {
                            cur.add(peer)
                            _discoveredDevices.value = cur
                        }
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isScanning.value = false
                    _statusMessage.value = "Bluetooth scan finished (${_discoveredDevices.value.size} found)."
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    refreshBondedDevices()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startDiscovery() {
        val bt = adapter ?: run {
            _statusMessage.value = "Bluetooth hardware unavailable."
            return
        }
        if (!bt.isEnabled) {
            _statusMessage.value = "Turn on Bluetooth in Android settings first."
            return
        }
        if (!hasPermissions()) {
            _statusMessage.value = "Grant Bluetooth Scan & Connect permissions first."
            return
        }
        refreshBondedDevices()
        _discoveredDevices.value = emptyList()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(context, discoveryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        if (bt.isDiscovering) bt.cancelDiscovery()
        val started = bt.startDiscovery()
        _isScanning.value = started
        _statusMessage.value = if (started) {
            "Scanning nearby Bluetooth devices..."
        } else {
            "Could not start Bluetooth discovery."
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDiscovery() {
        if (!hasPermissions()) return
        runCatching {
            if (adapter?.isDiscovering == true) adapter?.cancelDiscovery()
        }
        _isScanning.value = false
    }

    @SuppressLint("MissingPermission")
    fun pairDevice(address: String): Boolean {
        val bt = adapter ?: return false
        if (!hasPermissions()) return false
        val device = runCatching { bt.getRemoteDevice(address) }.getOrNull() ?: return false
        stopDiscovery()
        val started = device.createBond()
        _statusMessage.value = if (started) "System pairing initiated with ${device.name ?: address}" else "Pairing initiation failed"
        return started
    }

    /**
     * Tests an RFCOMM SPP control ping to a bonded Windows PC running connecto.py with Bluetooth SPP active.
     * Clearly distinct from Wi-Fi HTTPS/WSS file transfer transport.
     */
    @SuppressLint("MissingPermission")
    suspend fun sendSppControlPing(address: String): Result<String> = withContext(Dispatchers.IO) {
        val bt = adapter ?: return@withContext Result.failure(IllegalStateException("Bluetooth unavailable"))
        if (!hasPermissions()) {
            return@withContext Result.failure(SecurityException("BLUETOOTH_CONNECT permission required"))
        }
        stopDiscovery()
        runCatching {
            val device = bt.getRemoteDevice(address)
            device.createRfcommSocketToServiceRecord(SPP_UUID).use { socket ->
                socket.connect()
                socket.outputStream.write("CONNECTO_BT_PING\n".toByteArray(Charsets.UTF_8))
                socket.outputStream.flush()
                val reader = BufferedReader(InputStreamReader(socket.inputStream))
                val line = reader.readLine() ?: "Connected (no banner returned)"
                line
            }
        }
    }

    fun release() {
        stopDiscovery()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(discoveryReceiver) }
            receiverRegistered = false
        }
    }
}
