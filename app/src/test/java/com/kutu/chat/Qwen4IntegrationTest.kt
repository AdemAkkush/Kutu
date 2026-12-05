package com.kutu.chat

import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.Qwen4Monitor
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.ApiException
import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.ChatRequest
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.Qwen4Control
import com.kutu.chat.data.api.Qwen4Phase
import com.kutu.chat.domain.ErrorAction
import com.kutu.chat.domain.ErrorClassifier
import com.kutu.chat.domain.ErrorKind
import com.kutu.chat.domain.ModelRef
import com.kutu.chat.domain.Providers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ev bilgisayarındaki `qwen4 ag` aracısını taklit eden sahte sunucuyla Qwen4 entegrasyonu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Qwen4IntegrationTest {
    private val key = "q4-test"
    private lateinit var server: MockWebServer

    /** Sahte aracının durumu: "kapali" → basla → "baslatiliyor" (2 yoklama) → "acik". */
    @Volatile private var durum = "kapali"
    @Volatile private var model: String? = null
    @Volatile private var startPolls = 0
    @Volatile private var idle = 15
    @Volatile private var failStart = false

    private fun status(hata: String? = null): String {
        val m = model?.let { "\"$it\"" } ?: "null"
        val h = hata?.let { "\"$it\"" } ?: "null"
        return """{"surum":2,"acik":${durum == "acik"},"model":$m,"durum":"$durum","uzaktan":true,"bosta_kapat_dk":$idle,"kalan_sn":${if (durum == "acik") 840 else "null"},"hata":$h,"yeni_alan":1}"""
    }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/kontrol") return MockResponse().setBody("<title>Qwen4 Kontrol</title>")
                if (request.getHeader("Authorization") != "Bearer $key") return json(401, """{"hata":"Geçersiz API anahtarı"}""")
                return when (path) {
                    "/kontrol/durum" -> {
                        if (durum == "baslatiliyor" && ++startPolls >= 2) {
                            if (failStart) { durum = "kapali"; model = null; return json(200, status("Model başlatılamadı (çıkış 1). CUDA out of memory")) }
                            durum = "acik"
                        }
                        json(200, status())
                    }
                    "/kontrol/basla", "/kontrol/basla-sansursuz" -> {
                        durum = "baslatiliyor"; startPolls = 0
                        model = if (path.endsWith("sansursuz")) "sansursuz" else "normal"
                        json(202, status())
                    }
                    "/kontrol/dur" -> { durum = "kapali"; model = null; json(202, status()) }
                    "/kontrol/ayar" -> {
                        idle = Regex("\\d+").find(request.body.readUtf8())!!.value.toInt()
                        json(200, status())
                    }
                    "/v1/models" -> json(200, """{"object":"list","data":[{"id":"qwen4","object":"model"}]}""")
                    "/v1/chat/completions" ->
                        if (durum != "acik") json(503, """{"error":{"code":"model_kapali","message":"Qwen4 kapalı. Önce başlatın.","type":"unavailable"}}""")
                        else json(200, """{"choices":[{"message":{"role":"assistant","content":"merhaba"}}]}""")
                    else -> json(404, "{}")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private val url get() = "${server.hostName}:${server.port}"

    private fun store(): SettingsStore = SettingsStore(ApplicationProvider.getApplicationContext()).also { s ->
        s.update { it.copy(qwen4Url = url, providerKeys = it.providerKeys + (Providers.QWEN4 to key)) }
    }

    @Test
    fun `adres normallestirme`() {
        assertEquals("http://100.64.0.5:8091", Qwen4Control.root("100.64.0.5"))
        assertEquals("http://100.64.0.5:8091", Qwen4Control.root(" http://100.64.0.5:8091/v1/ "))
        assertEquals("http://100.64.0.5:9000", Qwen4Control.root("100.64.0.5:9000/kontrol"))
        assertEquals("https://ev.example.ts.net:8091", Qwen4Control.root("https://ev.example.ts.net"))
        assertEquals("http://[fd7a::1]:8091", Qwen4Control.root("[fd7a::1]"))
        assertEquals("http://[fd7a::1]:8091/v1", Qwen4Control.apiBase("http://[fd7a::1]:8091"))
        assertEquals("", Qwen4Control.apiBase("   "))
    }

    @Test
    fun `ayarlar - saglayici yalnizca adres ve anahtarla hazir`() {
        val s = store().settings.value
        assertTrue(Providers.QWEN4 in s.configuredProviders)
        assertEquals("http://$url/v1", s.baseUrlFor(Providers.QWEN4))
        assertEquals(key, s.forProvider(Providers.QWEN4).apiKey)
        assertFalse(Providers.QWEN4 in s.copy(providerKeys = emptyMap()).configuredProviders)
        assertFalse(Providers.QWEN4 in s.copy(qwen4Url = "").configuredProviders)
        assertEquals(ModelRef(Providers.QWEN4, "qwen4"), ModelRef.parse("qwen4:qwen4"))
        // Kalıcılık: yeni örnek aynı adresi okur.
        assertEquals(url, SettingsStore(ApplicationProvider.getApplicationContext()).settings.value.qwen4Url)
    }

    @Test
    fun `durum baslat durdur ve otomatik kapanma ayari`() = runBlocking {
        val c = Qwen4Control()
        assertEquals(Qwen4Phase.OFF, c.status(url, key).phase)
        assertEquals(Qwen4Phase.STARTING, c.start(url, key).phase)
        c.status(url, key)
        val on = c.status(url, key)
        assertEquals(Qwen4Phase.ON, on.phase)
        assertEquals(840, on.remainingSec)
        assertTrue(Qwen4Control.describe(on).contains("14 dk"))
        assertEquals(30, c.setIdleMinutes(url, key, 30).idleMinutes)
        assertEquals(Qwen4Phase.OFF, c.stop(url, key).phase)
        try {
            c.status(url, "yanlis"); fail("401 beklenirdi")
        } catch (e: Exception) {
            assertTrue(e.message!!.contains("anahtarı yanlış"))
        }
    }

    @Test
    fun `izleyici - baslatip hazir olmasini bekler, sansursuz model`() = runBlocking {
        val m = Qwen4Monitor(store())
        assertEquals(Qwen4Phase.OFF, m.refresh().phase)
        assertTrue(m.startAndAwait(uncensored = true, timeoutMs = 20_000))
        assertEquals(Qwen4Phase.ON, m.state.value.phase)
        assertTrue(m.state.value.status!!.uncensored)
        assertTrue(m.stop())
        assertEquals(Qwen4Phase.OFF, m.state.value.phase)
    }

    @Test
    fun `izleyici - baslatma hatasini bildirir`() = runBlocking {
        failStart = true
        val m = Qwen4Monitor(store())
        assertFalse(m.startAndAwait(timeoutMs = 20_000))
        assertTrue(m.state.value.error!!.contains("out of memory"))
    }

    @Test
    fun `izleyici - ulasilamayan bilgisayar`() = runBlocking {
        val s = store()
        server.shutdown()
        val m = Qwen4Monitor(s)
        val st = m.refresh()
        assertEquals(Qwen4Phase.UNREACHABLE, st.phase)
        assertTrue(st.error!!.contains("Wi-Fi") || st.error!!.contains("Tailscale"))
        assertFalse(m.start())
    }

    @Test
    fun `teshis adimlari`() = runBlocking {
        val ok = Qwen4Control().diagnose(url, key)
        assertEquals(5, ok.size)
        assertTrue(ok.joinToString { "${it.title}:${it.ok}:${it.detail}" }, ok.all { it.ok == true })

        val wrong = Qwen4Control().diagnose(url, "yanlis")
        assertEquals(listOf(true, true, false, null, null), wrong.map { it.ok })
        assertTrue(wrong[2].detail.contains("qwen4 ag anahtar"))

        val noKey = Qwen4Control().diagnose(url, "")
        assertEquals(false, noKey[2].ok)

        val badAddr = Qwen4Control().diagnose("", key)
        assertEquals(listOf(false, null, null, null, null), badAddr.map { it.ok })
    }

    @Test
    fun `model kapaliyken sohbet istegi Qwen4 hatasi verir, yeniden denenmez`() = runBlocking {
        val s = store().settings.value.forProvider(Providers.QWEN4)
        val req = ChatRequest(model = "qwen4", messages = listOf(ChatMessageDto(role = "user", content = "selam")), stream = false)
        try {
            NvidiaApi().complete(s, req); fail("503 beklenirdi")
        } catch (e: ApiException) {
            assertFalse(e.retriable)
            val info = ErrorClassifier.classify(e.message!!)
            assertEquals(ErrorKind.QWEN4_OFF, info.kind)
            assertEquals(ErrorAction.START_QWEN4, info.primary)
        }
        durum = "acik"
        assertEquals("merhaba", NvidiaApi().complete(s, req))
        // Model kapalıyken de model listesi alınabilir (aracı sabit liste döner) — burada sahte sunucu.
        assertEquals(listOf("qwen4"), NvidiaApi().listModels(s))
    }

    @Test
    fun `diger 503 hatalari Qwen4 sanilmaz`() {
        assertEquals(ErrorKind.SERVER, ErrorClassifier.classify("Sunucu hatası (503)\nService Unavailable").kind)
    }
}
