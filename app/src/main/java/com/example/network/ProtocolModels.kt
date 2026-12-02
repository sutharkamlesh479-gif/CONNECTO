package com.example.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

const val CONNECTO_PROTOCOL_VERSION = "1.0"
const val DEFAULT_SERVER_PORT = 8765
const val DEFAULT_DISCOVERY_PORT = 8766
const val DEFAULT_WAKE_PORT = 8767
const val DEFAULT_EMERGENCY_PORT = 8769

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
    @Json(name = "public_key_spki_b64") val publicKeySpkiB64: String? = null,
    @Json(name = "key_fingerprint") val keyFingerprint: String? = null,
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
    @Json(name = "refresh_token") val refreshToken: String? = null,
    @Json(name = "expires_at") val expiresAt: Long = 0L,
    @Json(name = "refresh_expires_at") val refreshExpiresAt: Long = 0L,
    @Json(name = "key_fingerprint") val keyFingerprint: String = "",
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
    @Json(name = "public_key_spki_b64") val publicKeySpkiB64: String? = null,
    @Json(name = "key_fingerprint") val keyFingerprint: String? = null,
)

@JsonClass(generateAdapter = true)
data class AuthTimingDto(
    @Json(name = "server_verify_ms") val serverVerifyMs: Double = 0.0,
    @Json(name = "total_ms") val totalMs: Double = 0.0,
    @Json(name = "kdf_iterations") val kdfIterations: Int = 0,
)

@JsonClass(generateAdapter = true)
data class AuthVerifyResponse(
    val authorized: Boolean = false,
    @Json(name = "auth_token") val authToken: String = "",
    @Json(name = "refresh_token") val refreshToken: String = "",
    @Json(name = "expires_at") val expiresAt: Long = 0L,
    @Json(name = "refresh_expires_at") val refreshExpiresAt: Long = 0L,
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "cert_sha256") val certSha256: String = "",
    @Json(name = "auth_timing") val authTiming: AuthTimingDto? = null,
)

@JsonClass(generateAdapter = true)
data class RefreshTokenRequest(
    @Json(name = "device_id") val deviceId: String,
    @Json(name = "refresh_token") val refreshToken: String,
)

@JsonClass(generateAdapter = true)
data class RefreshTokenResponse(
    val authorized: Boolean = false,
    @Json(name = "auth_token") val authToken: String = "",
    @Json(name = "refresh_token") val refreshToken: String = "",
    @Json(name = "expires_at") val expiresAt: Long = 0L,
    @Json(name = "refresh_expires_at") val refreshExpiresAt: Long = 0L,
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
    @Json(name = "key_fingerprint") val keyFingerprint: String = "",
    @Json(name = "vip_wake_allowed") val vipWakeAllowed: Boolean = false,
    @Json(name = "emergency_control_allowed") val emergencyControlAllowed: Boolean = false,
    @Json(name = "last_wake_request") val lastWakeRequest: Long = 0L,
    val permissions: Map<String, Boolean> = emptyMap(),
    val revoked: Boolean = false,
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
    @Json(name = "wake_agent_online") val wakeAgentOnline: Boolean = false,
    @Json(name = "emergency_agent_online") val emergencyAgentOnline: Boolean = false,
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
    @Json(name = "created_ts") val createdTs: Long = 0L,
    val extension: String = "",
    @Json(name = "mime_type") val mimeType: String = "",
    val readonly: Boolean = false,
    @Json(name = "is_symlink") val isSymlink: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class FsListResponse(
    @Json(name = "current_path") val currentPath: String = "",
    @Json(name = "parent_path") val parentPath: String = "",
    val entries: List<FsEntryDto> = emptyList(),
    val offset: Int = 0,
    val limit: Int = 250,
    @Json(name = "total_count") val totalCount: Int = 0,
    @Json(name = "has_more") val hasMore: Boolean = false,
    @Json(name = "skipped_count") val skippedCount: Int = 0,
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
    val paused: Boolean = false,
    @Json(name = "control_enabled") val controlEnabled: Boolean = false,
    val quality: String = "medium",
    @Json(name = "desktop_view_granted") val desktopViewGranted: Boolean = false,
    @Json(name = "remote_input_granted") val remoteInputGranted: Boolean = false,
    @Json(name = "measured_fps") val measuredFps: Double = 0.0,
    @Json(name = "bitrate_kbps") val bitrateKbps: Int = 0,
    @Json(name = "congestion_factor") val congestionFactor: Double = 1.0,
    val encoder: String = "jpeg",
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
    val fps: Double = 0.0,
    @Json(name = "measured_fps") val measuredFps: Double = 0.0,
    @Json(name = "bitrate_kbps") val bitrateKbps: Int = 0,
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

// ---------- V4 DTOs: VIP Wake Agent, Emergency Control Agent, Activity Monitor, Chrome Tabs, Diagnostics ----------

enum class WakeUiState {
    SERVER_OFFLINE,
    WAKE_AGENT_AVAILABLE,
    VIP_WAKE_AVAILABLE,
    WAKE_REQUEST_SENT,
    SERVER_STARTING,
}

enum class EmergencyAgentState {
    EMERGENCY_AGENT_OFFLINE,
    EMERGENCY_AGENT_AVAILABLE,
    EMERGENCY_REQUEST_SENT,
    EMERGENCY_ACTION_PENDING,
    EMERGENCY_ACTION_COMPLETED,
    EMERGENCY_ACTION_FAILED,
    LAPTOP_POWERED_OFF,
}

@JsonClass(generateAdapter = true)
data class WakeHealthResponse(
    val service: String = "",
    val version: String = "",
    @Json(name = "main_server_running") val mainServerRunning: Boolean = false,
    @Json(name = "main_port") val mainPort: Int = DEFAULT_SERVER_PORT,
    @Json(name = "wake_port") val wakePort: Int = DEFAULT_WAKE_PORT,
)

@JsonClass(generateAdapter = true)
data class WakeServerRequest(
    @Json(name = "device_id") val deviceId: String,
    @Json(name = "key_fingerprint") val keyFingerprint: String,
    @Json(name = "timestamp_ms") val timestampMs: Long,
    val nonce: String,
    @Json(name = "signature_b64") val signatureB64: String,
    val action: String = "wake_server",
)

@JsonClass(generateAdapter = true)
data class WakeServerResponse(
    val ok: Boolean = false,
    val status: String = "",
    @Json(name = "server_port") val serverPort: Int = DEFAULT_SERVER_PORT,
    @Json(name = "power_state") val powerState: String = "",
    val message: String = "",
    val detail: String = "",
)

@JsonClass(generateAdapter = true)
data class DeviceAllowRequest(
    @Json(name = "device_id") val deviceId: String,
    val allowed: Boolean,
)

@JsonClass(generateAdapter = true)
data class EmergencyStatusResponse(
    val service: String = "",
    val online: Boolean = false,
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "relay_connected") val relayConnected: Boolean = false,
    @Json(name = "supported_actions") val supportedActions: List<String> = emptyList(),
    @Json(name = "os_platform") val osPlatform: String = "",
    @Json(name = "simulated_non_windows") val simulatedNonWindows: Boolean = false,
    @Json(name = "pending_action") val pendingAction: String? = null,
    @Json(name = "remaining_seconds") val remainingSeconds: Int = 0,
    @Json(name = "action_state") val actionState: String = "idle",
    @Json(name = "last_action") val lastAction: String = "",
    @Json(name = "last_message") val lastMessage: String = "",
    val error: String = "",
)

@JsonClass(generateAdapter = true)
data class EmergencyActionRequest(
    @Json(name = "device_id") val deviceId: String,
    val action: String,
    @Json(name = "delay_seconds") val delaySeconds: Int = 0,
    @Json(name = "timestamp_ms") val timestampMs: Long,
    val nonce: String,
    @Json(name = "signature_b64") val signatureB64: String,
    @Json(name = "key_fingerprint") val keyFingerprint: String,
)

@JsonClass(generateAdapter = true)
data class EmergencyActionResponse(
    val ok: Boolean = false,
    val status: String = "",
    val action: String = "",
    @Json(name = "pending_action") val pendingAction: String? = null,
    @Json(name = "remaining_seconds") val remainingSeconds: Int = 0,
    @Json(name = "action_state") val actionState: String = "",
    val message: String = "",
    val detail: String = "",
    @Json(name = "simulated_non_windows") val simulatedNonWindows: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class OpenWindowDto(
    val pid: Int = 0,
    @Json(name = "app_name") val appName: String = "",
    @Json(name = "process_name") val processName: String = "",
    @Json(name = "window_title") val windowTitle: String = "",
    @Json(name = "is_active") val isActive: Boolean = false,
    @Json(name = "is_minimized") val isMinimized: Boolean = false,
    @Json(name = "state_label") val stateLabel: String = "",
    @Json(name = "cpu_percent") val cpuPercent: Double = 0.0,
    @Json(name = "memory_mb") val memoryMb: Double = 0.0,
    @Json(name = "can_close") val canClose: Boolean = true,
)

@JsonClass(generateAdapter = true)
data class ActivityOverviewResponse(
    val platform: String = "",
    @Json(name = "open_windows") val openWindows: List<OpenWindowDto> = emptyList(),
    @Json(name = "background_apps") val backgroundApps: List<RunningAppDto> = emptyList(),
    @Json(name = "window_count") val windowCount: Int = 0,
    @Json(name = "background_count") val backgroundCount: Int = 0,
    @Json(name = "chrome_tabs_enabled") val chromeTabsEnabled: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class ChromeTabDto(
    @Json(name = "tab_id") val tabId: String = "",
    @Json(name = "window_id") val windowId: String = "",
    val title: String = "",
    val url: String = "",
    val active: Boolean = false,
    val pinned: Boolean = false,
    val audible: Boolean = false,
    val incognito: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class ChromeTabsResponse(
    val enabled: Boolean = false,
    val connected: Boolean = false,
    @Json(name = "extension_version") val extensionVersion: String = "",
    @Json(name = "updated_at_ms") val updatedAtMs: Long = 0L,
    val tabs: List<ChromeTabDto> = emptyList(),
    @Json(name = "status_message") val statusMessage: String = "",
)

@JsonClass(generateAdapter = true)
data class ChromeConfigRequest(
    val enabled: Boolean,
    @Json(name = "include_incognito") val includeIncognito: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class ChromeConfigResponse(
    @Json(name = "chrome_tabs_enabled") val chromeTabsEnabled: Boolean = false,
    @Json(name = "chrome_include_incognito") val chromeIncludeIncognito: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class AuthBenchmarkResponse(
    val kdf: String = "",
    @Json(name = "argon2_available") val argon2Available: Boolean = false,
    @Json(name = "ecdsa_available") val ecdsaAvailable: Boolean = false,
    @Json(name = "create_ms") val createMs: Double = 0.0,
    @Json(name = "verify_ms") val verifyMs: Double = 0.0,
    val verified: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class DiagnosticsSummaryResponse(
    @Json(name = "app_version") val appVersion: String = "",
    @Json(name = "protocol_version") val protocolVersion: String = "",
    @Json(name = "server_name") val serverName: String = "",
    @Json(name = "primary_ip") val primaryIp: String = "",
    val port: Int = DEFAULT_SERVER_PORT,
    @Json(name = "wake_port") val wakePort: Int = DEFAULT_WAKE_PORT,
    @Json(name = "emergency_port") val emergencyPort: Int = DEFAULT_EMERGENCY_PORT,
    @Json(name = "relay_enabled") val relayEnabled: Boolean = false,
    @Json(name = "relay_connected") val relayConnected: Boolean = false,
    @Json(name = "kdf_configured") val kdfConfigured: String = "",
)
