package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.connectoDataStore by preferencesDataStore(name = "connecto_settings")

enum class ThemeMode { LIGHT, DARK, SYSTEM }

data class ConnectoSettings(
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val autoReconnect: Boolean = true,
    val biometricUnlockEnabled: Boolean = false,
    val clipboardSyncPermitted: Boolean = false,
    val pcNotificationsEnabled: Boolean = true,
    val hotspotGatewayProbe: Boolean = true,
    val chunkSizeKb: Int = 512,
    val desktopQuality: String = "medium",
    val lastServerKey: String = "",
    val customDeviceName: String = "",
    val lastUploadDestination: String = "Downloads",
    val defaultUploadDestination: String = "Downloads",
    val remoteRelayEnabled: Boolean = false,
    val remoteRelayUrl: String = "",
    val remoteRelayId: String = "",
    val wakePort: Int = 8767,
    val emergencyPort: Int = 8769,
)

class SettingsDataStore(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val BIOMETRIC_UNLOCK = booleanPreferencesKey("biometric_unlock_enabled")
        val CLIPBOARD_SYNC = booleanPreferencesKey("clipboard_sync_permitted")
        val PC_NOTIFICATIONS = booleanPreferencesKey("pc_notifications_enabled")
        val HOTSPOT_PROBE = booleanPreferencesKey("hotspot_gateway_probe")
        val CHUNK_SIZE_KB = intPreferencesKey("chunk_size_kb")
        val DESKTOP_QUALITY = stringPreferencesKey("desktop_quality")
        val LAST_SERVER_KEY = stringPreferencesKey("last_server_key")
        val CUSTOM_DEVICE_NAME = stringPreferencesKey("custom_device_name")
        val LAST_UPLOAD_DEST = stringPreferencesKey("last_upload_destination")
        val DEFAULT_UPLOAD_DEST = stringPreferencesKey("default_upload_destination")
        val REMOTE_RELAY_ENABLED = booleanPreferencesKey("remote_relay_enabled")
        val REMOTE_RELAY_URL = stringPreferencesKey("remote_relay_url")
        val REMOTE_RELAY_ID = stringPreferencesKey("remote_relay_id")
        val WAKE_PORT = intPreferencesKey("wake_port")
        val EMERGENCY_PORT = intPreferencesKey("emergency_port")
    }

    val settings: Flow<ConnectoSettings> = context.connectoDataStore.data.map { prefs ->
        val themeStr = prefs[Keys.THEME_MODE] ?: ThemeMode.LIGHT.name
        val theme = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.LIGHT)
        ConnectoSettings(
            themeMode = theme,
            autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: true,
            biometricUnlockEnabled = prefs[Keys.BIOMETRIC_UNLOCK] ?: false,
            clipboardSyncPermitted = prefs[Keys.CLIPBOARD_SYNC] ?: false,
            pcNotificationsEnabled = prefs[Keys.PC_NOTIFICATIONS] ?: true,
            hotspotGatewayProbe = prefs[Keys.HOTSPOT_PROBE] ?: true,
            chunkSizeKb = prefs[Keys.CHUNK_SIZE_KB] ?: 512,
            desktopQuality = prefs[Keys.DESKTOP_QUALITY] ?: "medium",
            lastServerKey = prefs[Keys.LAST_SERVER_KEY] ?: "",
            customDeviceName = prefs[Keys.CUSTOM_DEVICE_NAME] ?: "",
            lastUploadDestination = prefs[Keys.LAST_UPLOAD_DEST] ?: "Downloads",
            defaultUploadDestination = prefs[Keys.DEFAULT_UPLOAD_DEST] ?: "Downloads",
            remoteRelayEnabled = prefs[Keys.REMOTE_RELAY_ENABLED] ?: false,
            remoteRelayUrl = prefs[Keys.REMOTE_RELAY_URL] ?: "",
            remoteRelayId = prefs[Keys.REMOTE_RELAY_ID] ?: "",
            wakePort = prefs[Keys.WAKE_PORT] ?: 8767,
            emergencyPort = prefs[Keys.EMERGENCY_PORT] ?: 8769,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.connectoDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.connectoDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setBiometricUnlockEnabled(enabled: Boolean) {
        context.connectoDataStore.edit { it[Keys.BIOMETRIC_UNLOCK] = enabled }
    }

    suspend fun setClipboardSyncPermitted(enabled: Boolean) {
        context.connectoDataStore.edit { it[Keys.CLIPBOARD_SYNC] = enabled }
    }

    suspend fun setPcNotificationsEnabled(enabled: Boolean) {
        context.connectoDataStore.edit { it[Keys.PC_NOTIFICATIONS] = enabled }
    }

    suspend fun setHotspotGatewayProbe(enabled: Boolean) {
        context.connectoDataStore.edit { it[Keys.HOTSPOT_PROBE] = enabled }
    }

    suspend fun setChunkSizeKb(kb: Int) {
        context.connectoDataStore.edit { it[Keys.CHUNK_SIZE_KB] = kb.coerceIn(128, 2048) }
    }

    suspend fun setDesktopQuality(quality: String) {
        val clean = if (quality in listOf("low", "medium", "high")) quality else "medium"
        context.connectoDataStore.edit { it[Keys.DESKTOP_QUALITY] = clean }
    }

    suspend fun setLastServerKey(key: String) {
        context.connectoDataStore.edit { it[Keys.LAST_SERVER_KEY] = key }
    }

    suspend fun setCustomDeviceName(name: String) {
        context.connectoDataStore.edit { it[Keys.CUSTOM_DEVICE_NAME] = name.trim() }
    }

    suspend fun setLastUploadDestination(dest: String) {
        context.connectoDataStore.edit { it[Keys.LAST_UPLOAD_DEST] = dest.trim().trim('/') }
    }

    suspend fun setDefaultUploadDestination(dest: String) {
        context.connectoDataStore.edit { it[Keys.DEFAULT_UPLOAD_DEST] = dest.trim().trim('/') }
    }

    suspend fun setRemoteRelayConfig(enabled: Boolean, url: String, relayId: String) {
        context.connectoDataStore.edit {
            it[Keys.REMOTE_RELAY_ENABLED] = enabled
            it[Keys.REMOTE_RELAY_URL] = url.trim().trimEnd('/')
            it[Keys.REMOTE_RELAY_ID] = relayId.trim()
        }
    }

    suspend fun setAgentPorts(wakePort: Int, emergencyPort: Int) {
        context.connectoDataStore.edit {
            it[Keys.WAKE_PORT] = wakePort.coerceIn(1024, 65535)
            it[Keys.EMERGENCY_PORT] = emergencyPort.coerceIn(1024, 65535)
        }
    }
}
