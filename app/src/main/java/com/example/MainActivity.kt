package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.local.ThemeMode
import com.example.ui.components.PendingPairingDialog
import com.example.ui.components.TofuFingerprintDialog
import com.example.ui.screens.AuthGateScreen
import com.example.ui.screens.CommandCenterScreen
import com.example.ui.screens.ConnectScreen
import com.example.ui.screens.DeviceManagerScreen
import com.example.ui.screens.EmergencyControlScreen
import com.example.ui.screens.FileTransferScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.PcMonitorScreen
import com.example.ui.screens.RemoteDesktopScreen
import com.example.ui.screens.RemotePcControlScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SharePhoneScreen
import com.example.ui.screens.TransfersScreen
import com.example.ui.screens.VipRequestScreen
import com.example.ui.theme.ConnectoTheme
import com.example.ui.viewmodel.AppLockState
import com.example.ui.viewmodel.ConnectoViewModel
import kotlinx.coroutines.launch

object ConnectoRoutes {
    const val HOME = "home"
    const val CONNECT = "connect"
    const val FILES = "files"
    const val REMOTE_DESKTOP = "remote_desktop"
    const val SHARE_PHONE = "share_phone"
    const val EMERGENCY = "emergency_control"
    const val APPS = "apps"
    const val POWER = "power"
    const val VIP_REQUEST = "vip_request"
    const val TRANSFERS = "transfers"
    const val MONITOR = "monitor"
    const val COMMAND = "command"
    const val REMOTE_CONTROL = "remote_control"
    const val DEVICES = "devices"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
}

private data class NavTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ConnectoRootApp()
        }
    }
}

@Composable
fun ConnectoRootApp(viewModel: ConnectoViewModel = viewModel()) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val sessionInfo by viewModel.sessionInfo.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val powerStatus by viewModel.powerStatus.collectAsStateWithLifecycle()
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val remoteTrustedDevices by viewModel.remoteTrustedDevices.collectAsStateWithLifecycle()
    val activeTransfers by viewModel.activeTransfers.collectAsStateWithLifecycle()
    val notifications by viewModel.incomingNotifications.collectAsStateWithLifecycle()
    val discoveredServers by viewModel.discoveredServers.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val bondedBt by viewModel.bondedBtDevices.collectAsStateWithLifecycle()
    val discoveredBt by viewModel.discoveredBtDevices.collectAsStateWithLifecycle()
    val isBtScanning by viewModel.isBtScanning.collectAsStateWithLifecycle()
    val btStatus by viewModel.btStatusMessage.collectAsStateWithLifecycle()
    val btPingResult by viewModel.btPingResult.collectAsStateWithLifecycle()
    val workspacePath by viewModel.workspacePath.collectAsStateWithLifecycle()
    val workspaceEntries by viewModel.workspaceEntries.collectAsStateWithLifecycle()
    val workspaceLoading by viewModel.workspaceLoading.collectAsStateWithLifecycle()
    val selectedUploadDest by viewModel.selectedUploadDestination.collectAsStateWithLifecycle()
    val destBrowserPath by viewModel.destBrowserPath.collectAsStateWithLifecycle()
    val destBrowserEntries by viewModel.destBrowserEntries.collectAsStateWithLifecycle()
    val destBrowserLoading by viewModel.destBrowserLoading.collectAsStateWithLifecycle()
    val fileConflictPrompt by viewModel.fileConflictPrompt.collectAsStateWithLifecycle()
    val commands by viewModel.commands.collectAsStateWithLifecycle()
    val scripts by viewModel.scripts.collectAsStateWithLifecycle()
    val lastCommandResult by viewModel.lastCommandResult.collectAsStateWithLifecycle()
    val isExecutingCmd by viewModel.isExecutingCommand.collectAsStateWithLifecycle()
    val runningApps by viewModel.runningApps.collectAsStateWithLifecycle()
    val runningAppsLoading by viewModel.runningAppsLoading.collectAsStateWithLifecycle()
    val securityStatus by viewModel.securityStatus.collectAsStateWithLifecycle()
    val incomingClipboard by viewModel.incomingClipboard.collectAsStateWithLifecycle()
    val transferHistory by viewModel.transferHistory.collectAsStateWithLifecycle()
    val connectionHistory by viewModel.connectionHistory.collectAsStateWithLifecycle()
    val commandHistory by viewModel.commandHistory.collectAsStateWithLifecycle()
    val diagnosticLogs by viewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val pendingPairing by viewModel.pendingPairing.collectAsStateWithLifecycle()
    val tofuConfirmation by viewModel.tofuConfirmation.collectAsStateWithLifecycle()
    val uiMessage by viewModel.uiMessage.collectAsStateWithLifecycle()

    // V3 State
    val appLockState by viewModel.appLockState.collectAsStateWithLifecycle()
    val authBusy by viewModel.authBusy.collectAsStateWithLifecycle()
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val drives by viewModel.drives.collectAsStateWithLifecycle()
    val fsCurrentPath by viewModel.fsCurrentPath.collectAsStateWithLifecycle()
    val fsParentPath by viewModel.fsParentPath.collectAsStateWithLifecycle()
    val fsEntries by viewModel.fsEntries.collectAsStateWithLifecycle()
    val fsLoading by viewModel.fsLoading.collectAsStateWithLifecycle()
    val fsSearchResults by viewModel.fsSearchResults.collectAsStateWithLifecycle()
    val fsProperties by viewModel.fsProperties.collectAsStateWithLifecycle()
    val fsStagedOp by viewModel.fsStagedOp.collectAsStateWithLifecycle()
    val selectedFsPaths by viewModel.selectedFsPaths.collectAsStateWithLifecycle()
    val vipPermissions by viewModel.vipPermissions.collectAsStateWithLifecycle()
    val vipPendingRequest by viewModel.vipPendingRequest.collectAsStateWithLifecycle()
    val vipLastStatus by viewModel.vipLastStatus.collectAsStateWithLifecycle()
    val desktopStatus by viewModel.desktopStatus.collectAsStateWithLifecycle()
    val desktopFrame by viewModel.desktopFrame.collectAsStateWithLifecycle()
    val desktopLatencyMs by viewModel.desktopLatencyMs.collectAsStateWithLifecycle()

    // V4 State
    val fsHasMore by viewModel.fsHasMore.collectAsStateWithLifecycle()
    val fsTotalCount by viewModel.fsTotalCount.collectAsStateWithLifecycle()
    val fsError by viewModel.fsError.collectAsStateWithLifecycle()
    val wakeUiState by viewModel.wakeUiState.collectAsStateWithLifecycle()
    val wakeStatusMessage by viewModel.wakeStatusMessage.collectAsStateWithLifecycle()
    val relayWakeOnline by viewModel.relayWakeOnline.collectAsStateWithLifecycle()
    val relayEmergencyOnline by viewModel.relayEmergencyOnline.collectAsStateWithLifecycle()
    val emergencyState by viewModel.emergencyState.collectAsStateWithLifecycle()
    val emergencyStatus by viewModel.emergencyStatus.collectAsStateWithLifecycle()
    val emergencyMessage by viewModel.emergencyMessage.collectAsStateWithLifecycle()
    val activityOverview by viewModel.activityOverview.collectAsStateWithLifecycle()
    val chromeTabs by viewModel.chromeTabs.collectAsStateWithLifecycle()
    val activityLoading by viewModel.activityLoading.collectAsStateWithLifecycle()
    val diagnosticsSummary by viewModel.diagnosticsSummary.collectAsStateWithLifecycle()
    val authBenchmark by viewModel.authBenchmark.collectAsStateWithLifecycle()
    val benchmarkRunning by viewModel.benchmarkRunning.collectAsStateWithLifecycle()
    val phoneShareSharing by viewModel.phoneShareSharing.collectAsStateWithLifecycle()
    val phoneSharePaused by viewModel.phoneSharePaused.collectAsStateWithLifecycle()
    val phoneShareFramesSent by viewModel.phoneShareFramesSent.collectAsStateWithLifecycle()
    val phoneShareResolution by viewModel.phoneShareResolution.collectAsStateWithLifecycle()

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val darkTheme = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiMessage) {
        uiMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeUiMessage()
        }
    }

    ConnectoTheme(darkTheme = darkTheme) {
        if (appLockState != AppLockState.UNLOCKED) {
            AuthGateScreen(
                lockState = appLockState,
                biometricEnabled = settings.biometricUnlockEnabled,
                authBusy = authBusy,
                authError = authError,
                onSetupPassword = viewModel::setupMasterPassword,
                onUnlockWithPassword = viewModel::unlockWithPassword,
                onBiometricSuccess = viewModel::unlockWithBiometricSucceeded,
                onClearError = viewModel::clearAuthError,
            )
            return@ConnectoTheme
        }

        val navController = rememberNavController()
        val backStack by navController.currentBackStackEntryAsState()
        val currentRoute = backStack?.destination?.route ?: ConnectoRoutes.HOME
        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
        val uiScope = rememberCoroutineScope()

        val primaryTabs = remember {
            listOf(
                NavTab(ConnectoRoutes.HOME, "Home", Icons.Rounded.Home),
                NavTab(ConnectoRoutes.CONNECT, "Connect", Icons.Rounded.Link),
                NavTab(ConnectoRoutes.FILES, "Files", Icons.Rounded.FolderCopy),
                NavTab(ConnectoRoutes.MONITOR, "Monitor", Icons.Rounded.MonitorHeart),
                NavTab(ConnectoRoutes.COMMAND, "Command", Icons.Rounded.Terminal),
            )
        }
        val showPrimaryNav = primaryTabs.any { it.route == currentRoute }

        fun navigateTopLevel(route: String) {
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        tofuConfirmation?.let { tofu ->
            TofuFingerprintDialog(
                state = tofu,
                onConfirm = viewModel::confirmTofuAndPair,
                onDismiss = viewModel::dismissTofuDialog,
            )
        }

        pendingPairing?.let { pairing ->
            PendingPairingDialog(
                state = pairing,
                onDismiss = viewModel::dismissPendingPairing,
            )
        }

        val drawerTabs = remember {
            listOf(
                NavTab(ConnectoRoutes.HOME, "Home Dashboard", Icons.Rounded.Home),
                NavTab(ConnectoRoutes.FILES, "File Manager", Icons.Rounded.FolderCopy),
                NavTab(ConnectoRoutes.REMOTE_DESKTOP, "Remote Desktop", Icons.Rounded.DesktopWindows),
                NavTab(ConnectoRoutes.SHARE_PHONE, "Share Phone Screen", Icons.Rounded.Cast),
                NavTab(ConnectoRoutes.EMERGENCY, "Emergency Control", Icons.Rounded.WarningAmber),
                NavTab(ConnectoRoutes.APPS, "PC Activity & Apps", Icons.Rounded.Apps),
                NavTab(ConnectoRoutes.POWER, "Power Management", Icons.Rounded.PowerSettingsNew),
                NavTab(ConnectoRoutes.VIP_REQUEST, "VIP Request", Icons.Rounded.Security),
                NavTab(ConnectoRoutes.TRANSFERS, "Transfers", Icons.Rounded.SwapVert),
                NavTab(ConnectoRoutes.HISTORY, "Connection History", Icons.Rounded.History),
                NavTab(ConnectoRoutes.SETTINGS, "Settings", Icons.Rounded.Settings),
                NavTab(ConnectoRoutes.CONNECT, "Connect & Pair PC", Icons.Rounded.Link),
                NavTab(ConnectoRoutes.DEVICES, "Trusted Devices", Icons.Rounded.Devices),
                NavTab(ConnectoRoutes.MONITOR, "PC Telemetry", Icons.Rounded.MonitorHeart),
                NavTab(ConnectoRoutes.COMMAND, "Commands & Clipboard", Icons.Rounded.Terminal),
            )
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = showPrimaryNav,
            drawerContent = {
                ModalDrawerSheet {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                    ) {
                        Text(
                            text = "CONNECTO V4",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                        drawerTabs.forEach { tab ->
                            NavigationDrawerItem(
                                label = { Text(tab.label) },
                                selected = currentRoute == tab.route,
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                onClick = {
                                    uiScope.launch { drawerState.close() }
                                    if (primaryTabs.any { it.route == tab.route }) {
                                        navigateTopLevel(tab.route)
                                    } else {
                                        navController.navigate(tab.route) { launchSingleTop = true }
                                    }
                                },
                                modifier = Modifier.testTag("drawer_${tab.route}"),
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }
            },
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 700.dp

                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        if (showPrimaryNav && !useRail) {
                            NavigationBar {
                                primaryTabs.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentRoute == tab.route,
                                        onClick = { navigateTopLevel(tab.route) },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag("nav_${tab.route}"),
                                    )
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    ) {
                        if (showPrimaryNav && useRail) {
                            NavigationRail {
                                primaryTabs.forEach { tab ->
                                    NavigationRailItem(
                                        selected = currentRoute == tab.route,
                                        onClick = { navigateTopLevel(tab.route) },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = ConnectoRoutes.HOME,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .widthIn(max = 760.dp),
                            ) {
                                composable(ConnectoRoutes.HOME) {
                                    HomeScreen(
                                        connectionState = connectionState,
                                        statusBanner = statusBanner,
                                        sessionInfo = sessionInfo,
                                        telemetry = telemetry,
                                        pairedDevices = pairedDevices,
                                        activeTransfers = activeTransfers,
                                        notifications = notifications,
                                        wakeUiState = wakeUiState,
                                        wakeStatusMessage = wakeStatusMessage,
                                        onConnectToggle = {
                                            viewModel.connectQuickOrLastPaired {
                                                navigateTopLevel(ConnectoRoutes.CONNECT)
                                            }
                                        },
                                        onProbeWake = { viewModel.probeWakeAvailability() },
                                        onTriggerWake = { viewModel.triggerVipWake() },
                                        onOpenConnect = { navigateTopLevel(ConnectoRoutes.CONNECT) },
                                        onOpenFiles = { navigateTopLevel(ConnectoRoutes.FILES) },
                                        onOpenRemoteDesktop = { navController.navigate(ConnectoRoutes.REMOTE_DESKTOP) },
                                        onOpenSharePhone = { navController.navigate(ConnectoRoutes.SHARE_PHONE) },
                                        onOpenEmergencyControl = { navController.navigate(ConnectoRoutes.EMERGENCY) },
                                        onOpenApps = { navController.navigate(ConnectoRoutes.APPS) },
                                        onOpenPower = { navController.navigate(ConnectoRoutes.POWER) },
                                        onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                        onOpenTransfers = { navController.navigate(ConnectoRoutes.TRANSFERS) },
                                        onOpenMonitor = { navigateTopLevel(ConnectoRoutes.MONITOR) },
                                        onOpenCommands = { navigateTopLevel(ConnectoRoutes.COMMAND) },
                                        onOpenDevices = { navController.navigate(ConnectoRoutes.DEVICES) },
                                        onOpenHistory = { navController.navigate(ConnectoRoutes.HISTORY) },
                                        onOpenSettings = { navController.navigate(ConnectoRoutes.SETTINGS) },
                                        onOpenRemoteControl = { navController.navigate(ConnectoRoutes.REMOTE_CONTROL) },
                                        onOpenDrawer = { uiScope.launch { drawerState.open() } },
                                        onSyncClipboard = viewModel::sendAndroidClipboardToPc,
                                    )
                                }

                            composable(ConnectoRoutes.CONNECT) {
                                val localIps = remember(discoveredServers) {
                                    viewModel.discovery.getLocalIpv4Addresses()
                                }
                                ConnectScreen(
                                    discoveredServers = discoveredServers,
                                    isScanning = isScanning,
                                    localIps = localIps,
                                    bondedBtDevices = bondedBt,
                                    discoveredBtDevices = discoveredBt,
                                    isBtScanning = isBtScanning,
                                    btStatusMessage = btStatus,
                                    btPingResult = btPingResult,
                                    btPermissionsGranted = viewModel.bluetooth.hasPermissions(),
                                    btRequiredPermissions = viewModel.bluetooth.requiredPermissions(),
                                    savedRelayUrl = settings.remoteRelayUrl,
                                    savedRelayId = settings.remoteRelayId,
                                    wakeUiState = wakeUiState,
                                    wakeStatusMessage = wakeStatusMessage,
                                    relayWakeOnline = relayWakeOnline,
                                    onProbeWake = viewModel::probeWakeAvailability,
                                    onTriggerWake = viewModel::triggerVipWake,
                                    onStartDiscovery = viewModel::startDiscovery,
                                    onSelectServer = viewModel::selectDiscoveredServer,
                                    onManualConnect = viewModel::initiateManualProbe,
                                    onPassphraseLocalConnect = viewModel::connectWithPassphraseLocal,
                                    onRemoteRelayConnect = viewModel::connectRemoteViaRelay,
                                    onQrScanned = viewModel::handleScannedQrContent,
                                    onStartBtScan = viewModel::startBluetoothScan,
                                    onRefreshBt = viewModel::refreshBluetooth,
                                    onPairBt = viewModel::pairBluetoothDevice,
                                    onTestBtSpp = viewModel::testBluetoothSppPing,
                                )
                            }

                            composable(ConnectoRoutes.FILES) {
                                FileTransferScreen(
                                    connectionState = connectionState,
                                    workspacePath = workspacePath,
                                    workspaceEntries = workspaceEntries,
                                    workspaceLoading = workspaceLoading,
                                    activeTransfers = activeTransfers,
                                    selectedDestination = selectedUploadDest,
                                    defaultDestination = settings.defaultUploadDestination,
                                    destBrowserPath = destBrowserPath,
                                    destBrowserEntries = destBrowserEntries,
                                    destBrowserLoading = destBrowserLoading,
                                    fileConflictPrompt = fileConflictPrompt,
                                    drives = drives,
                                    fsCurrentPath = fsCurrentPath,
                                    fsParentPath = fsParentPath,
                                    fsEntries = fsEntries,
                                    fsLoading = fsLoading,
                                    fsHasMore = fsHasMore,
                                    fsTotalCount = fsTotalCount,
                                    fsError = fsError,
                                    fsSearchResults = fsSearchResults,
                                    fsProperties = fsProperties,
                                    fsStagedOp = fsStagedOp,
                                    selectedFsPaths = selectedFsPaths,
                                    vipPermissions = vipPermissions,
                                    onSelectDestination = viewModel::selectUploadDestination,
                                    onSetDefaultDestination = viewModel::setDefaultUploadDestination,
                                    onRefreshDestBrowser = viewModel::refreshDestinationBrowser,
                                    onCreateDestFolder = viewModel::createDestinationFolder,
                                    onResolveFileConflict = viewModel::resolveFileConflict,
                                    onSendDocuments = viewModel::uploadUrisToPc,
                                    onRefreshWorkspace = viewModel::refreshWorkspace,
                                    onCreateFolder = viewModel::createFolder,
                                    onRenameEntry = viewModel::renameItem,
                                    onDeleteEntry = viewModel::deleteItem,
                                    onDownloadEntry = viewModel::downloadFromPc,
                                    onPauseTransfer = viewModel::pauseTransfer,
                                    onResumeTransfer = viewModel::resumeTransfer,
                                    onCancelTransfer = viewModel::cancelTransfer,
                                    onRefreshDrives = { viewModel.refreshDrives(true) },
                                    onBrowseFsPath = viewModel::browseFsPath,
                                    onLoadMoreFs = viewModel::loadMoreFsEntries,
                                    onCreateFsFolder = viewModel::createFsFolder,
                                    onCreateFsFile = viewModel::createFsFile,
                                    onRenameFsEntry = viewModel::renameFsEntry,
                                    onStageFsOp = viewModel::stageFsOperation,
                                    onClearStagedFsOp = viewModel::clearStagedFsOperation,
                                    onExecuteStagedFsOp = { viewModel.executeStagedFsOperation("ask") },
                                    onDeleteFsEntry = viewModel::deleteFsEntry,
                                    onSearchFs = viewModel::searchFs,
                                    onClearFsSearch = viewModel::clearFsSearch,
                                    onInspectFsProperties = viewModel::inspectFsProperties,
                                    onDismissFsProperties = viewModel::dismissFsProperties,
                                    onToggleFsSelection = viewModel::toggleFsSelection,
                                    onClearFsSelection = viewModel::clearFsSelection,
                                    onDownloadFsEntry = viewModel::downloadFsEntry,
                                    onDownloadSelectedFs = viewModel::downloadSelectedFsFiles,
                                    onUploadToFsPath = { viewModel.uploadUrisToCurrentFsPath(it) },
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                )
                            }

                            composable(ConnectoRoutes.REMOTE_DESKTOP) {
                                RemoteDesktopScreen(
                                    connectionState = connectionState,
                                    desktopStatus = desktopStatus,
                                    desktopFrame = desktopFrame,
                                    desktopLatencyMs = desktopLatencyMs,
                                    desktopQuality = settings.desktopQuality,
                                    vipPermissions = vipPermissions,
                                    onStartStream = viewModel::startRemoteDesktop,
                                    onStopStream = viewModel::stopRemoteDesktop,
                                    onSetPaused = viewModel::setRemoteDesktopPaused,
                                    onChangeQuality = viewModel::setDesktopQuality,
                                    onToggleRemoteControl = viewModel::toggleRemoteDesktopControl,
                                    onSendInput = viewModel::sendRemoteDesktopInput,
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                    onOpenSharePhone = { navController.navigate(ConnectoRoutes.SHARE_PHONE) },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.SHARE_PHONE) {
                                SharePhoneScreen(
                                    connectionState = connectionState,
                                    serverName = sessionInfo.serverName,
                                    isSharing = phoneShareSharing,
                                    isPaused = phoneSharePaused,
                                    framesSent = phoneShareFramesSent,
                                    resolutionLabel = phoneShareResolution,
                                    onShareStarted = viewModel::onPhoneScreenShareStarted,
                                    onTogglePause = viewModel::togglePhoneScreenSharePause,
                                    onStopSharing = viewModel::stopPhoneScreenShare,
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.EMERGENCY) {
                                val defaultHost = remember(sessionInfo.host, pairedDevices) {
                                    sessionInfo.host.takeIf { it.isNotBlank() && !sessionInfo.isRemoteRelay }
                                        ?: pairedDevices.firstOrNull { !it.serverKey.startsWith("relay:") }?.host.orEmpty()
                                }
                                EmergencyControlScreen(
                                    connectionState = connectionState,
                                    emergencyState = emergencyState,
                                    emergencyStatus = emergencyStatus,
                                    emergencyMessage = emergencyMessage,
                                    relayEmergencyOnline = relayEmergencyOnline,
                                    vipPermissions = vipPermissions,
                                    defaultHost = defaultHost,
                                    onRefreshStatus = viewModel::refreshEmergencyStatus,
                                    onSendEmergencyAction = viewModel::sendEmergencyAction,
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.VIP_REQUEST) {
                                VipRequestScreen(
                                    connectionState = connectionState,
                                    vipPermissions = vipPermissions,
                                    pendingRequest = vipPendingRequest,
                                    lastStatus = vipLastStatus,
                                    passphraseConfigured = securityStatus?.passphraseConfigured == true,
                                    onRefreshPermissions = viewModel::refreshVipPermissions,
                                    onSubmitVipRequest = viewModel::submitVipRequestWithAuth,
                                    onRevokeScopes = viewModel::revokeVipScopes,
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.TRANSFERS) {
                                TransfersScreen(
                                    activeTransfers = activeTransfers,
                                    transferHistory = transferHistory,
                                    onPauseTransfer = viewModel::pauseTransfer,
                                    onResumeTransfer = viewModel::resumeTransfer,
                                    onCancelTransfer = viewModel::cancelTransfer,
                                    onClearHistory = viewModel::clearTransferHistory,
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.MONITOR) {
                                PcMonitorScreen(
                                    connectionState = connectionState,
                                    telemetry = telemetry,
                                )
                            }

                            composable(ConnectoRoutes.COMMAND) {
                                CommandCenterScreen(
                                    connectionState = connectionState,
                                    clipboardPermitted = settings.clipboardSyncPermitted,
                                    incomingClipboard = incomingClipboard,
                                    commands = commands,
                                    scripts = scripts,
                                    lastResult = lastCommandResult,
                                    isExecuting = isExecutingCmd,
                                    onToggleClipboardPermission = viewModel::setClipboardPermitted,
                                    onSendClipboardToPc = viewModel::sendAndroidClipboardToPc,
                                    onPullClipboardFromPc = viewModel::pullPcClipboardToAndroid,
                                    onSendTextToPc = viewModel::sendTextToPc,
                                    onRefreshCommands = viewModel::refreshCommands,
                                    onExecuteCommand = viewModel::executeCommand,
                                )
                            }

                            composable(ConnectoRoutes.REMOTE_CONTROL) {
                                RemotePcControlScreen(
                                    connectionState = connectionState,
                                    sessionInfo = sessionInfo,
                                    telemetry = telemetry,
                                    localDeviceName = viewModel.localDeviceName(),
                                    runningApps = runningApps,
                                    runningAppsLoading = runningAppsLoading,
                                    powerStatus = powerStatus,
                                    securityStatus = securityStatus,
                                    vipPermissions = vipPermissions,
                                    activityOverview = activityOverview,
                                    chromeTabs = chromeTabs,
                                    activityLoading = activityLoading,
                                    initialTab = "Dashboard",
                                    onRefreshDashboard = viewModel::refreshRemoteDashboard,
                                    onRefreshApps = viewModel::refreshRunningApps,
                                    onRefreshActivity = viewModel::refreshActivityOverview,
                                    onRefreshChromeTabs = viewModel::refreshChromeTabs,
                                    onSetChromeTabsConfig = viewModel::setChromeTabsConfig,
                                    onCloseApp = viewModel::closeRunningApp,
                                    onSchedulePowerAction = viewModel::schedulePowerAction,
                                    onSchedulePowerActionWithAuth = viewModel::schedulePowerActionWithAuth,
                                    onCancelPowerAction = viewModel::cancelPowerAction,
                                    onOpenSettings = { navController.navigate(ConnectoRoutes.SETTINGS) },
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                    onOpenEmergencyControl = { navController.navigate(ConnectoRoutes.EMERGENCY) },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.APPS) {
                                RemotePcControlScreen(
                                    connectionState = connectionState,
                                    sessionInfo = sessionInfo,
                                    telemetry = telemetry,
                                    localDeviceName = viewModel.localDeviceName(),
                                    runningApps = runningApps,
                                    runningAppsLoading = runningAppsLoading,
                                    powerStatus = powerStatus,
                                    securityStatus = securityStatus,
                                    vipPermissions = vipPermissions,
                                    activityOverview = activityOverview,
                                    chromeTabs = chromeTabs,
                                    activityLoading = activityLoading,
                                    initialTab = "Activity",
                                    onRefreshDashboard = viewModel::refreshRemoteDashboard,
                                    onRefreshApps = viewModel::refreshRunningApps,
                                    onRefreshActivity = viewModel::refreshActivityOverview,
                                    onRefreshChromeTabs = viewModel::refreshChromeTabs,
                                    onSetChromeTabsConfig = viewModel::setChromeTabsConfig,
                                    onCloseApp = viewModel::closeRunningApp,
                                    onSchedulePowerAction = viewModel::schedulePowerAction,
                                    onSchedulePowerActionWithAuth = viewModel::schedulePowerActionWithAuth,
                                    onCancelPowerAction = viewModel::cancelPowerAction,
                                    onOpenSettings = { navController.navigate(ConnectoRoutes.SETTINGS) },
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                    onOpenEmergencyControl = { navController.navigate(ConnectoRoutes.EMERGENCY) },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.POWER) {
                                RemotePcControlScreen(
                                    connectionState = connectionState,
                                    sessionInfo = sessionInfo,
                                    telemetry = telemetry,
                                    localDeviceName = viewModel.localDeviceName(),
                                    runningApps = runningApps,
                                    runningAppsLoading = runningAppsLoading,
                                    powerStatus = powerStatus,
                                    securityStatus = securityStatus,
                                    vipPermissions = vipPermissions,
                                    activityOverview = activityOverview,
                                    chromeTabs = chromeTabs,
                                    activityLoading = activityLoading,
                                    initialTab = "Power",
                                    onRefreshDashboard = viewModel::refreshRemoteDashboard,
                                    onRefreshApps = viewModel::refreshRunningApps,
                                    onRefreshActivity = viewModel::refreshActivityOverview,
                                    onRefreshChromeTabs = viewModel::refreshChromeTabs,
                                    onSetChromeTabsConfig = viewModel::setChromeTabsConfig,
                                    onCloseApp = viewModel::closeRunningApp,
                                    onSchedulePowerAction = viewModel::schedulePowerAction,
                                    onSchedulePowerActionWithAuth = viewModel::schedulePowerActionWithAuth,
                                    onCancelPowerAction = viewModel::cancelPowerAction,
                                    onOpenSettings = { navController.navigate(ConnectoRoutes.SETTINGS) },
                                    onOpenVipRequest = { navController.navigate(ConnectoRoutes.VIP_REQUEST) },
                                    onOpenEmergencyControl = { navController.navigate(ConnectoRoutes.EMERGENCY) },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.DEVICES) {
                                DeviceManagerScreen(
                                    pairedDevices = pairedDevices,
                                    remoteTrustedDevices = remoteTrustedDevices,
                                    connectionState = connectionState,
                                    activeSession = sessionInfo,
                                    localDeviceId = viewModel.localDeviceId,
                                    onConnectDevice = {
                                        viewModel.connectToPairedDevice(it)
                                        navController.popBackStack()
                                    },
                                    onForgetDevice = viewModel::forgetPairedDevice,
                                    onRefreshRemoteDevices = viewModel::refreshRemoteTrustedDevices,
                                    onRevokeRemoteDevice = viewModel::revokeRemoteTrustedDevice,
                                    onSetDeviceWakeAllowed = viewModel::setDeviceWakeAllowed,
                                    onSetDeviceEmergencyAllowed = viewModel::setDeviceEmergencyAllowed,
                                    onGoToConnect = {
                                        navController.popBackStack()
                                        navigateTopLevel(ConnectoRoutes.CONNECT)
                                    },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.HISTORY) {
                                HistoryScreen(
                                    transfers = transferHistory,
                                    connections = connectionHistory,
                                    commands = commandHistory,
                                    diagnostics = diagnosticLogs,
                                    onClearTransfers = viewModel::clearTransferHistory,
                                    onClearConnections = viewModel::clearConnectionHistory,
                                    onClearCommands = viewModel::clearCommandHistory,
                                    onClearDiagnostics = viewModel::clearDiagnosticLogs,
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable(ConnectoRoutes.SETTINGS) {
                                SettingsScreen(
                                    settings = settings,
                                    connectionState = connectionState,
                                    sessionInfo = sessionInfo,
                                    securityStatus = securityStatus,
                                    localDeviceId = viewModel.localDeviceId,
                                    deviceKeyFingerprint = viewModel.deviceKeyFingerprint,
                                    diagnosticsSummary = diagnosticsSummary,
                                    authBenchmark = authBenchmark,
                                    benchmarkRunning = benchmarkRunning,
                                    onSetThemeMode = viewModel::setThemeMode,
                                    onSetAutoReconnect = viewModel::setAutoReconnect,
                                    onSetBiometricUnlock = viewModel::setBiometricUnlock,
                                    onSetDesktopQuality = viewModel::setDesktopQuality,
                                    onChangeMasterPassword = viewModel::changeMasterPassword,
                                    onLockApp = viewModel::lockApp,
                                    onSetClipboardPermitted = viewModel::setClipboardPermitted,
                                    onSetPcNotifications = viewModel::setPcNotifications,
                                    onSetHotspotProbe = viewModel::setHotspotProbe,
                                    onSetChunkSizeKb = viewModel::setChunkSizeKb,
                                    onSetDeviceName = viewModel::setCustomDeviceName,
                                    onSetAgentPorts = viewModel::setAgentPorts,
                                    onRefreshDiagnostics = viewModel::refreshDiagnosticsSummary,
                                    onRunAuthBenchmark = viewModel::runAuthBenchmark,
                                    onUpdatePcPassphrase = viewModel::updatePcPassphrase,
                                    onUpdateRelayConfig = viewModel::updatePcRelayConfig,
                                    onBack = { navController.popBackStack() },
                                )
                            }
                            }
                        }
                    }
                }
            }
        }
    }
}
