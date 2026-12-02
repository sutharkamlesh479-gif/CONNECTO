package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.network.ConnectionState
import com.example.ui.FormatUtils
import com.example.ui.theme.ConnectoAmber
import com.example.ui.theme.ConnectoAmberSoft
import com.example.ui.theme.ConnectoCobalt
import com.example.ui.theme.ConnectoCobaltSoft
import com.example.ui.theme.ConnectoRed
import com.example.ui.theme.ConnectoRedSoft
import com.example.ui.theme.ConnectoTeal
import com.example.ui.theme.ConnectoTealSoft
import com.example.ui.viewmodel.PendingPairingUiState
import com.example.ui.viewmodel.TofuConfirmationUiState

@Composable
fun ConnectoCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun ConnectionStatusBadge(
    state: ConnectionState,
    isRemoteRelay: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val (label, bg, fg) = when (state) {
        ConnectionState.CONNECTED -> if (isRemoteRelay) {
            Triple("CONNECTED — REMOTE", ConnectoCobaltSoft, ConnectoCobalt)
        } else {
            Triple("CONNECTED — LOCAL", ConnectoTealSoft, ConnectoTeal)
        }
        ConnectionState.CONNECTING -> Triple("CONNECTING", ConnectoCobaltSoft, ConnectoCobalt)
        ConnectionState.PAIRING -> Triple("PAIRING", ConnectoAmberSoft, ConnectoAmber)
        ConnectionState.RECONNECTING -> Triple("RECONNECTING", ConnectoAmberSoft, ConnectoAmber)
        ConnectionState.AUTH_FAILED -> Triple("AUTH FAILED", ConnectoRedSoft, ConnectoRed)
        ConnectionState.PC_OFFLINE -> Triple("PC OFFLINE", MaterialTheme.colorScheme.surfaceVariant, ConnectoAmber)
        ConnectionState.RELAY_UNAVAILABLE -> Triple("RELAY UNAVAILABLE", ConnectoRedSoft, ConnectoRed)
        ConnectionState.REVOKED -> Triple("REVOKED", ConnectoRedSoft, ConnectoRed)
        ConnectionState.ERROR -> Triple("ERROR", ConnectoRedSoft, ConnectoRed)
        ConnectionState.DISCONNECTED -> Triple("DISCONNECTED", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val animatedBg by animateColorAsState(bg, label = "badgeBg")
    val animatedFg by animateColorAsState(fg, label = "badgeFg")

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = animatedBg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(animatedFg),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = animatedFg,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
fun SectionHeader(title: String, subtitle: String? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun TofuFingerprintDialog(
    state: TofuConfirmationUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = "Verify TLS certificate",
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text("Verify Windows PC Fingerprint") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Confirm that this SHA-256 TLS certificate fingerprint matches the CONNECTO terminal on ${state.serverName} (${state.host}:${state.port}):",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = state.certSha256.chunked(8).joinToString(" "),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Text(
                    text = "This certificate will be pinned locally for all future connections.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("confirm_tofu_button"),
            ) {
                Text("Trust & Request Pairing")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun PendingPairingDialog(
    state: PendingPairingUiState,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = "Pairing approval pending",
                tint = ConnectoAmber,
            )
        },
        title = { Text("Approve on Windows Laptop") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "A pairing request was sent to ${state.serverName} (${state.host}:${state.port}). Type 'y' in the Windows CONNECTO terminal to accept.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "VERIFICATION CODE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = state.verificationCode,
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = if (state.qrVerified) "QR verified • waiting for laptop approval..." else "Waiting for laptop approval...",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    text = "TLS FP: ${FormatUtils.shortFingerprint(state.certSha256)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("dismiss_pairing_dialog_button"),
            ) {
                Text("Hide")
            }
        },
    )
}
