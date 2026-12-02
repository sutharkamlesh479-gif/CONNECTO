package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.network.ActiveTransfer
import com.example.network.ConnectionState
import com.example.network.DriveInfoDto
import com.example.network.FsEntryDto
import com.example.network.FsPropertiesResponse
import com.example.network.WorkspaceEntry
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader
import com.example.ui.viewmodel.FileConflictPromptState

@Composable
fun FileTransferScreen(
    connectionState: ConnectionState,
    workspacePath: String,
    workspaceEntries: List<WorkspaceEntry>,
    workspaceLoading: Boolean,
    activeTransfers: List<ActiveTransfer>,
    selectedDestination: String,
    defaultDestination: String,
    destBrowserPath: String,
    destBrowserEntries: List<WorkspaceEntry>,
    destBrowserLoading: Boolean,
    fileConflictPrompt: FileConflictPromptState?,
    drives: List<DriveInfoDto> = emptyList(),
    fsCurrentPath: String = "",
    fsParentPath: String = "",
    fsEntries: List<FsEntryDto> = emptyList(),
    fsLoading: Boolean = false,
    fsHasMore: Boolean = false,
    fsTotalCount: Int = 0,
    fsError: String? = null,
    fsSearchResults: List<FsEntryDto>? = null,
    fsProperties: FsPropertiesResponse? = null,
    fsStagedOp: Pair<String, FsEntryDto>? = null,
    selectedFsPaths: Set<String> = emptySet(),
    vipPermissions: Map<String, Boolean> = emptyMap(),
    onSelectDestination: (String) -> Unit,
    onSetDefaultDestination: (String) -> Unit,
    onRefreshDestBrowser: (String) -> Unit,
    onCreateDestFolder: (String, String) -> Unit,
    onResolveFileConflict: (String) -> Unit,
    onSendDocuments: (List<android.net.Uri>) -> Unit,
    onRefreshWorkspace: (String) -> Unit,
    onCreateFolder: (String) -> Unit,
    onRenameEntry: (WorkspaceEntry, String) -> Unit,
    onDeleteEntry: (WorkspaceEntry) -> Unit,
    onDownloadEntry: (WorkspaceEntry) -> Unit,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRefreshDrives: () -> Unit = {},
    onBrowseFsPath: (String) -> Unit = {},
    onLoadMoreFs: () -> Unit = {},
    onCreateFsFolder: (String) -> Unit = {},
    onCreateFsFile: (String, String) -> Unit = { _, _ -> },
    onRenameFsEntry: (FsEntryDto, String) -> Unit = { _, _ -> },
    onStageFsOp: (String, FsEntryDto) -> Unit = { _, _ -> },
    onClearStagedFsOp: () -> Unit = {},
    onExecuteStagedFsOp: () -> Unit = {},
    onDeleteFsEntry: (FsEntryDto, Boolean) -> Unit = { _, _ -> },
    onSearchFs: (String) -> Unit = {},
    onClearFsSearch: () -> Unit = {},
    onInspectFsProperties: (FsEntryDto) -> Unit = {},
    onDismissFsProperties: () -> Unit = {},
    onToggleFsSelection: (String) -> Unit = {},
    onClearFsSelection: () -> Unit = {},
    onDownloadFsEntry: (FsEntryDto) -> Unit = {},
    onDownloadSelectedFs: () -> Unit = {},
    onUploadToFsPath: (List<android.net.Uri>) -> Unit = {},
    onOpenVipRequest: () -> Unit = {},
) {
    val isConnected = connectionState == ConnectionState.CONNECTED
    var fileMode by remember { mutableStateOf("Drives") }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var showDestinationPicker by remember { mutableStateOf(false) }
    var destNewFolderName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<WorkspaceEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<WorkspaceEntry?>(null) }

    var showFsNewFolder by remember { mutableStateOf(false) }
    var showFsNewFile by remember { mutableStateOf(false) }
    var fsRenameTarget by remember { mutableStateOf<FsEntryDto?>(null) }
    var fsDeleteTarget by remember { mutableStateOf<FsEntryDto?>(null) }
    var fsSearchQuery by remember { mutableStateOf("") }

    MultiDriveDialogs(
        showNewFolder = showFsNewFolder,
        onDismissNewFolder = { showFsNewFolder = false },
        showNewFile = showFsNewFile,
        onDismissNewFile = { showFsNewFile = false },
        renameTarget = fsRenameTarget,
        onDismissRename = { fsRenameTarget = null },
        deleteTarget = fsDeleteTarget,
        onDismissDelete = { fsDeleteTarget = null },
        properties = fsProperties,
        actions = FsDialogActions(
            onCreateFolder = onCreateFsFolder,
            onCreateFile = onCreateFsFile,
            onRename = onRenameFsEntry,
            onDelete = onDeleteFsEntry,
            onDismissProperties = onDismissFsProperties,
        ),
    )

    val documentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onSendDocuments(uris)
    }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) onSendDocuments(uris)
    }

    // V2 File Already Exists Conflict Prompt (Never Overwrite Silently)
    fileConflictPrompt?.let { conflict ->
        AlertDialog(
            onDismissRequest = { onResolveFileConflict("cancel") },
            title = { Text("File Already Exists") },
            text = {
                Text(
                    "'${conflict.fileName}' already exists in ${conflict.targetDir.ifBlank { "/workspace" }}. Choose how to proceed:",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onResolveFileConflict("rename") }) {
                        Text("Keep Both")
                    }
                    Button(
                        onClick = { onResolveFileConflict("replace") },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text("Replace")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { onResolveFileConflict("cancel") }) { Text("Cancel") }
            },
        )
    }

    // V2 Smart File Destination Browser & Folder Creator Dialog
    if (showDestinationPicker) {
        AlertDialog(
            onDismissRequest = { showDestinationPicker = false },
            title = { Text("Choose PC Destination Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (destBrowserPath.isBlank()) "/workspace" else "/workspace/$destBrowserPath",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (destBrowserPath.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    onRefreshDestBrowser(destBrowserPath.substringBeforeLast('/', ""))
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Up")
                            }
                        }
                        IconButton(onClick = { onRefreshDestBrowser(destBrowserPath) }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh folders")
                        }
                    }

                    if (destBrowserLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                        if (destBrowserEntries.isEmpty()) {
                            item {
                                Text(
                                    "No subfolders here. Create one below or select this folder.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        } else {
                            items(destBrowserEntries.distinctBy { it.path }, key = { it.path }) { folder ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Text(folder.name, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { onRefreshDestBrowser(folder.path) }) {
                                            Text("Open")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                onSelectDestination(folder.path)
                                                showDestinationPicker = false
                                            },
                                        ) {
                                            Text("Select")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = destNewFolderName,
                            onValueChange = { destNewFolderName = it },
                            label = { Text("New folder name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                onCreateDestFolder(destBrowserPath, destNewFolderName)
                                destNewFolderName = ""
                            },
                            enabled = destNewFolderName.isNotBlank(),
                        ) {
                            Text("Create")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSelectDestination(destBrowserPath)
                        showDestinationPicker = false
                    },
                ) {
                    Text("Use Current Folder")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        onSetDefaultDestination(destBrowserPath)
                        showDestinationPicker = false
                    },
                ) {
                    Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Set Default")
                }
            },
        )
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("Create Workspace Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCreateFolder(newFolderName)
                        newFolderName = ""
                        showNewFolderDialog = false
                    },
                ) { Text("Create") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            },
        )
    }

    renameTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename '${entry.name}'") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("New name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameEntry(entry, renameText)
                        renameTarget = null
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                OutlinedButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete '${entry.name}'?") },
            text = {
                Text(
                    "This permanently removes '${entry.name}' from your Windows PC authorized workspace.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteEntry(entry)
                        deleteTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = fileMode == "Drives",
                    onClick = { fileMode = "Drives" },
                    label = { Text("Windows Drives") },
                    modifier = Modifier.testTag("files_mode_drives"),
                )
                FilterChip(
                    selected = fileMode == "Workspace",
                    onClick = { fileMode = "Workspace" },
                    label = { Text("Smart Upload & Workspace") },
                    modifier = Modifier.testTag("files_mode_workspace"),
                )
            }
        }

        if (fileMode == "Drives") {
            item {
                MultiDriveToolbarCard(
                    isConnected = isConnected,
                    drives = drives,
                    currentPath = fsCurrentPath,
                    parentPath = fsParentPath,
                    fsLoading = fsLoading,
                    fsError = fsError,
                    stagedOp = fsStagedOp,
                    selectedPaths = selectedFsPaths,
                    vipPermissions = vipPermissions,
                    searchQuery = fsSearchQuery,
                    onSearchQueryChange = { fsSearchQuery = it },
                    onSubmitSearch = onSearchFs,
                    onClearSearch = onClearFsSearch,
                    onRefreshDrives = onRefreshDrives,
                    onBrowsePath = onBrowseFsPath,
                    onUploadDocuments = onUploadToFsPath,
                    onOpenNewFolder = { showFsNewFolder = true },
                    onOpenNewFile = { showFsNewFile = true },
                    onExecuteStaged = onExecuteStagedFsOp,
                    onClearStaged = onClearStagedFsOp,
                    onDownloadSelected = onDownloadSelectedFs,
                    onClearSelection = onClearFsSelection,
                    onOpenVipRequest = onOpenVipRequest,
                )
            }
            val displayed = fsSearchResults ?: fsEntries
            if (isConnected && displayed.isEmpty() && !fsLoading && fsError.isNullOrBlank()) {
                item {
                    ConnectoCard {
                        Text(
                            if (fsSearchResults != null) "No matching files found." else "This folder is empty or select a drive above.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (isConnected) {
                multiDriveEntriesList(
                    entries = displayed,
                    selectedPaths = selectedFsPaths,
                    onToggleSelect = onToggleFsSelection,
                    onOpenDir = onBrowseFsPath,
                    onDownload = onDownloadFsEntry,
                    onCopy = { onStageFsOp("copy", it) },
                    onMove = { onStageFsOp("move", it) },
                    onRename = { fsRenameTarget = it },
                    onDelete = { fsDeleteTarget = it },
                    onProperties = onInspectFsProperties,
                )
                if (fsSearchResults == null && fsEntries.isNotEmpty() && (fsHasMore || fsTotalCount > fsEntries.size)) {
                    item {
                        ConnectoCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Showing ${fsEntries.size} of $fsTotalCount items",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    onClick = onLoadMoreFs,
                                    enabled = !fsLoading && fsHasMore,
                                    modifier = Modifier.testTag("fs_load_more_button"),
                                ) {
                                    Text("Load More")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (fileMode == "Workspace") {
        // Send From Phone Card + Smart File Destination Manager
        item {
            ConnectoCard {
                SectionHeader(
                    title = "Send Phone Files to PC",
                    subtitle = "Choose destination folder on Windows before transferring",
                )
                Spacer(modifier = Modifier.height(10.dp))

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PC Destination Path",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = if (selectedDestination.isBlank()) "PC Workspace" else "PC Workspace/$selectedDestination",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (selectedDestination == defaultDestination) {
                                Text(
                                    text = "Default destination",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                onRefreshDestBrowser("")
                                showDestinationPicker = true
                            },
                            enabled = isConnected,
                            modifier = Modifier.testTag("choose_destination_button"),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Browse")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("Downloads", "APKs", "Photos", "Videos", "Documents").forEach { folder ->
                        FilterChip(
                            selected = selectedDestination.equals(folder, ignoreCase = true),
                            onClick = { onSelectDestination(folder) },
                            label = { Text(folder) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { documentPicker.launch(arrayOf("*/*")) },
                        enabled = isConnected,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("pick_documents_button"),
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Files / APKs")
                    }
                    OutlinedButton(
                        onClick = {
                            mediaPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        enabled = isConnected,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("pick_media_button"),
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Photos / Video")
                    }
                }
            }
        }

        // Active Transfers
        if (activeTransfers.isNotEmpty()) {
            item {
                SectionHeader(title = "Active & Recent Transfers")
            }
            items(activeTransfers, key = { it.transferId }) { tr ->
                val progress = if (tr.totalBytes > 0) {
                    (tr.bytesTransferred.toFloat() / tr.totalBytes).coerceIn(0f, 1f)
                } else 0f
                ConnectoCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tr.fileName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${if (tr.direction == "PHONE_TO_PC") "Phone -> PC" else "PC -> Phone"} • ${FormatUtils.formatBytes(tr.bytesTransferred)} / ${FormatUtils.formatBytes(tr.totalBytes)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                buildString {
                                    append(tr.status)
                                    if (tr.speedBytesPerSec > 0) append(" • ${FormatUtils.formatSpeed(tr.speedBytesPerSec)}")
                                    if (tr.verified) append(" • SHA-256 OK")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (tr.verified) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            )
                            if (!tr.errorMessage.isNullOrBlank()) {
                                Text(
                                    tr.errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        if (tr.verified) {
                            Icon(
                                Icons.Rounded.Verified,
                                contentDescription = "SHA-256 verified",
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                        } else if (tr.status == "IN_PROGRESS" || tr.status == "PAUSED") {
                            Row {
                                IconButton(
                                    onClick = {
                                        if (tr.status == "PAUSED") onResumeTransfer(tr.transferId)
                                        else onPauseTransfer(tr.transferId)
                                    },
                                ) {
                                    Icon(
                                        if (tr.status == "PAUSED") Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = if (tr.status == "PAUSED") "Resume" else "Pause",
                                    )
                                }
                                IconButton(onClick = { onCancelTransfer(tr.transferId) }) {
                                    Icon(Icons.Rounded.Cancel, contentDescription = "Cancel")
                                }
                            }
                        }
                    }
                    if (tr.status != "COMPLETED" && tr.status != "CANCELLED" && tr.status != "ERROR") {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        // Authorized Windows Workspace Browser
        item {
            ConnectoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("PC Workspace Browser", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (workspacePath.isBlank()) "/workspace" else "/workspace/$workspacePath",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row {
                        if (workspacePath.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    val parent = workspacePath.substringBeforeLast('/', "")
                                    onRefreshWorkspace(parent)
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Parent folder")
                            }
                        }
                        IconButton(
                            onClick = { showNewFolderDialog = true },
                            enabled = isConnected,
                            modifier = Modifier.testTag("mkdir_button"),
                        ) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New Folder")
                        }
                        IconButton(
                            onClick = { onRefreshWorkspace(workspacePath) },
                            enabled = isConnected,
                            modifier = Modifier.testTag("refresh_workspace_button"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Workspace")
                        }
                    }
                }

                if (!isConnected) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "Connect to your Windows PC to browse, upload, download, rename, or delete authorized workspace files.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (workspaceLoading) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (isConnected) {
            items(workspaceEntries.distinctBy { it.path }, key = { it.path }) { entry ->
                ConnectoCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (entry.isDir) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = if (entry.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp),
                            )
                            Column {
                                Text(entry.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (entry.isDir) "Folder" else FormatUtils.formatBytes(entry.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row {
                            if (entry.isDir) {
                                TextButton(
                                    onClick = { onSelectDestination(entry.path) },
                                ) {
                                    Text("Set Dest")
                                }
                                OutlinedButton(onClick = { onRefreshWorkspace(entry.path) }) {
                                    Text("Open")
                                }
                            } else {
                                IconButton(
                                    onClick = { onDownloadEntry(entry) },
                                    modifier = Modifier.testTag("download_${entry.name}"),
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Download to phone")
                                }
                            }
                            IconButton(
                                onClick = {
                                    renameTarget = entry
                                    renameText = entry.name
                                },
                            ) {
                                Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = "Rename")
                            }
                            IconButton(onClick = { deleteTarget = entry }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete")
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
