package com.example.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

const val CONNECTO_PROTOCOL_VERSION = "1.0"
const val DEFAULT_SERVER_PORT = 8765
const val DEFAULT_DISCOVERY_PORT = 8766

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val service: String = "",
    @Json(name = "protocol_version") val protocolVersion: String = CONNECTO_PROTOCOL_VERSION,
    @Json(name = "app_version") val appVersion: String = "",
    @Json(name = "server_name") val serverName: String = "",
    val ip: String = "",
    val port: Int = DEFAULT_SERVER_PORT,
    val tls: Boolean = true,
    @Json(name = "cert_sha256") val certSha256: String = "",
)

@JsonClass(generateAdapter = true)
data class QrPairingPayload(
    val v: String = CONNECTO_PROTOCOL_VERSION,
    val host: String,
    val port: Int = DEFAULT_SERVER_PORT,
    val tls: Boolean = true,
    val fp: String = "",
    val code: String? = null,
    val name: String = "",
)

@JsonClass(generateAdapter = true)
data class PairRequestDto(
    @Json(name = "protocol_version") val protocolVersion: String = CONNECTO_PROTOCOL_VERSION,
    @Json(name = "device_id") val deviceId: String,
    @Json(name = "device_name") val deviceName: String,
    @Json(name = "device_model") val deviceModel: String,
    @Json(name = "pairing_code") val pairingCode: String? = null,
)

@JsonClass(generateAdapter = true)
data class PairRequestResponse(
    @Json(name = "request_id") val requestId: String,
    @Json(name = "verification_code") val verificationCode: String,
    @Json(name = "qr_verified") val qrVerified: Boolean = false,
    val status: String,
    @Json(name = "expires_in") val expiresIn: Int = 60,
)

@JsonClass(generateAdapter = true)
data class PairStatusResponse(
    @Json(name = "request_id") val requestId: String,
    val status: String,
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "cert_sha256") val certSha256: String = "",
    @Json(name = "auth_token") val authToken: String? = null,
)

@JsonClass(generateAdapter = true)
data class PairVerifyResponse(
    val authorized: Boolean = false,
    @Json(name = "device_id") val deviceId: String = "",
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "windows_version") val windowsVersion: String = "",
    @Json(name = "workspace_dir") val workspaceDir: String = "",
)

data class DiscoveredServer(
    val host: String,
    val port: Int,
    val serverName: String,
    val certSha256: String,
    val discoverySource: String,
    val tls: Boolean = true,
    val discoveredAt: Long = System.currentTimeMillis(),
)

@JsonClass(generateAdapter = true)
data class WsEnvelope(
    val v: String = CONNECTO_PROTOCOL_VERSION,
    val type: String,
    val id: String = "",
    val ts: Long = System.currentTimeMillis(),
    val payload: Map<String, Any?> = emptyMap(),
)

@JsonClass(generateAdapter = true)
data class DiskInfo(
    val mount: String = "",
    val fstype: String = "",
    @Json(name = "total_bytes") val totalBytes: Long = 0L,
    @Json(name = "used_bytes") val usedBytes: Long = 0L,
    @Json(name = "free_bytes") val freeBytes: Long = 0L,
    val percent: Double = 0.0,
)

@JsonClass(generateAdapter = true)
data class BatteryInfo(
    val percent: Double = 0.0,
    val plugged: Boolean = false,
    @Json(name = "secs_left") val secsLeft: Int = -1,
    val health: String = "",
)

@JsonClass(generateAdapter = true)
data class NetworkStats(
    @Json(name = "up_bytes_per_sec") val upBytesPerSec: Long = 0L,
    @Json(name = "down_bytes_per_sec") val downBytesPerSec: Long = 0L,
    @Json(name = "total_sent_bytes") val totalSentBytes: Long = 0L,
    @Json(name = "total_recv_bytes") val totalRecvBytes: Long = 0L,
)

@JsonClass(generateAdapter = true)
data class ProcessInfo(
    val pid: Int = 0,
    val name: String = "",
    @Json(name = "cpu_percent") val cpuPercent: Double = 0.0,
    @Json(name = "memory_mb") val memoryMb: Double = 0.0,
    val status: String = "",
)

@JsonClass(generateAdapter = true)
data class TelemetrySnapshot(
    @Json(name = "cpu_percent") val cpuPercent: Double = 0.0,
    @Json(name = "cpu_name") val cpuName: String = "",
    @Json(name = "cpu_cores") val cpuCores: List<Double> = emptyList(),
    @Json(name = "ram_used_bytes") val ramUsedBytes: Long = 0L,
    @Json(name = "ram_total_bytes") val ramTotalBytes: Long = 0L,
    @Json(name = "ram_percent") val ramPercent: Double = 0.0,
    val disks: List<DiskInfo> = emptyList(),
    val battery: BatteryInfo? = null,
    val network: NetworkStats = NetworkStats(),
    @Json(name = "os_version") val osVersion: String = "",
    val hostname: String = "",
    @Json(name = "local_ip") val localIp: String = "",
    @Json(name = "uptime_seconds") val uptimeSeconds: Long = 0L,
    @Json(name = "relay_connected") val relayConnected: Boolean = false,
    val processes: List<ProcessInfo> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class WorkspaceEntry(
    val name: String = "",
    val path: String = "",
    @Json(name = "is_dir") val isDir: Boolean = false,
    val size: Long = 0L,
    @Json(name = "modified_ts") val modifiedTs: Long = 0L,
)

@JsonClass(generateAdapter = true)
data class WorkspaceListResponse(
    @Json(name = "current_path") val currentPath: String = "",
    @Json(name = "parent_path") val parentPath: String = "",
    @Json(name = "workspace_root") val workspaceRoot: String = "",
    val entries: List<WorkspaceEntry> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class UploadInitRequest(
    @Json(name = "transfer_id") val transferId: String? = null,
    val filename: String,
    @Json(name = "target_dir") val targetDir: String = "",
    @Json(name = "total_bytes") val totalBytes: Long,
    val sha256: String,
    @Json(name = "chunk_size") val chunkSize: Int = 512 * 1024,
    @Json(name = "conflict_policy") val conflictPolicy: String = "ask",
)

@JsonClass(generateAdapter = true)
data class UploadInitResponse(
    @Json(name = "transfer_id") val transferId: String,
    @Json(name = "received_bytes") val receivedBytes: Long = 0L,
    @Json(name = "chunk_size") val chunkSize: Int = 512 * 1024,
)

@JsonClass(generateAdapter = true)
data class UploadCompleteResponse(
    @Json(name = "saved_path") val savedPath: String = "",
    val size: Long = 0L,
    val sha256: String = "",
)

@JsonClass(generateAdapter = true)
data class FileInfoResponse(
    val name: String = "",
    val path: String = "",
    val size: Long = 0L,
    val sha256: String = "",
    @Json(name = "mime_type") val mimeType: String = "application/octet-stream",
)

@JsonClass(generateAdapter = true)
data class CommandSpec(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val sensitive: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class WorkspaceScript(
    val name: String = "",
    val size: Long = 0L,
    @Json(name = "modified_ts") val modifiedTs: Long = 0L,
)

@JsonClass(generateAdapter = true)
data class CommandExecResult(
    @Json(name = "exec_id") val execId: String = "",
    @Json(name = "command_id") val commandId: String = "",
    val status: String = "",
    @Json(name = "exit_code") val exitCode: Int = 0,
    val stdout: String = "",
    val stderr: String = "",
    @Json(name = "duration_ms") val durationMs: Long = 0L,
)

@JsonClass(generateAdapter = true)
data class CommandsListResponse(
    val commands: List<CommandSpec> = emptyList(),
    val scripts: List<WorkspaceScript> = emptyList(),
)

data class PcNotificationItem(
    val id: String,
    val title: String,
    val body: String,
    val category: String,
    val severity: String,
    val timestamp: Long,
)

// ---------- V2 DTOs: Security Passphrase, Remote Relay, Running Apps, Power Control ----------

@JsonClass(generateAdapter = true)
data class PassphraseSetDto(
    @Json(name = "new_passphrase") val newPassphrase: String,
    @Json(name = "current_passphrase") val currentPassphrase: String? = null,
)

@JsonClass(generateAdapter = true)
data class SecurityStatusResponse(
    @Json(name = "passphrase_configured") val passphraseConfigured: Boolean = false,
    @Json(name = "trusted_device_count") val trustedDeviceCount: Int = 0,
    @Json(name = "relay_enabled") val relayEnabled: Boolean = false,
    @Json(name = "relay_connected") val relayConnected: Boolean = false,
    @Json(name = "relay_url") val relayUrl: String = "",
    @Json(name = "relay_id") val relayId: String = "",
)

@JsonClass(generateAdapter = true)
data class AuthChallengeRequest(
    @Json(name = "device_id") val deviceId: String,
)

@JsonClass(generateAdapter = true)
data class AuthChallengeResponse(
    val nonce: String = "",
    val kdf: String = "pbkdf2_hmac_sha256",
    val iterations: Int = 210_000,
    @Json(name = "salt_hex") val saltHex: String = "",
)

@JsonClass(generateAdapter = true)
data class AuthVerifyRequest(
    @Json(name = "device_id") val deviceId: String,
    @Json(name = "device_name") val deviceName: String,
    @Json(name = "device_model") val deviceModel: String = "Android",
    val nonce: String,
    @Json(name = "proof_hmac") val proofHmac: String,
)

@JsonClass(generateAdapter = true)
data class AuthVerifyResponse(
    val authorized: Boolean = false,
    @Json(name = "auth_token") val authToken: String = "",
    @Json(name = "expires_at") val expiresAt: Long = 0L,
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "cert_sha256") val certSha256: String = "",
)

@JsonClass(generateAdapter = true)
data class AuthReverifyRequest(
    val nonce: String,
    @Json(name = "proof_hmac") val proofHmac: String,
)

@JsonClass(generateAdapter = true)
data class TrustedDeviceDto(
    @Json(name = "device_id") val deviceId: String = "",
    @Json(name = "device_name") val deviceName: String = "",
    @Json(name = "device_model") val deviceModel: String = "",
    @Json(name = "paired_at") val pairedAt: Long = 0L,
    @Json(name = "last_seen") val lastSeen: Long = 0L,
    @Json(name = "connection_type") val connectionType: String = "Local",
    val online: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class TrustedDevicesResponse(
    val devices: List<TrustedDeviceDto> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class DeviceRevokeRequest(
    @Json(name = "device_id") val deviceId: String,
)

@JsonClass(generateAdapter = true)
data class RunningAppDto(
    val pid: Int = 0,
    @Json(name = "app_name") val appName: String = "",
    @Json(name = "process_name") val processName: String = "",
    @Json(name = "cpu_percent") val cpuPercent: Double = 0.0,
    @Json(name = "memory_mb") val memoryMb: Double = 0.0,
    val status: String = "",
    @Json(name = "can_close") val canClose: Boolean = true,
)

@JsonClass(generateAdapter = true)
data class RunningAppsResponse(
    val apps: List<RunningAppDto> = emptyList(),
    val count: Int = 0,
)

@JsonClass(generateAdapter = true)
data class AppCloseRequest(
    val pid: Int,
    @Json(name = "process_name") val processName: String,
)

@JsonClass(generateAdapter = true)
data class AppCloseResponse(
    val closed: Boolean = false,
    val message: String = "",
)

@JsonClass(generateAdapter = true)
data class PowerStatusResponse(
    @Json(name = "target_pc") val targetPc: String = "",
    @Json(name = "pending_action") val pendingAction: String? = null,
    @Json(name = "remaining_seconds") val remainingSeconds: Int = 0,
)

@JsonClass(generateAdapter = true)
data class PowerActionRequest(
    val action: String, // shutdown | restart | cancel
    @Json(name = "delay_seconds") val delaySeconds: Int = 30,
    val confirmed: Boolean = false,
    val nonce: String? = null,
    @Json(name = "proof_hmac") val proofHmac: String? = null,
)

@JsonClass(generateAdapter = true)
data class RelayConfigRequest(
    @Json(name = "relay_enabled") val relayEnabled: Boolean,
    @Json(name = "relay_url") val relayUrl: String,
    @Json(name = "relay_id") val relayId: String,
    @Json(name = "relay_secret") val relaySecret: String = "",
)

@JsonClass(generateAdapter = true)
data class RelayStatusResponse(
    @Json(name = "relay_id") val relayId: String = "",
    val online: Boolean = false,
    @Json(name = "pc_name") val pcName: String = "",
    @Json(name = "connected_at") val connectedAt: Long = 0L,
)

// ---------- V3 DTOs: Multi-Drive File Manager, VIP REQUEST, Remote Desktop ----------

@JsonClass(generateAdapter = true)
data class DriveInfoDto(
    @Json(name = "drive_id") val driveId: String = "",
    val letter: String = "",
    val name: String = "",
    val mount: String = "",
    val fstype: String = "",
    @Json(name = "total_bytes") val totalBytes: Long = 0L,
    @Json(name = "used_bytes") val usedBytes: Long = 0L,
    @Json(name = "free_bytes") val freeBytes: Long = 0L,
    val percent: Double = 0.0,
    val authorized: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class DrivesListResponse(
    val drives: List<DriveInfoDto> = emptyList(),
    @Json(name = "workspace_dir") val workspaceDir: String = "",
    @Json(name = "authorized_drives") val authorizedDrives: List<String> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class FsEntryDto(
    val name: String = "",
    val path: String = "",
    @Json(name = "is_dir") val isDir: Boolean = false,
    val size: Long = 0L,
    @Json(name = "modified_ts") val modifiedTs: Long = 0L,
    val extension: String = "",
    val readonly: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class FsListResponse(
    @Json(name = "current_path") val currentPath: String = "",
    @Json(name = "parent_path") val parentPath: String = "",
    val entries: List<FsEntryDto> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class FsSearchResponse(
    val root: String = "",
    val query: String = "",
    val entries: List<FsEntryDto> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class FsPropertiesResponse(
    val name: String = "",
    val path: String = "",
    @Json(name = "is_dir") val isDir: Boolean = false,
    val size: Long = 0L,
    val extension: String = "",
    @Json(name = "mime_type") val mimeType: String = "",
    @Json(name = "modified_ts") val modifiedTs: Long = 0L,
    @Json(name = "created_ts") val createdTs: Long = 0L,
    val readonly: Boolean = false,
    val sha256: String = "",
)

@JsonClass(generateAdapter = true)
data class FsCreateFileRequest(
    val path: String,
    val content: String = "",
    @Json(name = "conflict_policy") val conflictPolicy: String = "ask",
)

@JsonClass(generateAdapter = true)
data class FsRenameRequest(
    @Json(name = "old_path") val oldPath: String,
    @Json(name = "new_name") val newName: String,
)

@JsonClass(generateAdapter = true)
data class FsMoveCopyRequest(
    @Json(name = "src_path") val srcPath: String,
    @Json(name = "dest_dir") val destDir: String,
    @Json(name = "conflict_policy") val conflictPolicy: String = "ask",
)

@JsonClass(generateAdapter = true)
data class DrivesAuthRequest(
    @Json(name = "authorized_drives") val authorizedDrives: List<String>,
)

@JsonClass(generateAdapter = true)
data class VipPermissionsResponse(
    @Json(name = "device_id") val deviceId: String = "",
    val permissions: Map<String, Boolean> = emptyMap(),
    @Json(name = "available_scopes") val availableScopes: List<String> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class VipRequestDto(
    val scopes: List<String>,
    val reason: String = "",
    val nonce: String? = null,
    @Json(name = "proof_hmac") val proofHmac: String? = null,
)

@JsonClass(generateAdapter = true)
data class VipRequestResponse(
    @Json(name = "request_id") val requestId: String = "",
    val status: String = "pending",
    val scopes: List<String> = emptyList(),
    @Json(name = "expires_in") val expiresIn: Int = 90,
)

@JsonClass(generateAdapter = true)
data class VipStatusResponse(
    @Json(name = "request_id") val requestId: String = "",
    val status: String = "pending",
    val scopes: List<String> = emptyList(),
    val permissions: Map<String, Boolean> = emptyMap(),
)

@JsonClass(generateAdapter = true)
data class VipRevokeRequest(
    val scopes: List<String>,
)

@JsonClass(generateAdapter = true)
data class DesktopStatusResponse(
    val streaming: Boolean = false,
    @Json(name = "control_enabled") val controlEnabled: Boolean = false,
    val quality: String = "medium",
    @Json(name = "desktop_view_granted") val desktopViewGranted: Boolean = false,
    @Json(name = "remote_input_granted") val remoteInputGranted: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class DesktopFrameDto(
    val available: Boolean = false,
    val unchanged: Boolean = false,
    @Json(name = "frame_hash") val frameHash: String = "",
    val width: Int = 0,
    val height: Int = 0,
    @Json(name = "screen_width") val screenWidth: Int = 0,
    @Json(name = "screen_height") val screenHeight: Int = 0,
    val quality: String = "medium",
    @Json(name = "image_b64") val imageB64: String = "",
    val message: String = "",
    val error: String = "",
    val ts: Long = 0L,
)

@JsonClass(generateAdapter = true)
data class DesktopControlToggleRequest(
    val enabled: Boolean,
)

@JsonClass(generateAdapter = true)
data class DesktopInputRequest(
    val action: String,
    val x: Double = 0.5,
    val y: Double = 0.5,
    @Json(name = "delta_y") val deltaY: Int = 0,
    val key: String = "",
    val text: String = "",
)
