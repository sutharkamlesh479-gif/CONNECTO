package com.example.ui.screens

import android.app.Activity
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.service.ScreenShareService
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharePhoneScreen(
    connectionState: ConnectionState,
    serverName: String,
    isSharing: Boolean,
    isPaused: Boolean,
    framesSent: Long,
    resolutionLabel: String,
    onShareStarted: (width: Int, height: Int) -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onStopSharing: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val isConnected = connectionState == ConnectionState.CONNECTED

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val metrics = context.resources.displayMetrics
            ScreenShareService.start(context, result.resultCode, result.data!!)
            onShareStarted(metrics.widthPixels.coerceAtMost(720), metrics.heightPixels)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Share Phone Screen") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("phone_share_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                ConnectoCard {
                    SectionHeader(
                        title = "Android → Windows Live Mirroring",
                        subtitle = "Uses Android MediaProjection foreground service over encrypted CONNECTO WebSocket",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.PrivacyTip, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            Text(
                                "Android will ask for your explicit screen capture consent before streaming. Everything on your display is visible on ${serverName.ifBlank { "your Windows PC" }} while active.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }

            item {
                ConnectoCard {
                    Text(
                        text = when {
                            !isConnected -> "Connect to Windows PC first"
                            isSharing && isPaused -> "Screen Share Paused"
                            isSharing -> "Live Sharing to ${serverName.ifBlank { "Windows PC" }}"
                            else -> "Ready to Share Screen"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isSharing) {
                            "Frames streamed: $framesSent • Resolution: ${resolutionLabel.ifBlank { "Auto" }}"
                        } else {
                            "View-only display mirror inside the Windows CONNECTO Console."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    if (!isSharing) {
                        Button(
                            onClick = {
                                val mgr = context.getSystemService(MediaProjectionManager::class.java)
                                projectionLauncher.launch(mgr.createScreenCaptureIntent())
                            },
                            enabled = isConnected,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("start_phone_share_button"),
                        ) {
                            Icon(Icons.Rounded.Cast, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Start Sharing Phone Screen")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onTogglePause(!isPaused) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("pause_phone_share_button"),
                            ) {
                                Icon(
                                    if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isPaused) "Resume" else "Pause")
                            }
                            Button(
                                onClick = onStopSharing,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("stop_phone_share_button"),
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Stop Sharing")
                            }
                        }
                    }
                }
            }
        }
    }
}
