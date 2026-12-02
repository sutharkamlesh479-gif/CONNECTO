package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.network.DesktopFrameDto
import com.example.network.DesktopInputRequest
import com.example.network.DesktopStatusResponse
import com.example.ui.components.ConnectoCard
import com.example.ui.components.SectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteDesktopScreen(
    connectionState: ConnectionState,
    desktopStatus: DesktopStatusResponse,
    desktopFrame: DesktopFrameDto?,
    desktopLatencyMs: Long,
    desktopQuality: String,
    vipPermissions: Map<String, Boolean>,
    onStartStream: (String) -> Unit,
    onStopStream: () -> Unit,
    onSetPaused: (Boolean) -> Unit = {},
    onChangeQuality: (String) -> Unit,
    onToggleRemoteControl: (Boolean) -> Unit,
    onSendInput: (DesktopInputRequest) -> Unit,
    onOpenVipRequest: () -> Unit,
    onOpenSharePhone: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val isConnected = connectionState == ConnectionState.CONNECTED
    val canView = vipPermissions["desktop_view"] == true
    val canControl = vipPermissions["remote_input"] == true

    var isFullscreen by remember { mutableStateOf(false) }
    var typingText by remember { mutableStateOf("") }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var lastRenderedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var lastNormX by remember { mutableStateOf(0.5) }
    var lastNormY by remember { mutableStateOf(0.5) }

    val decodedBitmap = remember(desktopFrame?.frameHash, desktopFrame?.ts, desktopStatus.paused) {
        if (desktopStatus.paused) {
            lastRenderedBitmap
        } else {
            val b64 = desktopFrame?.imageB64
            if (!b64.isNullOrBlank()) {
                runCatching {
                    val raw = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
                }.getOrNull()?.also { lastRenderedBitmap = it } ?: lastRenderedBitmap
            } else {
                lastRenderedBitmap
            }
        }
    }

    DisposableEffect(isFullscreen) {
        if (isFullscreen) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose { }
    }

    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            onStopStream()
        }
    }

    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }

    if (isFullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            DesktopCanvasSurface(
                bitmap = decodedBitmap,
                frame = desktopFrame,
                controlEnabled = desktopStatus.controlEnabled && canControl,
                onSizeChanged = { canvasSize = it },
                onTapNorm = { nx, ny ->
                    lastNormX = nx; lastNormY = ny
                    onSendInput(DesktopInputRequest(action = "left_click", x = nx, y = ny))
                },
                onDoubleTapNorm = { nx, ny ->
                    lastNormX = nx; lastNormY = ny
                    onSendInput(DesktopInputRequest(action = "double_click", x = nx, y = ny))
                },
                onLongPressNorm = { nx, ny ->
                    lastNormX = nx; lastNormY = ny
                    onSendInput(DesktopInputRequest(action = "right_click", x = nx, y = ny))
                },
                onMoveNorm = { nx, ny ->
                    lastNormX = nx; lastNormY = ny
                    onSendInput(DesktopInputRequest(action = "move", x = nx, y = ny))
                },
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = Color.Black.copy(alpha = 0.65f),
                ) {
                    Text(
                        text = buildString {
                            append(if (desktopStatus.controlEnabled) "CONTROL ON" else "VIEW ONLY")
                            if (desktopLatencyMs > 0) append(" • ${desktopLatencyMs}ms")
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                IconButton(
                    onClick = { isFullscreen = false },
                    modifier = Modifier.testTag("desktop_exit_fullscreen_button"),
                ) {
                    Icon(Icons.Rounded.FullscreenExit, contentDescription = "Exit Fullscreen", tint = Color.White)
                }
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Remote Desktop") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("desktop_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenSharePhone,
                        modifier = Modifier.testTag("desktop_to_share_phone_button"),
                    ) {
                        Icon(Icons.Rounded.Cast, contentDescription = "Share Phone Screen")
                    }
                    if (desktopStatus.streaming) {
                        IconButton(
                            onClick = { isFullscreen = true },
                            modifier = Modifier.testTag("desktop_fullscreen_button"),
                        ) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = "Fullscreen Landscape")
                        }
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
            if (!isConnected) {
                item {
                    ConnectoCard {
                        Text("PC Offline / Disconnected", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Connect to your Windows PC over Local Wi-Fi/Hotspot or Remote Relay to view your desktop.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (!canView) {
                item {
                    ConnectoCard {
                        SectionHeader(
                            title = "VIP Permission Required",
                            subtitle = "Grant 'desktop_view' in VIP Request before viewing the Windows screen.",
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onOpenVipRequest,
                            modifier = Modifier.fillMaxWidth().testTag("desktop_open_vip_button"),
                        ) {
                            Icon(Icons.Rounded.Security, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Open VIP Request")
                        }
                    }
                }
            } else {
                // Stream Controls & Quality
                item {
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (desktopStatus.streaming) "Streaming Windows Desktop" else "Remote Desktop Ready",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = buildString {
                                        append("Quality: ${desktopQuality.uppercase()}")
                                        if (desktopStatus.measuredFps > 0.0) append(" • ${"%.1f".format(desktopStatus.measuredFps)} FPS")
                                        if (desktopStatus.bitrateKbps > 0) append(" • ${desktopStatus.bitrateKbps} kbps")
                                        if (desktopLatencyMs > 0) append(" • ${desktopLatencyMs} ms")
                                        desktopFrame?.let {
                                            if (it.screenWidth > 0) append(" • ${it.screenWidth}x${it.screenHeight}")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (desktopStatus.streaming) {
                                Button(
                                    onClick = onStopStream,
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.testTag("desktop_stop_button"),
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Stop")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        onStartStream(desktopQuality)
                                    },
                                    modifier = Modifier.testTag("desktop_start_button"),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Start View")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf("low", "medium", "high").forEach { q ->
                                FilterChip(
                                    selected = desktopQuality == q,
                                    onClick = { onChangeQuality(q) },
                                    label = { Text(q.replaceFirstChar { it.uppercase() }) },
                                    modifier = Modifier.testTag("desktop_quality_$q"),
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            if (desktopStatus.streaming) {
                                OutlinedButton(
                                    onClick = { onSetPaused(!desktopStatus.paused) },
                                    modifier = Modifier.testTag("desktop_pause_button"),
                                ) {
                                    Icon(
                                        if (desktopStatus.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (desktopStatus.paused) "Resume" else "Pause")
                                }
                            }
                        }
                    }
                }

                // Live Frame Viewport
                item {
                    ConnectoCard {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .background(Color(0xFF0F172A), MaterialTheme.shapes.small),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (decodedBitmap != null) {
                                DesktopCanvasSurface(
                                    bitmap = decodedBitmap,
                                    frame = desktopFrame,
                                    controlEnabled = desktopStatus.controlEnabled && canControl,
                                    onSizeChanged = { canvasSize = it },
                                    onTapNorm = { nx, ny ->
                                        lastNormX = nx; lastNormY = ny
                                        onSendInput(DesktopInputRequest(action = "left_click", x = nx, y = ny))
                                    },
                                    onDoubleTapNorm = { nx, ny ->
                                        lastNormX = nx; lastNormY = ny
                                        onSendInput(DesktopInputRequest(action = "double_click", x = nx, y = ny))
                                    },
                                    onLongPressNorm = { nx, ny ->
                                        lastNormX = nx; lastNormY = ny
                                        onSendInput(DesktopInputRequest(action = "right_click", x = nx, y = ny))
                                    },
                                    onMoveNorm = { nx, ny ->
                                        lastNormX = nx; lastNormY = ny
                                        onSendInput(DesktopInputRequest(action = "move", x = nx, y = ny))
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(16.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.DesktopWindows,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.7f),
                                        modifier = Modifier.size(40.dp),
                                    )
                                    Text(
                                        text = desktopFrame?.error?.takeIf { it.isNotBlank() }
                                            ?: desktopFrame?.message?.takeIf { it.isNotBlank() }
                                            ?: if (desktopStatus.streaming) "Waiting for desktop frame..." else "Tap 'Start View' to stream your Windows screen.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White.copy(alpha = 0.85f),
                                    )
                                }
                            }
                        }
                    }
                }

                // Remote Input Control Toggle & Tools
                item {
                    ConnectoCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text("Enable Remote Control", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (!canControl) {
                                        "Locked — grant 'remote_input' via VIP Request first"
                                    } else if (desktopStatus.controlEnabled) {
                                        "Touch screen to move/click mouse. Warning banner shown on PC."
                                    } else {
                                        "View-only mode active (safe)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = desktopStatus.controlEnabled,
                                onCheckedChange = { onToggleRemoteControl(it) },
                                enabled = canControl,
                                modifier = Modifier.testTag("desktop_control_switch"),
                            )
                        }

                        if (!canControl) {
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onOpenVipRequest,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Request 'remote_input' in VIP Request")
                            }
                        } else if (desktopStatus.controlEnabled) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Text(
                                        "Remote control active (tap=left click, double-tap=double click, long-press=right click). Standard user permissions apply; UAC prompts are never bypassed.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { onSendInput(DesktopInputRequest(action = "left_click", x = lastNormX, y = lastNormY)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Mouse, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("L-Click")
                                }
                                OutlinedButton(
                                    onClick = { onSendInput(DesktopInputRequest(action = "right_click", x = lastNormX, y = lastNormY)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("R-Click")
                                }
                                OutlinedButton(
                                    onClick = { onSendInput(DesktopInputRequest(action = "scroll", x = lastNormX, y = lastNormY, deltaY = 120)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Scroll ↑")
                                }
                                OutlinedButton(
                                    onClick = { onSendInput(DesktopInputRequest(action = "scroll", x = lastNormX, y = lastNormY, deltaY = -120)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Scroll ↓")
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = typingText,
                                    onValueChange = { typingText = it },
                                    label = { Text("Type text on Windows PC") },
                                    leadingIcon = { Icon(Icons.Rounded.Keyboard, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).testTag("desktop_type_input"),
                                )
                                Button(
                                    onClick = {
                                        if (typingText.isNotEmpty()) {
                                            onSendInput(DesktopInputRequest(action = "text", text = typingText))
                                            typingText = ""
                                        }
                                    },
                                    enabled = typingText.isNotEmpty(),
                                    modifier = Modifier.testTag("desktop_type_send"),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send text")
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf("Enter", "Backspace", "Tab", "Escape").forEach { keyName ->
                                    FilterChip(
                                        selected = false,
                                        onClick = { onSendInput(DesktopInputRequest(action = "key_tap", key = keyName.lowercase())) },
                                        label = { Text(keyName) },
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

@Composable
private fun DesktopCanvasSurface(
    bitmap: ImageBitmap?,
    frame: DesktopFrameDto?,
    controlEnabled: Boolean,
    onSizeChanged: (IntSize) -> Unit,
    onTapNorm: (Double, Double) -> Unit,
    onDoubleTapNorm: (Double, Double) -> Unit,
    onLongPressNorm: (Double, Double) -> Unit,
    onMoveNorm: (Double, Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    val pointerMod = if (controlEnabled) {
        modifier
            .onSizeChanged {
                boxSize = it
                onSizeChanged(it)
            }
            .pointerInput(controlEnabled, boxSize) {
                detectTapGestures(
                    onTap = { offset ->
                        val nx = (offset.x / boxSize.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        val ny = (offset.y / boxSize.height.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        onTapNorm(nx, ny)
                    },
                    onDoubleTap = { offset ->
                        val nx = (offset.x / boxSize.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        val ny = (offset.y / boxSize.height.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        onDoubleTapNorm(nx, ny)
                    },
                    onLongPress = { offset ->
                        val nx = (offset.x / boxSize.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        val ny = (offset.y / boxSize.height.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                        onLongPressNorm(nx, ny)
                    },
                )
            }
            .pointerInput(controlEnabled, boxSize) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val nx = (change.position.x / boxSize.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                    val ny = (change.position.y / boxSize.height.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0)
                    onMoveNorm(nx, ny)
                }
            }
    } else {
        modifier.onSizeChanged {
            boxSize = it
            onSizeChanged(it)
        }
    }

    Box(modifier = pointerMod, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = frame?.let { "Windows Desktop ${it.screenWidth}x${it.screenHeight}" } ?: "Windows Desktop",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
