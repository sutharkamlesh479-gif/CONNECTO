package com.example

import com.example.network.AuthChallengeResponse
import com.example.network.AuthVerifyRequest
import com.example.network.AuthVerifyResponse
import com.example.network.CONNECTO_PROTOCOL_VERSION
import com.example.network.CommandExecResult
import com.example.network.CommandsListResponse
import com.example.network.HealthResponse
import com.example.network.PairRequestDto
import com.example.network.PairStatusResponse
import com.example.network.PassphraseCrypto
import com.example.network.PinningTlsFactory
import com.example.network.PowerActionRequest
import com.example.network.PowerStatusResponse
import com.example.network.QrPairingPayload
import com.example.network.RunningAppsResponse
import com.example.network.SecurityStatusResponse
import com.example.network.TelemetrySnapshot
import com.example.network.TrustedDevicesResponse
import com.example.network.UploadCompleteResponse
import com.example.network.UploadInitRequest
import com.example.network.UploadInitResponse
import com.example.network.WorkspaceListResponse
import com.example.network.WsEnvelope
import com.example.ui.FormatUtils
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.CertificateException
import javax.net.ssl.X509TrustManager

class ConnectoProtocolTest {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Test
    fun `health and qr payloads match connecto_py schema`() {
        val healthJson = """
            {"service":"connecto","protocol_version":"1.0","app_version":"2.0.0","server_name":"WIN11-PC","ip":"192.168.137.1","port":8765,"tls":true,"cert_sha256":"deadbeef"}
        """.trimIndent()
        val health = moshi.adapter(HealthResponse::class.java).fromJson(healthJson)
        assertNotNull(health)
        assertEquals("connecto", health?.service)
        assertEquals(CONNECTO_PROTOCOL_VERSION, health?.protocolVersion)
        assertEquals("2.0.0", health?.appVersion)
        assertEquals(8765, health?.port)

        val qrJson = """
            {"v":"1.0","host":"192.168.137.1","port":8765,"tls":true,"fp":"abcd1234","code":"482910","name":"WIN11-PC"}
        """.trimIndent()
        val qr = moshi.adapter(QrPairingPayload::class.java).fromJson(qrJson)
        assertNotNull(qr)
        assertEquals("482910", qr?.code)
        assertEquals("abcd1234", qr?.fp)
    }

    @Test
    fun `pairing and upload dtos serialize with exact python snake_case keys`() {
        val pairReq = PairRequestDto(
            protocolVersion = "1.0",
            deviceId = "android-123",
            deviceName = "Pixel 8",
            deviceModel = "Google Pixel 8",
            pairingCode = "482910",
        )
        val pairJson = moshi.adapter(PairRequestDto::class.java).toJson(pairReq)
        assertTrue(pairJson.contains("\"protocol_version\":\"1.0\""))
        assertTrue(pairJson.contains("\"device_id\":\"android-123\""))
        assertTrue(pairJson.contains("\"pairing_code\":\"482910\""))

        val statusJson = """{"request_id":"r1","status":"approved","server_name":"LAPTOP","cert_sha256":"fp1","auth_token":"tok_abc"}"""
        val status = moshi.adapter(PairStatusResponse::class.java).fromJson(statusJson)
        assertEquals("approved", status?.status)
        assertEquals("tok_abc", status?.authToken)

        val initReq = UploadInitRequest(
            transferId = "t1",
            filename = "archive.zip",
            targetDir = "APKs",
            totalBytes = 2048L,
            sha256 = "a".repeat(64),
            chunkSize = 524288,
            conflictPolicy = "ask",
        )
        val initJson = moshi.adapter(UploadInitRequest::class.java).toJson(initReq)
        assertTrue(initJson.contains("\"total_bytes\":2048"))
        assertTrue(initJson.contains("\"target_dir\":\"APKs\""))
        assertTrue(initJson.contains("\"conflict_policy\":\"ask\""))

        val initResp = moshi.adapter(UploadInitResponse::class.java)
            .fromJson("""{"transfer_id":"t1","received_bytes":1024,"chunk_size":524288}""")
        assertEquals(1024L, initResp?.receivedBytes)

        val completeResp = moshi.adapter(UploadCompleteResponse::class.java)
            .fromJson("""{"saved_path":"APKs/archive.zip","size":2048,"sha256":"${"a".repeat(64)}"}""")
        assertEquals("APKs/archive.zip", completeResp?.savedPath)
    }

    @Test
    fun `workspace listing telemetry and command results deserialize cleanly`() {
        val listJson = """
            {"current_path":"docs","parent_path":"","workspace_root":"C:\\workspace","entries":[{"name":"notes.txt","path":"docs/notes.txt","is_dir":false,"size":1024,"modified_ts":1700000000000}]}
        """.trimIndent()
        val list = moshi.adapter(WorkspaceListResponse::class.java).fromJson(listJson)
        assertEquals(1, list?.entries?.size)
        assertEquals("notes.txt", list?.entries?.first()?.name)

        val telemetryJson = """
            {
              "cpu_percent": 31.4,
              "cpu_cores": [30.0, 32.8],
              "ram_used_bytes": 4000000000,
              "ram_total_bytes": 8000000000,
              "ram_percent": 50.0,
              "disks": [{"mount":"C:\\","fstype":"NTFS","total_bytes":1000,"used_bytes":500,"free_bytes":500,"percent":50.0}],
              "battery": {"percent": 75.0, "plugged": false, "secs_left": 7200},
              "network": {"up_bytes_per_sec": 2048, "down_bytes_per_sec": 102400, "total_sent_bytes": 10, "total_recv_bytes": 20},
              "os_version": "Windows 11",
              "hostname": "WIN11-LAPTOP",
              "local_ip": "192.168.137.1",
              "processes": [{"pid": 42, "name": "connecto.py", "cpu_percent": 0.5, "memory_mb": 34.0, "status": "running"}]
            }
        """.trimIndent()
        val snap = moshi.adapter(TelemetrySnapshot::class.java).fromJson(telemetryJson)
        assertEquals(75.0, snap?.battery?.percent ?: 0.0, 0.1)
        assertEquals("connecto.py", snap?.processes?.first()?.name)

        val cmdsJson = """
            {"commands":[{"id":"sys_info","name":"System Summary","description":"OS","sensitive":false}],"scripts":[{"name":"system_health_check.py","size":900,"modified_ts":1700000000000}]}
        """.trimIndent()
        val cmds = moshi.adapter(CommandsListResponse::class.java).fromJson(cmdsJson)
        assertEquals(1, cmds?.commands?.size)
        assertEquals("system_health_check.py", cmds?.scripts?.first()?.name)

        val execJson = """
            {"exec_id":"e1","command_id":"sys_info","status":"completed","exit_code":0,"stdout":"OK","stderr":"","duration_ms":12}
        """.trimIndent()
        val execRes = moshi.adapter(CommandExecResult::class.java).fromJson(execJson)
        assertEquals(0, execRes?.exitCode)

        val wsEnv = moshi.adapter(WsEnvelope::class.java)
            .fromJson("""{"v":"1.0","type":"pong","id":"1","ts":100,"payload":{"client_ts":90,"server_ts":100}}""")
        assertEquals("pong", wsEnv?.type)
    }

    @Test
    fun `v2 security apps power and trusted devices dtos match connecto_py schema`() {
        val secJson = """{"passphrase_configured":true,"trusted_device_count":2,"relay_enabled":true,"relay_connected":true,"relay_url":"wss://relay.example.com","relay_id":"win11-pc"}"""
        val sec = moshi.adapter(SecurityStatusResponse::class.java).fromJson(secJson)
        assertTrue(sec?.passphraseConfigured == true)
        assertTrue(sec?.relayConnected == true)

        val chal = moshi.adapter(AuthChallengeResponse::class.java)
            .fromJson("""{"nonce":"nonce-abc","kdf":"pbkdf2_hmac_sha256","iterations":210000,"salt_hex":"00112233445566778899aabbccddeeff"}""")
        assertEquals(210_000, chal?.iterations)

        val verifyReqJson = moshi.adapter(AuthVerifyRequest::class.java)
            .toJson(AuthVerifyRequest("dev-1", "Phone", "Pixel", "nonce-abc", "655982b2393c2eb08e32554726fb397a51ad5c54abd64e2fd2bdb7728fdd8d87"))
        assertTrue(verifyReqJson.contains("\"proof_hmac\":\"655982b239"))

        val verifyRes = moshi.adapter(AuthVerifyResponse::class.java)
            .fromJson("""{"authorized":true,"auth_token":"tok_xyz","server_name":"WIN11","cert_sha256":"fp99"}""")
        assertTrue(verifyRes?.authorized == true)

        val apps = moshi.adapter(RunningAppsResponse::class.java)
            .fromJson("""{"apps":[{"pid":1234,"app_name":"Notepad","process_name":"notepad.exe","cpu_percent":0.2,"memory_mb":14.5,"status":"running","can_close":true}],"count":1}""")
        assertEquals("Notepad", apps?.apps?.first()?.appName)

        val powerReq = moshi.adapter(PowerActionRequest::class.java).toJson(PowerActionRequest("restart", 30, true))
        assertTrue(powerReq.contains("\"delay_seconds\":30"))
        val powerRes = moshi.adapter(PowerStatusResponse::class.java)
            .fromJson("""{"target_pc":"WIN11","pending_action":"restart","remaining_seconds":28}""")
        assertEquals("restart", powerRes?.pendingAction)

        val devs = moshi.adapter(TrustedDevicesResponse::class.java)
            .fromJson("""{"devices":[{"device_id":"d1","device_name":"Pixel","device_model":"Pixel 8","paired_at":100,"last_seen":200,"connection_type":"Remote","online":false}]}""")
        assertEquals("Remote", devs?.devices?.first()?.connectionType)
        assertFalse(devs?.devices?.first()?.online ?: true)
    }

    @Test
    fun `pbkdf2 challenge proof matches python hashlib pbkdf2_hmac vector`() {
        val proof = PassphraseCrypto.computeChallengeProofHex(
            passphrase = "connecto-v2-secret",
            saltHex = "00112233445566778899aabbccddeeff",
            iterations = 210_000,
            nonce = "nonce-abc",
            deviceId = "dev-1",
        )
        assertEquals("655982b2393c2eb08e32554726fb397a51ad5c54abd64e2fd2bdb7728fdd8d87", proof)
    }

    @Test(expected = CertificateException::class)
    fun `pinning trust manager rejects empty certificate chain`() {
        val client = PinningTlsFactory.buildClient("abcd1234")
        val tm = client.x509TrustManager as X509TrustManager
        tm.checkServerTrusted(emptyArray(), "RSA")
    }

    @Test
    fun `format utils formats sizes speeds and fingerprints`() {
        assertEquals("0 B", FormatUtils.formatBytes(0))
        assertEquals("1.5 KB", FormatUtils.formatBytes(1536))
        assertEquals("1.0 MB/s", FormatUtils.formatSpeed(1024 * 1024))
        assertEquals("ABCDEF12...89ABCDEF", FormatUtils.shortFingerprint("abcdef120000000089abcdef"))
        assertEquals("1d 2h 5m", FormatUtils.formatUptime(93900L))
    }

    @Test
    fun `salted pbkdf2 master password record verifies and rejects wrong password`() {
        val record = PassphraseCrypto.createSaltedPasswordRecord("ConnectoV3!Strong#9")
        assertTrue(record.startsWith("pbkdf2_sha256\$210000\$"))
        assertTrue(PassphraseCrypto.verifySaltedPasswordRecord("ConnectoV3!Strong#9", record))
        assertFalse(PassphraseCrypto.verifySaltedPasswordRecord("WrongPassword!", record))
    }

    @Test
    fun `v3 multi-drive fs vip and desktop dtos match connecto_py schema`() {
        val drivesJson = """
            {
              "drives": [{"drive_id":"C:\\","letter":"C:","name":"Windows (C:)","mount":"C:\\","fstype":"NTFS","total_bytes":500000,"used_bytes":250000,"free_bytes":250000,"percent":50.0,"authorized":true}],
              "workspace_dir": "C:\\CONNECTO\\workspace",
              "authorized_drives": ["C:"]
            }
        """.trimIndent()
        val drives = moshi.adapter(com.example.network.DrivesListResponse::class.java).fromJson(drivesJson)
        assertEquals(1, drives?.drives?.size)
        assertEquals("Windows (C:)", drives?.drives?.first()?.name)
        assertTrue(drives?.drives?.first()?.authorized == true)

        val fsJson = """
            {"current_path":"C:\\Users","parent_path":"C:\\","entries":[{"name":"Docs","path":"C:\\Users\\Docs","is_dir":true,"size":0,"modified_ts":1700000000000,"extension":"","readonly":false}]}
        """.trimIndent()
        val fsList = moshi.adapter(com.example.network.FsListResponse::class.java).fromJson(fsJson)
        assertEquals("C:\\Users", fsList?.currentPath)
        assertTrue(fsList?.entries?.first()?.isDir == true)

        val vipPermJson = """{"device_id":"dev-1","permissions":{"file_view":true,"desktop_view":true,"remote_input":false},"available_scopes":["file_view","desktop_view","remote_input"]}"""
        val vipPerms = moshi.adapter(com.example.network.VipPermissionsResponse::class.java).fromJson(vipPermJson)
        assertTrue(vipPerms?.permissions?.get("desktop_view") == true)
        assertFalse(vipPerms?.permissions?.get("remote_input") == true)

        val desktopFrameJson = """{"available":true,"unchanged":false,"frame_hash":"abc123","width":1280,"height":720,"screen_width":1920,"screen_height":1080,"quality":"medium","image_b64":"AQID","ts":1700000000000}"""
        val frame = moshi.adapter(com.example.network.DesktopFrameDto::class.java).fromJson(desktopFrameJson)
        assertTrue(frame?.available == true)
        assertEquals(1920, frame?.screenWidth)

        val inputJson = moshi.adapter(com.example.network.DesktopInputRequest::class.java)
            .toJson(com.example.network.DesktopInputRequest(action = "scroll", x = 0.5, y = 0.5, deltaY = 120))
        assertTrue(inputJson.contains("\"delta_y\":120"))
    }
}
