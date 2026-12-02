package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import com.example.network.DriveInfoDto
import com.example.network.FsEntryDto
import com.example.network.FsPropertiesResponse
import com.example.ui.FormatUtils
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

data class FsDialogActions(
    val onCreateFolder: (String) -> Unit,
    val onCreateFile: (String, String) -> Unit,
    val onRename: (FsEntryDto, String) -> Unit,
    val onDelete: (FsEntryDto, Boolean) -> Unit,
    val onDismissProperties: () -> Unit,
)

@Composable
fun MultiDriveDialogs(
    showNewFolder: Boolean,
    onDismissNewFolder: () -> Unit,
    showNewFile: Boolean,
    onDismissNewFile: () -> Unit,
    renameTarget: FsEntryDto?,
    onDismissRename: () -> Unit,
    deleteTarget: FsEntryDto?,
    onDismissDelete: () -> Unit,
    properties: FsPropertiesResponse?,
    actions: FsDialogActions,
) {
    var folderName by remember(showNewFolder) { mutableStateOf("") }
    var fileName by remember(showNewFile) { mutableStateOf("note.txt") }
    var fileContent by remember(showNewFile) { mutableStateOf("") }
    var renameText by remember(renameTarget) { mutableStateOf(renameTarget?.name.orEmpty()) }
    var permanentDelete by remember(deleteTarget) { mutableStateOf(false) }

    if (showNewFolder) {
        AlertDialog(
            onDismissRequest = onDismissNewFolder,
            title = { Text("Create Windows Folder") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("fs_mkdir_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onCreateFolder(folderName)
                        onDismissNewFolder()
                    },
                    enabled = folderName.isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissNewFolder) { Text("Cancel") }
            },
        )
    }

    if (showNewFile) {
        AlertDialog(
            onDismissRequest = onDismissNewFile,
            title = { Text("Create File on Windows") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        label = { Text("File name (e.g. notes.txt, config.json)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("fs_create_file_name"),
                    )
                    OutlinedTextField(
                        value = fileContent,
                        onValueChange = { fileContent = it },
                        label = { Text("Initial text content (optional)") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onCreateFile(fileName, fileContent)
                        onDismissNewFile()
                    },
                    enabled = fileName.isNotBlank(),
                ) { Text("Create File") }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissNewFile) { Text("Cancel") }
            },
        )
    }

    renameTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = onDismissRename,
            title = { Text("Rename '${entry.name}'") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onRename(entry, renameText)
                        onDismissRename()
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissRename) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text("Delete '${entry.name}'?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "By default CONNECTO sends deleted items to the Windows Recycle Bin so you can recover them if needed.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = permanentDelete, onCheckedChange = { permanentDelete = it })
                        Text("Permanently delete (skip Recycle Bin)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onDelete(entry, permanentDelete)
                        onDismissDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(if (permanentDelete) "Delete Forever" else "Move to Recycle Bin") }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissDelete) { Text("Cancel") }
            },
        )
    }

    properties?.let { props ->
        AlertDialog(
            onDismissRequest = actions.onDismissProperties,
            title = { Text(props.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Path: ${props.path}", style = MaterialTheme.typography.bodySmall)
                    Text("Type: ${if (props.isDir) "Directory" else props.mimeType}", style = MaterialTheme.typography.bodySmall)
                    Text("Size: ${FormatUtils.formatBytes(props.size)}", style = MaterialTheme.typography.bodySmall)
                    Text("Modified: ${FormatUtils.formatTimestamp(props.modifiedTs * 1000L)}", style = MaterialTheme.typography.bodySmall)
                    Text("Read-only: ${if (props.readonly) "Yes" else "No"}", style = MaterialTheme.typography.bodySmall)
                    if (props.sha256.isNotBlank()) {
                        Text("SHA-256: ${props.sha256.take(24)}...", style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = actions.onDismissProperties) { Text("Close") }
            },
        )
    }
}

@Composable
fun MultiDriveToolbarCard(
    isConnected: Boolean,
    drives: List<DriveInfoDto>,
    currentPath: String,
    parentPath: String,
    fsLoading: Boolean,
    fsError: String? = null,
    stagedOp: Pair<String, FsEntryDto>?,
    selectedPaths: Set<String>,
    vipPermissions: Map<String, Boolean>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onClearSearch: () -> Unit,
    onRefreshDrives: () -> Unit,
    onBrowsePath: (String) -> Unit,
    onUploadDocuments: (List<Uri>) -> Unit,
    onOpenNewFolder: () -> Unit,
    onOpenNewFile: () -> Unit,
    onExecuteStaged: () -> Unit,
    onClearStaged: () -> Unit,
    onDownloadSelected: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenVipRequest: () -> Unit,
) {
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onUploadDocuments(uris)
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) onUploadDocuments(uris)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (isConnected && vipPermissions["file_view"] != true) {
            ConnectoCard {
                SectionHeader(
                    title = "Drive Permission Needed",
                    subtitle = "Grant 'file_view' (and 'file_modify' / 'file_delete' for edits) in VIP Request to access full Windows drives.",
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(onClick = onOpenVipRequest, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open VIP Request")
                }
            }
        }

        // Drive selector cards
        ConnectoCard {
            SectionHeader(
                title = "Windows Drives",
                subtitle = if (drives.isEmpty()) "Select an authorized Windows drive" else "${drives.size} drive(s) detected",
                trailing = {
                    IconButton(onClick = onRefreshDrives, enabled = isConnected) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh drives")
                    }
                },
            )
            if (drives.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    drives.forEach { d ->
                        val driveTarget = d.mount.ifBlank { d.driveId }
                        val active = currentPath.startsWith(driveTarget, ignoreCase = true)
                        Surface(
                            onClick = { onBrowsePath(driveTarget) },
                            enabled = isConnected && d.authorized,
                            shape = MaterialTheme.shapes.small,
                            color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.width(190.dp).testTag("drive_card_${d.letter.ifBlank { driveTarget }}"),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = d.name.ifBlank { driveTarget },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (d.authorized) {
                                        "${FormatUtils.formatBytes(d.freeBytes)} free / ${FormatUtils.formatBytes(d.totalBytes)}"
                                    } else {
                                        "Not authorized on PC GUI"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (d.authorized) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                )
                                if (d.authorized && d.totalBytes > 0) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { (d.percent / 100.0).toFloat().coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(5.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Current Path & Actions
        ConnectoCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Current Directory", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = currentPath.ifBlank { "Select a drive above" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row {
                    if (parentPath.isNotBlank() && parentPath != currentPath) {
                        IconButton(onClick = { onBrowsePath(parentPath) }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Up directory")
                        }
                    }
                    IconButton(onClick = onOpenNewFolder, enabled = isConnected && currentPath.isNotBlank()) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New Folder")
                    }
                    IconButton(onClick = onOpenNewFile, enabled = isConnected && currentPath.isNotBlank()) {
                        Icon(Icons.Rounded.NoteAdd, contentDescription = "New File")
                    }
                    IconButton(onClick = { onBrowsePath(currentPath) }, enabled = isConnected && currentPath.isNotBlank()) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh directory")
                    }
                }
            }

            if (fsLoading) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!fsError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = fsError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        OutlinedButton(onClick = { onBrowsePath(currentPath) }) {
                            Text("Retry")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text("Search inside current folder") },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    onSearchQueryChange("")
                                    onClearSearch()
                                },
                            ) {
                                Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("fs_search_input"),
                )
                Button(
                    onClick = { onSubmitSearch(searchQuery) },
                    enabled = isConnected && currentPath.isNotBlank() && searchQuery.isNotBlank(),
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = "Search")
                }
            }

            if (currentPath.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { docPicker.launch(arrayOf("*/*")) },
                        enabled = isConnected,
                        modifier = Modifier.weight(1f).testTag("fs_upload_docs_button"),
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Upload Files")
                    }
                    OutlinedButton(
                        onClick = { mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                        enabled = isConnected,
                        modifier = Modifier.weight(1f).testTag("fs_upload_media_button"),
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Photos/Video")
                    }
                }
            }

            stagedOp?.let { (op, item) ->
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${op.uppercase()}: ${item.name}",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = onExecuteStaged, enabled = currentPath.isNotBlank()) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Paste")
                            }
                            TextButton(onClick = onClearStaged) { Text("Cancel") }
                        }
                    }
                }
            }

            if (selectedPaths.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${selectedPaths.size} selected", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = onDownloadSelected) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Download")
                            }
                            TextButton(onClick = onClearSelection) { Text("Clear") }
                        }
                    }
                }
            }
        }
    }
}

fun LazyListScope.multiDriveEntriesList(
    entries: List<FsEntryDto>,
    selectedPaths: Set<String>,
    onToggleSelect: (String) -> Unit,
    onOpenDir: (String) -> Unit,
    onDownload: (FsEntryDto) -> Unit,
    onCopy: (FsEntryDto) -> Unit,
    onMove: (FsEntryDto) -> Unit,
    onRename: (FsEntryDto) -> Unit,
    onDelete: (FsEntryDto) -> Unit,
    onProperties: (FsEntryDto) -> Unit,
) {
    val uniqueEntries = entries.distinctBy { it.path }
    items(uniqueEntries, key = { it.path }) { entry ->
        ConnectoCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (!entry.isDir) {
                        Checkbox(
                            checked = entry.path in selectedPaths,
                            onCheckedChange = { onToggleSelect(entry.path) },
                        )
                    }
                    Icon(
                        imageVector = if (entry.isDir) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                        contentDescription = null,
                        tint = if (entry.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
                if (entry.isDir) {
                    OutlinedButton(onClick = { onOpenDir(entry.path) }) { Text("Open") }
                } else {
                    IconButton(onClick = { onDownload(entry) }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Download")
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = false,
                    onClick = { onProperties(entry) },
                    label = { Text("Info") },
                    leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                FilterChip(
                    selected = false,
                    onClick = { onCopy(entry) },
                    label = { Text("Copy") },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                FilterChip(
                    selected = false,
                    onClick = { onMove(entry) },
                    label = { Text("Move") },
                    leadingIcon = { Icon(Icons.Rounded.DriveFileMove, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                FilterChip(
                    selected = false,
                    onClick = { onRename(entry) },
                    label = { Text("Rename") },
                    leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                FilterChip(
                    selected = false,
                    onClick = { onDelete(entry) },
                    label = { Text("Delete") },
                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }
        }
    }
}
