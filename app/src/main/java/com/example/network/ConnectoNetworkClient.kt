package com.example.network

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ConnectionState {
    DISCONNECTED,
    PAIRING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    AUTH_FAILED,
    PC_OFFLINE,
    RELAY_UNAVAILABLE,
    REVOKED,
    ERROR,
}

class FileAlreadyExistsException(
    val fileName: String,
    val targetDir: String,
    override val message: String,
) : Exception(message)

data class AuthSuccessResult(
    val serverKey: String,
    val serverName: String,
    val host: String,
    val port: Int,
    val certSha256: String,
    val authToken: String,
    val connectionMode: String,
    val expiresAt: Long = 0L,
    val refreshToken: String = "",
    val refreshExpiresAt: Long = 0L,
)

data class ActiveSessionInfo(
    val serverKey: String = "",
    val serverName: String = "",
    val host: String = "",
    val port: Int = DEFAULT_SERVER_PORT,
    val certSha256: String = "",
    val connectionMode: String = "Wi-Fi Hotspot",
    val isRemoteRelay: Boolean = false,
    val relayUrl: String = "",
    val relayId: String = "",
    val windowsVersion: String = "",
    val workspaceDir: String = "",
    val latencyMs: Long = -1L,
    val connectedSince: Long = 0L,
)

data class ActiveTransfer(
    val transferId: String,
    val fileName: String,
    val direction: String, // PHONE_TO_PC | PC_TO_PHONE
    val totalBytes: Long,
    val bytesTransferred: Long,
    val speedBytesPerSec: Long,
    val status: String, // PREPARING | IN_PROGRESS | PAUSED | VERIFYING | COMPLETED | CANCELLED | ERROR
    val sha256: String = "",
    val verified: Boolean = false,
    val errorMessage: String? = null,
)

class ConnectoNetworkClient(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private val healthAdapter = moshi.adapter(HealthResponse::class.java)
    private val pairReqAdapter = moshi.adapter(PairRequestDto::class.java)
    private val pairRespAdapter = moshi.adapter(PairRequestResponse::class.java)
    private val pairStatusAdapter = moshi.adapter(PairStatusResponse::class.java)
    private val pairVerifyAdapter = moshi.adapter(PairVerifyResponse::class.java)
    private val wsEnvelopeAdapter = moshi.adapter(WsEnvelope::class.java)
    private val telemetryAdapter = moshi.adapter(TelemetrySnapshot::class.java)
    private val listAdapter = moshi.adapter(WorkspaceListResponse::class.java)
    private val uploadInitReqAdapter = moshi.adapter(UploadInitRequest::class.java)
    private val uploadInitRespAdapter = moshi.adapter(UploadInitResponse::class.java)
    private val uploadCompleteAdapter = moshi.adapter(UploadCompleteResponse::class.java)
    private val fileInfoAdapter = moshi.adapter(FileInfoResponse::class.java)
    private val commandsListAdapter = moshi.adapter(CommandsListResponse::class.java)
    private val commandExecReqAdapter = moshi.adapter(CommandExecBodyDto::class.java)
    private val commandExecResAdapter = moshi.adapter(CommandExecResult::class.java)

    private val securityStatusAdapter = moshi.adapter(SecurityStatusResponse::class.java)
    private val passphraseSetAdapter = moshi.adapter(PassphraseSetDto::class.java)
    private val authChallengeReqAdapter = moshi.adapter(AuthChallengeRequest::class.java)
    private val authChallengeResAdapter = moshi.adapter(AuthChallengeResponse::class.java)
    private val authVerifyReqAdapter = moshi.adapter(AuthVerifyRequest::class.java)
    private val authVerifyResAdapter = moshi.adapter(AuthVerifyResponse::class.java)
    private val trustedDevicesAdapter = moshi.adapter(TrustedDevicesResponse::class.java)
    private val deviceRevokeAdapter = moshi.adapter(DeviceRevokeRequest::class.java)
    private val runningAppsAdapter = moshi.adapter(RunningAppsResponse::class.java)
    private val appCloseReqAdapter = moshi.adapter(AppCloseRequest::class.java)
    private val appCloseResAdapter = moshi.adapter(AppCloseResponse::class.java)
    private val powerStatusAdapter = moshi.adapter(PowerStatusResponse::class.java)
    private val powerActionReqAdapter = moshi.adapter(PowerActionRequest::class.java)
    private val relayConfigReqAdapter = moshi.adapter(RelayConfigRequest::class.java)

    // V3 Adapters
    private val drivesListAdapter = moshi.adapter(DrivesListResponse::class.java)
    private val drivesAuthAdapter = moshi.adapter(DrivesAuthRequest::class.java)
    private val fsListAdapter = moshi.adapter(FsListResponse::class.java)
    private val fsSearchAdapter = moshi.adapter(FsSearchResponse::class.java)
    private val fsPropsAdapter = moshi.adapter(FsPropertiesResponse::class.java)
    private val fsCreateFileAdapter = moshi.adapter(FsCreateFileRequest::class.java)
    private val fsRenameAdapter = moshi.adapter(FsRenameRequest::class.java)
    private val fsMoveCopyAdapter = moshi.adapter(FsMoveCopyRequest::class.java)
    private val vipPermsAdapter = moshi.adapter(VipPermissionsResponse::class.java)
    private val vipReqAdapter = moshi.adapter(VipRequestDto::class.java)
    private val vipReqResAdapter = moshi.adapter(VipRequestResponse::class.java)
    private val vipStatusAdapter = moshi.adapter(VipStatusResponse::class.java)
    private val vipRevokeAdapter = moshi.adapter(VipRevokeRequest::class.java)
    private val desktopStatusAdapter = moshi.adapter(DesktopStatusResponse::class.java)
    private val desktopFrameAdapter = moshi.adapter(DesktopFrameDto::class.java)
    private val desktopCtrlAdapter = moshi.adapter(DesktopControlToggleRequest::class.java)
    private val desktopInputAdapter = moshi.adapter(DesktopInputRequest::class.java)

    // V4 Adapters
    private val refreshTokenReqAdapter = moshi.adapter(RefreshTokenRequest::class.java)
    private val refreshTokenResAdapter = moshi.adapter(RefreshTokenResponse::class.java)
    private val wakeHealthAdapter = moshi.adapter(WakeHealthResponse::class.java)
    private val wakeReqAdapter = moshi.adapter(WakeServerRequest::class.java)
    private val wakeResAdapter = moshi.adapter(WakeServerResponse::class.java)
    private val deviceAllowAdapter = moshi.adapter(DeviceAllowRequest::class.java)
    private val emergencyStatusAdapter = moshi.adapter(EmergencyStatusResponse::class.java)
    private val emergencyReqAdapter = moshi.adapter(EmergencyActionRequest::class.java)
    private val emergencyResAdapter = moshi.adapter(EmergencyActionResponse::class.java)
    private val activityOverviewAdapter = moshi.adapter(ActivityOverviewResponse::class.java)
    private val chromeTabsAdapter = moshi.adapter(ChromeTabsResponse::class.java)
    private val chromeConfigReqAdapter = moshi.adapter(ChromeConfigRequest::class.java)
    private val chromeConfigResAdapter = moshi.adapter(ChromeConfigResponse::class.java)
    private val relayStatusAdapter = moshi.adapter(RelayStatusResponse::class.java)
    private val authBenchmarkAdapter = moshi.adapter(AuthBenchmarkResponse::class.java)
    private val diagnosticsSummaryAdapter = moshi.adapter(DiagnosticsSummaryResponse::class.java)

    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )

    val deviceKeyManager = DeviceKeyManager(context)
    val deviceKeyFingerprint: String
        get() = deviceKeyManager.getKeyFingerprintHex()

    var onTokensRefreshed: ((serverKey: String, authToken: String, refreshToken: String, expiresAt: Long, refreshExpiresAt: Long) -> Unit)? = null

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _statusBanner = MutableStateFlow("Not connected")
    val statusBanner: StateFlow<String> = _statusBanner.asStateFlow()

    private val _sessionInfo = MutableStateFlow(ActiveSessionInfo())
    val sessionInfo: StateFlow<ActiveSessionInfo> = _sessionInfo.asStateFlow()

    private val _telemetry = MutableStateFlow<TelemetrySnapshot?>(null)
    val telemetry: StateFlow<TelemetrySnapshot?> = _telemetry.asStateFlow()

    private val _powerStatus = MutableStateFlow<PowerStatusResponse?>(null)
    val powerStatus: StateFlow<PowerStatusResponse?> = _powerStatus.asStateFlow()

    private val _vipPermissions = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val vipPermissions: StateFlow<Map<String, Boolean>> = _vipPermissions.asStateFlow()

    private val _desktopStatus = MutableStateFlow(DesktopStatusResponse())
    val desktopStatus: StateFlow<DesktopStatusResponse> = _desktopStatus.asStateFlow()

    private val _desktopFrame = MutableStateFlow<DesktopFrameDto?>(null)
    val desktopFrame: StateFlow<DesktopFrameDto?> = _desktopFrame.asStateFlow()

    private val _desktopLatencyMs = MutableStateFlow(0L)
    val desktopLatencyMs: StateFlow<Long> = _desktopLatencyMs.asStateFlow()

    private val _relayWakeOnline = MutableStateFlow(false)
    val relayWakeOnline: StateFlow<Boolean> = _relayWakeOnline.asStateFlow()

    private val _relayEmergencyOnline = MutableStateFlow(false)
    val relayEmergencyOnline: StateFlow<Boolean> = _relayEmergencyOnline.asStateFlow()

    private val _activeTransfers = MutableStateFlow<List<ActiveTransfer>>(emptyList())
    val activeTransfers: StateFlow<List<ActiveTransfer>> = _activeTransfers.asStateFlow()

    private val _incomingNotifications = MutableStateFlow<List<PcNotificationItem>>(emptyList())
    val incomingNotifications: StateFlow<List<PcNotificationItem>> = _incomingNotifications.asStateFlow()

    private val _incomingClipboardText = MutableStateFlow("")
    val incomingClipboardText: StateFlow<String> = _incomingClipboardText.asStateFlow()

    private val _commandOutputEvents = MutableSharedFlow<CommandExecResult>(extraBufferCapacity = 16)
    val commandOutputEvents: SharedFlow<CommandExecResult> = _commandOutputEvents.asSharedFlow()

    private val _diagnosticEvents = MutableSharedFlow<Triple<String, String, String>>(extraBufferCapacity = 64)
    val diagnosticEvents: SharedFlow<Triple<String, String, String>> = _diagnosticEvents.asSharedFlow()

    private val _transferCompletionEvents = MutableSharedFlow<ActiveTransfer>(extraBufferCapacity = 32)
    val transferCompletionEvents: SharedFlow<ActiveTransfer> = _transferCompletionEvents.asSharedFlow()

    private val _welcomeEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val welcomeEvents: SharedFlow<String> = _welcomeEvents.asSharedFlow()

    private var pinnedClient: OkHttpClient? = null
    private val relayClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private var currentToken: String? = null
    private var currentRefreshToken: String? = null
    private var currentDeviceId: String = ""
    private var activeWebSocket: WebSocket? = null
    private var isRelayMode: Boolean = false
    private var relayPcOnline: Boolean = false
    private var relayPcStatusSignal: CompletableDeferred<Boolean>? = null
    private val pendingRelayHttp = ConcurrentHashMap<String, CompletableDeferred<HttpExecResult>>()
    private val pendingWakeRequests = ConcurrentHashMap<String, CompletableDeferred<HttpExecResult>>()
    private val pendingEmergencyRequests = ConcurrentHashMap<String, CompletableDeferred<HttpExecResult>>()
    private val pendingEmergencyStatusQueries = ConcurrentHashMap<String, CompletableDeferred<EmergencyStatusResponse>>()

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var autoReconnectEnabled: Boolean = true
    private var manualDisconnectRequested = false
    private var lastPongTs = 0L

    private val transferControlFlags = ConcurrentHashMap<String, TransferControl>()

    private data class TransferControl(
        val paused: AtomicBoolean = AtomicBoolean(false),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private data class HttpExecResult(
        val code: Int,
        val text: String,
        val bytes: ByteArray = ByteArray(0),
    )

    data class CommandExecBodyDto(
        val command_id: String,
        val script_name: String? = null,
        val args: List<String> = emptyList(),
    )

    private fun emitLog(level: String, tag: String, msg: String) {
        _diagnosticEvents.tryEmit(Triple(level, tag, msg))
    }

    fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
    }

    private fun baseUrl(host: String, port: Int): String = "https://$host:$port"

    private fun wsUrl(host: String, port: Int, deviceId: String): String =
        "wss://$host:$port/ws?device_id=$deviceId"

    private fun normalizeRelayWsBase(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
            trimmed.startsWith("wss://", ignoreCase = true) || trimmed.startsWith("ws://", ignoreCase = true) -> trimmed
            else -> "wss://$trimmed"
        }
    }

    private fun normalizeRelayHttpBase(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
            trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
            trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    }

    private fun extractErrorDetail(raw: String, fallback: String): String {
        if (raw.isBlank()) return fallback
        val parsed = runCatching { mapAdapter.fromJson(raw) }.getOrNull()
        val detail = parsed?.get("detail")?.toString() ?: parsed?.get("message")?.toString()
        return detail?.takeIf { it.isNotBlank() } ?: raw.take(180)
    }

    // ---------- Local Pairing & Auth ----------

    suspend fun requestPairing(
        host: String,
        port: Int,
        expectedFingerprint: String,
        deviceId: String,
        deviceName: String,
        pairingCode: String?,
    ): Result<PairRequestResponse> = withContext(Dispatchers.IO) {
        _connectionState.value = ConnectionState.PAIRING
        _statusBanner.value = "Requesting pairing approval from $host..."
        val client = PinningTlsFactory.buildClient(expectedFingerprint.ifBlank { null })
        val spki = runCatching { deviceKeyManager.getPublicKeySpkiB64() }.getOrNull()
        val fp = runCatching { deviceKeyManager.getKeyFingerprintHex() }.getOrNull()
        val dto = PairRequestDto(
            protocolVersion = CONNECTO_PROTOCOL_VERSION,
            deviceId = deviceId,
            deviceName = deviceName,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            pairingCode = pairingCode?.takeIf { it.isNotBlank() },
            publicKeySpkiB64 = spki,
            keyFingerprint = fp,
        )
        val body = pairReqAdapter.toJson(dto).toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("${baseUrl(host, port)}/api/v1/pair/request").post(body).build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                }
                pairRespAdapter.fromJson(raw) ?: error("Invalid pairing response")
            }
        }.onFailure {
            _connectionState.value = ConnectionState.ERROR
            _statusBanner.value = "Pairing request failed: ${it.message}"
            emitLog("ERROR", "PAIR", "Pairing request to $host:$port failed: ${it.message}")
        }
    }

    suspend fun pollPairingUntilResolved(
        host: String,
        port: Int,
        expectedFingerprint: String,
        requestId: String,
        timeoutSeconds: Int = 65,
    ): Result<PairStatusResponse> = withContext(Dispatchers.IO) {
        val client = PinningTlsFactory.buildClient(expectedFingerprint.ifBlank { null })
        val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
        while (System.currentTimeMillis() < deadline && isActive) {
            val req = Request.Builder()
                .url("${baseUrl(host, port)}/api/v1/pair/status/$requestId")
                .get()
                .build()
            val result = runCatching {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                    pairStatusAdapter.fromJson(raw) ?: error("Invalid status JSON")
                }
            }
            if (result.isFailure) return@withContext result
            val status = result.getOrThrow()
            when (status.status) {
                "approved" -> return@withContext Result.success(status)
                "rejected" -> {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _statusBanner.value = "Pairing rejected on Windows PC."
                    return@withContext Result.failure(IllegalStateException("Pairing was rejected on Windows laptop."))
                }
                "expired" -> {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _statusBanner.value = "Pairing request expired."
                    return@withContext Result.failure(IllegalStateException("Pairing request timed out."))
                }
            }
            delay(1000)
        }
        Result.failure(IllegalStateException("Pairing timed out waiting for laptop approval."))
    }

    suspend fun connectAuthenticated(
        serverKey: String,
        serverName: String,
        host: String,
        port: Int,
        certSha256: String,
        deviceId: String,
        authToken: String,
        connectionMode: String,
        refreshToken: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        manualDisconnectRequested = false
        isRelayMode = false
        reconnectJob?.cancel()
        currentRefreshToken = refreshToken?.takeIf { it.isNotBlank() }
        currentDeviceId = deviceId
        _connectionState.value = ConnectionState.CONNECTING
        _statusBanner.value = "Verifying TLS & session with $serverName..."

        val client = PinningTlsFactory.buildClient(certSha256, readTimeoutSeconds = 30)
        var activeToken = authToken
        var verifyReq = Request.Builder()
            .url("${baseUrl(host, port)}/api/v1/pair/verify")
            .header("Authorization", "Bearer $activeToken")
            .header("X-Device-Id", deviceId)
            .get()
            .build()

        var verifyResult = runCatching {
            client.newCall(verifyReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && !currentRefreshToken.isNullOrBlank()) {
                    throw SecurityException("TOKEN_EXPIRED")
                }
                if (resp.code == 401) {
                    _connectionState.value = ConnectionState.AUTH_FAILED
                    _statusBanner.value = "Authentication failed or session expired."
                    error(extractErrorDetail(raw, "Device authorization was revoked or expired."))
                }
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                pairVerifyAdapter.fromJson(raw) ?: error("Invalid verify payload")
            }
        }
        if (verifyResult.exceptionOrNull() is SecurityException && verifyResult.exceptionOrNull()?.message == "TOKEN_EXPIRED") {
            val refreshed = tryRefreshTokenDirect(client, host, port, serverKey, deviceId, currentRefreshToken.orEmpty())
            if (refreshed != null) {
                activeToken = refreshed.authToken
                verifyReq = Request.Builder()
                    .url("${baseUrl(host, port)}/api/v1/pair/verify")
                    .header("Authorization", "Bearer $activeToken")
                    .header("X-Device-Id", deviceId)
                    .get()
                    .build()
                verifyResult = runCatching {
                    client.newCall(verifyReq).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.code == 401) {
                            _connectionState.value = ConnectionState.AUTH_FAILED
                            _statusBanner.value = "Authentication failed or session expired."
                            error(extractErrorDetail(raw, "Device authorization was revoked or expired."))
                        }
                        if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                        pairVerifyAdapter.fromJson(raw) ?: error("Invalid verify payload")
                    }
                }
            } else {
                _connectionState.value = ConnectionState.AUTH_FAILED
                _statusBanner.value = "Session expired and refresh token rejected."
                verifyResult = Result.failure(IllegalStateException("Session expired. Please re-authenticate."))
            }
        }

        if (verifyResult.isFailure) {
            val err = verifyResult.exceptionOrNull()!!
            if (_connectionState.value != ConnectionState.REVOKED &&
                _connectionState.value != ConnectionState.AUTH_FAILED
            ) {
                val isReachability = err is java.io.IOException
                _connectionState.value = if (isReachability) ConnectionState.PC_OFFLINE else ConnectionState.ERROR
                _statusBanner.value = if (isReachability) {
                    "$serverName is offline or unreachable on local network"
                } else {
                    "Connection failed: ${err.message}"
                }
            }
            emitLog("ERROR", "CONNECT", "Verify failed for $host:$port: ${err.message}")
            return@withContext Result.failure(err)
        }

        val verified = verifyResult.getOrThrow()
        pinnedClient = client
        currentToken = activeToken
        currentDeviceId = deviceId
        _sessionInfo.value = ActiveSessionInfo(
            serverKey = serverKey,
            serverName = verified.serverName.ifBlank { serverName },
            host = host,
            port = port,
            certSha256 = certSha256,
            connectionMode = connectionMode,
            isRemoteRelay = false,
            windowsVersion = verified.windowsVersion,
            workspaceDir = verified.workspaceDir,
            latencyMs = -1L,
            connectedSince = System.currentTimeMillis(),
        )
        openLocalWebSocketInternal()
        Result.success(Unit)
    }

    /**
     * Authenticate locally via PBKDF2-HMAC-SHA256 Security Passphrase challenge-response.
     */
    suspend fun connectWithPassphraseLocal(
        host: String,
        port: Int,
        expectedFingerprint: String,
        passphrase: String,
        deviceId: String,
        deviceName: String,
        mode: String,
    ): Result<AuthSuccessResult> = withContext(Dispatchers.IO) {
        _connectionState.value = ConnectionState.CONNECTING
        _statusBanner.value = "Authenticating with Security Password..."
        runCatching {
            val fp = expectedFingerprint.ifBlank {
                val probeClient = PinningTlsFactory.buildClient(null, readTimeoutSeconds = 8)
                val hReq = Request.Builder().url("${baseUrl(host, port)}/api/v1/health").get().build()
                probeClient.newCall(hReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error(extractErrorDetail(raw, "PC unreachable (HTTP ${resp.code})"))
                    healthAdapter.fromJson(raw)?.certSha256.orEmpty()
                }
            }
            val client = PinningTlsFactory.buildClient(fp.ifBlank { null }, readTimeoutSeconds = 15)

            val chalBody = authChallengeReqAdapter.toJson(AuthChallengeRequest(deviceId))
                .toRequestBody("application/json".toMediaType())
            val chalReq = Request.Builder().url("${baseUrl(host, port)}/api/v1/auth/challenge").post(chalBody).build()
            val challenge = client.newCall(chalReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "Challenge failed (HTTP ${resp.code})"))
                authChallengeResAdapter.fromJson(raw) ?: error("Invalid challenge response")
            }

            val proofHex = PassphraseCrypto.computeChallengeProofHex(
                passphrase = passphrase,
                saltHex = challenge.saltHex,
                iterations = challenge.iterations,
                nonce = challenge.nonce,
                deviceId = deviceId,
            )

            val spki = runCatching { deviceKeyManager.getPublicKeySpkiB64() }.getOrNull()
            val keyFp = runCatching { deviceKeyManager.getKeyFingerprintHex() }.getOrNull()
            val verifyBody = authVerifyReqAdapter.toJson(
                AuthVerifyRequest(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                    nonce = challenge.nonce,
                    proofHmac = proofHex,
                    publicKeySpkiB64 = spki,
                    keyFingerprint = keyFp,
                ),
            ).toRequestBody("application/json".toMediaType())
            val verReq = Request.Builder().url("${baseUrl(host, port)}/api/v1/auth/verify").post(verifyBody).build()
            val verified = client.newCall(verReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "Authentication failed (HTTP ${resp.code})"))
                authVerifyResAdapter.fromJson(raw) ?: error("Invalid auth verify payload")
            }

            val finalFp = verified.certSha256.ifBlank { fp }
            val serverKey = "$host:$port"
            connectAuthenticated(
                serverKey = serverKey,
                serverName = verified.serverName.ifBlank { host },
                host = host,
                port = port,
                certSha256 = finalFp,
                deviceId = deviceId,
                authToken = verified.authToken,
                connectionMode = mode,
                refreshToken = verified.refreshToken.takeIf { it.isNotBlank() },
            ).getOrThrow()

            AuthSuccessResult(
                serverKey = serverKey,
                serverName = verified.serverName.ifBlank { host },
                host = host,
                port = port,
                certSha256 = finalFp,
                authToken = verified.authToken,
                connectionMode = mode,
                expiresAt = verified.expiresAt,
                refreshToken = verified.refreshToken,
                refreshExpiresAt = verified.refreshExpiresAt,
            )
        }.onFailure { err ->
            val msg = err.message ?: "Authentication failed"
            _connectionState.value = when {
                err is java.io.IOException -> ConnectionState.PC_OFFLINE
                msg.contains("wrong", true) || msg.contains("locked", true) || msg.contains("HTTP 401", true) -> ConnectionState.AUTH_FAILED
                else -> ConnectionState.AUTH_FAILED
            }
            _statusBanner.value = msg
        }
    }

    /**
     * Connect over the optional outbound-only Cloud Relay (WSS tunnel) from any network.
     * Supports either a previously stored authToken/refreshToken or Security Passphrase challenge-response.
     */
    suspend fun connectRemoteViaRelay(
        relayUrl: String,
        relayId: String,
        passphrase: String?,
        savedToken: String?,
        deviceId: String,
        deviceName: String,
        savedRefreshToken: String? = null,
    ): Result<AuthSuccessResult> = withContext(Dispatchers.IO) {
        val cleanId = relayId.trim()
        val wsBase = normalizeRelayWsBase(relayUrl)
        if (cleanId.length < 4 || wsBase.length < 8) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid Relay Server URL and Relay ID."))
        }

        manualDisconnectRequested = false
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        activeWebSocket?.cancel()
        pendingRelayHttp.values.forEach { it.cancel() }
        pendingRelayHttp.clear()

        isRelayMode = true
        relayPcOnline = false
        currentDeviceId = deviceId
        _connectionState.value = ConnectionState.CONNECTING
        _statusBanner.value = "Connecting to Remote Relay..."

        val statusSignal = CompletableDeferred<Boolean>()
        relayPcStatusSignal = statusSignal

        val fullWsUrl = "$wsBase/relay/client?relay_id=${URLEncoder.encode(cleanId, "UTF-8")}&device_id=${URLEncoder.encode(deviceId, "UTF-8")}"
        _sessionInfo.value = ActiveSessionInfo(
            serverKey = "relay:$cleanId",
            serverName = cleanId,
            host = cleanId,
            port = 443,
            connectionMode = "Remote (Relay)",
            isRemoteRelay = true,
            relayUrl = wsBase,
            relayId = cleanId,
            connectedSince = System.currentTimeMillis(),
        )

        val opened = CompletableDeferred<Unit>()
        val req = Request.Builder().url(fullWsUrl).build()
        activeWebSocket = relayClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                    emitLog("INFO", "RELAY", "Connected to relay socket $wsBase")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleIncomingRelayMessage(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    heartbeatJob?.cancel()
                    pendingRelayHttp.values.forEach {
                        it.completeExceptionally(IllegalStateException("Relay closed ($code)"))
                    }
                    pendingRelayHttp.clear()
                    if (!manualDisconnectRequested && _connectionState.value == ConnectionState.CONNECTED) {
                        scheduleReconnect("Relay closed ($code)")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    heartbeatJob?.cancel()
                    if (!opened.isCompleted) opened.completeExceptionally(t)
                    if (!statusSignal.isCompleted) statusSignal.completeExceptionally(t)
                    pendingRelayHttp.values.forEach {
                        it.completeExceptionally(IllegalStateException(t.message ?: "Relay connection lost"))
                    }
                    pendingRelayHttp.clear()
                    if (!manualDisconnectRequested) {
                        if (_connectionState.value == ConnectionState.CONNECTED) {
                            scheduleReconnect(t.message ?: "Relay interrupted")
                        } else {
                            _connectionState.value = ConnectionState.RELAY_UNAVAILABLE
                            _statusBanner.value = "Relay unavailable: ${t.message}"
                        }
                    }
                }
            },
        )

        val setupResult = runCatching {
            runCatching { withTimeout(12_000L) { opened.await() } }.getOrElse {
                _connectionState.value = ConnectionState.RELAY_UNAVAILABLE
                error("Relay unavailable: ${it.message ?: "could not reach relay server"}")
            }
            val pcIsUp = runCatching { withTimeout(10_000L) { statusSignal.await() } }.getOrDefault(false)
            if (!pcIsUp) {
                _connectionState.value = ConnectionState.PC_OFFLINE
                error("PC offline: target Windows PC is not online on relay '$cleanId'.")
            }

            var finalToken = savedToken.orEmpty()
            var finalRefreshToken = savedRefreshToken.orEmpty()
            currentRefreshToken = finalRefreshToken.takeIf { it.isNotBlank() }
            var finalExpiresAt = 0L
            var finalRefreshExpiresAt = 0L
            var serverName = _sessionInfo.value.serverName
            var certFp = ""

            if (finalToken.isNotBlank()) {
                currentToken = finalToken
                val verifyRes = executeApi("GET", "/api/v1/pair/verify")
                if (verifyRes.code == 401) {
                    finalToken = ""
                    currentToken = null
                } else if (verifyRes.code !in 200..299) {
                    error(extractErrorDetail(verifyRes.text, "Remote verification failed (HTTP ${verifyRes.code})"))
                } else {
                    val v = pairVerifyAdapter.fromJson(verifyRes.text)
                    if (v != null && v.serverName.isNotBlank()) {
                        serverName = v.serverName
                    }
                    finalToken = currentToken ?: finalToken
                }
            }

            if (finalToken.isBlank() && finalRefreshToken.isNotBlank()) {
                val refreshed = tryRefreshAccessTokenInternal()
                if (refreshed != null) {
                    finalToken = refreshed.authToken
                    finalRefreshToken = refreshed.refreshToken
                    finalExpiresAt = refreshed.expiresAt
                    finalRefreshExpiresAt = refreshed.refreshExpiresAt
                }
            }

            if (finalToken.isBlank()) {
                val pass = passphrase?.takeIf { it.isNotBlank() }
                    ?: error("Enter your Windows Security Password to connect remotely.")
                _statusBanner.value = "Authenticating Security Password via Relay..."
                val chalJson = authChallengeReqAdapter.toJson(AuthChallengeRequest(deviceId))
                val chalRes = executeApi("POST", "/api/v1/auth/challenge", jsonBody = chalJson, authenticated = false)
                if (chalRes.code !in 200..299) {
                    error(extractErrorDetail(chalRes.text, "Auth challenge failed (HTTP ${chalRes.code})"))
                }
                val challenge = authChallengeResAdapter.fromJson(chalRes.text) ?: error("Invalid relay challenge")
                val proofHex = PassphraseCrypto.computeChallengeProofHex(
                    passphrase = pass,
                    saltHex = challenge.saltHex,
                    iterations = challenge.iterations,
                    nonce = challenge.nonce,
                    deviceId = deviceId,
                )
                val spki = runCatching { deviceKeyManager.getPublicKeySpkiB64() }.getOrNull()
                val keyFp = runCatching { deviceKeyManager.getKeyFingerprintHex() }.getOrNull()
                val verJson = authVerifyReqAdapter.toJson(
                    AuthVerifyRequest(
                        deviceId = deviceId,
                        deviceName = deviceName,
                        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        nonce = challenge.nonce,
                        proofHmac = proofHex,
                        publicKeySpkiB64 = spki,
                        keyFingerprint = keyFp,
                    ),
                )
                val verRes = executeApi("POST", "/api/v1/auth/verify", jsonBody = verJson, authenticated = false)
                if (verRes.code !in 200..299) {
                    error(extractErrorDetail(verRes.text, "Wrong security passphrase (HTTP ${verRes.code})"))
                }
                val verified = authVerifyResAdapter.fromJson(verRes.text) ?: error("Invalid verify response")
                finalToken = verified.authToken
                finalRefreshToken = verified.refreshToken
                finalExpiresAt = verified.expiresAt
                finalRefreshExpiresAt = verified.refreshExpiresAt
                serverName = verified.serverName.ifBlank { serverName }
                certFp = verified.certSha256
            }

            currentToken = finalToken
            if (finalRefreshToken.isNotBlank()) currentRefreshToken = finalRefreshToken
            val authMsg = mapAdapter.toJson(
                mapOf(
                    "type" to "relay_ws_auth",
                    "device_id" to deviceId,
                    "token" to finalToken,
                ),
            )
            activeWebSocket?.send(authMsg) ?: error("Relay socket closed")

            _sessionInfo.value = _sessionInfo.value.copy(
                serverName = serverName,
                certSha256 = certFp,
                connectionMode = "Remote (Relay)",
                isRemoteRelay = true,
            )
            _connectionState.value = ConnectionState.CONNECTED
            lastPongTs = System.currentTimeMillis()
            startHeartbeat(activeWebSocket!!)
            sendWsMessage("telemetry_subscribe", mapOf("enabled" to true, "interval_ms" to 2000))

            AuthSuccessResult(
                serverKey = "relay:$cleanId",
                serverName = serverName,
                host = cleanId,
                port = 443,
                certSha256 = certFp,
                authToken = finalToken,
                connectionMode = "Remote (Relay)",
                expiresAt = finalExpiresAt,
                refreshToken = finalRefreshToken,
                refreshExpiresAt = finalRefreshExpiresAt,
            )
        }

        if (setupResult.isFailure) {
            val err = setupResult.exceptionOrNull()!!
            activeWebSocket?.close(1000, "Setup failed")
            activeWebSocket = null
            val msg = err.message ?: "Remote connection failed"
            if (_connectionState.value != ConnectionState.PC_OFFLINE &&
                _connectionState.value != ConnectionState.RELAY_UNAVAILABLE
            ) {
                _connectionState.value = when {
                    msg.contains("passphrase", true) || msg.contains("wrong", true) || msg.contains("HTTP 401", true) -> ConnectionState.AUTH_FAILED
                    msg.contains("offline", true) -> ConnectionState.PC_OFFLINE
                    else -> ConnectionState.RELAY_UNAVAILABLE
                }
            }
            _statusBanner.value = msg
            emitLog("ERROR", "RELAY", "Remote connection failed: $msg")
        }
        setupResult
    }

    private fun openLocalWebSocketInternal() {
        val client = pinnedClient ?: return
        val token = currentToken ?: return
        val info = _sessionInfo.value
        if (info.host.isBlank()) return

        activeWebSocket?.cancel()
        val req = Request.Builder()
            .url(wsUrl(info.host, info.port, currentDeviceId))
            .header("Authorization", "Bearer $token")
            .header("X-Device-Id", currentDeviceId)
            .build()

        activeWebSocket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    _connectionState.value = ConnectionState.CONNECTED
                    _statusBanner.value = "CONNECTO: Connected to ${_sessionInfo.value.serverName} successfully!"
                    lastPongTs = System.currentTimeMillis()
                    emitLog("INFO", "WS", "WebSocket connected to ${info.host}:${info.port}")
                    startHeartbeat(webSocket)
                    sendWsMessage("telemetry_subscribe", mapOf("enabled" to true, "interval_ms" to 2000))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleIncomingWsFrame(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    heartbeatJob?.cancel()
                    if (code == 4401) {
                        _connectionState.value = ConnectionState.REVOKED
                        _statusBanner.value = "Access revoked by Windows PC."
                        emitLog("WARN", "AUTH", "Server closed socket with 4401 (revoked)")
                        return
                    }
                    if (!manualDisconnectRequested) {
                        scheduleReconnect("Socket closed ($code)")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    heartbeatJob?.cancel()
                    if (!manualDisconnectRequested) {
                        emitLog("WARN", "WS", "WebSocket error: ${t.message}")
                        scheduleReconnect(t.message ?: "Network error")
                    }
                }
            },
        )
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _connectionState.value == ConnectionState.CONNECTED) {
                val now = System.currentTimeMillis()
                if (now - lastPongTs > 28_000L) {
                    emitLog("WARN", "PING", "Heartbeat timeout; triggering reconnect")
                    ws.cancel()
                    break
                }
                sendWsMessage("ping", mapOf("client_ts" to now))
                delay(10_000L)
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (!autoReconnectEnabled || manualDisconnectRequested) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _statusBanner.value = "Disconnected: $reason"
            return
        }
        if (reconnectJob?.isActive == true) return
        _connectionState.value = ConnectionState.RECONNECTING
        _statusBanner.value = "Reconnecting ($reason)..."
        reconnectJob = scope.launch {
            val backoffs = listOf(1000L, 2000L, 4000L, 8000L, 15000L)
            var attempt = 0
            while (isActive && !manualDisconnectRequested && _connectionState.value == ConnectionState.RECONNECTING) {
                val waitMs = backoffs[attempt.coerceAtMost(backoffs.lastIndex)]
                attempt++
                _statusBanner.value = "Reconnecting (attempt #$attempt)..."
                delay(waitMs)
                val info = _sessionInfo.value
                val token = currentToken ?: break

                if (info.isRemoteRelay) {
                    val res = connectRemoteViaRelay(
                        relayUrl = info.relayUrl,
                        relayId = info.relayId,
                        passphrase = null,
                        savedToken = token,
                        deviceId = currentDeviceId,
                        deviceName = Build.MODEL,
                    )
                    if (res.isSuccess) break
                } else {
                    val verified = runCatching {
                        val req = Request.Builder()
                            .url("${baseUrl(info.host, info.port)}/api/v1/pair/verify")
                            .header("Authorization", "Bearer $token")
                            .header("X-Device-Id", currentDeviceId)
                            .get()
                            .build()
                        pinnedClient?.newCall(req)?.execute()?.use { it.code }
                    }.getOrNull()

                    if (verified == 401) {
                        _connectionState.value = ConnectionState.REVOKED
                        _statusBanner.value = "Access revoked by Windows PC."
                        break
                    }
                    if (verified == 200) {
                        openLocalWebSocketInternal()
                        break
                    }
                }
            }
        }
    }

    private fun handleIncomingRelayMessage(rawJson: String) {
        val parsed = runCatching { mapAdapter.fromJson(rawJson) }.getOrNull() ?: return
        (parsed["wake_agent_online"] as? Boolean)?.let { _relayWakeOnline.value = it }
        (parsed["emergency_agent_online"] as? Boolean)?.let { _relayEmergencyOnline.value = it }

        val relayEvent = parsed["relay_event"]?.toString()
        when (relayEvent) {
            "pc_online" -> {
                val pcName = parsed["pc_name"]?.toString().orEmpty()
                relayPcOnline = true
                if (pcName.isNotBlank()) {
                    _sessionInfo.value = _sessionInfo.value.copy(serverName = pcName)
                }
                relayPcStatusSignal?.complete(true)
                relayPcStatusSignal = null
                return
            }
            "pc_offline" -> {
                relayPcOnline = false
                val reqId = parsed["req_id"]?.toString()
                if (!reqId.isNullOrBlank()) {
                    pendingRelayHttp.remove(reqId)?.completeExceptionally(
                        IllegalStateException(parsed["error"]?.toString() ?: "Target Windows PC is offline."),
                    )
                } else {
                    relayPcStatusSignal?.complete(false)
                    relayPcStatusSignal = null
                    if (_connectionState.value == ConnectionState.CONNECTED) {
                        _statusBanner.value = "Windows PC went offline on Remote Relay"
                        scheduleReconnect("PC offline")
                    }
                }
                return
            }
            "wake_agent_online" -> {
                _relayWakeOnline.value = true
                return
            }
            "wake_agent_offline" -> {
                _relayWakeOnline.value = false
                val reqId = parsed["request_id"]?.toString()
                if (!reqId.isNullOrBlank()) {
                    pendingWakeRequests.remove(reqId)?.completeExceptionally(
                        IllegalStateException(parsed["error"]?.toString() ?: "Wake Agent is offline."),
                    )
                }
                return
            }
            "emergency_agent_online" -> {
                _relayEmergencyOnline.value = true
                return
            }
            "emergency_agent_offline" -> {
                _relayEmergencyOnline.value = false
                val reqId = parsed["request_id"]?.toString()
                if (!reqId.isNullOrBlank()) {
                    pendingEmergencyRequests.remove(reqId)?.completeExceptionally(
                        IllegalStateException(parsed["error"]?.toString() ?: "Emergency Control Agent is offline."),
                    )
                    pendingEmergencyStatusQueries.remove(reqId)?.complete(EmergencyStatusResponse(online = false, error = "Emergency Control Agent is offline."))
                }
                return
            }
        }

        when (parsed["type"]?.toString()) {
            "relay_http_res" -> {
                val reqId = parsed["req_id"]?.toString() ?: return
                val status = (parsed["status"] as? Number)?.toInt() ?: 500
                val bodyStr = parsed["body"]?.toString().orEmpty()
                val bodyB64 = parsed["body_b64"]?.toString().orEmpty()
                val rawBytes = if (bodyB64.isNotEmpty()) {
                    Base64.decode(bodyB64, Base64.DEFAULT)
                } else {
                    bodyStr.toByteArray(Charsets.UTF_8)
                }
                pendingRelayHttp.remove(reqId)?.complete(HttpExecResult(status, bodyStr, rawBytes))
            }
            "relay_ws_out" -> {
                val envObj = parsed["envelope"] ?: return
                val envJson = mapAdapter.toJson(envObj as Map<String, Any?>)
                handleIncomingWsFrame(envJson)
            }
            "wake_response" -> {
                val reqId = parsed["request_id"]?.toString() ?: return
                val statusCode = (parsed["status_code"] as? Number)?.toInt() ?: 500
                val payloadMap = parsed["payload"] as? Map<String, Any?> ?: emptyMap()
                val payloadJson = mapAdapter.toJson(payloadMap)
                pendingWakeRequests.remove(reqId)?.complete(HttpExecResult(statusCode, payloadJson))
            }
            "emergency_response" -> {
                val reqId = parsed["request_id"]?.toString() ?: return
                val statusCode = (parsed["status_code"] as? Number)?.toInt() ?: 500
                val payloadMap = parsed["payload"] as? Map<String, Any?> ?: emptyMap()
                val payloadJson = mapAdapter.toJson(payloadMap)
                pendingEmergencyRequests.remove(reqId)?.complete(HttpExecResult(statusCode, payloadJson))
            }
            "emergency_status_response" -> {
                val reqId = parsed["request_id"]?.toString() ?: return
                val payloadMap = parsed["payload"] as? Map<String, Any?> ?: emptyMap()
                val payloadJson = mapAdapter.toJson(payloadMap)
                val statusObj = runCatching { emergencyStatusAdapter.fromJson(payloadJson) }.getOrNull()
                    ?: EmergencyStatusResponse(online = false)
                pendingEmergencyStatusQueries.remove(reqId)?.complete(statusObj)
            }
        }
    }

    private fun handleIncomingWsFrame(rawJson: String) {
        val env = runCatching { wsEnvelopeAdapter.fromJson(rawJson) }.getOrNull() ?: return
        val payloadJson = mapAdapter.toJson(env.payload)
        when (env.type) {
            "auth_ok" -> {
                val sName = env.payload["server_name"]?.toString().orEmpty()
                val winVer = env.payload["windows_version"]?.toString().orEmpty()
                val wsDir = env.payload["workspace_dir"]?.toString().orEmpty()
                val welcome = env.payload["welcome_message"]?.toString()
                    ?: "CONNECTO: Connected to ${sName.ifBlank { _sessionInfo.value.serverName }} successfully!"
                _sessionInfo.value = _sessionInfo.value.copy(
                    serverName = sName.ifBlank { _sessionInfo.value.serverName },
                    windowsVersion = winVer.ifBlank { _sessionInfo.value.windowsVersion },
                    workspaceDir = wsDir.ifBlank { _sessionInfo.value.workspaceDir },
                )
                _statusBanner.value = welcome
                _welcomeEvents.tryEmit(welcome)
            }
            "pong" -> {
                lastPongTs = System.currentTimeMillis()
                val clientTs = (env.payload["client_ts"] as? Number)?.toLong() ?: lastPongTs
                val rtt = (lastPongTs - clientTs).coerceAtLeast(1L)
                _sessionInfo.value = _sessionInfo.value.copy(latencyMs = rtt)
            }
            "telemetry_update" -> {
                runCatching { telemetryAdapter.fromJson(payloadJson) }.getOrNull()?.let {
                    _telemetry.value = it
                }
            }
            "power_status" -> {
                runCatching { powerStatusAdapter.fromJson(payloadJson) }.getOrNull()?.let {
                    _powerStatus.value = it
                }
            }
            "desktop_frame" -> {
                runCatching { desktopFrameAdapter.fromJson(payloadJson) }.getOrNull()?.let { frame ->
                    if (!frame.unchanged) {
                        _desktopFrame.value = frame
                    }
                    if (frame.ts > 0L) {
                        val delta = (System.currentTimeMillis() - frame.ts).coerceAtLeast(0L)
                        _desktopLatencyMs.value = delta
                    }
                }
            }
            "vip_status" -> {
                runCatching { vipStatusAdapter.fromJson(payloadJson) }.getOrNull()?.let { st ->
                    if (st.permissions.isNotEmpty()) {
                        _vipPermissions.value = st.permissions
                    }
                }
            }
            "clipboard_sync" -> {
                val text = env.payload["text"]?.toString().orEmpty()
                if (text.isNotEmpty()) _incomingClipboardText.value = text
            }
            "text_message" -> {
                val text = env.payload["text"]?.toString().orEmpty()
                if (text.isNotEmpty()) {
                    addPcNotification(
                        title = "Message from ${_sessionInfo.value.serverName}",
                        body = text,
                        category = "message",
                        severity = "info",
                    )
                }
            }
            "pc_notification" -> {
                addPcNotification(
                    title = env.payload["title"]?.toString() ?: "PC Notification",
                    body = env.payload["body"]?.toString().orEmpty(),
                    category = env.payload["category"]?.toString() ?: "system",
                    severity = env.payload["severity"]?.toString() ?: "info",
                )
            }
            "command_exec_result" -> {
                runCatching { commandExecResAdapter.fromJson(payloadJson) }.getOrNull()?.let {
                    _commandOutputEvents.tryEmit(it)
                }
            }
            "device_revoked" -> {
                _connectionState.value = ConnectionState.REVOKED
                _statusBanner.value = "Device access was revoked on Windows PC."
                disconnect(userInitiated = true)
            }
            "error" -> {
                val msg = env.payload["message"]?.toString() ?: "Protocol error"
                emitLog("ERROR", "SERVER", msg)
            }
        }
    }

    private fun addPcNotification(title: String, body: String, category: String, severity: String) {
        val item = PcNotificationItem(
            id = UUID.randomUUID().toString(),
            title = title,
            body = body,
            category = category,
            severity = severity,
            timestamp = System.currentTimeMillis(),
        )
        _incomingNotifications.value = (listOf(item) + _incomingNotifications.value).take(50)
    }

    fun sendWsMessage(type: String, payload: Map<String, Any?>): Boolean {
        val ws = activeWebSocket ?: return false
        val envelope = WsEnvelope(
            v = CONNECTO_PROTOCOL_VERSION,
            type = type,
            id = UUID.randomUUID().toString(),
            ts = System.currentTimeMillis(),
            payload = payload,
        )
        if (isRelayMode) {
            val wrapped = mapAdapter.toJson(
                mapOf(
                    "type" to "relay_ws_in",
                    "device_id" to currentDeviceId,
                    "envelope" to mapOf(
                        "v" to envelope.v,
                        "type" to envelope.type,
                        "id" to envelope.id,
                        "ts" to envelope.ts,
                        "payload" to envelope.payload,
                    ),
                ),
            )
            return ws.send(wrapped)
        }
        return ws.send(wsEnvelopeAdapter.toJson(envelope))
    }

    fun disconnect(userInitiated: Boolean = true) {
        manualDisconnectRequested = userInitiated
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        if (isRelayMode && activeWebSocket != null) {
            runCatching {
                activeWebSocket?.send(
                    mapAdapter.toJson(mapOf("type" to "relay_ws_close", "device_id" to currentDeviceId)),
                )
            }
        }
        activeWebSocket?.close(1000, "Client disconnected")
        activeWebSocket = null
        isRelayMode = false
        relayPcOnline = false
        pendingRelayHttp.values.forEach { it.cancel() }
        pendingRelayHttp.clear()
        _powerStatus.value = null
        _desktopFrame.value = null
        _desktopStatus.value = DesktopStatusResponse()
        if (_connectionState.value != ConnectionState.REVOKED) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _statusBanner.value = "Disconnected"
        }
        _telemetry.value = null
    }

    // ---------- Unified Local HTTPS / Remote Relay HTTP Transport ----------

    private suspend fun tryRefreshTokenDirect(
        client: OkHttpClient,
        host: String,
        port: Int,
        serverKey: String,
        deviceId: String,
        refreshToken: String,
    ): RefreshTokenResponse? {
        if (refreshToken.isBlank()) return null
        return runCatching {
            val body = refreshTokenReqAdapter.toJson(RefreshTokenRequest(deviceId, refreshToken))
                .toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("${baseUrl(host, port)}/api/v1/auth/refresh").post(body).build()
            client.newCall(req).execute().use { resp ->
                if (resp.code !in 200..299) return@use null
                val parsed = refreshTokenResAdapter.fromJson(resp.body?.string().orEmpty()) ?: return@use null
                if (!parsed.authorized || parsed.authToken.isBlank()) return@use null
                currentToken = parsed.authToken
                if (parsed.refreshToken.isNotBlank()) currentRefreshToken = parsed.refreshToken
                onTokensRefreshed?.invoke(
                    serverKey,
                    parsed.authToken,
                    parsed.refreshToken.ifBlank { refreshToken },
                    parsed.expiresAt,
                    parsed.refreshExpiresAt,
                )
                parsed
            }
        }.getOrNull()
    }

    private suspend fun tryRefreshAccessTokenInternal(): RefreshTokenResponse? {
        val rt = currentRefreshToken?.takeIf { it.isNotBlank() } ?: return null
        val devId = currentDeviceId.ifBlank { return null }
        val info = _sessionInfo.value
        val reqJson = refreshTokenReqAdapter.toJson(RefreshTokenRequest(devId, rt))
        val res = runCatching {
            executeApi(
                method = "POST",
                pathAndQuery = "/api/v1/auth/refresh",
                jsonBody = reqJson,
                authenticated = false,
                timeoutSeconds = 15,
                allowTokenRefresh = false,
            )
        }.getOrNull() ?: return null
        if (res.code !in 200..299) return null
        val parsed = runCatching { refreshTokenResAdapter.fromJson(res.text) }.getOrNull() ?: return null
        if (!parsed.authorized || parsed.authToken.isBlank()) return null
        currentToken = parsed.authToken
        if (parsed.refreshToken.isNotBlank()) currentRefreshToken = parsed.refreshToken
        onTokensRefreshed?.invoke(
            info.serverKey,
            parsed.authToken,
            parsed.refreshToken.ifBlank { rt },
            parsed.expiresAt,
            parsed.refreshExpiresAt,
        )
        return parsed
    }

    private suspend fun executeApi(
        method: String,
        pathAndQuery: String,
        jsonBody: String? = null,
        rawBytesBody: ByteArray? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        authenticated: Boolean = true,
        timeoutSeconds: Long = 35,
        allowTokenRefresh: Boolean = true,
    ): HttpExecResult = withContext(Dispatchers.IO) {
        val firstResult = if (isRelayMode) {
            val ws = activeWebSocket ?: error("Relay socket not connected")
            val reqId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<HttpExecResult>()
            pendingRelayHttp[reqId] = deferred

            val headers = extraHeaders.toMutableMap()
            if (authenticated) {
                val tok = currentToken ?: error("Not authenticated")
                headers["Authorization"] = "Bearer $tok"
                headers["X-Device-Id"] = currentDeviceId
            }
            if (jsonBody != null) {
                headers["Content-Type"] = "application/json"
            }

            val msgMap = mutableMapOf<String, Any?>(
                "type" to "relay_http_req",
                "req_id" to reqId,
                "method" to method,
                "path" to pathAndQuery,
                "headers" to headers,
            )
            if (rawBytesBody != null) {
                msgMap["body_b64"] = Base64.encodeToString(rawBytesBody, Base64.NO_WRAP)
            } else if (jsonBody != null) {
                msgMap["body"] = jsonBody
            }

            if (!ws.send(mapAdapter.toJson(msgMap))) {
                pendingRelayHttp.remove(reqId)
                error("Failed to send request through relay")
            }

            try {
                withTimeout(timeoutSeconds * 1000L) { deferred.await() }
            } catch (t: Throwable) {
                pendingRelayHttp.remove(reqId)
                throw t
            }
        } else {
            val base = pinnedClient ?: error("Not connected")
            val client = if (timeoutSeconds != 35L) {
                base.newBuilder().readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
            } else {
                base
            }
            val info = _sessionInfo.value
            val builder = Request.Builder().url("${baseUrl(info.host, info.port)}$pathAndQuery")
            if (authenticated) {
                val token = currentToken ?: error("Not authenticated")
                builder.header("Authorization", "Bearer $token")
                builder.header("X-Device-Id", currentDeviceId)
            }
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }

            when (method.uppercase()) {
                "GET" -> builder.get()
                "DELETE" -> builder.delete()
                "POST" -> {
                    val rb = when {
                        rawBytesBody != null -> rawBytesBody.toRequestBody("application/octet-stream".toMediaType())
                        jsonBody != null -> jsonBody.toRequestBody("application/json".toMediaType())
                        else -> ByteArray(0).toRequestBody()
                    }
                    builder.post(rb)
                }
                "PUT" -> {
                    val rb = rawBytesBody?.toRequestBody("application/octet-stream".toMediaType())
                        ?: (jsonBody ?: "").toRequestBody("application/json".toMediaType())
                    builder.put(rb)
                }
                else -> error("Unsupported HTTP method: $method")
            }

            client.newCall(builder.build()).execute().use { resp ->
                val rawBytes = resp.body?.bytes() ?: ByteArray(0)
                val text = rawBytes.toString(Charsets.UTF_8)
                HttpExecResult(resp.code, text, rawBytes)
            }
        }

        if (firstResult.code == 401 && authenticated && allowTokenRefresh && !currentRefreshToken.isNullOrBlank()) {
            val refreshed = tryRefreshAccessTokenInternal()
            if (refreshed != null) {
                return@withContext executeApi(
                    method = method,
                    pathAndQuery = pathAndQuery,
                    jsonBody = jsonBody,
                    rawBytesBody = rawBytesBody,
                    extraHeaders = extraHeaders,
                    authenticated = true,
                    timeoutSeconds = timeoutSeconds,
                    allowTokenRefresh = false,
                )
            }
        }
        firstResult
    }

    // ---------- Workspace File Browser & Smart Destination Manager ----------

    suspend fun listWorkspace(relPath: String): Result<WorkspaceListResponse> = runCatching {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val res = executeApi("GET", "/api/v1/files/list?path=$encoded")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        listAdapter.fromJson(res.text) ?: error("Malformed directory response")
    }

    suspend fun createWorkspaceFolder(relPath: String): Result<Unit> = runCatching {
        val json = mapAdapter.toJson(mapOf("path" to relPath))
        val res = executeApi("POST", "/api/v1/files/mkdir", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun renameWorkspaceItem(oldPath: String, newName: String): Result<Unit> = runCatching {
        val json = mapAdapter.toJson(mapOf("old_path" to oldPath, "new_name" to newName))
        val res = executeApi("POST", "/api/v1/files/rename", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun deleteWorkspaceItem(relPath: String): Result<Unit> = runCatching {
        val encoded = URLEncoder.encode(relPath, "UTF-8")
        val res = executeApi("DELETE", "/api/v1/files/delete?path=$encoded")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    // ---------- Chunked Two-Way File Transfer with Conflict Detection, Pause/Resume & SHA-256 ----------

    private fun updateTransfer(transferId: String, transform: (ActiveTransfer) -> ActiveTransfer) {
        val list = _activeTransfers.value.toMutableList()
        val idx = list.indexOfFirst { it.transferId == transferId }
        if (idx >= 0) {
            list[idx] = transform(list[idx])
            _activeTransfers.value = list
        }
    }

    private fun removeTransfer(transferId: String) {
        _activeTransfers.value = _activeTransfers.value.filterNot { it.transferId == transferId }
    }

    fun pauseTransfer(transferId: String) {
        transferControlFlags[transferId]?.paused?.set(true)
        updateTransfer(transferId) { it.copy(status = "PAUSED", speedBytesPerSec = 0) }
    }

    fun resumeTransfer(transferId: String) {
        transferControlFlags[transferId]?.paused?.set(false)
        updateTransfer(transferId) { it.copy(status = "IN_PROGRESS") }
    }

    fun cancelTransfer(transferId: String) {
        transferControlFlags[transferId]?.cancelled?.set(true)
        transferControlFlags[transferId]?.paused?.set(false)
        updateTransfer(transferId) { it.copy(status = "CANCELLED", speedBytesPerSec = 0) }
    }

    suspend fun uploadUriToPc(
        uri: Uri,
        targetDir: String,
        chunkSizeBytes: Int,
        conflictPolicy: String = "ask",
    ): Result<ActiveTransfer> = withContext(Dispatchers.IO) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            return@withContext Result.failure(IllegalStateException("Not connected to Windows PC."))
        }
        val resolver = context.contentResolver
        val (fileName, fileSize) = queryUriMetadata(resolver, uri)
        val tid = UUID.randomUUID().toString()
        val ctrl = TransferControl()
        transferControlFlags[tid] = ctrl

        val initial = ActiveTransfer(
            transferId = tid,
            fileName = fileName,
            direction = "PHONE_TO_PC",
            totalBytes = fileSize,
            bytesTransferred = 0L,
            speedBytesPerSec = 0L,
            status = "PREPARING",
        )
        _activeTransfers.value = listOf(initial) + _activeTransfers.value

        val result = runCatching {
            val sha256 = computeUriSha256(resolver, uri)
            updateTransfer(tid) { it.copy(sha256 = sha256, status = "IN_PROGRESS") }

            val initDto = UploadInitRequest(
                transferId = tid,
                filename = fileName,
                targetDir = targetDir,
                totalBytes = fileSize,
                sha256 = sha256,
                chunkSize = chunkSizeBytes,
                conflictPolicy = conflictPolicy,
            )
            val initRes = executeApi(
                method = "POST",
                pathAndQuery = "/api/v1/files/upload/init",
                jsonBody = uploadInitReqAdapter.toJson(initDto),
            )
            if (initRes.code == 409) {
                removeTransfer(tid)
                throw FileAlreadyExistsException(
                    fileName = fileName,
                    targetDir = targetDir,
                    message = extractErrorDetail(initRes.text, "File '$fileName' already exists."),
                )
            }
            if (initRes.code == 507) {
                error(extractErrorDetail(initRes.text, "Insufficient disk space on Windows PC."))
            }
            if (initRes.code == 403) {
                error(extractErrorDetail(initRes.text, "Permission denied in destination folder."))
            }
            if (initRes.code !in 200..299) {
                error(extractErrorDetail(initRes.text, "Upload init failed: HTTP ${initRes.code}"))
            }
            val initResp = uploadInitRespAdapter.fromJson(initRes.text) ?: error("Invalid init JSON")

            var offset = initResp.receivedBytes
            val effectiveChunk = if (isRelayMode) minOf(chunkSizeBytes, 512 * 1024) else chunkSizeBytes
            val buffer = ByteArray(effectiveChunk)
            resolver.openInputStream(uri)?.use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val s = input.skip(offset - skipped)
                    if (s <= 0) break
                    skipped += s
                }

                while (offset < fileSize) {
                    if (ctrl.cancelled.get()) {
                        runCatching { executeApi("POST", "/api/v1/files/upload/cancel?transfer_id=$tid") }
                        error("Transfer cancelled by user")
                    }
                    while (ctrl.paused.get() && !ctrl.cancelled.get()) {
                        delay(250)
                    }
                    if (ctrl.cancelled.get()) error("Transfer cancelled by user")

                    var readTotal = 0
                    while (readTotal < buffer.size) {
                        val r = input.read(buffer, readTotal, buffer.size - readTotal)
                        if (r < 0) break
                        readTotal += r
                    }
                    if (readTotal <= 0) break

                    val chunkStart = System.currentTimeMillis()
                    val chunkRes = executeApi(
                        method = "PUT",
                        pathAndQuery = "/api/v1/files/upload/chunk?transfer_id=$tid&offset=$offset",
                        rawBytesBody = buffer.copyOf(readTotal),
                    )
                    if (chunkRes.code !in 200..299) {
                        error("Chunk failed at $offset: ${extractErrorDetail(chunkRes.text, "HTTP ${chunkRes.code}")}")
                    }
                    offset += readTotal
                    val elapsedMs = (System.currentTimeMillis() - chunkStart).coerceAtLeast(1L)
                    val speed = (readTotal * 1000L) / elapsedMs
                    updateTransfer(tid) {
                        it.copy(
                            bytesTransferred = offset,
                            speedBytesPerSec = speed,
                            status = if (ctrl.paused.get()) "PAUSED" else "IN_PROGRESS",
                        )
                    }
                }
            } ?: error("Cannot open selected file URI")

            updateTransfer(tid) { it.copy(status = "VERIFYING", speedBytesPerSec = 0) }
            val completeRes = executeApi("POST", "/api/v1/files/upload/complete?transfer_id=$tid", timeoutSeconds = 60)
            if (completeRes.code !in 200..299) {
                error("Integrity check failed: ${extractErrorDetail(completeRes.text, "HTTP ${completeRes.code}")}")
            }
            val completeResp = uploadCompleteAdapter.fromJson(completeRes.text) ?: error("Invalid complete JSON")

            val done = ActiveTransfer(
                transferId = tid,
                fileName = fileName,
                direction = "PHONE_TO_PC",
                totalBytes = fileSize,
                bytesTransferred = fileSize,
                speedBytesPerSec = 0L,
                status = "COMPLETED",
                sha256 = completeResp.sha256,
                verified = completeResp.sha256.equals(sha256, ignoreCase = true),
            )
            updateTransfer(tid) { done }
            _transferCompletionEvents.tryEmit(done)
            done
        }.onFailure { err ->
            if (err !is FileAlreadyExistsException) {
                val cancelled = ctrl.cancelled.get()
                val failed = _activeTransfers.value.firstOrNull { it.transferId == tid }?.copy(
                    status = if (cancelled) "CANCELLED" else "ERROR",
                    speedBytesPerSec = 0,
                    errorMessage = err.message,
                )
                if (failed != null) {
                    updateTransfer(tid) { failed }
                    _transferCompletionEvents.tryEmit(failed)
                }
                emitLog("ERROR", "UPLOAD", "$fileName failed: ${err.message}")
            }
        }
        transferControlFlags.remove(tid)
        result
    }

    suspend fun downloadFileFromPc(remotePath: String): Result<ActiveTransfer> = withContext(Dispatchers.IO) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            return@withContext Result.failure(IllegalStateException("Not connected to Windows PC."))
        }
        val tid = UUID.randomUUID().toString()
        val ctrl = TransferControl()
        transferControlFlags[tid] = ctrl
        val encoded = URLEncoder.encode(remotePath, "UTF-8")

        val stagingFile = File(context.cacheDir, "connecto_dl_$tid.part")
        val initial = ActiveTransfer(
            transferId = tid,
            fileName = remotePath.substringAfterLast('/'),
            direction = "PC_TO_PHONE",
            totalBytes = 0L,
            bytesTransferred = 0L,
            speedBytesPerSec = 0L,
            status = "PREPARING",
        )
        _activeTransfers.value = listOf(initial) + _activeTransfers.value

        val result = runCatching {
            val infoRes = executeApi("GET", "/api/v1/files/info?path=$encoded")
            if (infoRes.code !in 200..299) error(extractErrorDetail(infoRes.text, "HTTP ${infoRes.code}"))
            val info = fileInfoAdapter.fromJson(infoRes.text) ?: error("Invalid file info")
            updateTransfer(tid) {
                it.copy(
                    fileName = info.name,
                    totalBytes = info.size,
                    sha256 = info.sha256,
                    status = "IN_PROGRESS",
                )
            }

            var downloaded = 0L
            val chunkWindow = if (isRelayMode) 512 * 1024L else 1024 * 1024L
            RandomAccessFile(stagingFile, "rw").use { raf ->
                while (downloaded < info.size) {
                    if (ctrl.cancelled.get()) error("Download cancelled")
                    while (ctrl.paused.get() && !ctrl.cancelled.get()) {
                        delay(250)
                    }
                    if (ctrl.cancelled.get()) error("Download cancelled")

                    val rangeEnd = minOf(info.size - 1, downloaded + chunkWindow - 1)
                    val startMs = System.currentTimeMillis()
                    val dlRes = executeApi(
                        method = "GET",
                        pathAndQuery = "/api/v1/files/download?path=$encoded",
                        extraHeaders = mapOf("Range" to "bytes=$downloaded-$rangeEnd"),
                        timeoutSeconds = 60,
                    )
                    if (dlRes.code != 200 && dlRes.code != 206) {
                        error("Download failed: ${extractErrorDetail(dlRes.text, "HTTP ${dlRes.code}")}")
                    }
                    raf.seek(downloaded)
                    raf.write(dlRes.bytes)
                    downloaded += dlRes.bytes.size

                    val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    val speed = (dlRes.bytes.size * 1000L) / elapsedMs
                    updateTransfer(tid) {
                        it.copy(
                            bytesTransferred = downloaded,
                            speedBytesPerSec = speed.coerceAtLeast(0),
                            status = if (ctrl.paused.get()) "PAUSED" else "IN_PROGRESS",
                        )
                    }
                    if (dlRes.bytes.isEmpty()) break
                }
            }

            updateTransfer(tid) { it.copy(status = "VERIFYING", speedBytesPerSec = 0) }
            val actualSha = computeFileSha256(stagingFile)
            if (!actualSha.equals(info.sha256, ignoreCase = true)) {
                error("SHA-256 verification failed! Expected ${info.sha256}, got $actualSha")
            }

            saveDownloadedFileToDownloads(stagingFile, info.name, info.mimeType)
            stagingFile.delete()

            val done = ActiveTransfer(
                transferId = tid,
                fileName = info.name,
                direction = "PC_TO_PHONE",
                totalBytes = info.size,
                bytesTransferred = info.size,
                speedBytesPerSec = 0L,
                status = "COMPLETED",
                sha256 = actualSha,
                verified = true,
            )
            updateTransfer(tid) { done }
            _transferCompletionEvents.tryEmit(done)
            done
        }.onFailure { err ->
            stagingFile.delete()
            val cancelled = ctrl.cancelled.get()
            val failed = _activeTransfers.value.firstOrNull { it.transferId == tid }?.copy(
                status = if (cancelled) "CANCELLED" else "ERROR",
                speedBytesPerSec = 0,
                errorMessage = err.message,
            )
            if (failed != null) {
                updateTransfer(tid) { failed }
                _transferCompletionEvents.tryEmit(failed)
            }
            emitLog("ERROR", "DOWNLOAD", "$remotePath failed: ${err.message}")
        }
        transferControlFlags.remove(tid)
        result
    }

    private fun saveDownloadedFileToDownloads(source: File, fileName: String, mimeType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/CONNECTO")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create MediaStore Download entry")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        } else {
            val appDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(appDownloads, "CONNECTO").apply { mkdirs() }
            val dest = File(dir, fileName)
            source.inputStream().use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out) }
            }
        }
    }

    // ---------- Clipboard, Text, Commands ----------

    suspend fun sendClipboardToPc(text: String): Result<Unit> = runCatching {
        val json = mapAdapter.toJson(mapOf("text" to text))
        val res = executeApi("POST", "/api/v1/clipboard", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun fetchClipboardFromPc(): Result<String> = runCatching {
        val res = executeApi("GET", "/api/v1/clipboard")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val parsed = mapAdapter.fromJson(res.text)
        val text = parsed?.get("text")?.toString().orEmpty()
        _incomingClipboardText.value = text
        text
    }

    suspend fun sendTextToPc(text: String): Result<Unit> = runCatching {
        val json = mapAdapter.toJson(mapOf("text" to text))
        val res = executeApi("POST", "/api/v1/text", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun fetchCommandsList(): Result<CommandsListResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/commands/list")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        commandsListAdapter.fromJson(res.text) ?: error("Invalid commands JSON")
    }

    suspend fun executeCommand(
        commandId: String,
        scriptName: String? = null,
        args: List<String> = emptyList(),
    ): Result<CommandExecResult> = runCatching {
        val json = commandExecReqAdapter.toJson(CommandExecBodyDto(commandId, scriptName, args))
        val res = executeApi("POST", "/api/v1/commands/execute", jsonBody = json, timeoutSeconds = 65)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val result = commandExecResAdapter.fromJson(res.text) ?: error("Invalid command output")
        _commandOutputEvents.tryEmit(result)
        result
    }

    // ---------- V2 Security Password, Relay Config, Trusted Devices, Apps & Power ----------

    suspend fun fetchSecurityStatus(): Result<SecurityStatusResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/security/status")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        securityStatusAdapter.fromJson(res.text) ?: error("Invalid security status response")
    }

    suspend fun setSecurityPassphrase(
        newPassphrase: String,
        currentPassphrase: String? = null,
    ): Result<Unit> = runCatching {
        val json = passphraseSetAdapter.toJson(
            PassphraseSetDto(newPassphrase = newPassphrase, currentPassphrase = currentPassphrase?.takeIf { it.isNotBlank() }),
        )
        val res = executeApi("POST", "/api/v1/security/passphrase", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "Failed to update password (HTTP ${res.code})"))
    }

    suspend fun configureServerRelay(
        enabled: Boolean,
        relayUrl: String,
        relayId: String,
        relaySecret: String,
    ): Result<Unit> = runCatching {
        val json = relayConfigReqAdapter.toJson(RelayConfigRequest(enabled, relayUrl, relayId, relaySecret))
        val res = executeApi("POST", "/api/v1/security/relay", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "Failed to save relay config (HTTP ${res.code})"))
    }

    suspend fun fetchTrustedDevices(): Result<List<TrustedDeviceDto>> = runCatching {
        val res = executeApi("GET", "/api/v1/devices/list")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        (trustedDevicesAdapter.fromJson(res.text) ?: error("Invalid devices JSON")).devices
    }

    suspend fun revokeRemoteDevice(deviceId: String): Result<Unit> = runCatching {
        val json = deviceRevokeAdapter.toJson(DeviceRevokeRequest(deviceId))
        val res = executeApi("POST", "/api/v1/devices/revoke", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun fetchRunningApps(): Result<List<RunningAppDto>> = runCatching {
        val res = executeApi("GET", "/api/v1/apps/list")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        (runningAppsAdapter.fromJson(res.text) ?: error("Invalid apps JSON")).apps
    }

    suspend fun requestCloseApp(pid: Int, processName: String): Result<String> = runCatching {
        val json = appCloseReqAdapter.toJson(AppCloseRequest(pid, processName))
        val res = executeApi("POST", "/api/v1/apps/close", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "Close failed (HTTP ${res.code})"))
        (appCloseResAdapter.fromJson(res.text) ?: error("Invalid close response")).message
    }

    suspend fun fetchPowerStatus(): Result<PowerStatusResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/power/status")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val status = powerStatusAdapter.fromJson(res.text) ?: error("Invalid power status JSON")
        _powerStatus.value = status
        status
    }

    suspend fun sendPowerAction(
        action: String,
        delaySeconds: Int = 30,
        confirmed: Boolean = true,
        pcPassphrase: String? = null,
    ): Result<PowerStatusResponse> = runCatching {
        var nonce: String? = null
        var proofHex: String? = null
        if (!pcPassphrase.isNullOrBlank() && action != "cancel") {
            val chalJson = authChallengeReqAdapter.toJson(AuthChallengeRequest(currentDeviceId))
            val chalRes = executeApi("POST", "/api/v1/auth/challenge", jsonBody = chalJson, authenticated = false)
            if (chalRes.code in 200..299) {
                val challenge = authChallengeResAdapter.fromJson(chalRes.text) ?: error("Invalid challenge")
                nonce = challenge.nonce
                proofHex = PassphraseCrypto.computeChallengeProofHex(
                    passphrase = pcPassphrase,
                    saltHex = challenge.saltHex,
                    iterations = challenge.iterations,
                    nonce = challenge.nonce,
                    deviceId = currentDeviceId,
                )
            }
        }
        val json = powerActionReqAdapter.toJson(PowerActionRequest(action, delaySeconds, confirmed, nonce, proofHex))
        val res = executeApi("POST", "/api/v1/power/action", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "Power action failed (HTTP ${res.code})"))
        val status = powerStatusAdapter.fromJson(res.text) ?: error("Invalid power response")
        _powerStatus.value = status
        status
    }

    suspend fun refreshTelemetrySnapshotOnce(): Result<TelemetrySnapshot> = runCatching {
        val res = executeApi("GET", "/api/v1/system/snapshot")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val snap = telemetryAdapter.fromJson(res.text) ?: error("Invalid telemetry response")
        _telemetry.value = snap
        snap
    }

    // ---------- V3 Multi-Drive Windows File Manager ----------

    suspend fun fetchDrives(force: Boolean = false): Result<DrivesListResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/fs/drives?force=$force")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        drivesListAdapter.fromJson(res.text) ?: error("Invalid drives JSON")
    }

    suspend fun setAuthorizedDrives(drives: List<String>): Result<DrivesListResponse> = runCatching {
        val json = drivesAuthAdapter.toJson(DrivesAuthRequest(drives))
        val res = executeApi("POST", "/api/v1/fs/authorized_drives", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        drivesListAdapter.fromJson(res.text) ?: error("Invalid drives JSON")
    }

    suspend fun listFsPath(
        path: String,
        offset: Int = 0,
        limit: Int = 250,
    ): Result<FsListResponse> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val urlPath = "/api/v1/fs/list?path=$encoded&offset=${offset.coerceAtLeast(0)}&limit=${limit.coerceIn(25, 1000)}"
        var lastErr: Throwable? = null
        for (attempt in 0 until 2) {
            coroutineContext.ensureActive()
            try {
                val res = executeApi("GET", urlPath, timeoutSeconds = 30)
                if (res.code == 403) {
                    return@withContext Result.failure(
                        SecurityException(extractErrorDetail(res.text, "Access denied to Windows path.")),
                    )
                }
                if (res.code == 404) {
                    return@withContext Result.failure(
                        IllegalStateException(extractErrorDetail(res.text, "Folder not found on Windows PC.")),
                    )
                }
                if (res.code !in 200..299) {
                    val detail = extractErrorDetail(res.text, "HTTP ${res.code}")
                    if (res.code in 500..599 && attempt == 0) {
                        delay(300)
                        continue
                    }
                    return@withContext Result.failure(IllegalStateException(detail))
                }
                val parsed = fsListAdapter.fromJson(res.text)
                    ?: return@withContext Result.failure(IllegalStateException("Malformed directory listing"))
                return@withContext Result.success(parsed)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastErr = t
                if (attempt == 0) delay(300)
            }
        }
        Result.failure(lastErr ?: IllegalStateException("Failed to load Windows folder"))
    }

    suspend fun createFsFolder(path: String): Result<Unit> = runCatching {
        val json = mapAdapter.toJson(mapOf("path" to path))
        val res = executeApi("POST", "/api/v1/fs/mkdir", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun createFsFile(path: String, content: String = "", conflictPolicy: String = "ask"): Result<Unit> = runCatching {
        val json = fsCreateFileAdapter.toJson(FsCreateFileRequest(path, content, conflictPolicy))
        val res = executeApi("POST", "/api/v1/fs/create_file", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun renameFsItem(oldPath: String, newName: String): Result<Unit> = runCatching {
        val json = fsRenameAdapter.toJson(FsRenameRequest(oldPath, newName))
        val res = executeApi("POST", "/api/v1/fs/rename", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun moveFsItem(srcPath: String, destDir: String, conflictPolicy: String = "ask"): Result<Unit> = runCatching {
        val json = fsMoveCopyAdapter.toJson(FsMoveCopyRequest(srcPath, destDir, conflictPolicy))
        val res = executeApi("POST", "/api/v1/fs/move", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun copyFsItem(srcPath: String, destDir: String, conflictPolicy: String = "ask"): Result<Unit> = runCatching {
        val json = fsMoveCopyAdapter.toJson(FsMoveCopyRequest(srcPath, destDir, conflictPolicy))
        val res = executeApi("POST", "/api/v1/fs/copy", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun deleteFsItem(path: String, permanent: Boolean = false): Result<Unit> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val res = executeApi("DELETE", "/api/v1/fs/delete?path=$encoded&permanent=$permanent")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun searchFs(root: String, query: String): Result<FsSearchResponse> = runCatching {
        val encRoot = URLEncoder.encode(root, "UTF-8")
        val encQuery = URLEncoder.encode(query, "UTF-8")
        val res = executeApi("GET", "/api/v1/fs/search?root=$encRoot&query=$encQuery")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        fsSearchAdapter.fromJson(res.text) ?: error("Invalid search response")
    }

    suspend fun fetchFsProperties(path: String): Result<FsPropertiesResponse> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val res = executeApi("GET", "/api/v1/fs/properties?path=$encoded", timeoutSeconds = 60)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        fsPropsAdapter.fromJson(res.text) ?: error("Invalid properties JSON")
    }

    suspend fun uploadUriToFsPath(
        uri: Uri,
        targetDir: String,
        chunkSizeBytes: Int,
        conflictPolicy: String = "ask",
    ): Result<ActiveTransfer> = withContext(Dispatchers.IO) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            return@withContext Result.failure(IllegalStateException("Not connected to Windows PC."))
        }
        val resolver = context.contentResolver
        val (fileName, fileSize) = queryUriMetadata(resolver, uri)
        val tid = UUID.randomUUID().toString()
        val ctrl = TransferControl()
        transferControlFlags[tid] = ctrl

        val initial = ActiveTransfer(
            transferId = tid,
            fileName = fileName,
            direction = "PHONE_TO_PC",
            totalBytes = fileSize,
            bytesTransferred = 0L,
            speedBytesPerSec = 0L,
            status = "PREPARING",
        )
        _activeTransfers.value = listOf(initial) + _activeTransfers.value

        val result = runCatching {
            val sha256 = computeUriSha256(resolver, uri)
            updateTransfer(tid) { it.copy(sha256 = sha256, status = "IN_PROGRESS") }

            val initDto = UploadInitRequest(
                transferId = tid,
                filename = fileName,
                targetDir = targetDir,
                totalBytes = fileSize,
                sha256 = sha256,
                chunkSize = chunkSizeBytes,
                conflictPolicy = conflictPolicy,
            )
            val initRes = executeApi("POST", "/api/v1/fs/upload/init", jsonBody = uploadInitReqAdapter.toJson(initDto))
            if (initRes.code == 409) {
                removeTransfer(tid)
                throw FileAlreadyExistsException(
                    fileName = fileName,
                    targetDir = targetDir,
                    message = extractErrorDetail(initRes.text, "File '$fileName' already exists."),
                )
            }
            if (initRes.code !in 200..299) {
                error(extractErrorDetail(initRes.text, "Upload init failed (HTTP ${initRes.code})"))
            }
            val initResp = uploadInitRespAdapter.fromJson(initRes.text) ?: error("Invalid init JSON")

            var offset = initResp.receivedBytes
            val effectiveChunk = if (isRelayMode) minOf(chunkSizeBytes, 512 * 1024) else chunkSizeBytes
            val buffer = ByteArray(effectiveChunk)
            resolver.openInputStream(uri)?.use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val s = input.skip(offset - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                while (offset < fileSize) {
                    if (ctrl.cancelled.get()) {
                        runCatching { executeApi("POST", "/api/v1/fs/upload/cancel?transfer_id=$tid") }
                        error("Transfer cancelled by user")
                    }
                    while (ctrl.paused.get() && !ctrl.cancelled.get()) {
                        delay(250)
                    }
                    if (ctrl.cancelled.get()) error("Transfer cancelled by user")

                    var readTotal = 0
                    while (readTotal < buffer.size) {
                        val r = input.read(buffer, readTotal, buffer.size - readTotal)
                        if (r < 0) break
                        readTotal += r
                    }
                    if (readTotal <= 0) break

                    val chunkStart = System.currentTimeMillis()
                    val chunkRes = executeApi(
                        method = "PUT",
                        pathAndQuery = "/api/v1/fs/upload/chunk?transfer_id=$tid&offset=$offset",
                        rawBytesBody = buffer.copyOf(readTotal),
                    )
                    if (chunkRes.code !in 200..299) {
                        error("Chunk failed: ${extractErrorDetail(chunkRes.text, "HTTP ${chunkRes.code}")}")
                    }
                    offset += readTotal
                    val elapsedMs = (System.currentTimeMillis() - chunkStart).coerceAtLeast(1L)
                    updateTransfer(tid) {
                        it.copy(
                            bytesTransferred = offset,
                            speedBytesPerSec = (readTotal * 1000L) / elapsedMs,
                            status = if (ctrl.paused.get()) "PAUSED" else "IN_PROGRESS",
                        )
                    }
                }
            } ?: error("Cannot open selected file URI")

            updateTransfer(tid) { it.copy(status = "VERIFYING", speedBytesPerSec = 0) }
            val completeRes = executeApi("POST", "/api/v1/fs/upload/complete?transfer_id=$tid", timeoutSeconds = 60)
            if (completeRes.code !in 200..299) {
                error("Integrity check failed: ${extractErrorDetail(completeRes.text, "HTTP ${completeRes.code}")}")
            }
            val completeResp = uploadCompleteAdapter.fromJson(completeRes.text) ?: error("Invalid complete JSON")

            val done = ActiveTransfer(
                transferId = tid,
                fileName = fileName,
                direction = "PHONE_TO_PC",
                totalBytes = fileSize,
                bytesTransferred = fileSize,
                speedBytesPerSec = 0L,
                status = "COMPLETED",
                sha256 = completeResp.sha256,
                verified = completeResp.sha256.equals(sha256, ignoreCase = true),
            )
            updateTransfer(tid) { done }
            _transferCompletionEvents.tryEmit(done)
            done
        }.onFailure { err ->
            if (err !is FileAlreadyExistsException) {
                val cancelled = ctrl.cancelled.get()
                val failed = _activeTransfers.value.firstOrNull { it.transferId == tid }?.copy(
                    status = if (cancelled) "CANCELLED" else "ERROR",
                    speedBytesPerSec = 0,
                    errorMessage = err.message,
                )
                if (failed != null) {
                    updateTransfer(tid) { failed }
                    _transferCompletionEvents.tryEmit(failed)
                }
            }
        }
        transferControlFlags.remove(tid)
        result
    }

    suspend fun downloadFsFileFromPc(remotePath: String): Result<ActiveTransfer> = withContext(Dispatchers.IO) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            return@withContext Result.failure(IllegalStateException("Not connected to Windows PC."))
        }
        val tid = UUID.randomUUID().toString()
        val ctrl = TransferControl()
        transferControlFlags[tid] = ctrl
        val encoded = URLEncoder.encode(remotePath, "UTF-8")

        val stagingFile = File(context.cacheDir, "connecto_fsdl_$tid.part")
        val initial = ActiveTransfer(
            transferId = tid,
            fileName = remotePath.replace('\\', '/').substringAfterLast('/'),
            direction = "PC_TO_PHONE",
            totalBytes = 0L,
            bytesTransferred = 0L,
            speedBytesPerSec = 0L,
            status = "PREPARING",
        )
        _activeTransfers.value = listOf(initial) + _activeTransfers.value

        val result = runCatching {
            val infoRes = executeApi("GET", "/api/v1/fs/info?path=$encoded")
            if (infoRes.code !in 200..299) error(extractErrorDetail(infoRes.text, "HTTP ${infoRes.code}"))
            val info = fileInfoAdapter.fromJson(infoRes.text) ?: error("Invalid file info")
            updateTransfer(tid) {
                it.copy(fileName = info.name, totalBytes = info.size, sha256 = info.sha256, status = "IN_PROGRESS")
            }

            var downloaded = 0L
            val chunkWindow = if (isRelayMode) 512 * 1024L else 1024 * 1024L
            RandomAccessFile(stagingFile, "rw").use { raf ->
                while (downloaded < info.size) {
                    if (ctrl.cancelled.get()) error("Download cancelled")
                    while (ctrl.paused.get() && !ctrl.cancelled.get()) {
                        delay(250)
                    }
                    if (ctrl.cancelled.get()) error("Download cancelled")
                    val rangeEnd = minOf(info.size - 1, downloaded + chunkWindow - 1)
                    val startMs = System.currentTimeMillis()
                    val dlRes = executeApi(
                        method = "GET",
                        pathAndQuery = "/api/v1/fs/download?path=$encoded",
                        extraHeaders = mapOf("Range" to "bytes=$downloaded-$rangeEnd"),
                        timeoutSeconds = 60,
                    )
                    if (dlRes.code != 200 && dlRes.code != 206) {
                        error("Download failed: ${extractErrorDetail(dlRes.text, "HTTP ${dlRes.code}")}")
                    }
                    raf.seek(downloaded)
                    raf.write(dlRes.bytes)
                    downloaded += dlRes.bytes.size
                    val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    updateTransfer(tid) {
                        it.copy(
                            bytesTransferred = downloaded,
                            speedBytesPerSec = (dlRes.bytes.size * 1000L) / elapsedMs,
                            status = if (ctrl.paused.get()) "PAUSED" else "IN_PROGRESS",
                        )
                    }
                    if (dlRes.bytes.isEmpty()) break
                }
            }

            updateTransfer(tid) { it.copy(status = "VERIFYING", speedBytesPerSec = 0) }
            val actualSha = computeFileSha256(stagingFile)
            if (!actualSha.equals(info.sha256, ignoreCase = true)) {
                error("SHA-256 verification failed!")
            }

            saveDownloadedFileToDownloads(stagingFile, info.name, info.mimeType)
            stagingFile.delete()

            val done = ActiveTransfer(
                transferId = tid,
                fileName = info.name,
                direction = "PC_TO_PHONE",
                totalBytes = info.size,
                bytesTransferred = info.size,
                speedBytesPerSec = 0L,
                status = "COMPLETED",
                sha256 = actualSha,
                verified = true,
            )
            updateTransfer(tid) { done }
            _transferCompletionEvents.tryEmit(done)
            done
        }.onFailure { err ->
            stagingFile.delete()
            val cancelled = ctrl.cancelled.get()
            val failed = _activeTransfers.value.firstOrNull { it.transferId == tid }?.copy(
                status = if (cancelled) "CANCELLED" else "ERROR",
                speedBytesPerSec = 0,
                errorMessage = err.message,
            )
            if (failed != null) {
                updateTransfer(tid) { failed }
                _transferCompletionEvents.tryEmit(failed)
            }
        }
        transferControlFlags.remove(tid)
        result
    }

    // ---------- V3 VIP REQUEST & Permissions ----------

    suspend fun fetchVipPermissions(): Result<Map<String, Boolean>> = runCatching {
        val res = executeApi("GET", "/api/v1/vip/permissions")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val parsed = vipPermsAdapter.fromJson(res.text) ?: error("Invalid VIP permissions JSON")
        _vipPermissions.value = parsed.permissions
        parsed.permissions
    }

    suspend fun submitVipRequest(
        scopes: List<String>,
        reason: String,
        pcPassphrase: String? = null,
    ): Result<VipRequestResponse> = runCatching {
        var nonce: String? = null
        var proofHex: String? = null
        if (!pcPassphrase.isNullOrBlank()) {
            val chalJson = authChallengeReqAdapter.toJson(AuthChallengeRequest(currentDeviceId))
            val chalRes = executeApi("POST", "/api/v1/auth/challenge", jsonBody = chalJson, authenticated = false)
            if (chalRes.code in 200..299) {
                val challenge = authChallengeResAdapter.fromJson(chalRes.text) ?: error("Invalid challenge")
                nonce = challenge.nonce
                proofHex = PassphraseCrypto.computeChallengeProofHex(
                    passphrase = pcPassphrase,
                    saltHex = challenge.saltHex,
                    iterations = challenge.iterations,
                    nonce = challenge.nonce,
                    deviceId = currentDeviceId,
                )
            }
        }
        val json = vipReqAdapter.toJson(VipRequestDto(scopes, reason, nonce, proofHex))
        val res = executeApi("POST", "/api/v1/vip/request", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "VIP request failed (HTTP ${res.code})"))
        vipReqResAdapter.fromJson(res.text) ?: error("Invalid VIP response")
    }

    suspend fun pollVipStatusUntilResolved(requestId: String, timeoutSeconds: Int = 92): Result<VipStatusResponse> = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
        while (System.currentTimeMillis() < deadline && isActive) {
            val res = runCatching {
                val r = executeApi("GET", "/api/v1/vip/status/$requestId")
                if (r.code !in 200..299) error(extractErrorDetail(r.text, "HTTP ${r.code}"))
                vipStatusAdapter.fromJson(r.text) ?: error("Invalid VIP status JSON")
            }
            if (res.isFailure) return@withContext res
            val st = res.getOrThrow()
            if (st.permissions.isNotEmpty()) {
                _vipPermissions.value = st.permissions
            }
            if (st.status != "pending") {
                return@withContext Result.success(st)
            }
            delay(1000)
        }
        Result.failure(IllegalStateException("VIP Request expired waiting for Windows PC approval."))
    }

    suspend fun revokeVipScopes(scopes: List<String>): Result<Map<String, Boolean>> = runCatching {
        val json = vipRevokeAdapter.toJson(VipRevokeRequest(scopes))
        val res = executeApi("POST", "/api/v1/vip/revoke", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val parsed = vipPermsAdapter.fromJson(res.text) ?: error("Invalid revoke response")
        _vipPermissions.value = parsed.permissions
        parsed.permissions
    }

    // ---------- V3 Remote Desktop Viewing & Input Control ----------

    suspend fun fetchDesktopStatus(): Result<DesktopStatusResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/desktop/status")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        val st = desktopStatusAdapter.fromJson(res.text) ?: error("Invalid desktop status")
        _desktopStatus.value = st
        st
    }

    fun startDesktopStream(quality: String, controlEnabled: Boolean = false): Boolean {
        _desktopStatus.value = _desktopStatus.value.copy(
            streaming = true,
            paused = false,
            quality = quality,
            controlEnabled = controlEnabled,
        )
        return sendWsMessage(
            "desktop_stream_start",
            mapOf("quality" to quality, "control_enabled" to controlEnabled),
        )
    }

    fun setDesktopPaused(paused: Boolean): Boolean {
        _desktopStatus.value = _desktopStatus.value.copy(paused = paused)
        return sendWsMessage(if (paused) "desktop_pause" else "desktop_resume", emptyMap())
    }

    fun stopDesktopStream() {
        sendWsMessage("desktop_stream_stop", emptyMap())
        _desktopStatus.value = _desktopStatus.value.copy(streaming = false, paused = false, controlEnabled = false)
        _desktopFrame.value = null
    }

    fun sendPhoneScreenStart(width: Int, height: Int): Boolean =
        sendWsMessage("phone_screen_start", mapOf("width" to width, "height" to height))

    fun sendPhoneScreenFrame(imageB64: String, width: Int, height: Int, ts: Long): Boolean =
        sendWsMessage(
            "phone_screen_frame",
            mapOf("image_b64" to imageB64, "width" to width, "height" to height, "ts" to ts),
        )

    fun sendPhoneScreenStop(): Boolean =
        sendWsMessage("phone_screen_stop", emptyMap())

    suspend fun toggleRemoteDesktopControl(enabled: Boolean): Result<Boolean> = runCatching {
        val json = desktopCtrlAdapter.toJson(DesktopControlToggleRequest(enabled))
        val res = executeApi("POST", "/api/v1/desktop/control", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        _desktopStatus.value = _desktopStatus.value.copy(controlEnabled = enabled)
        enabled
    }

    suspend fun sendRemoteDesktopInput(req: DesktopInputRequest): Result<Unit> = runCatching {
        val sentWs = if (activeWebSocket != null) {
            sendWsMessage(
                "desktop_input",
                mapOf(
                    "action" to req.action,
                    "x" to req.x,
                    "y" to req.y,
                    "delta_y" to req.deltaY,
                    "key" to req.key,
                    "text" to req.text,
                ),
            )
        } else false
        if (!sentWs) {
            val json = desktopInputAdapter.toJson(req)
            val res = executeApi("POST", "/api/v1/desktop/input", jsonBody = json)
            if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        }
    }

    // ---------- V4 PC Activity Monitor, Chrome Tabs, Diagnostics & Per-Device Agent Toggles ----------

    suspend fun fetchActivityOverview(): Result<ActivityOverviewResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/activity/overview")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        activityOverviewAdapter.fromJson(res.text) ?: error("Invalid activity overview JSON")
    }

    suspend fun fetchChromeTabs(): Result<ChromeTabsResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/activity/chrome_tabs")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        chromeTabsAdapter.fromJson(res.text) ?: error("Invalid Chrome tabs JSON")
    }

    suspend fun setChromeTabsConfig(enabled: Boolean, includeIncognito: Boolean = false): Result<ChromeConfigResponse> = runCatching {
        val json = chromeConfigReqAdapter.toJson(ChromeConfigRequest(enabled, includeIncognito))
        val res = executeApi("POST", "/api/v1/activity/chrome_config", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        chromeConfigResAdapter.fromJson(res.text) ?: error("Invalid Chrome config JSON")
    }

    suspend fun setDeviceWakeAllowed(deviceId: String, allowed: Boolean): Result<Unit> = runCatching {
        val json = deviceAllowAdapter.toJson(DeviceAllowRequest(deviceId, allowed))
        val res = executeApi("POST", "/api/v1/vip/wake_allow", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun setDeviceEmergencyAllowed(deviceId: String, allowed: Boolean): Result<Unit> = runCatching {
        val json = deviceAllowAdapter.toJson(DeviceAllowRequest(deviceId, allowed))
        val res = executeApi("POST", "/api/v1/vip/emergency_allow", jsonBody = json)
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
    }

    suspend fun fetchDiagnosticsSummary(): Result<DiagnosticsSummaryResponse> = runCatching {
        val res = executeApi("GET", "/api/v1/diagnostics/summary")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        diagnosticsSummaryAdapter.fromJson(res.text) ?: error("Invalid diagnostics JSON")
    }

    suspend fun runAuthBenchmark(): Result<AuthBenchmarkResponse> = runCatching {
        val res = executeApi("POST", "/api/v1/diagnostics/benchmark_auth")
        if (res.code !in 200..299) error(extractErrorDetail(res.text, "HTTP ${res.code}"))
        authBenchmarkAdapter.fromJson(res.text) ?: error("Invalid benchmark JSON")
    }

    suspend fun fetchRelayAgentStatus(relayUrl: String, relayId: String): Result<RelayStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val httpBase = normalizeRelayHttpBase(relayUrl)
            val encId = URLEncoder.encode(relayId.trim(), "UTF-8")
            val req = Request.Builder().url("$httpBase/api/v3/relay/status?relay_id=$encId").get().build()
            relayClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                val parsed = relayStatusAdapter.fromJson(raw) ?: error("Invalid relay status JSON")
                _relayWakeOnline.value = parsed.wakeAgentOnline
                _relayEmergencyOnline.value = parsed.emergencyAgentOnline
                parsed
            }
        }
    }

    // ---------- V4 Independent VIP Wake Agent (:8767 LAN + Relay) ----------

    suspend fun probeWakeAgentLan(host: String, wakePort: Int = DEFAULT_WAKE_PORT): Result<WakeHealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val probeClient = PinningTlsFactory.buildClient(null, readTimeoutSeconds = 5)
            val req = Request.Builder().url("${baseUrl(host, wakePort)}/api/v1/wake/health").get().build()
            probeClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                wakeHealthAdapter.fromJson(raw) ?: error("Invalid Wake Agent response")
            }
        }
    }

    suspend fun triggerWakeAgentLan(
        host: String,
        wakePort: Int = DEFAULT_WAKE_PORT,
        deviceId: String,
    ): Result<WakeServerResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val tsMs = System.currentTimeMillis()
            val nonce = deviceKeyManager.generateNonce(16)
            val fp = deviceKeyManager.getKeyFingerprintHex()
            val canonical = DeviceKeyManager.buildWakeCanonicalMessage(deviceId, fp, tsMs, nonce)
            val sig = deviceKeyManager.signCanonical(canonical)
            val dto = WakeServerRequest(deviceId, fp, tsMs, nonce, sig)
            val probeClient = PinningTlsFactory.buildClient(null, readTimeoutSeconds = 12)
            val body = wakeReqAdapter.toJson(dto).toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("${baseUrl(host, wakePort)}/api/v1/wake/server").post(body).build()
            probeClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching { wakeResAdapter.fromJson(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    error(parsed?.detail?.takeIf { it.isNotBlank() } ?: extractErrorDetail(raw, "Wake rejected (HTTP ${resp.code})"))
                }
                parsed ?: error("Invalid Wake response")
            }
        }
    }

    suspend fun triggerWakeAgentRelay(
        relayUrl: String,
        relayId: String,
        deviceId: String,
    ): Result<WakeServerResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val tsMs = System.currentTimeMillis()
            val nonce = deviceKeyManager.generateNonce(16)
            val fp = deviceKeyManager.getKeyFingerprintHex()
            val canonical = DeviceKeyManager.buildWakeCanonicalMessage(deviceId, fp, tsMs, nonce)
            val sig = deviceKeyManager.signCanonical(canonical)
            val reqId = UUID.randomUUID().toString()
            val envelope = mapAdapter.toJson(
                mapOf(
                    "type" to "wake_request",
                    "request_id" to reqId,
                    "payload" to mapOf(
                        "device_id" to deviceId,
                        "key_fingerprint" to fp,
                        "timestamp_ms" to tsMs,
                        "nonce" to nonce,
                        "signature_b64" to sig,
                        "action" to "wake_server",
                    ),
                ),
            )
            val res = sendOneShotOrActiveRelayControl(relayUrl, relayId, deviceId, reqId, envelope, pendingWakeRequests, timeoutMs = 15_000L)
            val parsed = runCatching { wakeResAdapter.fromJson(res.text) }.getOrNull()
            if (res.code !in 200..299) {
                error(parsed?.detail?.takeIf { it.isNotBlank() } ?: extractErrorDetail(res.text, "Wake rejected (HTTP ${res.code})"))
            }
            parsed ?: error("Invalid Relay Wake response")
        }
    }

    // ---------- V4 Independent Emergency Control Agent (:8769 LAN + Relay) ----------

    suspend fun probeEmergencyAgentLan(host: String, emergencyPort: Int = DEFAULT_EMERGENCY_PORT): Result<EmergencyStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val probeClient = PinningTlsFactory.buildClient(null, readTimeoutSeconds = 5)
            val req = Request.Builder().url("${baseUrl(host, emergencyPort)}/api/v1/emergency/status").get().build()
            probeClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error(extractErrorDetail(raw, "HTTP ${resp.code}"))
                emergencyStatusAdapter.fromJson(raw) ?: error("Invalid Emergency status JSON")
            }
        }
    }

    suspend fun sendEmergencyActionLan(
        host: String,
        emergencyPort: Int = DEFAULT_EMERGENCY_PORT,
        deviceId: String,
        action: String,
        delaySeconds: Int = 0,
    ): Result<EmergencyActionResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val effDelay = delaySeconds.coerceIn(0, 300)
            val tsMs = System.currentTimeMillis()
            val nonce = deviceKeyManager.generateNonce(16)
            val fp = deviceKeyManager.getKeyFingerprintHex()
            val canonical = DeviceKeyManager.buildEmergencyCanonicalMessage(deviceId, fp, action, effDelay, tsMs, nonce)
            val sig = deviceKeyManager.signCanonical(canonical)
            val dto = EmergencyActionRequest(deviceId, action, effDelay, tsMs, nonce, sig, fp)
            val probeClient = PinningTlsFactory.buildClient(null, readTimeoutSeconds = 12)
            val body = emergencyReqAdapter.toJson(dto).toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("${baseUrl(host, emergencyPort)}/api/v1/emergency/action").post(body).build()
            probeClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching { emergencyResAdapter.fromJson(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    error(parsed?.detail?.takeIf { it.isNotBlank() } ?: extractErrorDetail(raw, "Emergency action rejected (HTTP ${resp.code})"))
                }
                parsed ?: error("Invalid Emergency response")
            }
        }
    }

    suspend fun queryEmergencyStatusRelay(
        relayUrl: String,
        relayId: String,
        deviceId: String,
    ): Result<EmergencyStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val reqId = UUID.randomUUID().toString()
            val existingWs = if (isRelayMode) activeWebSocket else null
            if (existingWs != null) {
                val deferred = CompletableDeferred<EmergencyStatusResponse>()
                pendingEmergencyStatusQueries[reqId] = deferred
                val sent = existingWs.send(mapAdapter.toJson(mapOf("type" to "emergency_status_query", "request_id" to reqId)))
                if (!sent) {
                    pendingEmergencyStatusQueries.remove(reqId)
                    error("Relay socket send failed")
                }
                return@runCatching try {
                    withTimeout(10_000L) { deferred.await() }
                } finally {
                    pendingEmergencyStatusQueries.remove(reqId)
                }
            }
            val wsBase = normalizeRelayWsBase(relayUrl)
            val fullUrl = "$wsBase/relay/client?relay_id=${URLEncoder.encode(relayId.trim(), "UTF-8")}&device_id=${URLEncoder.encode(deviceId, "UTF-8")}"
            val resultDeferred = CompletableDeferred<EmergencyStatusResponse>()
            val oneShotWs = relayClient.newWebSocket(
                Request.Builder().url(fullUrl).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(mapAdapter.toJson(mapOf("type" to "emergency_status_query", "request_id" to reqId)))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val parsed = runCatching { mapAdapter.fromJson(text) }.getOrNull() ?: return
                        (parsed["emergency_agent_online"] as? Boolean)?.let { _relayEmergencyOnline.value = it }
                        if (parsed["type"] == "emergency_status_response" && parsed["request_id"] == reqId) {
                            val payloadMap = parsed["payload"] as? Map<String, Any?> ?: emptyMap()
                            val statusObj = runCatching {
                                emergencyStatusAdapter.fromJson(mapAdapter.toJson(payloadMap))
                            }.getOrNull() ?: EmergencyStatusResponse(online = false)
                            resultDeferred.complete(statusObj)
                        } else if (parsed["relay_event"] == "emergency_agent_offline" && parsed["request_id"] == reqId) {
                            resultDeferred.complete(EmergencyStatusResponse(online = false, error = "Emergency Control Agent offline"))
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (!resultDeferred.isCompleted) resultDeferred.completeExceptionally(t)
                    }
                },
            )
            try {
                withTimeout(10_000L) { resultDeferred.await() }
            } finally {
                oneShotWs.close(1000, "Done")
            }
        }
    }

    suspend fun sendEmergencyActionRelay(
        relayUrl: String,
        relayId: String,
        deviceId: String,
        action: String,
        delaySeconds: Int = 0,
    ): Result<EmergencyActionResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val effDelay = delaySeconds.coerceIn(0, 300)
            val tsMs = System.currentTimeMillis()
            val nonce = deviceKeyManager.generateNonce(16)
            val fp = deviceKeyManager.getKeyFingerprintHex()
            val canonical = DeviceKeyManager.buildEmergencyCanonicalMessage(deviceId, fp, action, effDelay, tsMs, nonce)
            val sig = deviceKeyManager.signCanonical(canonical)
            val reqId = UUID.randomUUID().toString()
            val envelope = mapAdapter.toJson(
                mapOf(
                    "type" to "emergency_request",
                    "request_id" to reqId,
                    "payload" to mapOf(
                        "device_id" to deviceId,
                        "action" to action,
                        "delay_seconds" to effDelay,
                        "timestamp_ms" to tsMs,
                        "nonce" to nonce,
                        "signature_b64" to sig,
                        "key_fingerprint" to fp,
                    ),
                ),
            )
            val res = sendOneShotOrActiveRelayControl(relayUrl, relayId, deviceId, reqId, envelope, pendingEmergencyRequests, timeoutMs = 15_000L)
            val parsed = runCatching { emergencyResAdapter.fromJson(res.text) }.getOrNull()
            if (res.code !in 200..299) {
                error(parsed?.detail?.takeIf { it.isNotBlank() } ?: extractErrorDetail(res.text, "Emergency action rejected (HTTP ${res.code})"))
            }
            parsed ?: error("Invalid Emergency Relay response")
        }
    }

    private suspend fun sendOneShotOrActiveRelayControl(
        relayUrl: String,
        relayId: String,
        deviceId: String,
        reqId: String,
        jsonEnvelope: String,
        pendingMap: ConcurrentHashMap<String, CompletableDeferred<HttpExecResult>>,
        timeoutMs: Long = 15_000L,
    ): HttpExecResult {
        val existingWs = if (isRelayMode) activeWebSocket else null
        if (existingWs != null) {
            val deferred = CompletableDeferred<HttpExecResult>()
            pendingMap[reqId] = deferred
            if (!existingWs.send(jsonEnvelope)) {
                pendingMap.remove(reqId)
                error("Relay socket send failed")
            }
            return try {
                withTimeout(timeoutMs) { deferred.await() }
            } finally {
                pendingMap.remove(reqId)
            }
        }

        val wsBase = normalizeRelayWsBase(relayUrl)
        val fullUrl = "$wsBase/relay/client?relay_id=${URLEncoder.encode(relayId.trim(), "UTF-8")}&device_id=${URLEncoder.encode(deviceId, "UTF-8")}"
        val resultDeferred = CompletableDeferred<HttpExecResult>()
        val oneShotWs = relayClient.newWebSocket(
            Request.Builder().url(fullUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(jsonEnvelope)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val parsed = runCatching { mapAdapter.fromJson(text) }.getOrNull() ?: return
                    val msgType = parsed["type"]?.toString()
                    val msgReqId = parsed["request_id"]?.toString()
                    if ((msgType == "wake_response" || msgType == "emergency_response") && msgReqId == reqId) {
                        val code = (parsed["status_code"] as? Number)?.toInt() ?: 500
                        val payloadMap = parsed["payload"] as? Map<String, Any?> ?: emptyMap()
                        resultDeferred.complete(HttpExecResult(code, mapAdapter.toJson(payloadMap)))
                    } else if ((parsed["relay_event"] == "wake_agent_offline" || parsed["relay_event"] == "emergency_agent_offline") && msgReqId == reqId) {
                        resultDeferred.completeExceptionally(
                            IllegalStateException(parsed["error"]?.toString() ?: "Target agent is offline on relay"),
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!resultDeferred.isCompleted) resultDeferred.completeExceptionally(t)
                }
            },
        )
        return try {
            withTimeout(timeoutMs) { resultDeferred.await() }
        } finally {
            oneShotWs.close(1000, "Done")
        }
    }

    private fun queryUriMetadata(resolver: ContentResolver, uri: Uri): Pair<String, Long> {
        var name = "file_${System.currentTimeMillis()}"
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
                if (sizeIdx >= 0) size = c.getLong(sizeIdx)
            }
        }
        if (size <= 0L) {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0) size = afd.length
            }
        }
        return name to size
    }

    private fun computeUriSha256(resolver: ContentResolver, uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        resolver.openInputStream(uri)?.use { input ->
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        } ?: error("Unable to read selected file for SHA-256 verification")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
