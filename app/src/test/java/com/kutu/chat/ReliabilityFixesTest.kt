package com.kutu.chat

import com.kutu.chat.domain.ErrorAction
import com.kutu.chat.domain.ErrorClassifier
import com.kutu.chat.domain.ErrorKind
import com.kutu.chat.domain.agent.AdbBridge
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.PromptToolProtocol
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.domain.agent.TermuxHealth
import com.kutu.chat.domain.agent.ToolCallRepair
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.StreamChunk
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliabilityFixesTest {

    // ---- Araç çağrısı onarımı ----

    @Test fun nameRepeatedEveryChunkIsNotDuplicated() {
        var name = ""
        repeat(3) { name = ToolCallRepair.mergeNameDelta(name, "read_file") }
        assertEquals("read_file", name)
    }

    @Test fun nameStreamedInPiecesIsConcatenated() {
        var name = ""
        listOf("list", "_", "dir").forEach { name = ToolCallRepair.mergeNameDelta(name, it) }
        assertEquals("list_dir", name)
    }

    @Test fun argumentsResentInFullAreNotConcatenated() {
        var args = ""
        listOf("{\"path\":", "\"a.kt\"}", "{\"path\":\"a.kt\"}").forEach { args = ToolCallRepair.mergeArgsDelta(args, it) }
        assertEquals("{\"path\":\"a.kt\"}", args)
    }

    @Test fun repairsCommonArgumentDefects() {
        assertEquals("a.kt", ToolCallRepair.repairArguments("```json\n{\"path\":\"a.kt\"}\n```")!!.str("path"))
        assertEquals("a.kt", ToolCallRepair.repairArguments("\"{\\\"path\\\":\\\"a.kt\\\"}\"")!!.str("path"))
        assertEquals("a.kt", ToolCallRepair.repairArguments("{\"path\":\"a.kt\",}")!!.str("path"))
        assertEquals("a.kt", ToolCallRepair.repairArguments("{\"path\":\"a.kt\"}{\"path\":\"a.kt\"}")!!.str("path"))
        assertEquals("a.kt", ToolCallRepair.repairArguments("Şunu çağırıyorum: {\"path\":\"a.kt\"} tamam")!!.str("path"))
        // Kesilmiş JSON kapatılır.
        assertEquals("a.kt", ToolCallRepair.repairArguments("{\"path\":\"a.kt\", \"content\":\"fun main() {")!!.str("path"))
        // Sarmalayıcı nesne açılır.
        assertEquals("a.kt", ToolCallRepair.repairArguments("{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.kt\"}}")!!.str("path"))
        assertTrue(ToolCallRepair.repairArguments("")!!.isEmpty())
        assertNull(ToolCallRepair.repairArguments("bu json değil"))
    }

    @Test fun normalizesToolNameVariants() {
        val known = AgentTools.ALL_NAMES
        assertEquals("read_file", ToolCallRepair.normalizeToolName("functions.read_file", known))
        assertEquals("read_file", ToolCallRepair.normalizeToolName("readFile", known))
        assertEquals("read_file", ToolCallRepair.normalizeToolName("Read-File", known))
        assertEquals("termux_run", ToolCallRepair.normalizeToolName("default_api:termux_run", known))
        assertEquals("tamamen_uydurma", ToolCallRepair.normalizeToolName("tamamen_uydurma", known))
        assertTrue("read_file" in ToolCallRepair.suggest("read_fil", known))
    }

    @Test fun loopDetectorFlagsRepeatedIdenticalFailures() {
        val d = ToolCallRepair.LoopDetector(threshold = 3)
        assertFalse(d.isLooping(d.record("read_file", "{\"path\":\"x\"}", failed = true)))
        assertFalse(d.isLooping(d.record("read_file", "{ \"path\": \"x\" }", failed = true)))
        assertTrue(d.isLooping(d.record("read_file", "{\"path\":\"x\"}", failed = true)))
        // Başarılı çağrı sayacı sıfırlar.
        d.record("read_file", "{\"path\":\"x\"}", failed = false)
        assertFalse(d.isLooping(d.record("read_file", "{\"path\":\"x\"}", failed = true)))
    }

    @Test fun streamChunkWithObjectArgumentsIsNotDropped() {
        val raw = """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"read_file","arguments":{"path":"a.kt"}}}]}}]}"""
        val chunk = NvidiaApi.JSON.decodeFromString(StreamChunk.serializer(), raw)
        val args = chunk.choices.first().delta!!.toolCalls!!.first().function!!.arguments!!
        assertEquals("a.kt", ToolCallRepair.repairArguments(args)!!.str("path"))
    }

    // ---- Metin tabanlı araç protokolü ----

    @Test fun promptProtocolHandlesUnclosedTag() {
        val p = PromptToolProtocol.parse("Okuyorum.\n<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.kt\"}}", 1)
        assertEquals(1, p.calls.size)
        assertEquals("Okuyorum.", p.cleanedText)
    }

    @Test fun promptProtocolHandlesLlamaFunctionTag() {
        val p = PromptToolProtocol.parse("<function=list_dir>{\"path\":\"src\"}</function>", 2)
        assertEquals("list_dir", p.calls.single().function.name)
        assertTrue(p.calls.single().function.arguments.contains("src"))
    }

    @Test fun promptProtocolHandlesMistralAndFencedJson() {
        val m = PromptToolProtocol.parse("[TOOL_CALLS][{\"name\":\"read_file\",\"arguments\":{\"path\":\"b\"}}]", 3)
        assertEquals("read_file", m.calls.single().function.name)
        val f = PromptToolProtocol.parse("Şimdi:\n```json\n{\"name\":\"find_files\",\"arguments\":{\"pattern\":\"*.kt\"}}\n```", 4)
        assertEquals("find_files", f.calls.single().function.name)
        assertEquals("Şimdi:", f.cleanedText)
    }

    @Test fun promptProtocolIgnoresOrdinaryJsonCodeBlocks() {
        val text = "Örnek yapılandırma:\n```json\n{\"name\":\"kutu\",\"version\":2}\n```"
        val p = PromptToolProtocol.parse(text, 5)
        assertTrue(p.calls.isEmpty())
        assertEquals(text, p.cleanedText)
    }

    // ---- Termux / ADB ----

    @Test fun bridgeScriptReportsVersionAndForcesExternalApps() {
        val script = TermuxBridge.bridgeSetupCommand("tok123")
        assertTrue(script.contains("VERSION = ${TermuxBridge.BRIDGE_VERSION}"))
        assertTrue(script.contains("start_new_session=True"))
        assertTrue(script.contains("os.killpg"))
        assertTrue(script.contains("maxStdout"))
        // Var olan "allow-external-apps = false" satırı silinip true yazılır.
        assertTrue(script.contains("sed -i '/^[[:space:]]*#*[[:space:]]*allow-external-apps/d'"))
        assertFalse(script.contains("grep -q '^allow-external-apps'"))
    }

    @Test fun oldBridgeWithoutVersionIsOutdated() {
        val old = NvidiaApi.JSON.decodeFromString(TermuxHealth.serializer(), """{"ok":true,"tools":{},"home":"/h"}""")
        assertTrue(old.isOutdated)
        val fresh = NvidiaApi.JSON.decodeFromString(TermuxHealth.serializer(), """{"ok":true,"version":${TermuxBridge.BRIDGE_VERSION}}""")
        assertFalse(fresh.isOutdated)
    }

    @Test fun pngBase64PrefixMatchesRealPngHeader() {
        val header = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D)
        val b64 = java.util.Base64.getEncoder().encodeToString(header)
        assertTrue(b64.startsWith(AdbBridge.PNG_BASE64_PREFIX))
    }

    @Test fun detectsX86AdbOnArmPhone() {
        assertTrue(AdbBridge.isWrongArchBinary("/data/data/com.termux/files/home/android-sdk/platform-tools/adb: 37: Syntax error: \"(\" unexpected"))
        assertTrue(AdbBridge.isWrongArchBinary("adb: Exec format error"))
        assertFalse(AdbBridge.isWrongArchBinary("Android Debug Bridge version 1.0.41"))
    }

    @Test fun bridgePutsTermuxBinBeforeSdkPlatformTools() {
        val script = TermuxBridge.bridgeSetupCommand("tok")
        assertTrue(script.contains("env[\"PATH\"] = \":\".join([prefix_bin] + parts + tail)"))
    }

    @Test fun bridgeRefusesInaccessibleCwdInsteadOfDroppingConnection() {
        val script = TermuxBridge.bridgeSetupCommand("tok")
        assertTrue(script.contains("def check_cwd(cwd):"))
        assertTrue(script.contains("termux-setup-storage"))
        assertTrue(script.contains("\"storage\": storage_ok()"))
        assertTrue(script.contains("VERSION = ${TermuxBridge.BRIDGE_VERSION}"))
    }

    @Test fun droppedExecResponseExplainsStoragePermission() = kotlinx.coroutines.runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        var starts = 0
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse =
                if (request.path == "/health") {
                    okhttp3.mockwebserver.MockResponse().setBody("""{"ok":true,"version":3}""")
                } else {
                    okhttp3.mockwebserver.MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
        }
        server.start()
        try {
            val bridge = TermuxBridge(autoStarter = { starts++; true }, wakePollDelayMs = 1)
            val e = runCatching { bridge.exec(server.url("/").toString(), "tok", "pwd", cwd = "/storage/emulated/0/İbni sina") }.exceptionOrNull()
            assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("termux-setup-storage"))
            assertEquals("köprü ayaktayken gereksiz uyandırma yapılmamalı", 0, starts)
        } finally {
            server.shutdown()
        }
    }

    @Test fun adbCommandsAlwaysPreferTermuxBinary() = kotlinx.coroutines.runBlocking {
        val server = okhttp3.mockwebserver.MockWebServer()
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                bodies += request.body.readUtf8()
                return okhttp3.mockwebserver.MockResponse().setBody("""{"exitCode":0,"stdout":"Android Debug Bridge version 1.0.41","stderr":""}""")
            }
        }
        server.start()
        try {
            val adb = AdbBridge(termux = TermuxBridge(), cacheDir = java.nio.file.Files.createTempDirectory("adb").toFile())
            assertTrue(adb.ensureAdbInstalled(server.url("/").toString(), "tok").first)
            assertTrue(bodies.single().contains("export PATH=\\\"${AdbBridge.TERMUX_BIN}:"))
        } finally {
            server.shutdown()
        }
    }

    // ---- Sohbet hata sınıflandırması ----

    @Test fun classifiesCommonErrors() {
        assertEquals(ErrorKind.AUTH, ErrorClassifier.classify("Yetkilendirme hatası (401): API anahtarınızı kontrol edin.").kind)
        val rate = ErrorClassifier.classify("İstek sınırı aşıldı (429): biraz bekleyip tekrar deneyin.\nPlease retry after 12 seconds")
        assertEquals(ErrorKind.RATE_LIMIT, rate.kind)
        assertEquals(ErrorAction.RETRY_AFTER_WAIT, rate.primary)
        assertEquals(12, rate.waitSeconds)
        assertEquals(ErrorKind.MODEL_UNAVAILABLE, ErrorClassifier.classify("Model kullanılamıyor (404): kaldırılmış").kind)
        val ctx = ErrorClassifier.classify("Sunucu hatası (400)\nThis model's maximum context length is 32768 tokens")
        assertEquals(ErrorKind.CONTEXT_TOO_LONG, ctx.kind)
        assertEquals(ErrorAction.COMPACT, ctx.primary)
        assertEquals(ErrorKind.TERMUX, ErrorClassifier.classify("Ajan hatası: Termux köprüsü çalışmıyor ve otomatik başlatılamadı.").kind)
        assertEquals(ErrorKind.ADB, ErrorClassifier.classify("ADB bağlı cihaz yok").kind)
        assertEquals(ErrorKind.SERVER, ErrorClassifier.classify("Sunucu hatası (503)").kind)
        val cut = ErrorClassifier.classify("Bağlantı yarıda kesildi (akış tamamlanmadan kapandı).", hasPartialContent = true)
        assertEquals(ErrorKind.INTERRUPTED, cut.kind)
        assertEquals(ErrorAction.CONTINUE, cut.primary)
        assertEquals(ErrorKind.UNKNOWN, ErrorClassifier.classify("Garip bir şey oldu").kind)
        // "loadbalancer" içindeki "adb" ADB sayılmaz.
        assertTrue(ErrorClassifier.classify("loadbalancer failure").kind != ErrorKind.ADB)
    }

    private fun kotlinx.serialization.json.JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.content
}
