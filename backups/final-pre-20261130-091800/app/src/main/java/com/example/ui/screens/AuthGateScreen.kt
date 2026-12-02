package com.example.ui.screens

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ui.components.ConnectoCard
import com.example.ui.viewmodel.AppLockState

@Composable
fun AuthGateScreen(
    lockState: AppLockState,
    biometricEnabled: Boolean,
    authBusy: Boolean,
    authError: String?,
    onSetupPassword: (password: String, confirm: String, enableBiometric: Boolean) -> Unit,
    onUnlockWithPassword: (password: String) -> Unit,
    onBiometricSuccess: () -> Unit,
    onClearError: () -> Unit,
) {
    val context = LocalContext.current
    var password by remember(lockState) { mutableStateOf("") }
    var confirm by remember(lockState) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var enableBiometricDraft by remember { mutableStateOf(true) }
    var biometricNote by remember { mutableStateOf<String?>(null) }

    val biometricSupported = remember(context) { canAuthenticateBiometric(context) }
    val activeCancellation = remember { mutableStateOf<CancellationSignal?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeCancellation.value?.cancel()
            activeCancellation.value = null
        }
    }

    fun triggerBiometricPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !biometricSupported) {
            biometricNote = "Biometric hardware not enrolled on this device."
            return
        }
        activeCancellation.value?.cancel()
        val signal = CancellationSignal()
        activeCancellation.value = signal
        biometricNote = null
        try {
            val builder = BiometricPrompt.Builder(context)
                .setTitle("Unlock CONNECTO")
                .setSubtitle("Verify your identity to access your paired Windows PC")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setNegativeButton("Use Password", context.mainExecutor) { _, _ -> }
            }
            val prompt = builder.build()
            prompt.authenticate(
                signal,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onBiometricSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED &&
                            errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                        ) {
                            biometricNote = errString?.toString() ?: "Biometric unlock unavailable."
                        }
                    }

                    override fun onAuthenticationFailed() {
                        biometricNote = "Biometric not recognized. Try again or use your password."
                    }
                },
            )
        } catch (t: Throwable) {
            biometricNote = t.message ?: "Biometric prompt unavailable."
        }
    }

    LaunchedEffect(lockState, biometricEnabled, biometricSupported) {
        if (lockState == AppLockState.LOCKED && biometricEnabled && biometricSupported) {
            triggerBiometricPrompt()
        }
    }

    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(72.dp),
                ) {
                    Icon(
                        imageVector = if (lockState == AppLockState.NEEDS_SETUP) Icons.Rounded.Security else Icons.Rounded.Lock,
                        contentDescription = "CONNECTO Security Lock",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(18.dp),
                    )
                }

                Text(
                    text = "CONNECTO",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (lockState == AppLockState.NEEDS_SETUP) {
                        "First-Time Security Setup"
                    } else {
                        "Enter your CONNECTO password to unlock and reconnect"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                ConnectoCard {
                    Text(
                        text = if (lockState == AppLockState.NEEDS_SETUP) {
                            "Create Your Master App Password"
                        } else {
                            "Unlock CONNECTO Vault"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (lockState == AppLockState.NEEDS_SETUP) {
                            "Stored only as a salted PBKDF2-HMAC-SHA256 hash inside Android Keystore AES-256-GCM. Never stored in plaintext."
                        } else {
                            "Required before accessing files, remote desktop, commands, or power controls."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            onClearError()
                        },
                        label = {
                            Text(
                                if (lockState == AppLockState.NEEDS_SETUP) {
                                    "CONNECTO Password (min 8 chars)"
                                } else {
                                    "CONNECTO Password"
                                },
                            )
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = if (lockState == AppLockState.NEEDS_SETUP) ImeAction.Next else ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (lockState == AppLockState.LOCKED && !authBusy) {
                                    onUnlockWithPassword(password)
                                }
                            },
                        ),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showPassword) "Hide password" else "Show password",
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_password_input"),
                    )

                    if (lockState == AppLockState.NEEDS_SETUP) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = confirm,
                            onValueChange = {
                                confirm = it
                                onClearError()
                            },
                            label = { Text("Confirm CONNECTO Password") },
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (!authBusy) {
                                        onSetupPassword(password, confirm, enableBiometricDraft && biometricSupported)
                                    }
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_confirm_password_input"),
                        )

                        if (biometricSupported) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("Enable Biometric Unlock", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "Allow fingerprint / face unlock for quick access",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = enableBiometricDraft,
                                    onCheckedChange = { enableBiometricDraft = it },
                                    modifier = Modifier.testTag("auth_setup_biometric_switch"),
                                )
                            }
                        }
                    }

                    val displayedError = authError ?: biometricNote
                    if (!displayedError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = displayedError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (lockState == AppLockState.NEEDS_SETUP) {
                                onSetupPassword(password, confirm, enableBiometricDraft && biometricSupported)
                            } else {
                                onUnlockWithPassword(password)
                            }
                        },
                        enabled = !authBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("auth_submit_button"),
                    ) {
                        if (authBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Verifying...")
                        } else {
                            Text(
                                if (lockState == AppLockState.NEEDS_SETUP) {
                                    "Save Password & Continue"
                                } else {
                                    "Unlock CONNECTO"
                                },
                            )
                        }
                    }

                    if (lockState == AppLockState.LOCKED && biometricEnabled && biometricSupported) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { triggerBiometricPrompt() },
                            enabled = !authBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("auth_biometric_button"),
                        ) {
                            Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Unlock with Biometrics")
                        }
                    }
                }
            }
        }
    }
}

private fun canAuthenticateBiometric(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val mgr = context.getSystemService(BiometricManager::class.java) ?: return false
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            mgr.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK,
            )
        } else {
            @Suppress("DEPRECATION")
            mgr.canAuthenticate()
        }
        code == BiometricManager.BIOMETRIC_SUCCESS
    } else {
        true
    }
}
