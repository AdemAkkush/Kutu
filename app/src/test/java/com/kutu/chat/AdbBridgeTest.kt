package com.kutu.chat

import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.agent.AdbBridge
import com.kutu.chat.domain.agent.AdbEndpoint
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.TermuxBridge
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdbBridgeTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun execJson(exitCode: Int, stdout: String = "", stderr: String = ""): MockResponse =
        MockResponse().setResponseCode(200).setBody(
            buildJsonObject {
                put("exitCode", exitCode)
                put("stdout", stdout)
                put("stderr", stderr)
                put("timedOut", false)
                put("durationMs", 12)
            }.toString(),
        )

    @Test
    fun normalizeHostPortHandlesPortsAddressesAndRejectsInvalid() {
        assertEquals("127.0.0.1:41235", AdbBridge.normalizeHostPort("41235"))
        assertEquals("127.0.0.1:41235", AdbBridge.normalizeHostPort("127.0.0.1:41235"))
        assertEquals("192.168.1.44:5555", AdbBridge.normalizeHostPort("adb://192.168.1.44:5555"))
        assertNull(AdbBridge.normalizeHostPort(""))
        assertNull(AdbBridge.normalizeHostPort("99999"))
        assertNull(AdbBridge.normalizeHostPort("bad host:5555"))
        // Eski cihazlar/TV: yalnızca IP → 5555
        assertEquals("192.168.1.60:5555", AdbBridge.normalizeHostPort("192.168.1.60"))
    }

    @Test
    fun ensureConnectedPrefersSavedRemoteTargetOverLocalPhone() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("adb version\"") -> execJson(0, "Android Debug Bridge version 1.0.41")
                    body.contains("adb devices -l") -> execJson(
                        0,
                        "List of devices attached\n127.0.0.1:41000 device model:Self\n192.168.1.80:37000 device model:Tablet\n",
                    )
                    else -> execJson(0, "ok")
                }
            }
        }
        val adb = AdbBridge(termux = TermuxBridge(), cacheDir = temp.newFolder("multi"))
        val res = adb.ensureConnected(server.url("/").toString(), "tok", savedTarget = "192.168.1.80:37000")
        assertTrue(res.ok)
        assertEquals("192.168.1.80:37000", res.activeSerial)
    }

    @Test
    fun requestedSerialDoesNotSilentlyFallBackToAnotherDevice() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("adb version\"") -> execJson(0, "Android Debug Bridge version 1.0.41")
                    body.contains("adb connect '192.168.1.90:5555'") ->
                        execJson(1, "failed to connect to '192.168.1.90:5555': No route to host")
                    body.contains("adb devices -l") -> execJson(0, "List of devices attached\n127.0.0.1:41000 device model:Self\n")
                    else -> execJson(0, "ok")
                }
            }
        }
        val adb = AdbBridge(
            termux = TermuxBridge(),
            cacheDir = temp.newFolder("strict"),
            discoverConnectOverride = { emptyList() },
        )
        val res = adb.ensureConnected(server.url("/").toString(), "tok", preferredSerial = "192.168.1.90")
        assertFalse(res.ok)
        assertTrue(res.message, res.message.contains("aynı Wi-Fi"))
    }

    @Test
    fun manualConnectFailsWhenOnlyAnotherDeviceIsReady() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("adb version\"") -> execJson(0, "Android Debug Bridge version 1.0.41")
                    body.contains("adb connect") -> execJson(1, "failed to connect to 192.168.1.70:41111: Connection refused")
                    body.contains("adb devices -l") -> execJson(0, "List of devices attached\n127.0.0.1:41000 device model:Self\n")
                    else -> execJson(0, "ok")
                }
            }
        }
        val adb = AdbBridge(termux = TermuxBridge(), cacheDir = temp.newFolder("manual"))
        val res = adb.connect(server.url("/").toString(), "tok", "192.168.1.70:41111")
        assertFalse(res.ok)
        assertTrue(res.message, res.message.contains("Port kapalı"))
    }

    @Test
    fun explainsUnauthorizedAndAuthFailures() {
        assertTrue(AdbBridge.explainConnectFailure("", "unauthorized", false).contains("izin"))
        assertTrue(AdbBridge.explainConnectFailure("failed to authenticate to 1.2.3.4:5", "", false).contains("eşleştir"))
        assertEquals("R58N12ABC", AdbBridge.deviceLabel("adb-R58N12ABC-xYz12"))
    }

    @Test
    fun parseDevicesOutputExtractsReadyOfflineAndModel() {
        val out = """
            List of devices attached
            127.0.0.1:41235       device product:dm3qxxx model:SM_S918B device:dm3q transport_id:2
            192.168.1.10:5555     offline
            192.168.1.11:5555     unauthorized
        """.trimIndent()
        val devices = AdbBridge.parseDevicesOutput(out)
        assertEquals(3, devices.size)
        assertTrue(devices[0].isReady)
        assertEquals("127.0.0.1:41235", devices[0].serial)
        assertEquals("SM_S918B", devices[0].model)
        assertFalse(devices[1].isReady)
        assertEquals("offline", devices[1].state)
        assertEquals("unauthorized", devices[2].state)
    }

    @Test
    fun parseUiHierarchyProducesActionableTapCoordinates() {
        val xml = """
            <hierarchy rotation="0">
              <node index="0" text="" class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
                <node index="0" text="Giriş Yap" resource-id="com.example:id/btn_login" class="android.widget.Button" clickable="true" bounds="[100,1000][500,1200]" />
                <node index="1" text="" content-desc="Ayarlar" class="android.widget.ImageButton" clickable="true" bounds="[900,100][1020,220]" />
              </node>
            </hierarchy>
        """.trimIndent()
        val parsed = AdbBridge.parseUiHierarchy(xml)
        assertTrue(parsed.contains("Button \"Giriş Yap\""))
        assertTrue(parsed.contains("id=btn_login"))
        assertTrue(parsed.contains("[clickable]"))
        assertTrue(parsed.contains("@(300,1100)"))
        assertTrue(parsed.contains("desc=\"Ayarlar\""))
        assertTrue(parsed.contains("@(960,160)"))
    }

    @Test
    fun checkDangerousAdbShellBlocksDestructiveAndAllowsNormalCommands() {
        assertNotNull(AdbBridge.checkDangerousAdbShell("rm -rf /"))
        assertNotNull(AdbBridge.checkDangerousAdbShell("reboot recovery"))
        assertNotNull(AdbBridge.checkDangerousAdbShell("pm uninstall com.kutu.chat"))
        assertNotNull(AdbBridge.checkDangerousAdbShell("settings put global adb_enabled 0"))

        assertNull(AdbBridge.checkDangerousAdbShell("input tap 540 1200"))
        assertNull(AdbBridge.checkDangerousAdbShell("am start -n com.example/.MainActivity"))
        assertNull(AdbBridge.checkDangerousAdbShell("pm grant com.example android.permission.CAMERA"))
        assertNull(AdbBridge.checkDangerousAdbShell("dumpsys activity top | head -n 20"))
    }

    @Test
    fun ensureConnectedAutoInstallsAdbAndConnectsViaMdns() = runBlocking {
        var adbInstalled = false
        var connected = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("libc++ android-tools") -> {
                        adbInstalled = true
                        execJson(0, "Android Debug Bridge version 1.0.41")
                    }
                    body.contains("adb version\"") -> {
                        if (adbInstalled) execJson(0, "Android Debug Bridge version 1.0.41")
                        else execJson(127, "", "adb: not found")
                    }
                    body.contains("adb connect '127.0.0.1:42555'") -> {
                        connected = true
                        execJson(0, "connected to 127.0.0.1:42555")
                    }
                    body.contains("adb devices -l") -> {
                        if (connected) execJson(0, "List of devices attached\n127.0.0.1:42555 device model:Pixel_9\n")
                        else execJson(0, "List of devices attached\n")
                    }
                    else -> execJson(0, "ok")
                }
            }
        }

        val termux = TermuxBridge()
        val adb = AdbBridge(
            termux = termux,
            cacheDir = temp.newFolder("cache"),
            discoverConnectOverride = { listOf(AdbEndpoint("192.168.1.50", 42555, "adb-local")) },
        )
        val res = adb.ensureConnected(server.url("/").toString(), "tok", savedTarget = "")
        assertTrue(res.ok)
        assertTrue(res.adbInstalled)
        assertEquals("127.0.0.1:42555", res.activeSerial)
        assertEquals(1, res.discoveredEndpoints.size)
    }

    @Test
    fun ensureAdbInstalledSelfHealsLibcxxLinkerMismatch() = runBlocking {
        var upgraded = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("libc++ android-tools") -> {
                        upgraded = true
                        execJson(0, "Setting up libc++...\nAndroid Debug Bridge version 1.0.41")
                    }
                    body.contains("adb version\"") -> {
                        if (upgraded) execJson(0, "Android Debug Bridge version 1.0.41")
                        else execJson(
                            1,
                            "",
                            "CANNOT LINK EXECUTABLE \"adb\": cannot locate symbol \"_ZNSt6__ndk113__hash_memoryEPKvm\"",
                        )
                    }
                    else -> execJson(0, "ok")
                }
            }
        }

        val adb = AdbBridge(termux = TermuxBridge(), cacheDir = temp.newFolder("cache_heal"))
        val (ok, msg) = adb.ensureAdbInstalled(server.url("/").toString(), "tok")
        assertTrue(ok)
        assertTrue(upgraded)
        assertTrue(msg.contains("Android Debug Bridge"))
    }

    @Test
    fun agentToolsExposeAndExecuteAdbTools() = runBlocking {
        val defs = AgentTools.definitions(includeTermux = true, includeAdb = true).map { it.function.name }.toSet()
        assertTrue(AgentTools.ADB_STATUS in defs)
        assertTrue(AgentTools.ADB_INSTALL in defs)
        assertTrue(AgentTools.ADB_LOGCAT in defs)
        assertTrue(AgentTools.ADB_SCREENSHOT in defs)
        assertTrue(AgentTools.ADB_UI_TREE in defs)
        assertTrue(AgentTools.ADB_SHELL in defs)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("adb version\"") -> execJson(0, "Android Debug Bridge version 1.0.41")
                    body.contains("adb devices -l") -> execJson(0, "List of devices attached\n127.0.0.1:41000 device model:Galaxy\n")
                    body.contains("install -r -g") -> execJson(0, "Performing Streamed Install\nSuccess")
                    body.contains("monkey -p") -> execJson(0, "Events injected: 1")
                    body.contains("logcat -b crash") -> execJson(0, "FATAL EXCEPTION: main\nNullPointerException")
                    body.contains("uiautomator dump") -> execJson(
                        0,
                        """<hierarchy><node text="Tamam" class="android.widget.Button" clickable="true" bounds="[0,0][200,100]" /></hierarchy>""",
                    )
                    body.contains("adb -s '127.0.0.1:41000' shell 'input tap 100 50'") -> execJson(0, "")
                    else -> execJson(0, "ok")
                }
            }
        }

        val wsDir = temp.newFolder("ws")
        File(wsDir, "app-debug.apk").writeText("fake-apk")
        val termux = TermuxBridge()
        val adb = AdbBridge(termux = termux, cacheDir = temp.newFolder("adb_cache"))
        val exec = AgentToolExecutor(
            backend = FileWorkspaceBackend(wsDir),
            checkpoints = null,
            chatId = 1L,
            termuxBridge = termux,
            termuxUrl = server.url("/").toString(),
            termuxToken = "tok",
            adbBridge = adb,
            adbTarget = "127.0.0.1:41000",
            termuxEnabled = true,
        )

        val pInstall = exec.prepare("c1", AgentTools.ADB_INSTALL, """{"apk_path":"app-debug.apk","launch_package":"com.demo.app"}""")
        assertTrue(pInstall.mutating)
        assertNull(pInstall.preError)
        val rInstall = exec.execute(pInstall)
        assertTrue(rInstall.ok)
        assertTrue(rInstall.modelOutput.contains("Success"))
        assertTrue(rInstall.modelOutput.contains("com.demo.app"))

        val pCrash = exec.prepare("c2", AgentTools.ADB_LOGCAT, """{"crash_only":true}""")
        val rCrash = exec.execute(pCrash)
        assertTrue(rCrash.ok)
        assertTrue(rCrash.modelOutput.contains("FATAL EXCEPTION"))

        val pUi = exec.prepare("c3", AgentTools.ADB_UI_TREE, "{}")
        val rUi = exec.execute(pUi)
        assertTrue(rUi.ok)
        assertTrue(rUi.modelOutput.contains("Button \"Tamam\""))
        assertTrue(rUi.modelOutput.contains("@(100,50)"))

        val pDanger = exec.prepare("c4", AgentTools.ADB_SHELL, """{"command":"reboot recovery"}""")
        assertNotNull(pDanger.preError)

        val pTap = exec.prepare("c5", AgentTools.ADB_SHELL, """{"command":"input tap 100 50"}""")
        assertNull(pTap.preError)
        val rTap = exec.execute(pTap)
        assertTrue(rTap.ok)
    }
}
