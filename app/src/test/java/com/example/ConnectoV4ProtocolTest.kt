package com.example

import com.example.network.ActivityOverviewResponse
import com.example.network.AuthBenchmarkResponse
import com.example.network.ChromeTabsResponse
import com.example.network.DesktopStatusResponse
import com.example.network.DeviceKeyManager
import com.example.network.DiagnosticsSummaryResponse
import com.example.network.EmergencyActionRequest
import com.example.network.EmergencyActionResponse
import com.example.network.EmergencyAgentState
import com.example.network.EmergencyStatusResponse
import com.example.network.FsEntryDto
import com.example.network.FsListResponse
import com.example.network.RefreshTokenRequest
import com.example.network.RefreshTokenResponse
import com.example.network.TrustedDeviceDto
import com.example.network.WakeHealthResponse
import com.example.network.WakeServerRequest
import com.example.network.WakeServerResponse
import com.example.network.WakeUiState
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class ConnectoV4ProtocolTest {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun `canonical wake and emergency payloads sign and verify with ECDSA P-256 and detect tampering`() {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pair = kpg.generateKeyPair()

        val fpHex = MessageDigest.getInstance("SHA-256")
            .digest(pair.public.encoded)
            .joinToString("") { "%02x".format(it) }
            .lowercase()
        assertEquals(64, fpHex.length)

        val nonce = "0123456789abcdef01234567"
        val wakeCanonical = DeviceKeyManager.buildWakeCanonicalMessage("android-dev1", fpHex, 1733040000000L, nonce)
        assertEquals("CONNECTO_WAKE_V1|android-dev1|$fpHex|1733040000000|$nonce", wakeCanonical)

        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(wakeCanonical.toByteArray(Charsets.UTF_8))
        val wakeSigB64 = Base64.getEncoder().encodeToString(signer.sign())

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pair.public)
        verifier.update(wakeCanonical.toByteArray(Charsets.UTF_8))
        assertTrue(verifier.verify(Base64.getDecoder().decode(wakeSigB64)))

        val emgCanonical = DeviceKeyManager.buildEmergencyCanonicalMessage(
            deviceId = "android-dev1",
            keyFingerprint = fpHex,
            action = "Shutdown",
            delaySeconds = 30,
            timestampMs = 1733040000000L,
            nonce = nonce,
        )
        assertEquals("CONNECTO_EMERGENCY_V1|android-dev1|$fpHex|shutdown|30|1733040000000|$nonce", emgCanonical)

        signer.initSign(pair.private)
        signer.update(emgCanonical.toByteArray(Charsets.UTF_8))
        val emgSig = signer.sign()

        verifier.initVerify(pair.public)
        verifier.update(emgCanonical.toByteArray(Charsets.UTF_8))
        assertTrue(verifier.verify(emgSig))

        val tamperedCanonical = DeviceKeyManager.buildEmergencyCanonicalMessage(
            deviceId = "android-dev1",
            keyFingerprint = fpHex,
            action = "shutdown",
            delaySeconds = 0,
            timestampMs = 1733040000000L,
            nonce = nonce,
        )
        verifier.initVerify(pair.public)
        verifier.update(tamperedCanonical.toByteArray(Charsets.UTF_8))
        assertFalse(verifier.verify(emgSig))
    }

    @Test
    fun `v4 protocol DTOs and refresh token schemas serialize and deserialize cleanly`() {
        val fsPageJson = """
            {
              "current_path": "C:\\Users\\Docs",
              "parent_path": "C:\\Users",
              "entries": [
                {"name":"report.pdf","path":"C:\\Users\\Docs\\report.pdf","is_dir":false,"size":4096,"modified_ts":1700000000000,"extension":".pdf","readonly":false},
                {"name":"report.pdf","path":"C:\\Users\\Docs\\report.pdf","is_dir":false,"size":4096,"modified_ts":1700000000000,"extension":".pdf","readonly":false}
              ],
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
        val deduped: List<FsEntryDto> = fsPage!!.entries.distinctBy { it.path }
        assertEquals(1, deduped.size)

        val refreshReqJson = moshi.adapter(RefreshTokenRequest::class.java)
            .toJson(RefreshTokenRequest(deviceId = "android-1", refreshToken = "ref_1234567890abcdef"))
        assertTrue(refreshReqJson.contains("\"refresh_token\":\"ref_1234567890abcdef\""))

        val refreshRes = moshi.adapter(RefreshTokenResponse::class.java)
            .fromJson("""{"authorized":true,"auth_token":"acc_new","refresh_token":"ref_new","expires_at":1733049999000}""")
        assertTrue(refreshRes?.authorized == true)
        assertEquals("acc_new", refreshRes?.authToken)
        assertEquals("ref_new", refreshRes?.refreshToken)

        val desktopStatus = moshi.adapter(DesktopStatusResponse::class.java)
            .fromJson("""{"streaming":true,"paused":true,"control_enabled":false,"quality":"medium","measured_fps":14.5,"bitrate_kbps":820,"congestion_factor":0.85}""")
        assertTrue(desktopStatus?.paused == true)
        assertEquals(820, desktopStatus?.bitrateKbps)
        assertEquals(14.5, desktopStatus?.measuredFps ?: 0.0, 0.01)

        val wakeHealth = moshi.adapter(WakeHealthResponse::class.java)
            .fromJson("""{"service":"connecto_wake_agent","version":"1.0","main_server_running":false,"main_port":8765,"wake_port":8767}""")
        assertEquals(8767, wakeHealth?.wakePort)

        val wakeReqJson = moshi.adapter(WakeServerRequest::class.java)
            .toJson(WakeServerRequest("dev1", "fphex", 123456L, "nonce-12345678", "sig-b64"))
        assertTrue(wakeReqJson.contains("\"action\":\"wake_server\""))

        val wakeRes = moshi.adapter(WakeServerResponse::class.java)
            .fromJson("""{"ok":true,"status":"started","server_port":8765,"message":"Ready"}""")
        assertTrue(wakeRes?.ok == true)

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
    fun `v4 enums cover all wake and emergency states`() {
        assertTrue(WakeUiState.entries.contains(WakeUiState.SERVER_OFFLINE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.WAKE_AGENT_AVAILABLE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.VIP_WAKE_AVAILABLE))
        assertTrue(WakeUiState.entries.contains(WakeUiState.WAKE_REQUEST_SENT))
        assertTrue(WakeUiState.entries.contains(WakeUiState.SERVER_STARTING))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.EMERGENCY_AGENT_AVAILABLE))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.EMERGENCY_AGENT_OFFLINE))
        assertTrue(EmergencyAgentState.entries.contains(EmergencyAgentState.LAPTOP_POWERED_OFF))
    }
}
