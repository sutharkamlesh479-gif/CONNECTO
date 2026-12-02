package com.example

import android.content.Context
import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.SecureCredentialStore
import com.example.network.ActivityOverviewResponse
import com.example.network.AuthBenchmarkResponse
import com.example.network.ChromeTabsResponse
import com.example.network.ConnectionState
import com.example.network.DeviceKeyManager
import com.example.network.DiagnosticsSummaryResponse
import com.example.network.EmergencyActionRequest
import com.example.network.EmergencyActionResponse
import com.example.network.EmergencyAgentState
import com.example.network.EmergencyStatusResponse
import com.example.network.FsListResponse
import com.example.network.TrustedDeviceDto
import com.example.network.WakeHealthResponse
import com.example.network.WakeServerRequest
import com.example.network.WakeServerResponse
import com.example.network.WakeUiState
import com.example.ui.screens.EmergencyControlScreen
import com.example.ui.theme.ConnectoTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConnectoV4Test {

    @get:Rule
    val composeRule = createComposeRule()

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun `device key manager generates persistent ECDSA P-256 keypair and verifiable signatures`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyManager = DeviceKeyManager(context)

        val spkiB64 = keyManager.getPublicKeySpkiB64()
        val fpHex = keyManager.getKeyFingerprintHex()
        assertTrue(spkiB64.isNotBlank())
        assertEquals(64, fpHex.length)
        assertEquals(fpHex, fpHex.lowercase())

        // Subsequent calls must return the same persisted identity key
        assertEquals(spkiB64, keyManager.getPublicKeySpkiB64())
        assertEquals(fpHex, keyManager.getKeyFingerprintHex())

        val derBytes = Base64.decode(spkiB64, Base64.NO_WRAP)
        val expectedFp = MessageDigest.getInstance("SHA-256").digest(derBytes)
            .joinToString("") { "%02x".format(it) }.lowercase()
        assertEquals(expectedFp, fpHex)

        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(derBytes))

        val nonce = keyManager.generateNonce()
        assertTrue(nonce.length >= 24)

        val wakeCanonical = DeviceKeyManager.buildWakeCanonicalMessage("dev-pixel", fpHex, 1733040000000L, nonce)
        assertEquals("CONNECTO_WAKE_V1|dev-pixel|$fpHex|1733040000000|$nonce", wakeCanonical)
        val wakeSig = keyManager.signCanonical(wakeCanonical)

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pubKey)
        verifier.update(wakeCanonical.toByteArray(Charsets.UTF_8))
        assertTrue(verifier.verify(Base64.decode(wakeSig, Base64.NO_WRAP)))

        val emgCanonical = DeviceKeyManager.buildEmergencyCanonicalMessage("dev-pixel", fpHex, "Shutdown", 30, 1733040000000L, nonce)
        assertEquals("CONNECTO_EMERGENCY_V1|dev-pixel|$fpHex|shutdown|30|1733040000000|$nonce", emgCanonical)
        val emgSig = keyManager.signCanonical(emgCanonical)

        verifier.initVerify(pubKey)
        verifier.update(emgCanonical.toByteArray(Charsets.UTF_8))
        assertTrue(verifier.verify(Base64.decode(emgSig, Base64.NO_WRAP)))

        // Tampering delay or action must fail verification
        val tampered = DeviceKeyManager.buildEmergencyCanonicalMessage("dev-pixel", fpHex, "shutdown", 0, 1733040000000L, nonce)
        verifier.initVerify(pubKey)
        verifier.update(tampered.toByteArray(Charsets.UTF_8))
        assertFalse(verifier.verify(Base64.decode(emgSig, Base64.NO_WRAP)))
    }

    @Test
    fun `v4 protocol DTOs deserialize and serialize cleanly`() {
        val fsPageJson = """
            {
              "current_path": "C:\\Users\\Docs",
              "parent_path": "C:\\Users",
              "entries": [{"name":"report.pdf","path":"C:\\Users\\Docs\\report.pdf","is_dir":false,"size":4096,"modified_ts":1700000000000,"extension":".pdf","readonly":false}],
              "offset": 0,
              "limit": 200,
              "total_count": 350,
              "has_more": true,
              "skipped_count": 2
            }
        """.trimIndent()
        val fsPage = moshi.adapter(FsListResponse::class.java).fromJson(fsPageJson)
        assertNotNull(fsPage)
        assertEquals(350, fsPage?.totalCount)
        assertTrue(fsPage?.hasMore == true)
        assertEquals(2, fsPage?.skippedCount)

        val wakeHealth = moshi.adapter(WakeHealthResponse::class.java)
            .fromJson("""{"service":"connecto_wake_agent","version":"1.0","main_server_running":false,"main_port":8765,"wake_port":8767}""")
        assertEquals(8767, wakeHealth?.wakePort)
        assertFalse(wakeHealth?.mainServerRunning ?: true)

        val wakeReqJson = moshi.adapter(WakeServerRequest::class.java)
            .toJson(WakeServerRequest("dev1", "fphex", 123456L, "nonce-12345678", "sig-b64"))
        assertTrue(wakeReqJson.contains("\"action\":\"wake_server\""))

        val wakeRes = moshi.adapter(WakeServerResponse::class.java)
            .fromJson("""{"ok":true,"status":"started","server_port":8765,"message":"Ready"}""")
        assertTrue(wakeRes?.ok == true)
        assertEquals("started", wakeRes?.status)

        val emgStatus = moshi.adapter(EmergencyStatusResponse::class.java)
            .fromJson("""{"online":true,"server_name":"LAPTOP","relay_connected":true,"action_state":"pending","pending_action":"shutdown","remaining_seconds":25}""")
        assertTrue(emgStatus?.online == true)
        assertEquals("shutdown", emgStatus?.pendingAction)

        val emgReqJson = moshi.adapter(EmergencyActionRequest::class.java)
            .toJson(EmergencyActionRequest("dev1", "lock", 0, 123456L, "nonce-12345678", "sig-b64", "fphex"))
        assertTrue(emgReqJson.contains("\"action\":\"lock\""))

        val emgRes = moshi.adapter(EmergencyActionResponse::class.java)
            .fromJson("""{"ok":true,"status":"completed","action":"lock","action_state":"completed","message":"Locked"}""")
        assertTrue(emgRes?.ok == true)

        val activity = moshi.adapter(ActivityOverviewResponse::class.java)
            .fromJson("""{"platform":"win32","open_windows":[{"pid":101,"app_name":"VS Code","process_name":"Code.exe","window_title":"Main.kt","is_active":true,"state_label":"Active"}],"background_apps":[{"pid":202,"app_name":"python","process_name":"python.exe","cpu_percent":1.2,"memory_mb":42.0,"status":"running","can_close":false}],"window_count":1,"background_count":1}""")
        assertEquals(1, activity?.openWindows?.size)
        assertEquals("VS Code", activity?.openWindows?.first()?.appName)

        val chrome = moshi.adapter(ChromeTabsResponse::class.java)
            .fromJson("""{"enabled":true,"connected":true,"tabs":[{"tab_id":"1","window_id":"1","title":"GitHub","url":"https://github.com","active":true}]}""")
        assertTrue(chrome?.enabled == true)
        assertEquals("GitHub", chrome?.tabs?.first()?.title)

        val diag = moshi.adapter(DiagnosticsSummaryResponse::class.java)
            .fromJson("""{"app_version":"4.0.0","protocol_version":"1.0","server_name":"WIN11","primary_ip":"192.168.137.1","port":8765,"wake_port":8767,"emergency_port":8769,"relay_enabled":true,"relay_connected":false,"kdf_configured":"argon2id"}""")
        assertEquals("argon2id", diag?.kdfConfigured)
        assertEquals(8767, diag?.wakePort)
        assertEquals(8769, diag?.emergencyPort)

        val bench = moshi.adapter(AuthBenchmarkResponse::class.java)
            .fromJson("""{"kdf":"scrypt","create_ms":14.5,"verify_ms":14.2,"verified":true}""")
        assertTrue(bench?.verified == true)

        val dev = moshi.adapter(TrustedDeviceDto::class.java)
            .fromJson("""{"device_id":"d1","device_name":"Pixel","device_model":"Pixel 9","key_fp_short":"ABCD:1234...","vip_wake_allowed":true,"emergency_control_allowed":true}""")
        assertTrue(dev?.vipWakeAllowed == true)
        assertTrue(dev?.emergencyControlAllowed == true)
    }

    @Test
    fun `secure credential store persists and removes refresh tokens`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SecureCredentialStore(context)
        val fp = "aabbccddeeff0011"
        assertNull(store.getRefreshToken(fp))
        store.saveRefreshToken(fp, "ref_token_xyz_123456")
        assertEquals("ref_token_xyz_123456", store.getRefreshToken(fp))
        store.removeToken(fp)
        assertNull(store.getRefreshToken(fp))
    }

    @Test
    fun `v4 enums cover all wake and emergency states`() {
        assertTrue(WakeUiState.entries.contains(WakeUiState.SERVER_OFFLINE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.WAKE_AGENT_AVAILABLE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.VIP_WAKE_AVAILABLE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.SERVER_STARTING))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.EMERGENCY_AGENT_AVAILABLE))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.EMERGENCY_AGENT_OFFLINE))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.LAPTOP_POWERED_OFF))
    }

    @Test
    fun `emergency control screen renders controls and enforces confirmation dialog for shutdown`() {
        var sentAction: String? = null
        var sentDelay = -1
        composeRule.setContent {
            ConnectoTheme {
                EmergencyControlScreen(
                    connectionState = ConnectionState.CONNECTED,
                    emergencyState = EmergencyAgentState.EMERGENCY_AGENT_AVAILABLE,
                    emergencyStatus = EmergencyStatusResponse(online = true, serverName = "WIN11-LAPTOP", actionState = "idle"),
                    emergencyMessage = "Emergency Agent online",
                    relayEmergencyOnline = false,
                    vipPermissions = mapOf("emergency_power_control" to true),
                    defaultHost = "192.168.137.1",
                    onRefreshStatus = {},
                    onSendEmergencyAction = { action, delay, _ ->
                        sentAction = action
                        sentDelay = delay
                    },
                    onOpenVipRequest = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("emergency_lock_button").assertIsDisplayed()
        composeRule.onNodeWithTag("emergency_sleep_button").assertIsDisplayed()
        composeRule.onNodeWithTag("emergency_hibernate_button").assertIsDisplayed()
        composeRule.onNodeWithTag("emergency_shutdown_button").assertIsDisplayed()
        composeRule.onNodeWithTag("emergency_restart_button").assertIsDisplayed()

        // Destructive action opens confirmation dialog before dispatching anything
        composeRule.onNodeWithTag("emergency_shutdown_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_emergency_destructive_button").assertIsDisplayed()
        assertNull(sentAction)

        composeRule.onNodeWithTag("confirm_emergency_destructive_button").performClick()
        composeRule.waitForIdle()
        assertEquals("shutdown", sentAction)
        assertEquals(15, sentDelay)
    }
}
