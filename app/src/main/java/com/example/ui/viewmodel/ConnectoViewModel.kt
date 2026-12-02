package com.example.ui.viewmodel

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ConnectoApplication
import com.example.data.local.CommandHistoryEntity
import com.example.data.local.ConnectionHistoryEntity
import com.example.data.local.ConnectoSettings
import com.example.data.local.DiagnosticLogEntity
import com.example.data.local.PairedDeviceEntity
import com.example.data.local.ThemeMode
import com.example.data.local.TransferHistoryEntity
import com.example.network.ActiveSessionInfo
import com.example.network.ActiveTransfer
import com.example.network.ActivityOverviewResponse
import com.example.network.AuthBenchmarkResponse
import com.example.network.BluetoothPeer
import com.example.network.ChromeTabsResponse
import com.example.network.CommandExecResult
import com.example.network.CommandSpec
import com.example.network.ConnectionState
import com.example.network.DEFAULT_EMERGENCY_PORT
import com.example.network.DEFAULT_SERVER_PORT
import com.example.network.DEFAULT_WAKE_PORT
import com.example.network.DesktopFrameDto
import com.example.network.DesktopInputRequest
import com.example.network.DesktopStatusResponse
import com.example.network.DiagnosticsSummaryResponse
import com.example.network.DiscoveredServer
import com.example.network.DriveInfoDto
import com.example.network.EmergencyAgentState
import com.example.network.EmergencyStatusResponse
import com.example.network.FileAlreadyExistsException
import com.example.network.FsEntryDto
import com.example.network.FsPropertiesResponse
import com.example.network.PcNotificationItem
import com.example.network.PowerStatusResponse
import com.example.network.QrPairingPayload
import com.example.network.RunningAppDto
import com.example.network.SecurityStatusResponse
import com.example.network.TelemetrySnapshot
import com.example.network.TrustedDeviceDto
import com.example.network.VipRequestResponse
import com.example.network.VipStatusResponse
import com.example.network.WakeUiState
import com.example.network.WorkspaceEntry
import com.example.network.WorkspaceScript
import com.example.service.ConnectoConnectionService
import com.example.service.ScreenShareService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppLockState { NEEDS_SETUP, LOCKED, UNLOCKED }

data class PendingPairingUiState(
    val serverName: String,
    val host: String,
    val port: Int,
    val certSha256: String,
    val verificationCode: String,
    val qrVerified: Boolean,
    val mode: String,
)

data class TofuConfirmationUiState(
    val host: String,
    val port: Int,
    val serverName: String,
    val certSha256: String,
    val pairingCode: String?,
    val mode: String,
)

data class FileConflictPromptState(
    val uri: Uri,
    val fileName: String,
    val targetDir: String,
    val remainingUris: List<Uri>,
)

class ConnectoViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ConnectoApplication
    private val repo = app.repository
    private val creds = app.credentialStore
    private val settingsStore = app.settingsDataStore
    val net = app.networkClient
    val discovery = app.discoveryManager
    val bluetooth = app.bluetoothController

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val qrAdapter = moshi.adapter(QrPairingPayload::class.java)

    val settings: StateFlow<ConnectoSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, ConnectoSettings())

    val connectionState: StateFlow<ConnectionState> = net.connectionState
    val statusBanner: StateFlow<String> = net.statusBanner
    val sessionInfo: StateFlow<ActiveSessionInfo> = net.sessionInfo
    val telemetry: StateFlow<TelemetrySnapshot?> = net.telemetry
    val powerStatus: StateFlow<PowerStatusResponse?> = net.powerStatus
    val activeTransfers: StateFlow<List<ActiveTransfer>> = net.activeTransfers
    val incomingNotifications: StateFlow<List<PcNotificationItem>> = net.incomingNotifications
    val incomingClipboard: StateFlow<String> = net.incomingClipboardText

    val discoveredServers: StateFlow<List<DiscoveredServer>> = discovery.discoveredServers
    val isScanning: StateFlow<Boolean> = discovery.isScanning

    val bondedBtDevices: StateFlow<List<BluetoothPeer>> = bluetooth.bondedDevices
    val discoveredBtDevices: StateFlow<List<BluetoothPeer>> = bluetooth.discoveredDevices
    val isBtScanning: StateFlow<Boolean> = bluetooth.isScanning
    val btStatusMessage: StateFlow<String> = bluetooth.statusMessage

    val pairedDevices: StateFlow<List<PairedDeviceEntity>> = repo.pairedDevices
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transferHistory: StateFlow<List<TransferHistoryEntity>> = repo.transferHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val connectionHistory: StateFlow<List<ConnectionHistoryEntity>> = repo.connectionHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val diagnosticLogs: StateFlow<List<DiagnosticLogEntity>> = repo.diagnosticLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val commandHistory: StateFlow<List<CommandHistoryEntity>> = repo.commandHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _pendingPairing = MutableStateFlow<PendingPairingUiState?>(null)
    val pendingPairing: StateFlow<PendingPairingUiState?> = _pendingPairing.asStateFlow()

    private val _tofuConfirmation = MutableStateFlow<TofuConfirmationUiState?>(null)
    val tofuConfirmation: StateFlow<TofuConfirmationUiState?> = _tofuConfirmation.asStateFlow()

    private val _fileConflictPrompt = MutableStateFlow<FileConflictPromptState?>(null)
    val fileConflictPrompt: StateFlow<FileConflictPromptState?> = _fileConflictPrompt.asStateFlow()

    private val _workspacePath = MutableStateFlow("")
    val workspacePath: StateFlow<String> = _workspacePath.asStateFlow()

    private val _workspaceEntries = MutableStateFlow<List<WorkspaceEntry>>(emptyList())
    val workspaceEntries: StateFlow<List<WorkspaceEntry>> = _workspaceEntries.asStateFlow()

    private val _workspaceLoading = MutableStateFlow(false)
    val workspaceLoading: StateFlow<Boolean> = _workspaceLoading.asStateFlow()

    // Smart File Destination Manager state
    private val _selectedUploadDestination = MutableStateFlow("Downloads")
    val selectedUploadDestination: StateFlow<String> = _selectedUploadDestination.asStateFlow()

    private val _destBrowserPath = MutableStateFlow("")
    val destBrowserPath: StateFlow<String> = _destBrowserPath.asStateFlow()

    private val _destBrowserEntries = MutableStateFlow<List<WorkspaceEntry>>(emptyList())
    val destBrowserEntries: StateFlow<List<WorkspaceEntry>> = _destBrowserEntries.asStateFlow()

    private val _destBrowserLoading = MutableStateFlow(false)
    val destBrowserLoading: StateFlow<Boolean> = _destBrowserLoading.asStateFlow()

    private val _commands = MutableStateFlow<List<CommandSpec>>(emptyList())
    val commands: StateFlow<List<CommandSpec>> = _commands.asStateFlow()

    private val _scripts = MutableStateFlow<List<WorkspaceScript>>(emptyList())
    val scripts: StateFlow<List<WorkspaceScript>> = _scripts.asStateFlow()

    private val _lastCommandResult = MutableStateFlow<CommandExecResult?>(null)
    val lastCommandResult: StateFlow<CommandExecResult?> = _lastCommandResult.asStateFlow()

    private val _isExecutingCommand = MutableStateFlow(false)
    val isExecutingCommand: StateFlow<Boolean> = _isExecutingCommand.asStateFlow()

    // V2 Remote Control, Apps, Security & Trusted Devices state
    private val _runningApps = MutableStateFlow<List<RunningAppDto>>(emptyList())
    val runningApps: StateFlow<List<RunningAppDto>> = _runningApps.asStateFlow()

    private val _runningAppsLoading = MutableStateFlow(false)
    val runningAppsLoading: StateFlow<Boolean> = _runningAppsLoading.asStateFlow()

    private val _securityStatus = MutableStateFlow<SecurityStatusResponse?>(null)
    val securityStatus: StateFlow<SecurityStatusResponse?> = _securityStatus.asStateFlow()

    private val _remoteTrustedDevices = MutableStateFlow<List<TrustedDeviceDto>>(emptyList())
    val remoteTrustedDevices: StateFlow<List<TrustedDeviceDto>> = _remoteTrustedDevices.asStateFlow()

    // V3 App Lock & Auto-Reconnect state
    private val _appLockState = MutableStateFlow(
        if (creds.hasMasterPassword()) AppLockState.LOCKED else AppLockState.NEEDS_SETUP,
    )
    val appLockState: StateFlow<AppLockState> = _appLockState.asStateFlow()

    private val _authBusy = MutableStateFlow(false)
    val authBusy: StateFlow<Boolean> = _authBusy.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private var failedUnlockCount = 0
    private var unlockLockoutUntilMs = 0L
    private var didAutoReconnectThisUnlock = false

    // V3 Multi-Drive Windows File Manager state
    private val _drives = MutableStateFlow<List<DriveInfoDto>>(emptyList())
    val drives: StateFlow<List<DriveInfoDto>> = _drives.asStateFlow()

    private val _fsCurrentPath = MutableStateFlow("")
    val fsCurrentPath: StateFlow<String> = _fsCurrentPath.asStateFlow()

    private val _fsParentPath = MutableStateFlow("")
    val fsParentPath: StateFlow<String> = _fsParentPath.asStateFlow()

    private val _fsEntries = MutableStateFlow<List<FsEntryDto>>(emptyList())
    val fsEntries: StateFlow<List<FsEntryDto>> = _fsEntries.asStateFlow()

    private val _fsLoading = MutableStateFlow(false)
    val fsLoading: StateFlow<Boolean> = _fsLoading.asStateFlow()

    private val _fsHasMore = MutableStateFlow(false)
    val fsHasMore: StateFlow<Boolean> = _fsHasMore.asStateFlow()

    private val _fsTotalCount = MutableStateFlow(0)
    val fsTotalCount: StateFlow<Int> = _fsTotalCount.asStateFlow()

    private val _fsError = MutableStateFlow<String?>(null)
    val fsError: StateFlow<String?> = _fsError.asStateFlow()

    private var fsBrowseJob: Job? = null

    private val _fsSearchResults = MutableStateFlow<List<FsEntryDto>?>(null)
    val fsSearchResults: StateFlow<List<FsEntryDto>?> = _fsSearchResults.asStateFlow()

    private val _fsProperties = MutableStateFlow<FsPropertiesResponse?>(null)
    val fsProperties: StateFlow<FsPropertiesResponse?> = _fsProperties.asStateFlow()

    private val _fsStagedOp = MutableStateFlow<Pair<String, FsEntryDto>?>(null)
    val fsStagedOp: StateFlow<Pair<String, FsEntryDto>?> = _fsStagedOp.asStateFlow()

    private val _selectedFsPaths = MutableStateFlow<Set<String>>(emptySet())
    val selectedFsPaths: StateFlow<Set<String>> = _selectedFsPaths.asStateFlow()

    // V3 VIP REQUEST & Remote Desktop state
    val vipPermissions: StateFlow<Map<String, Boolean>> = net.vipPermissions
    val desktopStatus: StateFlow<DesktopStatusResponse> = net.desktopStatus
    val desktopFrame: StateFlow<DesktopFrameDto?> = net.desktopFrame
    val desktopLatencyMs: StateFlow<Long> = net.desktopLatencyMs

    private val _vipPendingRequest = MutableStateFlow<VipRequestResponse?>(null)
    val vipPendingRequest: StateFlow<VipRequestResponse?> = _vipPendingRequest.asStateFlow()

    private val _vipLastStatus = MutableStateFlow<VipStatusResponse?>(null)
    val vipLastStatus: StateFlow<VipStatusResponse?> = _vipLastStatus.asStateFlow()

    // V4 VIP Wake Agent, Emergency Control Agent, Activity Monitor, Two-Way Screen Share & Diagnostics
    val relayWakeOnline: StateFlow<Boolean> = net.relayWakeOnline
    val relayEmergencyOnline: StateFlow<Boolean> = net.relayEmergencyOnline
    val deviceKeyFingerprint: String = net.deviceKeyFingerprint

    val phoneShareSharing: StateFlow<Boolean> = ScreenShareService.isSharing
    val phoneSharePaused: StateFlow<Boolean> = ScreenShareService.isPaused
    val phoneShareFramesSent: StateFlow<Long> = ScreenShareService.framesSent
    val phoneShareResolution: StateFlow<String> = ScreenShareService.resolutionLabel

    private val _wakeUiState = MutableStateFlow(WakeUiState.SERVER_OFFLINE)
    val wakeUiState: StateFlow<WakeUiState> = _wakeUiState.asStateFlow()

    private val _wakeStatusMessage = MutableStateFlow("Tap Check Wake Agent if main server is offline.")
    val wakeStatusMessage: StateFlow<String> = _wakeStatusMessage.asStateFlow()

    private val _emergencyState = MutableStateFlow(EmergencyAgentState.EMERGENCY_AGENT_OFFLINE)
    val emergencyState: StateFlow<EmergencyAgentState> = _emergencyState.asStateFlow()

    private val _emergencyStatus = MutableStateFlow<EmergencyStatusResponse?>(null)
    val emergencyStatus: StateFlow<EmergencyStatusResponse?> = _emergencyStatus.asStateFlow()

    private val _emergencyMessage = MutableStateFlow("Check Emergency Control Agent status on LAN or Relay.")
    val emergencyMessage: StateFlow<String> = _emergencyMessage.asStateFlow()

    private val _activityOverview = MutableStateFlow<ActivityOverviewResponse?>(null)
    val activityOverview: StateFlow<ActivityOverviewResponse?> = _activityOverview.asStateFlow()

    private val _chromeTabs = MutableStateFlow<ChromeTabsResponse?>(null)
    val chromeTabs: StateFlow<ChromeTabsResponse?> = _chromeTabs.asStateFlow()

    private val _activityLoading = MutableStateFlow(false)
    val activityLoading: StateFlow<Boolean> = _activityLoading.asStateFlow()

    private val _diagnosticsSummary = MutableStateFlow<DiagnosticsSummaryResponse?>(null)
    val diagnosticsSummary: StateFlow<DiagnosticsSummaryResponse?> = _diagnosticsSummary.asStateFlow()

    private val _authBenchmark = MutableStateFlow<AuthBenchmarkResponse?>(null)
    val authBenchmark: StateFlow<AuthBenchmarkResponse?> = _authBenchmark.asStateFlow()

    private val _benchmarkRunning = MutableStateFlow(false)
    val benchmarkRunning: StateFlow<Boolean> = _benchmarkRunning.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    private val _btPingResult = MutableStateFlow<String?>(null)
    val btPingResult: StateFlow<String?> = _btPingResult.asStateFlow()

    val localDeviceId: String = creds.getOrCreateDeviceId()

    init {
        net.onTokensRefreshed = { serverKey, authToken, refreshToken, expiresAt, refreshExpiresAt ->
            creds.saveToken(serverKey, authToken, expiresAt)
            if (refreshToken.isNotBlank()) {
                creds.saveRefreshToken(serverKey, refreshToken, refreshExpiresAt)
            }
        }
        viewModelScope.launch {
            ScreenShareService.frames.collect { frame ->
                if (connectionState.value == ConnectionState.CONNECTED) {
                    net.sendPhoneScreenFrame(frame.imageB64, frame.width, frame.height, frame.ts)
                }
            }
        }
        viewModelScope.launch {
            var initializedDest = false
            settings.collect { s ->
                net.setAutoReconnect(s.autoReconnect)
                if (!initializedDest) {
                    initializedDest = true
                    _selectedUploadDestination.value = s.lastUploadDestination.ifBlank { s.defaultUploadDestination }
                }
            }
        }
        viewModelScope.launch {
            net.welcomeEvents.collect { msg ->
                _uiMessage.value = msg
            }
        }
        viewModelScope.launch {
            net.diagnosticEvents.collect { (level, tag, msg) ->
                repo.logDiagnostic(level, tag, msg)
            }
        }
        viewModelScope.launch {
            net.transferCompletionEvents.collect { tr ->
                repo.saveTransfer(
                    TransferHistoryEntity(
                        transferId = tr.transferId,
                        fileName = tr.fileName,
                        direction = tr.direction,
                        totalBytes = tr.totalBytes,
                        transferredBytes = tr.bytesTransferred,
                        sha256 = tr.sha256,
                        verified = tr.verified,
                        status = tr.status,
                        speedBytesPerSec = tr.speedBytesPerSec,
                        timestamp = System.currentTimeMillis(),
                    ),
                )
            }
        }
        viewModelScope.launch {
            net.commandOutputEvents.collect { res ->
                _lastCommandResult.value = res
                _isExecutingCommand.value = false
                repo.logCommand(
                    commandId = res.commandId,
                    label = res.commandId,
                    status = res.status,
                    exitCode = res.exitCode,
                    outputPreview = res.stdout.ifBlank { res.stderr },
                    durationMs = res.durationMs,
                )
            }
        }
        viewModelScope.launch {
            net.connectionState.collect { state ->
                if (state == ConnectionState.CONNECTED) {
                    refreshWorkspace("")
                    refreshDestinationBrowser("")
                    refreshCommands()
                    refreshSecurityStatus()
                    refreshPowerStatus()
                    refreshVipPermissions()
                    refreshDrives(false)
                    browseFsPath(_fsCurrentPath.value)
                    refreshDiagnosticsSummary()
                    _wakeUiState.value = WakeUiState.SERVER_OFFLINE
                } else if (state == ConnectionState.PC_OFFLINE) {
                    probeWakeAvailability()
                }
            }
        }
    }

    fun consumeUiMessage() {
        _uiMessage.value = null
    }

    fun postMessage(msg: String) {
        _uiMessage.value = msg
    }

    fun clearAuthError() {
        _authError.value = null
    }

    // ---------- V3 Secure App Lock, Biometric & Auto-Reconnect ----------

    fun setupMasterPassword(password: String, confirm: String, enableBiometric: Boolean) {
        if (password.length < 8) {
            _authError.value = "Use at least 8 characters for your CONNECTO password."
            return
        }
        if (password != confirm) {
            _authError.value = "Password confirmation does not match."
            return
        }
        viewModelScope.launch {
            _authBusy.value = true
            _authError.value = null
            withContext(Dispatchers.Default) {
                creds.setMasterPassword(password)
            }
            settingsStore.setBiometricUnlockEnabled(enableBiometric)
            _authBusy.value = false
            _appLockState.value = AppLockState.UNLOCKED
            attemptAutoReconnectIfEnabled()
        }
    }

    fun unlockWithPassword(password: String) {
        val now = System.currentTimeMillis()
        if (now < unlockLockoutUntilMs) {
            val sec = ((unlockLockoutUntilMs - now) / 1000L) + 1L
            _authError.value = "Too many failed attempts. Try again in ${sec}s."
            return
        }
        if (password.isBlank()) {
            _authError.value = "Enter your CONNECTO password."
            return
        }
        viewModelScope.launch {
            _authBusy.value = true
            _authError.value = null
            val ok = withContext(Dispatchers.Default) { creds.verifyMasterPassword(password) }
            _authBusy.value = false
            if (ok) {
                failedUnlockCount = 0
                unlockLockoutUntilMs = 0L
                _appLockState.value = AppLockState.UNLOCKED
                attemptAutoReconnectIfEnabled()
            } else {
                failedUnlockCount++
                if (failedUnlockCount >= 5) {
                    unlockLockoutUntilMs = System.currentTimeMillis() + 30_000L
                    failedUnlockCount = 0
                    _authError.value = "5 failed attempts. Locked for 30 seconds."
                } else {
                    _authError.value = "Incorrect CONNECTO password."
                }
            }
        }
    }

    fun unlockWithBiometricSucceeded() {
        failedUnlockCount = 0
        unlockLockoutUntilMs = 0L
        _authError.value = null
        _appLockState.value = AppLockState.UNLOCKED
        attemptAutoReconnectIfEnabled()
    }

    fun lockApp() {
        didAutoReconnectThisUnlock = false
        net.stopDesktopStream()
        _appLockState.value = AppLockState.LOCKED
    }

    suspend fun verifyMasterPasswordForSensitiveAction(password: String): Boolean =
        withContext(Dispatchers.Default) { creds.verifyMasterPassword(password) }

    fun changeMasterPassword(current: String, next: String, confirm: String) {
        if (next.length < 8) {
            _uiMessage.value = "New CONNECTO password must be at least 8 characters."
            return
        }
        if (next != confirm) {
            _uiMessage.value = "New password confirmation does not match."
            return
        }
        viewModelScope.launch {
            val valid = withContext(Dispatchers.Default) { creds.verifyMasterPassword(current) }
            if (!valid) {
                _uiMessage.value = "Current CONNECTO password is incorrect."
                return@launch
            }
            withContext(Dispatchers.Default) { creds.setMasterPassword(next) }
            _uiMessage.value = "CONNECTO app password updated."
        }
    }

    private fun attemptAutoReconnectIfEnabled() {
        if (didAutoReconnectThisUnlock) return
        didAutoReconnectThisUnlock = true
        viewModelScope.launch {
            val s = settingsStore.settings.first()
            if (!s.autoReconnect) return@launch
            if (connectionState.value == ConnectionState.CONNECTED ||
                connectionState.value == ConnectionState.CONNECTING
            ) {
                return@launch
            }
            val devices = repo.pairedDevices.first()
            val target = devices.firstOrNull { it.serverKey == s.lastServerKey } ?: devices.firstOrNull() ?: return@launch
            val tok = creds.getToken(target.serverKey)
            if (!tok.isNullOrBlank()) {
                connectToPairedDevice(target)
            }
        }
    }

    fun localDeviceName(): String {
        val custom = settings.value.customDeviceName
        return custom.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }
    }

    fun startDiscovery() {
        viewModelScope.launch {
            discovery.scanForServers(
                includeHotspotProbe = settings.value.hotspotGatewayProbe,
                onLog = { logMsg ->
                    viewModelScope.launch { repo.logDiagnostic("INFO", "DISCOVERY", logMsg) }
                },
            )
        }
    }

    fun connectQuickOrLastPaired(onNeedConnectScreen: () -> Unit) {
        viewModelScope.launch {
            if (connectionState.value == ConnectionState.CONNECTED ||
                connectionState.value == ConnectionState.RECONNECTING ||
                connectionState.value == ConnectionState.CONNECTING
            ) {
                disconnect()
                return@launch
            }
            val devices = pairedDevices.value.ifEmpty { repo.pairedDevices.first() }
            val lastKey = settings.value.lastServerKey
            val target = devices.firstOrNull { it.serverKey == lastKey } ?: devices.firstOrNull()
            if (target == null) {
                onNeedConnectScreen()
                return@launch
            }
            connectToPairedDevice(target)
        }
    }

    fun connectToPairedDevice(device: PairedDeviceEntity) {
        viewModelScope.launch {
            val token = creds.getToken(device.serverKey)
            val refreshToken = creds.getRefreshToken(device.serverKey)
            if (token.isNullOrBlank() && refreshToken.isNullOrBlank()) {
                _uiMessage.value = "Saved token missing for ${device.serverName}. Please pair or enter your Security Password."
                return@launch
            }
            ConnectoConnectionService.start(app)
            if (device.serverKey.startsWith("relay:")) {
                val relayId = device.serverKey.removePrefix("relay:")
                val relayUrl = settings.value.remoteRelayUrl
                if (relayUrl.isBlank()) {
                    _uiMessage.value = "Remote Relay URL not configured."
                    return@launch
                }
                val res = net.connectRemoteViaRelay(
                    relayUrl = relayUrl,
                    relayId = relayId,
                    passphrase = null,
                    savedToken = token,
                    deviceId = localDeviceId,
                    deviceName = localDeviceName(),
                    savedRefreshToken = refreshToken,
                )
                if (res.isSuccess) {
                    val auth = res.getOrThrow()
                    creds.saveToken(auth.serverKey, auth.authToken, auth.expiresAt)
                    if (auth.refreshToken.isNotBlank()) {
                        creds.saveRefreshToken(auth.serverKey, auth.refreshToken, auth.refreshExpiresAt)
                    }
                    settingsStore.setLastServerKey(auth.serverKey)
                    repo.savePairedDevice(device.copy(lastConnectedAt = System.currentTimeMillis()))
                    repo.logConnection(auth.serverName, auth.host, auth.port, "Remote (Relay)", "CONNECTED", "Connected via Remote Relay")
                } else {
                    val msg = res.exceptionOrNull()?.message ?: "Remote connection failed"
                    _uiMessage.value = msg
                    repo.logConnection(device.serverName, device.host, device.port, "Remote (Relay)", "ERROR", msg)
                    probeWakeAvailability()
                }
                return@launch
            }

            val res = net.connectAuthenticated(
                serverKey = device.serverKey,
                serverName = device.serverName,
                host = device.host,
                port = device.port,
                certSha256 = device.certSha256,
                deviceId = localDeviceId,
                authToken = token.orEmpty(),
                connectionMode = device.connectionMode,
                refreshToken = refreshToken,
            )
            if (res.isSuccess) {
                settingsStore.setLastServerKey(device.serverKey)
                repo.savePairedDevice(device.copy(lastConnectedAt = System.currentTimeMillis()))
                repo.logConnection(
                    device.serverName,
                    device.host,
                    device.port,
                    device.connectionMode,
                    "CONNECTED",
                    "Authenticated TLS/WSS session established",
                )
            } else {
                val msg = res.exceptionOrNull()?.message ?: "Connection failed"
                _uiMessage.value = msg
                repo.logConnection(
                    device.serverName,
                    device.host,
                    device.port,
                    device.connectionMode,
                    "ERROR",
                    msg,
                )
                probeWakeAvailability(device.host)
            }
        }
    }

    fun connectWithPassphraseLocal(host: String, portStr: String, passphrase: String, mode: String) {
        val cleanHost = host.trim()
        val port = portStr.trim().toIntOrNull() ?: DEFAULT_SERVER_PORT
        if (cleanHost.isBlank() || passphrase.isBlank()) {
            _uiMessage.value = "Enter both PC IP address and Security Password."
            return
        }
        viewModelScope.launch {
            ConnectoConnectionService.start(app)
            val res = net.connectWithPassphraseLocal(
                host = cleanHost,
                port = port,
                expectedFingerprint = "",
                passphrase = passphrase,
                deviceId = localDeviceId,
                deviceName = localDeviceName(),
                mode = mode,
            )
            if (res.isSuccess) {
                val auth = res.getOrThrow()
                creds.saveToken(auth.serverKey, auth.authToken, auth.expiresAt)
                if (auth.refreshToken.isNotBlank()) {
                    creds.saveRefreshToken(auth.serverKey, auth.refreshToken, auth.refreshExpiresAt)
                }
                val entity = PairedDeviceEntity(
                    serverKey = auth.serverKey,
                    serverName = auth.serverName,
                    host = auth.host,
                    port = auth.port,
                    certSha256 = auth.certSha256,
                    pairedAt = System.currentTimeMillis(),
                    lastConnectedAt = System.currentTimeMillis(),
                    connectionMode = mode,
                )
                repo.savePairedDevice(entity)
                settingsStore.setLastServerKey(auth.serverKey)
                repo.logConnection(auth.serverName, auth.host, auth.port, mode, "CONNECTED", "Authenticated with Security Password")
            } else {
                val msg = res.exceptionOrNull()?.message ?: "Security Password login failed"
                _uiMessage.value = msg
                repo.logConnection(cleanHost, cleanHost, port, mode, "ERROR", msg)
            }
        }
    }

    fun connectRemoteViaRelay(relayUrl: String, relayId: String, passphrase: String) {
        val cleanUrl = relayUrl.trim()
        val cleanId = relayId.trim()
        if (cleanUrl.isBlank() || cleanId.isBlank()) {
            _uiMessage.value = "Enter Relay Server URL and Relay ID."
            return
        }
        viewModelScope.launch {
            val serverKey = "relay:$cleanId"
            val savedToken = creds.getToken(serverKey)
            val savedRefresh = creds.getRefreshToken(serverKey)
            ConnectoConnectionService.start(app)
            val res = net.connectRemoteViaRelay(
                relayUrl = cleanUrl,
                relayId = cleanId,
                passphrase = passphrase.takeIf { it.isNotBlank() },
                savedToken = if (passphrase.isBlank()) savedToken else null,
                deviceId = localDeviceId,
                deviceName = localDeviceName(),
                savedRefreshToken = if (passphrase.isBlank()) savedRefresh else null,
            )
            if (res.isSuccess) {
                val auth = res.getOrThrow()
                creds.saveToken(auth.serverKey, auth.authToken, auth.expiresAt)
                if (auth.refreshToken.isNotBlank()) {
                    creds.saveRefreshToken(auth.serverKey, auth.refreshToken, auth.refreshExpiresAt)
                }
                settingsStore.setRemoteRelayConfig(true, cleanUrl, cleanId)
                settingsStore.setLastServerKey(auth.serverKey)
                val entity = PairedDeviceEntity(
                    serverKey = auth.serverKey,
                    serverName = auth.serverName,
                    host = cleanId,
                    port = 443,
                    certSha256 = auth.certSha256.ifBlank { "wss-relay" },
                    pairedAt = System.currentTimeMillis(),
                    lastConnectedAt = System.currentTimeMillis(),
                    connectionMode = "Remote (Relay)",
                )
                repo.savePairedDevice(entity)
                repo.logConnection(auth.serverName, cleanId, 443, "Remote (Relay)", "CONNECTED", "Connected via Remote Relay")
            } else {
                val msg = res.exceptionOrNull()?.message ?: "Remote relay connection failed"
                _uiMessage.value = msg
                repo.logConnection(cleanId, cleanId, 443, "Remote (Relay)", "ERROR", msg)
                probeWakeAvailability()
            }
        }
    }

    fun initiateManualProbe(host: String, portStr: String, pairingCode: String?, mode: String) {
        val cleanHost = host.trim()
        val port = portStr.trim().toIntOrNull() ?: DEFAULT_SERVER_PORT
        if (cleanHost.isBlank()) {
            _uiMessage.value = "Enter a valid local IP address."
            return
        }
        viewModelScope.launch {
            val discovered = discovery.probeHostOverHttps(cleanHost, port)
            if (discovered == null) {
                _uiMessage.value = "Could not reach CONNECTO on $cleanHost:$port. Ensure connecto.py is running and firewall allows port $port."
                repo.logDiagnostic("WARN", "PROBE", "No server response at $cleanHost:$port")
                return@launch
            }
            val serverKey = "${discovered.host}:${discovered.port}"
            val existing = repo.getPairedDevice(serverKey)
            val existingToken = creds.getToken(serverKey)
            if (existing != null && !existingToken.isNullOrBlank() && existing.certSha256.equals(discovered.certSha256, true)) {
                connectToPairedDevice(existing)
            } else {
                _tofuConfirmation.value = TofuConfirmationUiState(
                    host = discovered.host,
                    port = discovered.port,
                    serverName = discovered.serverName,
                    certSha256 = discovered.certSha256,
                    pairingCode = pairingCode?.trim()?.takeIf { it.isNotBlank() },
                    mode = mode,
                )
            }
        }
    }

    fun selectDiscoveredServer(server: DiscoveredServer, mode: String) {
        viewModelScope.launch {
            val resolved = if (server.certSha256.isBlank()) {
                discovery.probeHostOverHttps(server.host, server.port) ?: server
            } else {
                server
            }
            val serverKey = "${resolved.host}:${resolved.port}"
            val existing = repo.getPairedDevice(serverKey)
            val existingToken = creds.getToken(serverKey)
            if (existing != null && !existingToken.isNullOrBlank() && existing.certSha256.equals(resolved.certSha256, true)) {
                connectToPairedDevice(existing)
            } else {
                _tofuConfirmation.value = TofuConfirmationUiState(
                    host = resolved.host,
                    port = resolved.port,
                    serverName = resolved.serverName,
                    certSha256 = resolved.certSha256,
                    pairingCode = null,
                    mode = mode,
                )
            }
        }
    }

    fun handleScannedQrContent(rawQr: String, mode: String) {
        val parsed = runCatching { qrAdapter.fromJson(rawQr.trim()) }.getOrNull()
        if (parsed == null || parsed.host.isBlank() || parsed.fp.isBlank()) {
            _uiMessage.value = "Invalid CONNECTO pairing QR code."
            return
        }
        startPairingFlow(
            host = parsed.host,
            port = parsed.port,
            serverName = parsed.name.ifBlank { parsed.host },
            certSha256 = parsed.fp,
            pairingCode = parsed.code,
            mode = mode,
        )
    }

    fun confirmTofuAndPair() {
        val tofu = _tofuConfirmation.value ?: return
        _tofuConfirmation.value = null
        startPairingFlow(
            host = tofu.host,
            port = tofu.port,
            serverName = tofu.serverName,
            certSha256 = tofu.certSha256,
            pairingCode = tofu.pairingCode,
            mode = tofu.mode,
        )
    }

    fun dismissTofuDialog() {
        _tofuConfirmation.value = null
    }

    fun dismissPendingPairing() {
        _pendingPairing.value = null
    }

    private fun startPairingFlow(
        host: String,
        port: Int,
        serverName: String,
        certSha256: String,
        pairingCode: String?,
        mode: String,
    ) {
        viewModelScope.launch {
            val reqRes = net.requestPairing(
                host = host,
                port = port,
                expectedFingerprint = certSha256,
                deviceId = localDeviceId,
                deviceName = localDeviceName(),
                pairingCode = pairingCode,
            )
            if (reqRes.isFailure) {
                _uiMessage.value = reqRes.exceptionOrNull()?.message ?: "Pairing request failed"
                return@launch
            }
            val req = reqRes.getOrThrow()
            _pendingPairing.value = PendingPairingUiState(
                serverName = serverName,
                host = host,
                port = port,
                certSha256 = certSha256,
                verificationCode = req.verificationCode,
                qrVerified = req.qrVerified,
                mode = mode,
            )

            val pollRes = net.pollPairingUntilResolved(
                host = host,
                port = port,
                expectedFingerprint = certSha256,
                requestId = req.requestId,
            )
            _pendingPairing.value = null
            if (pollRes.isFailure) {
                val msg = pollRes.exceptionOrNull()?.message ?: "Pairing failed"
                _uiMessage.value = msg
                repo.logConnection(serverName, host, port, mode, "PAIR_FAILED", msg)
                return@launch
            }

            val status = pollRes.getOrThrow()
            val token = status.authToken
            if (token.isNullOrBlank()) {
                _uiMessage.value = "Server approved pairing without issuing an auth token."
                return@launch
            }
            val serverKey = "$host:$port"
            val finalFp = status.certSha256.ifBlank { certSha256 }
            val finalName = status.serverName.ifBlank { serverName }
            creds.saveToken(serverKey, token, status.expiresAt)
            if (!status.refreshToken.isNullOrBlank()) {
                creds.saveRefreshToken(serverKey, status.refreshToken, status.refreshExpiresAt)
            }
            val entity = PairedDeviceEntity(
                serverKey = serverKey,
                serverName = finalName,
                host = host,
                port = port,
                certSha256 = finalFp,
                pairedAt = System.currentTimeMillis(),
                lastConnectedAt = System.currentTimeMillis(),
                connectionMode = mode,
            )
            repo.savePairedDevice(entity)
            settingsStore.setLastServerKey(serverKey)
            repo.logConnection(finalName, host, port, mode, "PAIR_APPROVED", "Device paired & token secured")
            connectToPairedDevice(entity)
        }
    }

    fun disconnect() {
        val info = sessionInfo.value
        net.disconnect(userInitiated = true)
        ConnectoConnectionService.stop(app)
        if (info.host.isNotBlank()) {
            viewModelScope.launch {
                repo.logConnection(
                    info.serverName,
                    info.host,
                    info.port,
                    info.connectionMode,
                    "DISCONNECTED",
                    "Disconnected by user",
                )
            }
        }
    }

    fun forgetPairedDevice(device: PairedDeviceEntity) {
        viewModelScope.launch {
            if (sessionInfo.value.serverKey == device.serverKey &&
                connectionState.value == ConnectionState.CONNECTED
            ) {
                disconnect()
            }
            creds.removeToken(device.serverKey)
            repo.removePairedDevice(device.serverKey)
            _uiMessage.value = "Removed ${device.serverName}"
        }
    }

    // ---------- Smart File Destination Manager & Transfers ----------

    fun selectUploadDestination(path: String) {
        val clean = path.trim().trim('/')
        _selectedUploadDestination.value = clean
        viewModelScope.launch { settingsStore.setLastUploadDestination(clean) }
    }

    fun setDefaultUploadDestination(path: String) {
        val clean = path.trim().trim('/')
        _selectedUploadDestination.value = clean
        viewModelScope.launch {
            settingsStore.setDefaultUploadDestination(clean)
            settingsStore.setLastUploadDestination(clean)
            _uiMessage.value = "Default destination set to /workspace${if (clean.isEmpty()) "" else "/$clean"}"
        }
    }

    fun refreshDestinationBrowser(path: String = _destBrowserPath.value) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            _destBrowserLoading.value = true
            val res = net.listWorkspace(path)
            _destBrowserLoading.value = false
            res.onSuccess { list ->
                _destBrowserPath.value = list.currentPath
                _destBrowserEntries.value = list.entries.filter { it.isDir }
            }.onFailure {
                _uiMessage.value = "Folder listing error: ${it.message}"
            }
        }
    }

    fun createDestinationFolder(parentPath: String, folderName: String) {
        val clean = folderName.trim()
        if (clean.isEmpty()) return
        val full = if (parentPath.isBlank()) clean else "$parentPath/$clean"
        viewModelScope.launch {
            net.createWorkspaceFolder(full)
                .onSuccess {
                    refreshDestinationBrowser(parentPath)
                    refreshWorkspace(_workspacePath.value)
                    selectUploadDestination(full)
                    _uiMessage.value = "Created folder /workspace/$full"
                }
                .onFailure { _uiMessage.value = "Create folder failed: ${it.message}" }
        }
    }

    fun refreshWorkspace(path: String = _workspacePath.value) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            _workspaceLoading.value = true
            val res = net.listWorkspace(path)
            _workspaceLoading.value = false
            res.onSuccess { list ->
                _workspacePath.value = list.currentPath
                _workspaceEntries.value = list.entries
            }.onFailure {
                _uiMessage.value = "Workspace error: ${it.message}"
            }
        }
    }

    fun uploadUrisToPc(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC before sending files."
            return
        }
        val targetDir = _selectedUploadDestination.value
        viewModelScope.launch {
            processUploadQueue(uris, targetDir, firstPolicy = "ask")
        }
    }

    fun resolveFileConflict(policy: String) {
        val prompt = _fileConflictPrompt.value ?: return
        _fileConflictPrompt.value = null
        viewModelScope.launch {
            val isFsPath = prompt.targetDir.contains(':') || prompt.targetDir.contains('\\')
            if (policy != "cancel") {
                val chunkBytes = settings.value.chunkSizeKb * 1024
                val res = if (isFsPath) {
                    net.uploadUriToFsPath(prompt.uri, prompt.targetDir, chunkBytes, conflictPolicy = policy)
                } else {
                    net.uploadUriToPc(prompt.uri, prompt.targetDir, chunkBytes, conflictPolicy = policy)
                }
                if (res.isSuccess) {
                    if (isFsPath) {
                        browseFsPath(prompt.targetDir)
                        _uiMessage.value = "Uploaded ${res.getOrThrow().fileName} to ${prompt.targetDir}"
                    } else {
                        refreshWorkspace(_workspacePath.value)
                        _uiMessage.value = "Sent ${res.getOrThrow().fileName} to /workspace/${prompt.targetDir}"
                    }
                } else {
                    _uiMessage.value = res.exceptionOrNull()?.message ?: "Upload failed"
                }
            }
            if (prompt.remainingUris.isNotEmpty()) {
                if (isFsPath) {
                    uploadUrisToCurrentFsPath(prompt.remainingUris, conflictPolicy = "ask")
                } else {
                    processUploadQueue(prompt.remainingUris, prompt.targetDir, firstPolicy = "ask")
                }
            }
        }
    }

    private suspend fun processUploadQueue(
        uris: List<Uri>,
        targetDir: String,
        firstPolicy: String,
    ) {
        val chunkBytes = settings.value.chunkSizeKb * 1024
        for (i in uris.indices) {
            val uri = uris[i]
            val policy = if (i == 0) firstPolicy else "ask"
            val res = net.uploadUriToPc(uri, targetDir, chunkBytes, conflictPolicy = policy)
            if (res.isSuccess) {
                refreshWorkspace(_workspacePath.value)
                _uiMessage.value = "Sent ${res.getOrThrow().fileName} (SHA-256 verified)"
            } else {
                val err = res.exceptionOrNull()
                if (err is FileAlreadyExistsException) {
                    _fileConflictPrompt.value = FileConflictPromptState(
                        uri = uri,
                        fileName = err.fileName,
                        targetDir = targetDir,
                        remainingUris = uris.drop(i + 1),
                    )
                    return
                } else {
                    _uiMessage.value = err?.message ?: "Upload failed"
                }
            }
        }
    }

    fun downloadFromPc(entry: WorkspaceEntry) {
        if (entry.isDir) return
        viewModelScope.launch {
            val res = net.downloadFileFromPc(entry.path)
            if (res.isSuccess) {
                _uiMessage.value = "Saved ${entry.name} to Downloads/CONNECTO (SHA-256 verified)"
            } else {
                _uiMessage.value = res.exceptionOrNull()?.message ?: "Download failed"
            }
        }
    }

    fun createFolder(folderName: String) {
        val clean = folderName.trim()
        if (clean.isEmpty()) return
        val full = if (_workspacePath.value.isBlank()) clean else "${_workspacePath.value}/$clean"
        viewModelScope.launch {
            net.createWorkspaceFolder(full)
                .onSuccess {
                    refreshWorkspace(_workspacePath.value)
                    refreshDestinationBrowser(_destBrowserPath.value)
                }
                .onFailure { _uiMessage.value = "Create folder failed: ${it.message}" }
        }
    }

    fun renameItem(entry: WorkspaceEntry, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            net.renameWorkspaceItem(entry.path, clean)
                .onSuccess {
                    refreshWorkspace(_workspacePath.value)
                    refreshDestinationBrowser(_destBrowserPath.value)
                }
                .onFailure { _uiMessage.value = "Rename failed: ${it.message}" }
        }
    }

    fun deleteItem(entry: WorkspaceEntry) {
        viewModelScope.launch {
            net.deleteWorkspaceItem(entry.path)
                .onSuccess { refreshWorkspace(_workspacePath.value) }
                .onFailure { _uiMessage.value = "Delete failed: ${it.message}" }
        }
    }

    fun pauseTransfer(id: String) = net.pauseTransfer(id)
    fun resumeTransfer(id: String) = net.resumeTransfer(id)
    fun cancelTransfer(id: String) = net.cancelTransfer(id)

    // ---------- V2 Remote PC Control, Running Apps, Power & Security Management ----------

    fun refreshRemoteDashboard() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.refreshTelemetrySnapshotOnce()
            refreshPowerStatus()
            refreshRunningApps()
            refreshSecurityStatus()
        }
    }

    fun refreshRunningApps() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            _runningAppsLoading.value = true
            val res = net.fetchRunningApps()
            _runningAppsLoading.value = false
            res.onSuccess { _runningApps.value = it }
                .onFailure { _uiMessage.value = "Apps refresh failed: ${it.message}" }
        }
    }

    fun closeRunningApp(appDto: RunningAppDto) {
        viewModelScope.launch {
            net.requestCloseApp(appDto.pid, appDto.processName)
                .onSuccess { msg ->
                    _uiMessage.value = msg
                    refreshRunningApps()
                }
                .onFailure { _uiMessage.value = it.message ?: "Failed to close app" }
        }
    }

    fun refreshPowerStatus() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchPowerStatus()
        }
    }

    fun schedulePowerAction(action: String, delaySeconds: Int = 30) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first."
            return
        }
        viewModelScope.launch {
            net.sendPowerAction(action, delaySeconds, confirmed = true)
                .onSuccess { status ->
                    _uiMessage.value = "${action.uppercase()} scheduled on ${status.targetPc} in ${status.remainingSeconds}s"
                }
                .onFailure { _uiMessage.value = it.message ?: "Power command failed" }
        }
    }

    fun cancelPowerAction() {
        viewModelScope.launch {
            net.sendPowerAction("cancel", 30, confirmed = true)
                .onSuccess { _uiMessage.value = "Pending power action cancelled." }
                .onFailure { _uiMessage.value = it.message ?: "Cancel failed" }
        }
    }

    fun refreshSecurityStatus() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchSecurityStatus().onSuccess { _securityStatus.value = it }
        }
    }

    fun updatePcPassphrase(newPassphrase: String, currentPassphrase: String?) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first to set its Security Password."
            return
        }
        viewModelScope.launch {
            net.setSecurityPassphrase(newPassphrase, currentPassphrase)
                .onSuccess {
                    refreshSecurityStatus()
                    _uiMessage.value = "Security Password updated on ${sessionInfo.value.serverName}."
                }
                .onFailure { _uiMessage.value = it.message ?: "Password update failed" }
        }
    }

    fun updatePcRelayConfig(enabled: Boolean, relayUrl: String, relayId: String, relaySecret: String) {
        viewModelScope.launch {
            settingsStore.setRemoteRelayConfig(enabled, relayUrl, relayId)
            if (connectionState.value == ConnectionState.CONNECTED) {
                net.configureServerRelay(enabled, relayUrl, relayId, relaySecret)
                    .onSuccess {
                        refreshSecurityStatus()
                        _uiMessage.value = "Relay settings saved on phone and PC."
                    }
                    .onFailure { _uiMessage.value = it.message ?: "Failed to push relay settings to PC" }
            } else {
                _uiMessage.value = "Saved Remote Relay settings locally on phone."
            }
        }
    }

    fun refreshRemoteTrustedDevices() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchTrustedDevices()
                .onSuccess { _remoteTrustedDevices.value = it }
                .onFailure { _uiMessage.value = "Could not load PC trusted devices: ${it.message}" }
        }
    }

    fun revokeRemoteTrustedDevice(deviceId: String) {
        viewModelScope.launch {
            net.revokeRemoteDevice(deviceId)
                .onSuccess {
                    _uiMessage.value = "Device access revoked on Windows PC."
                    refreshRemoteTrustedDevices()
                }
                .onFailure { _uiMessage.value = "Revoke failed: ${it.message}" }
        }
    }

    // ---------- Commands, Text & Clipboard ----------

    fun refreshCommands() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchCommandsList().onSuccess {
                _commands.value = it.commands
                _scripts.value = it.scripts
            }
        }
    }

    fun executeCommand(commandId: String, scriptName: String? = null) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first."
            return
        }
        viewModelScope.launch {
            _isExecutingCommand.value = true
            val res = net.executeCommand(commandId, scriptName)
            _isExecutingCommand.value = false
            res.onFailure {
                _uiMessage.value = "Command failed: ${it.message}"
            }
        }
    }

    fun sendTextToPc(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            net.sendTextToPc(clean)
                .onSuccess { _uiMessage.value = "Text delivered to ${sessionInfo.value.serverName}" }
                .onFailure { _uiMessage.value = "Send failed: ${it.message}" }
        }
    }

    fun sendAndroidClipboardToPc() {
        if (!settings.value.clipboardSyncPermitted) {
            _uiMessage.value = "Enable Clipboard Sharing permission in Settings or toggle it on first."
            return
        }
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(app)?.toString().orEmpty()
        if (clipText.isBlank()) {
            _uiMessage.value = "Android clipboard is empty."
            return
        }
        viewModelScope.launch {
            net.sendClipboardToPc(clipText)
                .onSuccess { _uiMessage.value = "Clipboard sent to PC (${clipText.length} chars)" }
                .onFailure { _uiMessage.value = "Clipboard sync failed: ${it.message}" }
        }
    }

    fun pullPcClipboardToAndroid() {
        if (!settings.value.clipboardSyncPermitted) {
            _uiMessage.value = "Enable Clipboard Sharing permission first."
            return
        }
        viewModelScope.launch {
            net.fetchClipboardFromPc()
                .onSuccess { text ->
                    if (text.isBlank()) {
                        _uiMessage.value = "PC clipboard is empty."
                    } else {
                        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("CONNECTO", text))
                        _uiMessage.value = "Copied PC clipboard to phone (${text.length} chars)"
                    }
                }
                .onFailure { _uiMessage.value = "Failed to read PC clipboard: ${it.message}" }
        }
    }

    // ---------- Bluetooth ----------

    fun refreshBluetooth() = bluetooth.refreshBondedDevices()
    fun startBluetoothScan() = bluetooth.startDiscovery()
    fun stopBluetoothScan() = bluetooth.stopDiscovery()
    fun pairBluetoothDevice(address: String) = bluetooth.pairDevice(address)

    fun testBluetoothSppPing(address: String) {
        viewModelScope.launch {
            _btPingResult.value = "Connecting over RFCOMM SPP..."
            val res = bluetooth.sendSppControlPing(address)
            _btPingResult.value = res.fold(
                onSuccess = { "SPP Response: $it" },
                onFailure = { "SPP Unavailable: ${it.message}" },
            )
        }
    }

    // ---------- Settings & History Clearing ----------

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { settingsStore.setThemeMode(mode) }
    fun setAutoReconnect(enabled: Boolean) = viewModelScope.launch { settingsStore.setAutoReconnect(enabled) }
    fun setBiometricUnlock(enabled: Boolean) = viewModelScope.launch { settingsStore.setBiometricUnlockEnabled(enabled) }
    fun setClipboardPermitted(enabled: Boolean) = viewModelScope.launch { settingsStore.setClipboardSyncPermitted(enabled) }
    fun setPcNotifications(enabled: Boolean) = viewModelScope.launch { settingsStore.setPcNotificationsEnabled(enabled) }
    fun setHotspotProbe(enabled: Boolean) = viewModelScope.launch { settingsStore.setHotspotGatewayProbe(enabled) }
    fun setChunkSizeKb(kb: Int) = viewModelScope.launch { settingsStore.setChunkSizeKb(kb) }
    fun setDesktopQuality(quality: String) = viewModelScope.launch {
        settingsStore.setDesktopQuality(quality)
        if (desktopStatus.value.streaming) {
            net.startDesktopStream(quality, desktopStatus.value.controlEnabled)
        }
    }
    fun setCustomDeviceName(name: String) = viewModelScope.launch { settingsStore.setCustomDeviceName(name) }

    // ---------- V3 Multi-Drive Windows File Manager ----------

    fun refreshDrives(force: Boolean = false) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchDrives(force)
                .onSuccess { _drives.value = it.drives }
                .onFailure { _uiMessage.value = "Drives refresh failed: ${it.message}" }
        }
    }

    fun browseFsPath(path: String = _fsCurrentPath.value) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        fsBrowseJob?.cancel()
        fsBrowseJob = viewModelScope.launch {
            _fsLoading.value = true
            _fsError.value = null
            _fsSearchResults.value = null
            _selectedFsPaths.value = emptySet()
            try {
                val res = net.listFsPath(path, offset = 0, limit = 250)
                _fsLoading.value = false
                res.onSuccess { list ->
                    _fsCurrentPath.value = list.currentPath
                    _fsParentPath.value = list.parentPath
                    _fsEntries.value = list.entries.distinctBy { it.path }
                    _fsHasMore.value = list.hasMore
                    _fsTotalCount.value = list.totalCount
                }.onFailure { err ->
                    _fsError.value = err.message ?: "Unable to read Windows folder."
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun loadMoreFsEntries() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        if (_fsLoading.value || !_fsHasMore.value) return
        val current = _fsCurrentPath.value
        val nextOffset = _fsEntries.value.size
        fsBrowseJob?.cancel()
        fsBrowseJob = viewModelScope.launch {
            _fsLoading.value = true
            _fsError.value = null
            try {
                val res = net.listFsPath(current, offset = nextOffset, limit = 250)
                _fsLoading.value = false
                res.onSuccess { list ->
                    _fsEntries.value = (_fsEntries.value + list.entries).distinctBy { it.path }
                    _fsHasMore.value = list.hasMore
                    _fsTotalCount.value = list.totalCount
                }.onFailure { err ->
                    _fsError.value = err.message ?: "Failed to load more entries."
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun createFsFolder(folderName: String) {
        val clean = folderName.trim()
        if (clean.isEmpty()) return
        val base = _fsCurrentPath.value
        val sep = if (base.contains('\\')) "\\" else "/"
        val full = if (base.isBlank()) clean else "${base.trimEnd('/', '\\')}$sep$clean"
        viewModelScope.launch {
            net.createFsFolder(full)
                .onSuccess {
                    browseFsPath(base)
                    _uiMessage.value = "Created folder '$clean'"
                }
                .onFailure { _uiMessage.value = "Create folder failed: ${it.message}" }
        }
    }

    fun createFsFile(fileName: String, content: String = "") {
        val clean = fileName.trim()
        if (clean.isEmpty()) return
        val base = _fsCurrentPath.value
        val sep = if (base.contains('\\')) "\\" else "/"
        val full = if (base.isBlank()) clean else "${base.trimEnd('/', '\\')}$sep$clean"
        viewModelScope.launch {
            net.createFsFile(full, content, conflictPolicy = "ask")
                .onSuccess {
                    browseFsPath(base)
                    _uiMessage.value = "Created file '$clean'"
                }
                .onFailure { _uiMessage.value = "Create file failed: ${it.message}" }
        }
    }

    fun renameFsEntry(entry: FsEntryDto, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            net.renameFsItem(entry.path, clean)
                .onSuccess {
                    browseFsPath(_fsCurrentPath.value)
                    _uiMessage.value = "Renamed to '$clean'"
                }
                .onFailure { _uiMessage.value = "Rename failed: ${it.message}" }
        }
    }

    fun stageFsOperation(op: String, entry: FsEntryDto) {
        _fsStagedOp.value = op to entry
        _uiMessage.value = "${op.uppercase()} ready: navigate to target folder and tap Paste."
    }

    fun clearStagedFsOperation() {
        _fsStagedOp.value = null
    }

    fun executeStagedFsOperation(conflictPolicy: String = "ask") {
        val (op, entry) = _fsStagedOp.value ?: return
        val destDir = _fsCurrentPath.value
        viewModelScope.launch {
            val res = if (op == "move") {
                net.moveFsItem(entry.path, destDir, conflictPolicy)
            } else {
                net.copyFsItem(entry.path, destDir, conflictPolicy)
            }
            res.onSuccess {
                _fsStagedOp.value = null
                browseFsPath(destDir)
                _uiMessage.value = "${if (op == "move") "Moved" else "Copied"} '${entry.name}'"
            }.onFailure { _uiMessage.value = it.message ?: "Operation failed" }
        }
    }

    fun deleteFsEntry(entry: FsEntryDto, permanent: Boolean = false) {
        viewModelScope.launch {
            net.deleteFsItem(entry.path, permanent)
                .onSuccess {
                    browseFsPath(_fsCurrentPath.value)
                    _uiMessage.value = if (permanent) "Permanently deleted '${entry.name}'" else "Moved '${entry.name}' to Recycle Bin"
                }
                .onFailure { _uiMessage.value = "Delete failed: ${it.message}" }
        }
    }

    fun searchFs(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            _fsSearchResults.value = null
            return
        }
        viewModelScope.launch {
            _fsLoading.value = true
            val res = net.searchFs(_fsCurrentPath.value, q)
            _fsLoading.value = false
            res.onSuccess { _fsSearchResults.value = it.entries }
                .onFailure { _uiMessage.value = "Search failed: ${it.message}" }
        }
    }

    fun clearFsSearch() {
        _fsSearchResults.value = null
    }

    fun inspectFsProperties(entry: FsEntryDto) {
        viewModelScope.launch {
            net.fetchFsProperties(entry.path)
                .onSuccess { _fsProperties.value = it }
                .onFailure { _uiMessage.value = "Properties failed: ${it.message}" }
        }
    }

    fun dismissFsProperties() {
        _fsProperties.value = null
    }

    fun toggleFsSelection(path: String) {
        val cur = _selectedFsPaths.value.toMutableSet()
        if (!cur.add(path)) cur.remove(path)
        _selectedFsPaths.value = cur
    }

    fun clearFsSelection() {
        _selectedFsPaths.value = emptySet()
    }

    fun downloadFsEntry(entry: FsEntryDto) {
        if (entry.isDir) return
        viewModelScope.launch {
            net.downloadFsFileFromPc(entry.path)
                .onSuccess { _uiMessage.value = "Downloaded '${entry.name}' (SHA-256 verified)" }
                .onFailure { _uiMessage.value = it.message ?: "Download failed" }
        }
    }

    fun downloadSelectedFsFiles() {
        val selected = _fsEntries.value.filter { !it.isDir && it.path in _selectedFsPaths.value }
        if (selected.isEmpty()) return
        viewModelScope.launch {
            var okCount = 0
            selected.forEach { item ->
                if (net.downloadFsFileFromPc(item.path).isSuccess) okCount++
            }
            _selectedFsPaths.value = emptySet()
            _uiMessage.value = "Downloaded $okCount/${selected.size} files to Downloads/CONNECTO"
        }
    }

    fun uploadUrisToCurrentFsPath(uris: List<Uri>, conflictPolicy: String = "ask") {
        if (uris.isEmpty()) return
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC before uploading files."
            return
        }
        val targetDir = _fsCurrentPath.value
        val chunkBytes = settings.value.chunkSizeKb * 1024
        viewModelScope.launch {
            for (uri in uris) {
                val res = net.uploadUriToFsPath(uri, targetDir, chunkBytes, conflictPolicy)
                res.onSuccess {
                    browseFsPath(targetDir)
                    _uiMessage.value = "Uploaded ${it.fileName} (SHA-256 verified)"
                }.onFailure { err ->
                    if (err is FileAlreadyExistsException) {
                        _fileConflictPrompt.value = FileConflictPromptState(
                            uri = uri,
                            fileName = err.fileName,
                            targetDir = targetDir,
                            remainingUris = emptyList(),
                        )
                        return@launch
                    } else {
                        _uiMessage.value = err.message ?: "Upload failed"
                    }
                }
            }
        }
    }

    // ---------- V3 VIP REQUEST & Scoped Permissions ----------

    fun refreshVipPermissions() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchVipPermissions()
        }
    }

    fun submitVipRequestWithAuth(
        appPassword: String,
        pcPassphrase: String?,
        scopes: List<String>,
        reason: String,
    ) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first."
            return
        }
        if (scopes.isEmpty()) {
            _uiMessage.value = "Select at least one permission scope."
            return
        }
        viewModelScope.launch {
            val validAppPw = verifyMasterPasswordForSensitiveAction(appPassword)
            if (!validAppPw) {
                _uiMessage.value = "Incorrect CONNECTO app password."
                return@launch
            }
            val subRes = net.submitVipRequest(scopes, reason, pcPassphrase)
            if (subRes.isFailure) {
                _uiMessage.value = subRes.exceptionOrNull()?.message ?: "VIP request failed"
                return@launch
            }
            val req = subRes.getOrThrow()
            _vipPendingRequest.value = req
            _uiMessage.value = "VIP Request sent — approve on Windows PC."
            val pollRes = net.pollVipStatusUntilResolved(req.requestId)
            _vipPendingRequest.value = null
            pollRes.onSuccess { st ->
                _vipLastStatus.value = st
                _uiMessage.value = when (st.status) {
                    "approved" -> "VIP Permissions Approved: ${st.scopes.joinToString()}"
                    "rejected" -> "VIP Request Rejected on Windows PC"
                    "expired" -> "VIP Request Expired"
                    else -> "VIP Request status: ${st.status}"
                }
            }.onFailure {
                _uiMessage.value = it.message ?: "VIP Request polling failed"
            }
        }
    }

    fun revokeVipScopes(scopes: List<String>) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.revokeVipScopes(scopes)
                .onSuccess { _uiMessage.value = "Revoked scopes: ${scopes.joinToString()}" }
                .onFailure { _uiMessage.value = "Revoke failed: ${it.message}" }
        }
    }

    // ---------- V3 Remote Desktop Viewing & Control ----------

    fun startRemoteDesktop(quality: String = settings.value.desktopQuality) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first."
            return
        }
        viewModelScope.launch {
            net.fetchDesktopStatus()
            val perms = net.vipPermissions.value
            if (perms["desktop_view"] != true) {
                _uiMessage.value = "Grant 'desktop_view' in VIP Request first."
                return@launch
            }
            net.startDesktopStream(quality, controlEnabled = false)
        }
    }

    fun stopRemoteDesktop() {
        net.stopDesktopStream()
    }

    fun toggleRemoteDesktopControl(enabled: Boolean) {
        viewModelScope.launch {
            net.toggleRemoteDesktopControl(enabled)
                .onSuccess {
                    if (desktopStatus.value.streaming) {
                        net.startDesktopStream(settings.value.desktopQuality, controlEnabled = it)
                    }
                    _uiMessage.value = if (it) "Remote Control ENABLED" else "Remote Control disabled (View-Only)"
                }
                .onFailure { _uiMessage.value = it.message ?: "Could not toggle remote control" }
        }
    }

    fun sendRemoteDesktopInput(req: DesktopInputRequest) {
        viewModelScope.launch {
            net.sendRemoteDesktopInput(req).onFailure {
                _uiMessage.value = it.message
            }
        }
    }

    // ---------- V3 Strong-Auth Power Action ----------

    fun schedulePowerActionWithAuth(
        appPassword: String,
        pcPassphrase: String?,
        action: String,
        delaySeconds: Int = 30,
    ) {
        if (connectionState.value != ConnectionState.CONNECTED) {
            _uiMessage.value = "Connect to your Windows PC first."
            return
        }
        viewModelScope.launch {
            val valid = verifyMasterPasswordForSensitiveAction(appPassword)
            if (!valid) {
                _uiMessage.value = "Authentication failed: incorrect CONNECTO app password."
                return@launch
            }
            net.sendPowerAction(action, delaySeconds, confirmed = true, pcPassphrase = pcPassphrase)
                .onSuccess { status ->
                    _uiMessage.value = "${action.uppercase()} scheduled on ${status.targetPc} in ${status.remainingSeconds}s"
                }
                .onFailure { _uiMessage.value = it.message ?: "Power command failed" }
        }
    }

    fun setRemoteDesktopPaused(paused: Boolean) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        net.setDesktopPaused(paused)
    }

    fun onPhoneScreenShareStarted(width: Int, height: Int) {
        if (connectionState.value == ConnectionState.CONNECTED) {
            net.sendPhoneScreenStart(width, height)
        }
    }

    fun togglePhoneScreenSharePause(paused: Boolean) {
        ScreenShareService.setPaused(app, paused)
        _uiMessage.value = if (paused) "Phone screen sharing paused" else "Phone screen sharing resumed"
    }

    fun stopPhoneScreenShare() {
        ScreenShareService.stop(app)
        if (connectionState.value == ConnectionState.CONNECTED) {
            net.sendPhoneScreenStop()
        }
        _uiMessage.value = "Phone screen sharing stopped"
    }

    // ---------- V4 VIP Wake Agent, Emergency Control Agent, Activity Monitor, Diagnostics & Per-Device Controls ----------

    fun setAgentPorts(wakePort: Int, emergencyPort: Int) = viewModelScope.launch {
        settingsStore.setAgentPorts(wakePort, emergencyPort)
        _uiMessage.value = "Updated Wake ($wakePort) and Emergency ($emergencyPort) ports"
    }

    private fun resolveTargetLanHost(manualHost: String?): String? {
        val clean = manualHost?.trim()?.takeIf { it.isNotBlank() }
        if (clean != null) return clean
        val sessionHost = sessionInfo.value.host.takeIf { it.isNotBlank() && !sessionInfo.value.isRemoteRelay }
        if (sessionHost != null) return sessionHost
        return pairedDevices.value.firstOrNull { !it.serverKey.startsWith("relay:") && it.host.isNotBlank() }?.host
    }

    fun probeWakeAvailability(manualHost: String? = null) {
        viewModelScope.launch {
            val s = settings.value
            val lanHost = resolveTargetLanHost(manualHost)
            if (lanHost != null) {
                val lanRes = net.probeWakeAgentLan(lanHost, s.wakePort)
                if (lanRes.isSuccess) {
                    val health = lanRes.getOrThrow()
                    _wakeUiState.value = if (health.mainServerRunning) WakeUiState.SERVER_STARTING else WakeUiState.VIP_WAKE_AVAILABLE
                    _wakeStatusMessage.value = if (health.mainServerRunning) {
                        "Main server reports online on $lanHost:${health.mainPort}."
                    } else {
                        "VIP Wake Agent online on $lanHost:${health.wakePort}. Tap WAKE CONNECTO to start PC server."
                    }
                    return@launch
                }
            }
            if (s.remoteRelayUrl.isNotBlank() && s.remoteRelayId.isNotBlank()) {
                val relayRes = net.fetchRelayAgentStatus(s.remoteRelayUrl, s.remoteRelayId)
                if (relayRes.isSuccess) {
                    val st = relayRes.getOrThrow()
                    if (st.wakeAgentOnline) {
                        _wakeUiState.value = if (st.online) WakeUiState.SERVER_STARTING else WakeUiState.VIP_WAKE_AVAILABLE
                        _wakeStatusMessage.value = if (st.online) {
                            "Main PC tunnel is already online on relay '${s.remoteRelayId}'."
                        } else {
                            "VIP Wake Agent is online via Relay '${s.remoteRelayId}'."
                        }
                        return@launch
                    }
                }
            }
            _wakeUiState.value = WakeUiState.SERVER_OFFLINE
            _wakeStatusMessage.value = "Wake Agent unreachable. PC may be asleep, powered off, or agent not running."
        }
    }

    fun triggerVipWake(manualHost: String? = null) {
        viewModelScope.launch {
            val s = settings.value
            val lanHost = resolveTargetLanHost(manualHost)
            _wakeUiState.value = WakeUiState.WAKE_REQUEST_SENT
            _wakeStatusMessage.value = "Sending signed ECDSA Wake request..."

            val res = if (lanHost != null && net.probeWakeAgentLan(lanHost, s.wakePort).isSuccess) {
                net.triggerWakeAgentLan(lanHost, s.wakePort, localDeviceId)
            } else if (s.remoteRelayUrl.isNotBlank() && s.remoteRelayId.isNotBlank()) {
                net.triggerWakeAgentRelay(s.remoteRelayUrl, s.remoteRelayId, localDeviceId)
            } else {
                Result.failure(IllegalStateException("No reachable Wake Agent on LAN or Relay."))
            }

            if (res.isFailure) {
                val err = res.exceptionOrNull()?.message ?: "Wake request failed"
                _wakeUiState.value = WakeUiState.SERVER_OFFLINE
                _wakeStatusMessage.value = err
                _uiMessage.value = err
                return@launch
            }

            val resp = res.getOrThrow()
            _wakeUiState.value = WakeUiState.SERVER_STARTING
            _wakeStatusMessage.value = resp.message.ifBlank { "Main CONNECTO server starting..." }
            _uiMessage.value = _wakeStatusMessage.value

            // Poll briefly until main server is ready and reconnect if a paired profile matches
            repeat(6) {
                delay(1500)
                if (lanHost != null && discovery.probeHostOverHttps(lanHost, DEFAULT_SERVER_PORT) != null) {
                    val target = pairedDevices.value.firstOrNull { it.host == lanHost }
                    if (target != null) connectToPairedDevice(target)
                    return@launch
                }
                if (s.remoteRelayUrl.isNotBlank() && s.remoteRelayId.isNotBlank()) {
                    val st = net.fetchRelayAgentStatus(s.remoteRelayUrl, s.remoteRelayId).getOrNull()
                    if (st?.online == true) {
                        val target = pairedDevices.value.firstOrNull { it.serverKey == "relay:${s.remoteRelayId}" }
                        if (target != null) connectToPairedDevice(target)
                        return@launch
                    }
                }
            }
        }
    }

    fun refreshEmergencyStatus(manualHost: String? = null) {
        viewModelScope.launch {
            val s = settings.value
            val lanHost = resolveTargetLanHost(manualHost)
            if (lanHost != null) {
                val lanRes = net.probeEmergencyAgentLan(lanHost, s.emergencyPort)
                if (lanRes.isSuccess) {
                    val st = lanRes.getOrThrow()
                    _emergencyStatus.value = st
                    _emergencyState.value = if (st.pendingAction != null && st.remainingSeconds > 0) {
                        EmergencyAgentState.EMERGENCY_ACTION_PENDING
                    } else {
                        EmergencyAgentState.EMERGENCY_AGENT_AVAILABLE
                    }
                    _emergencyMessage.value = st.lastMessage.ifBlank {
                        "Emergency Agent ready on $lanHost:${s.emergencyPort} (${st.osPlatform})"
                    }
                    return@launch
                }
            }
            if (s.remoteRelayUrl.isNotBlank() && s.remoteRelayId.isNotBlank()) {
                val stRes = net.queryEmergencyStatusRelay(s.remoteRelayUrl, s.remoteRelayId, localDeviceId)
                if (stRes.isSuccess) {
                    val st = stRes.getOrThrow()
                    _emergencyStatus.value = st
                    if (st.online) {
                        _emergencyState.value = if (st.pendingAction != null && st.remainingSeconds > 0) {
                            EmergencyAgentState.EMERGENCY_ACTION_PENDING
                        } else {
                            EmergencyAgentState.EMERGENCY_AGENT_AVAILABLE
                        }
                        _emergencyMessage.value = st.lastMessage.ifBlank {
                            "Emergency Agent online via Relay '${s.remoteRelayId}' (${st.osPlatform})"
                        }
                        return@launch
                    }
                }
            }
            _emergencyStatus.value = null
            _emergencyState.value = EmergencyAgentState.EMERGENCY_AGENT_OFFLINE
            _emergencyMessage.value = "Emergency Control Agent offline or unreachable."
        }
    }

    fun sendEmergencyAction(action: String, delaySeconds: Int = 0, manualHost: String? = null) {
        viewModelScope.launch {
            val s = settings.value
            val lanHost = resolveTargetLanHost(manualHost)
            _emergencyState.value = EmergencyAgentState.EMERGENCY_REQUEST_SENT
            _emergencyMessage.value = "Sending signed emergency '$action' command..."

            val res = if (lanHost != null && net.probeEmergencyAgentLan(lanHost, s.emergencyPort).isSuccess) {
                net.sendEmergencyActionLan(lanHost, s.emergencyPort, localDeviceId, action, delaySeconds)
            } else if (s.remoteRelayUrl.isNotBlank() && s.remoteRelayId.isNotBlank()) {
                net.sendEmergencyActionRelay(s.remoteRelayUrl, s.remoteRelayId, localDeviceId, action, delaySeconds)
            } else {
                Result.failure(IllegalStateException("Emergency Control Agent is not reachable."))
            }

            res.onSuccess { resp ->
                val stateStr = resp.actionState.lowercase()
                _emergencyState.value = when {
                    stateStr == "pending" -> EmergencyAgentState.EMERGENCY_ACTION_PENDING
                    action == "shutdown" && resp.remainingSeconds <= 0 -> EmergencyAgentState.LAPTOP_POWERED_OFF
                    resp.ok -> EmergencyAgentState.EMERGENCY_ACTION_COMPLETED
                    else -> EmergencyAgentState.EMERGENCY_ACTION_FAILED
                }
                _emergencyMessage.value = resp.message.ifBlank { "Emergency action '$action' processed." }
                _uiMessage.value = _emergencyMessage.value
                refreshEmergencyStatus(manualHost)
            }.onFailure { err ->
                val msg = err.message ?: "Emergency action failed"
                _emergencyState.value = EmergencyAgentState.EMERGENCY_ACTION_FAILED
                _emergencyMessage.value = msg
                _uiMessage.value = msg
            }
        }
    }

    fun refreshActivityOverview() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            _activityLoading.value = true
            val res = net.fetchActivityOverview()
            _activityLoading.value = false
            res.onSuccess { overview ->
                _activityOverview.value = overview
            }.onFailure {
                // Fallback to running apps if activity endpoint unavailable
                refreshRunningApps()
            }
        }
    }

    fun refreshChromeTabs() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchChromeTabs()
                .onSuccess { _chromeTabs.value = it }
                .onFailure { _uiMessage.value = "Chrome tabs unavailable: ${it.message}" }
        }
    }

    fun setChromeTabsConfig(enabled: Boolean, includeIncognito: Boolean = false) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.setChromeTabsConfig(enabled, includeIncognito)
                .onSuccess {
                    _uiMessage.value = if (it.chromeTabsEnabled) "Chrome tab sharing enabled" else "Chrome tab sharing disabled"
                    refreshActivityOverview()
                    refreshChromeTabs()
                }
                .onFailure { _uiMessage.value = "Chrome setting failed: ${it.message}" }
        }
    }

    fun setDeviceWakeAllowed(deviceId: String, allowed: Boolean) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.setDeviceWakeAllowed(deviceId, allowed)
                .onSuccess {
                    refreshRemoteTrustedDevices()
                    _uiMessage.value = "Updated Wake permission for $deviceId"
                }
                .onFailure { _uiMessage.value = "Failed: ${it.message}" }
        }
    }

    fun setDeviceEmergencyAllowed(deviceId: String, allowed: Boolean) {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.setDeviceEmergencyAllowed(deviceId, allowed)
                .onSuccess {
                    refreshRemoteTrustedDevices()
                    _uiMessage.value = "Updated Emergency Control permission for $deviceId"
                }
                .onFailure { _uiMessage.value = "Failed: ${it.message}" }
        }
    }

    fun refreshDiagnosticsSummary() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            net.fetchDiagnosticsSummary()
                .onSuccess { _diagnosticsSummary.value = it }
        }
    }

    fun runAuthBenchmark() {
        if (connectionState.value != ConnectionState.CONNECTED) return
        viewModelScope.launch {
            _benchmarkRunning.value = true
            val res = net.runAuthBenchmark()
            _benchmarkRunning.value = false
            res.onSuccess { _authBenchmark.value = it }
                .onFailure { _uiMessage.value = "Benchmark failed: ${it.message}" }
        }
    }

    fun clearTransferHistory() = viewModelScope.launch { repo.clearTransfers() }
    fun clearConnectionHistory() = viewModelScope.launch { repo.clearConnections() }
    fun clearDiagnosticLogs() = viewModelScope.launch { repo.clearDiagnostics() }
    fun clearCommandHistory() = viewModelScope.launch { repo.clearCommands() }

    override fun onCleared() {
        net.stopDesktopStream()
        ScreenShareService.stop(app)
        bluetooth.release()
        super.onCleared()
    }
}
