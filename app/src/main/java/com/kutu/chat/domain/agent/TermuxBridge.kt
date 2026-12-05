package com.kutu.chat.domain.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.kutu.chat.data.api.NvidiaApi
import java.io.IOException
import java.net.ConnectException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class TermuxHealth(
    val ok: Boolean = true,
    val tools: Map<String, String> = emptyMap(),
    val home: String = "",
    /** Köprü betiği sürümü; eski köprüler bu alanı göndermez (1 sayılır). */
    val version: Int = 1,
    /** v4+: Termux paylaşılan depolamaya (/storage/emulated/0) erişebiliyor mu; eski köprülerde null. */
    val storage: Boolean? = null,
) {
    val isOutdated: Boolean get() = version < TermuxBridge.BRIDGE_VERSION
}

/** Bağlantı sınamasında kırmızı adımın yanında gösterilen tek dokunuşla düzeltmeler. */
enum class TermuxFix(val label: String) {
    INSTALL_BRIDGE("Köprüyü kur"),
    UPDATE_BRIDGE("Köprüyü güncelle"),
    GRANT_STORAGE("Depolama izni ver"),
}

/** Ayarlar ekranındaki adım adım Termux tanılama sonucu. */
data class TermuxDiagnosis(
    val steps: List<Step>,
    val health: TermuxHealth? = null,
) {
    /** [fix]: uygulamanın tek dokunuşla deneyebileceği düzeltme (null = yalnızca açıklama). */
    data class Step(val label: String, val ok: Boolean, val hint: String = "", val fix: TermuxFix? = null)

    val allOk: Boolean get() = steps.all { it.ok }
    val firstProblem: Step? get() = steps.firstOrNull { !it.ok }
}

@Serializable
data class TermuxExecResponse(
    val exitCode: Int = -1,
    val stdout: String = "",
    val stderr: String = "",
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
    /** Köprü stdout'u maxStdout sınırında kestiyse true (v2+). */
    val truncated: Boolean = false,
)

/**
 * Çalışan bir köprü komutunu dışarıdan durdurmak için tutamaç (araç kartındaki "Durdur").
 * [stop] HTTP çağrısını iptal eder; köprü bağlantının koptuğunu görünce komutu alt süreçleriyle birlikte öldürür.
 */
class TermuxLiveCommand {
    @Volatile var stopped: Boolean = false
        private set
    @Volatile internal var call: okhttp3.Call? = null

    fun stop() {
        stopped = true
        call?.cancel()
    }
}

@Serializable
data class TermuxBgProcess(
    val id: String = "",
    val pid: Int = 0,
    val command: String = "",
    val running: Boolean = false,
    val exitCode: Int? = null,
    val logs: String = "",
)

@Serializable
data class MirrorFile(val p: String, val b64: String = "", val m: Long? = null)

@Serializable
data class MirrorPushRequest(val root: String, val files: List<MirrorFile> = emptyList(), val delete: List<String> = emptyList())

@Serializable
data class MirrorPushResponse(val ok: Boolean = false, val written: Int = 0, val root: String = "")

@Serializable
data class MirrorScanResponse(
    val all: List<String> = emptyList(),
    val changed: List<MirrorFile> = emptyList(),
    val skipped: List<String> = emptyList(),
    val exists: Boolean = false,
)

@Serializable
data class TermuxBgListResponse(
    val processes: List<TermuxBgProcess> = emptyList(),
)

/**
 * Telefondaki Termux ortamında çalışan yerel köprü (127.0.0.1:8765) ile iletişim kurar.
 * Köprü kapalıysa [autoStarter] üzerinden Termux'un resmi RUN_COMMAND servisiyle köprüyü
 * arka planda otomatik uyandırıp komutu veya arka plan sunucusunu kesintisiz çalıştırır.
 */
class TermuxBridge(
    private val client: OkHttpClient = defaultClient(),
    private val autoStarter: (suspend () -> Boolean)? = null,
    private val wakePollDelayMs: Long = 500L,
    private val wakeMaxAttempts: Int = 20,
) {
    suspend fun health(
        baseUrl: String,
        token: String,
        autoWake: Boolean = false,
    ): TermuxHealth = withContext(Dispatchers.IO) {
        try {
            healthOnce(baseUrl, token)
        } catch (e: IOException) {
            if (!autoWake || !isConnectFailure(e) || autoStarter == null) throw e
            wakeAndWait(baseUrl, token)
        }
    }

    suspend fun exec(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String = "",
        timeoutSec: Int = 180,
        autoWake: Boolean = true,
        maxStdout: Int = DEFAULT_MAX_STDOUT,
        /** Verilirse çıktı geldikçe (parça parça) çağrılır; köprü v6+ akış kipini kullanır. */
        onOutput: ((String) -> Unit)? = null,
        live: TermuxLiveCommand? = null,
    ): TermuxExecResponse = withContext(Dispatchers.IO) {
        ShellRunner.checkDangerous(command)?.let {
            return@withContext TermuxExecResponse(exitCode = -1, stderr = it)
        }
        if (onOutput == null && live == null) {
            return@withContext withAutoWake(baseUrl, token, autoWake) {
                execOnce(baseUrl, token, command, cwd, timeoutSec, maxStdout)
            }
        }
        val job = coroutineContext[kotlinx.coroutines.Job]
        val handle = live ?: TermuxLiveCommand()
        val cancelHook = job?.invokeOnCompletion { if (it != null) handle.call?.cancel() }
        try {
            withAutoWake(baseUrl, token, autoWake) {
                execStreamOnce(baseUrl, token, command, cwd, timeoutSec, maxStdout, onOutput ?: {}, handle)
            }
        } finally {
            cancelHook?.dispose()
        }
    }

    private fun execStreamOnce(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String,
        timeoutSec: Int,
        maxStdout: Int,
        onOutput: (String) -> Unit,
        live: TermuxLiveCommand,
    ): TermuxExecResponse {
        val safeTimeout = timeoutSec.coerceIn(5, 600)
        val payload = buildJsonObject {
            put("command", command)
            if (cwd.isNotBlank()) put("cwd", cwd)
            put("timeoutSec", safeTimeout)
            put("maxStdout", maxStdout.coerceIn(1_000, MAX_STDOUT_LIMIT))
            put("stream", true)
        }.toString()
        val req = Request.Builder()
            .url(baseUrl.trim().trimEnd('/') + "/exec")
            .header("X-Kutu-Token", token.trim())
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        // Akışta köprü en geç 2 sn'de bir sinyal yollar; eski köprü ise tüm süre boyunca susar.
        val call = client.newBuilder().readTimeout((safeTimeout + 20).toLong(), TimeUnit.SECONDS).build().newCall(req)
        live.call = call
        val t0 = System.currentTimeMillis()
        val out = StringBuilder()
        val err = StringBuilder()
        fun stoppedResponse() = TermuxExecResponse(
            exitCode = -1,
            stdout = out.toString().takeLast(maxStdout),
            stderr = (err.toString().takeLast(6000) + "\nKomut kullanıcı tarafından durduruldu.").trim(),
            durationMs = System.currentTimeMillis() - t0,
        )
        if (live.stopped) return stoppedResponse()
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) {
                    throw IOException("Termux köprüsü hatası (${res.code}): ${res.body?.string().orEmpty().take(300)}")
                }
                val source = res.body?.source() ?: throw IOException("Termux köprüsü boş yanıt döndü.")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    val obj = runCatching { NvidiaApi.JSON.parseToJsonElement(line) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: continue
                    val type = (obj["t"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    when (type) {
                        "o", "e" -> {
                            val d = (obj["d"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                            val sb = if (type == "o") out else err
                            sb.append(d)
                            if (sb.length > maxStdout * 2) sb.delete(0, sb.length - maxStdout)
                            onOutput(d)
                        }
                        "h" -> Unit
                        // "end" (v6+) ya da akışı bilmeyen eski köprünün tek seferlik yanıtı
                        else -> return NvidiaApi.JSON.decodeFromJsonElement(TermuxExecResponse.serializer(), obj)
                    }
                }
            }
        } catch (e: IOException) {
            if (live.stopped) return stoppedResponse()
            if (out.isEmpty() && err.isEmpty()) throw e
            return TermuxExecResponse(
                exitCode = -1,
                stdout = out.toString().takeLast(maxStdout),
                stderr = (err.toString().takeLast(6000) + "\nKöprü bağlantısı komut bitmeden koptu: ${e.message}").trim(),
                durationMs = System.currentTimeMillis() - t0,
            )
        } finally {
            live.call = null
        }
        if (live.stopped) return stoppedResponse()
        throw IOException("unexpected end of stream (köprü sonuç göndermeden kapandı)")
    }

    /**
     * Termux bağlantısını adım adım denetler: uygulama kurulu mu, RUN_COMMAND izni var mı,
     * köprü yanıt veriyor mu (gerekirse uyandırarak), token doğru mu, köprü güncel mi.
     * Kullanıcıya "ne yapmalıyım?" sorusunun cevabını tek ekranda verir.
     */
    suspend fun diagnose(
        baseUrl: String,
        token: String,
        termuxInstalled: Boolean,
        runCommandGranted: Boolean,
        /** Proje aynası kapalıysa Termux'un telefon depolamasına erişmesi zorunludur. */
        storageRequired: Boolean = true,
    ): TermuxDiagnosis {
        val steps = ArrayList<TermuxDiagnosis.Step>()
        steps += TermuxDiagnosis.Step(
            "Termux uygulaması kurulu",
            termuxInstalled,
            "Termux'u F-Droid ya da GitHub'dan kurun (Play Store sürümü eskidir ve RUN_COMMAND desteklemez).",
        )
        steps += TermuxDiagnosis.Step(
            "Otomatik başlatma izni (RUN_COMMAND)",
            runCommandGranted,
            "'Otomatik başlatma izni ver' düğmesine dokunun. Düğme işe yaramazsa: Ayarlar → Uygulamalar → Kutu → İzinler → Ek izinler → Termux komutu çalıştır.",
        )
        if (token.isBlank()) {
            steps += TermuxDiagnosis.Step("Güvenlik anahtarı", false, "Anahtar oluşturun ve kurulum komutunu yeniden çalıştırın.", TermuxFix.INSTALL_BRIDGE)
            return TermuxDiagnosis(steps)
        }
        val health = try {
            health(baseUrl, token, autoWake = termuxInstalled && runCommandGranted)
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val authFail = "401" in msg || "403" in msg || "yetkilendirme" in msg
            if (authFail) {
                steps += TermuxDiagnosis.Step("Köprü çalışıyor", true)
                steps += TermuxDiagnosis.Step(
                    "Güvenlik anahtarı eşleşiyor",
                    false,
                    "Köprü farklı bir anahtarla kurulmuş. Köprüyü bu anahtarla yeniden kurun.",
                    TermuxFix.UPDATE_BRIDGE,
                )
            } else {
                steps += TermuxDiagnosis.Step(
                    "Köprü çalışıyor",
                    false,
                    "Köprüye ulaşılamadı. Termux'u açıp 1. kurulum komutunu yapıştırın; zaten kurduysanız " +
                        "'sh ~/start-kutu-bridge.sh' çalıştırın. Pil tasarrufu Termux'u kapatıyorsa Termux için pil kısıtlamasını kaldırın. ($msg)",
                    TermuxFix.INSTALL_BRIDGE,
                )
            }
            return TermuxDiagnosis(steps)
        }
        steps += TermuxDiagnosis.Step("Köprü çalışıyor", true)
        steps += TermuxDiagnosis.Step("Güvenlik anahtarı eşleşiyor", true)
        steps += TermuxDiagnosis.Step(
            "Köprü sürümü güncel (v${health.version}/v$BRIDGE_VERSION)",
            !health.isOutdated,
            "Yeni köprü sürümü var (izinsiz klasörde çökme düzeltmesi dahil).",
            TermuxFix.UPDATE_BRIDGE,
        )
        if (health.storage != null && (storageRequired || !health.storage)) {
            steps += TermuxDiagnosis.Step(
                "Termux dosya erişimi (proje klasörü)",
                health.storage,
                "Termux açılınca çıkan dosya erişimi iznini verin. Bu olmadan ajan, telefon depolamasındaki projelerde Termux komutu çalıştıramaz.",
                TermuxFix.GRANT_STORAGE,
            ).let { if (storageRequired) it else it.copy(ok = true, label = "Termux dosya erişimi yok (proje aynası açık, gerekmiyor)") }
        }
        return TermuxDiagnosis(steps, health)
    }

    /** Proje aynasına (~/kutu-projects/…) dosya yazar/siler (köprü v5+). */
    suspend fun mirrorPush(baseUrl: String, token: String, request: MirrorPushRequest): MirrorPushResponse = withContext(Dispatchers.IO) {
        withAutoWake(baseUrl, token, autoWake = true) {
            postJson<MirrorPushResponse>(baseUrl, token, "/mirror/push", NvidiaApi.JSON.encodeToString(MirrorPushRequest.serializer(), request))
        }
    }

    /** Aynadaki dosyaları listeler; [sinceSec] sonrası değişenlerin içeriğini de döndürür. */
    suspend fun mirrorScan(baseUrl: String, token: String, root: String, sinceSec: Double, maxBytes: Int = 6_000_000): MirrorScanResponse =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("root", root)
                put("since", sinceSec)
                put("maxBytes", maxBytes)
            }.toString()
            withAutoWake(baseUrl, token, autoWake = true) { postJson<MirrorScanResponse>(baseUrl, token, "/mirror/scan", payload) }
        }

    /** Dev sunucusu (`npm run dev`, `python -m http.server` vb.) gibi uzun süreli işi arka planda başlatır. */
    suspend fun bgStart(
        baseUrl: String,
        token: String,
        name: String,
        command: String,
        cwd: String = "",
        autoWake: Boolean = true,
    ): TermuxBgProcess = withContext(Dispatchers.IO) {
        ShellRunner.checkDangerous(command)?.let { throw IOException(it) }
        val payload = buildJsonObject {
            put("id", name.ifBlank { "srv_${System.currentTimeMillis() % 10000}" })
            put("command", command)
            if (cwd.isNotBlank()) put("cwd", cwd)
        }.toString()
        withAutoWake(baseUrl, token, autoWake) {
            postJson(baseUrl, token, "/bg/start", payload)
        }
    }

    /** Arka plan sürecinin son log satırlarını ve çalışma durumunu okur (id boşsa çalışan tüm süreçleri listeler). */
    suspend fun bgLogs(
        baseUrl: String,
        token: String,
        id: String,
        tailLines: Int = 80,
        autoWake: Boolean = true,
    ): TermuxBgProcess = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("id", id)
            put("tail", tailLines.coerceIn(10, 400))
        }.toString()
        withAutoWake(baseUrl, token, autoWake) {
            postJson(baseUrl, token, "/bg/logs", payload)
        }
    }

    suspend fun bgList(
        baseUrl: String,
        token: String,
        autoWake: Boolean = true,
    ): List<TermuxBgProcess> = withContext(Dispatchers.IO) {
        withAutoWake(baseUrl, token, autoWake) {
            val url = baseUrl.trim().trimEnd('/') + "/bg/list"
            val req = Request.Builder().url(url).header("X-Kutu-Token", token.trim()).get().build()
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("Termux bg/list hatası (${res.code}): ${body.take(250)}")
                NvidiaApi.JSON.decodeFromString<TermuxBgListResponse>(body).processes
            }
        }
    }

    suspend fun bgStop(
        baseUrl: String,
        token: String,
        id: String,
        autoWake: Boolean = true,
    ): TermuxBgProcess = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("id", id) }.toString()
        withAutoWake(baseUrl, token, autoWake) {
            postJson(baseUrl, token, "/bg/stop", payload)
        }
    }

    private suspend fun <T> withAutoWake(
        baseUrl: String,
        token: String,
        autoWake: Boolean,
        block: () -> T,
    ): T {
        return try {
            block()
        } catch (e: IOException) {
            // Köprü ayaktaysa (health yanıt veriyor) bağlantıyı isteği işlerken kapatmıştır: uyandırıp tekrar denemek
            // aynı hatayı verir. Eski köprüler (v3 ve öncesi) erişilemeyen klasörde böyle çöker.
            if (isDroppedResponse(e) && runCatching { healthOnce(baseUrl, token) }.isSuccess) throw explainDropped(e)
            if (!autoWake || !isConnectFailure(e) || autoStarter == null) throw e
            wakeAndWait(baseUrl, token)
            try {
                block()
            } catch (e2: IOException) {
                throw if (isDroppedResponse(e2)) explainDropped(e2) else e2
            }
        }
    }

    private fun isDroppedResponse(e: IOException): Boolean = "unexpected end of stream" in e.message.orEmpty().lowercase()

    private fun explainDropped(e: IOException) = IOException(
        "Termux köprüsü çalışıyor ama bu komutu işlerken bağlantıyı yanıtsız kapattı. En sık neden: Termux'un proje klasörüne " +
            "erişim izni yok. Termux'ta 'termux-setup-storage' çalıştırıp izni verin ve Ayarlar → Termux'taki 1. kurulum komutuyla " +
            "köprüyü güncelleyin (yeni köprü gerçek hatayı gösterir). (${e.message})",
        e,
    )

    private inline fun <reified T> postJson(baseUrl: String, token: String, path: String, payload: String): T {
        val url = baseUrl.trim().trimEnd('/') + path
        val req = Request.Builder()
            .url(url)
            .header("X-Kutu-Token", token.trim())
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException(
                    if (res.code == 404) "Termux köprüsü eski sürüm ($path yok). Ayarlar → Termux → 1. kurulum komutunu yeniden çalıştırın."
                    else "Termux köprüsü hatası (${res.code}): ${body.take(300)}",
                )
            }
            return NvidiaApi.JSON.decodeFromString(body)
        }
    }

    private fun healthOnce(baseUrl: String, token: String): TermuxHealth {
        val url = baseUrl.trim().trimEnd('/') + "/health"
        val req = Request.Builder()
            .url(url)
            .header("X-Kutu-Token", token.trim())
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException(
                    when (res.code) {
                        401, 403 -> "Termux köprüsü yetkilendirme hatası (${res.code}): token eşleşmiyor."
                        else -> "Termux köprüsü yanıt vermedi (${res.code}): $body"
                    },
                )
            }
            return NvidiaApi.JSON.decodeFromString<TermuxHealth>(body)
        }
    }

    private fun execOnce(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String,
        timeoutSec: Int,
        maxStdout: Int,
    ): TermuxExecResponse {
        val safeTimeout = timeoutSec.coerceIn(5, 600)
        val payload = buildJsonObject {
            put("command", command)
            if (cwd.isNotBlank()) put("cwd", cwd)
            put("timeoutSec", safeTimeout)
            put("maxStdout", maxStdout.coerceIn(1_000, MAX_STDOUT_LIMIT))
        }.toString()
        val url = baseUrl.trim().trimEnd('/') + "/exec"
        val req = Request.Builder()
            .url(url)
            .header("X-Kutu-Token", token.trim())
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        val callClient = client.newBuilder()
            .readTimeout((safeTimeout + 20).toLong(), TimeUnit.SECONDS)
            .build()
        callClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("Termux köprüsü hatası (${res.code}): ${body.take(300)}")
            }
            return NvidiaApi.JSON.decodeFromString<TermuxExecResponse>(body)
        }
    }

    private suspend fun wakeAndWait(baseUrl: String, token: String): TermuxHealth {
        val started = runCatching { autoStarter?.invoke() == true }.getOrDefault(false)
        if (!started) {
            throw IOException(
                "Termux köprüsü çalışmıyor ve otomatik başlatılamadı. " +
                    "Ayarlar → Termux kartından 'Otomatik başlatma izni ver' seçeneğini onaylayın veya Termux'ta 'sh ~/start-kutu-bridge.sh' çalıştırın.",
            )
        }
        var lastErr: IOException? = null
        repeat(wakeMaxAttempts.coerceAtLeast(1)) {
            delay(wakePollDelayMs)
            try {
                return healthOnce(baseUrl, token)
            } catch (e: IOException) {
                lastErr = e
                if (e.message.orEmpty().contains("401") || e.message.orEmpty().contains("403")) throw e
            }
        }
        throw IOException(
            "Termux otomatik uyandırıldı ancak köprü yanıt vermedi. " +
                "Termux'ta 1. kurulum adımını çalıştırdığınızdan (allow-external-apps=true) emin olun. " +
                "Son hata: ${lastErr?.message.orEmpty()}",
        )
    }

    private fun isConnectFailure(e: IOException): Boolean {
        if (e is ConnectException) return true
        // Bağlantı kurulurken zaman aşımı (köprü süreci askıda/donmuş) da "köprü yok" sayılır.
        if (e is java.net.SocketTimeoutException && e.message.orEmpty().contains("connect", ignoreCase = true)) return true
        val msg = e.message.orEmpty().lowercase()
        return "failed to connect" in msg || "connection refused" in msg || "econnrefused" in msg ||
            "unexpected end of stream" in msg || "connection reset" in msg
    }

    companion object {
        const val DEFAULT_URL = "http://127.0.0.1:8765"
        /** Uygulamanın beklediği köprü betiği sürümü (bridgeSetupCommand içindeki BRIDGE_VERSION ile aynı olmalı). */
        const val BRIDGE_VERSION = 6
        const val DEFAULT_MAX_STDOUT = 16_000
        /** Ekran görüntüsü gibi base64 çıktılar için üst sınır (~8 MB). */
        const val MAX_STDOUT_LIMIT = 8_000_000
        const val TERMUX_PACKAGE = "com.termux"
        const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
        private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
        private const val TERMUX_HOME = "/data/data/com.termux/files/home"
        private const val START_SCRIPT_PATH = "$TERMUX_HOME/start-kutu-bridge.sh"

        private val JSON_MEDIA = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(200, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun isTermuxInstalled(context: Context): Boolean = runCatching {
            context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) != null
        }.getOrDefault(false)

        fun hasRunCommandPermission(context: Context): Boolean = runCatching {
            ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        fun androidAutoStarter(context: Context): suspend () -> Boolean = {
            if (!isTermuxInstalled(context) || !hasRunCommandPermission(context)) {
                false
            } else {
                val intent = Intent(ACTION_RUN_COMMAND).apply {
                    setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                    putExtra(EXTRA_COMMAND_PATH, START_SCRIPT_PATH)
                    putExtra(EXTRA_WORKDIR, TERMUX_HOME)
                    putExtra(EXTRA_BACKGROUND, true)
                    putExtra(EXTRA_SESSION_ACTION, "0")
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                    true
                }.getOrElse {
                    runCatching {
                        context.startService(intent)
                        true
                    }.getOrDefault(false)
                }
            }
        }

        private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"

        /**
         * [script]'i Termux'ta çalıştırır (RUN_COMMAND). [background] false ise Termux yeni bir oturumda açılır ve kullanıcı
         * çıktıyı orada görür (kurulumlar, izin pencereleri için). Termux'ta `allow-external-apps = true` gerekir; ilk kurulumda
         * henüz açık olmayabilir, bu yüzden çağıran taraf kopyala-yapıştır yedeğini de sunmalıdır.
         */
        fun runInTermux(context: Context, script: String, background: Boolean = false): Boolean {
            if (!isTermuxInstalled(context) || !hasRunCommandPermission(context)) return false
            val intent = Intent(ACTION_RUN_COMMAND).apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
                putExtra(EXTRA_ARGUMENTS, arrayOf("-c", script))
                putExtra(EXTRA_WORKDIR, TERMUX_HOME)
                putExtra(EXTRA_BACKGROUND, background)
                putExtra(EXTRA_SESSION_ACTION, "0")
            }
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
                true
            }.getOrElse { runCatching { context.startService(intent); true }.getOrDefault(false) }
        }

        /** Depolama iznini isteyen betik (~/storage varsa sorulan "devam?" sorusu otomatik onaylanır). */
        const val STORAGE_SETUP_SCRIPT =
            "echo 'Kutu: Termux dosya erisimi isteniyor. Acilan pencerede izin verin.'; yes | termux-setup-storage; sleep 3; " +
                "if [ -r /storage/emulated/0 ]; then echo 'Tamam: erisim var. Kutu ya donebilirsiniz.'; else echo 'Izin verilmedi gibi gorunuyor.'; fi"

        /**
         * Termux'ta tek yapıştırmayla:
         * 1) `allow-external-apps = true` ayarını açar (Kutu'nun otomatik uyandırabilmesi için),
         * 2) `~/kutu-bridge.py` köprüsünü kurar (exec + arka plan sunucu /bg/start, /bg/logs, /bg/stop + SDK ortam değişkenleri),
         * 3) `~/start-kutu-bridge.sh` ve `~/.termux/boot/kutu-bridge.sh` otomatik başlatma betiklerini yazar,
         * 4) Eski çalışan köprü varsa yeniler ve arka planda başlatır.
         */
        fun bridgeSetupCommand(token: String, port: Int = 8765): String = """
(command -v python >/dev/null 2>&1 || (yes | pkg update -y -o Dpkg::Options::=--force-confnew && pkg install -y python)) && \
mkdir -p ~/.termux ~/.termux/boot && touch ~/.termux/termux.properties && \
sed -i '/^[[:space:]]*#*[[:space:]]*allow-external-apps/d' ~/.termux/termux.properties && \
echo 'allow-external-apps = true' >> ~/.termux/termux.properties && \
(command -v termux-reload-settings >/dev/null 2>&1 && termux-reload-settings || true) && \
cat <<'PYEOF' > ~/kutu-bridge.py
import base64, codecs, json, os, queue, signal, shutil, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOKEN = "$token"
PORT = $port
VERSION = $BRIDGE_VERSION
BG_PROCS = {}

def build_env():
    env = os.environ.copy()
    home = os.path.expanduser("~")
    prefix_bin = "/data/data/com.termux/files/usr/bin"
    sdk = os.path.join(home, "android-sdk")
    tail = []
    if os.path.isdir(sdk):
        env["ANDROID_HOME"] = sdk
        env["ANDROID_SDK_ROOT"] = sdk
        # SDK klasorleri EN SONA eklenir: Google'in platform-tools/adb'si x86 icindir ve ARM telefonda
        # calismaz ("Syntax error"); Termux'un kendi adb/aapt2 ikilileri her zaman once bulunmalidir.
        tail = [os.path.join(sdk, "cmdline-tools", "latest", "bin"), os.path.join(sdk, "platform-tools")]
    parts = [p for p in env.get("PATH", "").split(":") if p and p != prefix_bin and p not in tail]
    env["PATH"] = ":".join([prefix_bin] + parts + tail)
    env["HOME"] = home
    env["DEBIAN_FRONTEND"] = "noninteractive"
    return env

SHARED = "/storage/emulated/0"
STORAGE_HINT = ("Termux bu klasore erisemiyor (depolama izni yok). Termux'ta 'termux-setup-storage' calistirip "
                "dosya erisim iznini verin, sonra komutu tekrar deneyin.")

def storage_ok():
    return os.path.isdir(SHARED) and os.access(SHARED, os.R_OK | os.X_OK)

def check_cwd(cwd):
    # (klasor, hata). Istenen klasore erisilemiyorsa komut BASKA bir yerde calistirilmaz (rm vb. yanlis yerde calismasin).
    home = os.path.expanduser("~")
    if not cwd: return home, None
    if not os.path.isdir(cwd):
        if cwd.startswith("/storage/") or cwd.startswith("/sdcard"):
            return None, "Calisma klasoru bulunamadi ya da erisilemiyor: " + cwd + ". " + STORAGE_HINT
        return home, None
    if not os.access(cwd, os.R_OK | os.X_OK):
        return None, "Calisma klasorune erisim reddedildi: " + cwd + ". " + STORAGE_HINT
    return cwd, None

MIRROR_SKIP = {".git", ".gradle", "build", "node_modules", ".idea", "__pycache__", ".venv", "venv", "dist", "target", ".cxx", ".kotlin"}

def mirror_root(root):
    base = os.path.realpath(os.path.join(os.path.expanduser("~"), "kutu-projects"))
    r = os.path.realpath(os.path.expanduser(root))
    if not r.startswith(base + os.sep):
        raise ValueError("Ayna klasoru ~/kutu-projects altinda olmali: " + root)
    return r

def safe_join(root, rel):
    p = os.path.realpath(os.path.join(root, rel))
    if not p.startswith(root + os.sep):
        raise ValueError("Gecersiz yol: " + rel)
    return p

def mirror_scan(root, since, max_total, max_file):
    all_paths, changed, skipped, total = [], [], [], 0
    if not os.path.isdir(root):
        return {"all": [], "changed": [], "skipped": [], "exists": False}
    for dp, dns, fns in os.walk(root):
        dns[:] = [d for d in dns if d not in MIRROR_SKIP]
        for fn in fns:
            full = os.path.join(dp, fn)
            rel = os.path.relpath(full, root).replace(os.sep, "/")
            all_paths.append(rel)
            try: st = os.stat(full)
            except OSError: continue
            if st.st_mtime < since: continue
            if st.st_size > max_file or total + st.st_size > max_total:
                skipped.append(rel); continue
            with open(full, "rb") as fh: data = fh.read()
            total += len(data)
            changed.append({"p": rel, "b64": base64.b64encode(data).decode("ascii")})
    return {"all": all_paths, "changed": changed, "skipped": skipped, "exists": True}

def detect_tools():
    env_path = build_env().get("PATH", "")
    found = {}
    for name in ["pkg", "java", "javac", "gradle", "python", "pip", "node", "npm", "git", "aapt2", "sdkmanager", "clang", "cmake", "go", "rustc"]:
        p = shutil.which(name, path=env_path)
        if p:
            found[name] = p
    return found

def bg_info(pid_key, tail=80):
    entry = BG_PROCS.get(pid_key)
    if not entry: return None
    proc = entry["proc"]
    rc = proc.poll()
    logs = ""
    try:
        with open(entry["log"], "r", encoding="utf-8", errors="replace") as f:
            lines = f.readlines()
            logs = "".join(lines[-tail:])[-12000:]
    except Exception:
        pass
    return {
        "id": pid_key,
        "pid": proc.pid,
        "command": entry["command"],
        "running": rc is None,
        "exitCode": rc,
        "logs": logs,
    }

class Handler(BaseHTTPRequestHandler):
    def _auth(self):
        if self.headers.get("X-Kutu-Token", "") != TOKEN:
            self.send_response(401)
            self.end_headers()
            self.wfile.write(b'{"error":"unauthorized"}')
            return False
        return True

    def _json(self, code, data):
        raw = json.dumps(data).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _body(self):
        n = int(self.headers.get("Content-Length", "0"))
        return json.loads(self.rfile.read(n).decode("utf-8")) if n > 0 else {}

    def do_GET(self):
        if not self._auth(): return
        if self.path == "/health":
            self._json(200, {"ok": True, "tools": detect_tools(), "home": os.path.expanduser("~"), "version": VERSION, "storage": storage_ok()})
        elif self.path == "/bg/list":
            items = [bg_info(k, 20) for k in list(BG_PROCS.keys())]
            self._json(200, {"processes": [x for x in items if x]})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if not self._auth(): return
        try:
            self._post()
        except Exception as e:
            # Yanit yazmadan baglanti kapanirsa uygulama yalnizca "unexpected end of stream" gorur; gercek hatayi dondur.
            try: self._json(200, {"exitCode": -1, "stdout": "", "stderr": "Kopru hatasi: " + type(e).__name__ + ": " + str(e), "error": str(e)})
            except Exception: pass

    def _post(self):
        req = self._body()
        if self.path == "/exec":
            cmd = req.get("command", "")
            cwd, cwd_err = check_cwd(req.get("cwd", ""))
            if cwd_err:
                self._json(200, {"exitCode": -1, "stdout": "", "stderr": cwd_err, "timedOut": False, "durationMs": 0})
                return
            timeout = min(max(int(req.get("timeoutSec", 180)), 5), 600)
            max_out = min(max(int(req.get("maxStdout", 16000)), 1000), 8000000)
            if req.get("stream"):
                self._exec_stream(cmd, cwd, timeout, max_out)
                return
            t0 = time.time()
            # Kendi süreç grubunda başlat: zaman aşımında tüm alt süreçler (gradle, node...) birlikte öldürülür.
            p = subprocess.Popen(cmd, shell=True, cwd=cwd, env=build_env(), stdin=subprocess.DEVNULL,
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True)
            timed_out = False
            try:
                out, err = p.communicate(timeout=timeout)
            except subprocess.TimeoutExpired:
                timed_out = True
                try: os.killpg(os.getpgid(p.pid), signal.SIGKILL)
                except Exception: p.kill()
                try: out, err = p.communicate(timeout=5)
                except Exception: out, err = b"", b""
            out = (out or b"").decode("utf-8", "replace")
            err = (err or b"").decode("utf-8", "replace")
            if timed_out:
                err = (err[-7000:] + "\nZaman asimi (" + str(timeout) + "s): komut ve alt surecleri sonlandirildi.").strip()
            self._json(200, {
                "exitCode": -1 if timed_out else p.returncode,
                "stdout": out[-max_out:],
                "stderr": err[-8000:],
                "timedOut": timed_out,
                "truncated": len(out) > max_out,
                "durationMs": int((time.time() - t0) * 1000),
            })
        elif self.path == "/mirror/push":
            root = mirror_root(req.get("root", ""))
            os.makedirs(root, exist_ok=True)
            written = 0
            for f in req.get("files", []):
                p = safe_join(root, f["p"])
                os.makedirs(os.path.dirname(p), exist_ok=True)
                data = base64.b64decode(f.get("b64", ""))
                with open(p, "wb") as fh: fh.write(data)
                if data[:2] == b"#!" or os.path.basename(p) == "gradlew": os.chmod(p, 0o755)
                m = f.get("m")
                if m: os.utime(p, (m / 1000.0, m / 1000.0))
                written += 1
            for rel in req.get("delete", []):
                try: os.remove(safe_join(root, rel))
                except FileNotFoundError: pass
            self._json(200, {"ok": True, "written": written, "root": root})
        elif self.path == "/mirror/scan":
            root = mirror_root(req.get("root", ""))
            self._json(200, mirror_scan(root, float(req.get("since", 0)), int(req.get("maxBytes", 6000000)), int(req.get("maxFile", 2000000))))
        elif self.path == "/bg/start":
            bid = str(req.get("id") or f"srv_{int(time.time())}")
            cmd = req.get("command", "")
            cwd, cwd_err = check_cwd(req.get("cwd", ""))
            if cwd_err:
                self._json(400, {"error": cwd_err})
                return
            if bid in BG_PROCS and BG_PROCS[bid]["proc"].poll() is None:
                try: os.killpg(os.getpgid(BG_PROCS[bid]["proc"].pid), signal.SIGTERM)
                except Exception: pass
            log_path = os.path.join(os.path.expanduser("~"), f".kutu-bg-{bid}.log")
            lf = open(log_path, "w", encoding="utf-8", errors="replace")
            proc = subprocess.Popen(cmd, shell=True, cwd=cwd, env=build_env(), stdout=lf, stderr=subprocess.STDOUT, start_new_session=True)
            BG_PROCS[bid] = {"proc": proc, "log": log_path, "command": cmd, "file": lf}
            time.sleep(0.6)
            self._json(200, bg_info(bid, 40))
        elif self.path == "/bg/logs":
            bid = str(req.get("id") or "")
            tail = int(req.get("tail", 80))
            info = bg_info(bid, tail)
            if not info: self._json(404, {"error": f"Surec bulunamadi: {bid}"})
            else: self._json(200, info)
        elif self.path == "/bg/stop":
            bid = str(req.get("id") or "")
            entry = BG_PROCS.get(bid)
            if not entry:
                self._json(404, {"error": f"Surec bulunamadi: {bid}"}); return
            proc = entry["proc"]
            if proc.poll() is None:
                try: os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
                except Exception: proc.terminate()
                try: proc.wait(timeout=3)
                except Exception:
                    try: os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
                    except Exception: proc.kill()
            try: entry["file"].close()
            except Exception: pass
            self._json(200, bg_info(bid, 30))
        else:
            self._json(404, {"error": "not found"})

    def _exec_stream(self, cmd, cwd, timeout, max_out):
        # Ciktiyi satir satir (NDJSON) akitir: {"t":"o"|"e","d":metin}, bos anlarda {"t":"h"}, sonda {"t":"end",...}.
        # Uygulama baglantiyi kapatirsa (Durdur) yazma hatasi alinir ve komut alt surecleriyle birlikte sonlandirilir.
        t0 = time.time()
        p = subprocess.Popen(cmd, shell=True, cwd=cwd, env=build_env(), stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, start_new_session=True)
        q = queue.Queue()
        def pump(pipe, tag):
            try:
                while True:
                    chunk = os.read(pipe.fileno(), 8192)
                    if not chunk: break
                    q.put((tag, chunk))
            except Exception:
                pass
            q.put((tag, None))
        for pipe, tag in ((p.stdout, "o"), (p.stderr, "e")):
            threading.Thread(target=pump, args=(pipe, tag), daemon=True).start()
        limits = {"o": max_out, "e": 8000}
        bufs = {"o": bytearray(), "e": bytearray()}
        decs = {"o": codecs.getincrementaldecoder("utf-8")("replace"), "e": codecs.getincrementaldecoder("utf-8")("replace")}
        def kill():
            try: os.killpg(os.getpgid(p.pid), signal.SIGKILL)
            except Exception:
                try: p.kill()
                except Exception: pass
        def send(obj):
            self.wfile.write((json.dumps(obj) + "\n").encode("utf-8"))
            self.wfile.flush()
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson")
        self.end_headers()
        open_pipes, timed_out, last = 2, False, time.time()
        try:
            while open_pipes > 0:
                if time.time() - t0 > timeout:
                    timed_out = True
                    kill()
                    break
                try:
                    item = q.get(timeout=1.0)
                except queue.Empty:
                    if time.time() - last > 2:
                        send({"t": "h"}); last = time.time()
                    continue
                pending = {"o": "", "e": ""}
                size = 0
                while item is not None:
                    tag, chunk = item
                    if chunk is None:
                        open_pipes -= 1
                    else:
                        b = bufs[tag]; b += chunk
                        if len(b) > limits[tag]: del b[:len(b) - limits[tag]]
                        pending[tag] += decs[tag].decode(chunk)
                        size += len(chunk)
                    if size > 65536: break
                    try: item = q.get_nowait()
                    except queue.Empty: item = None
                for tag in ("o", "e"):
                    if pending[tag]:
                        send({"t": tag, "d": pending[tag]}); last = time.time()
            try: p.wait(timeout=5)
            except Exception: kill()
            out = bufs["o"].decode("utf-8", "replace")
            err = bufs["e"].decode("utf-8", "replace")
            if timed_out:
                err = (err[-7000:] + "\nZaman asimi (" + str(timeout) + "s): komut ve alt surecleri sonlandirildi.").strip()
            send({"t": "end", "exitCode": -1 if timed_out else p.returncode, "stdout": out, "stderr": err,
                  "timedOut": timed_out, "truncated": False, "durationMs": int((time.time() - t0) * 1000)})
        except (BrokenPipeError, ConnectionResetError, OSError):
            kill()

    def log_message(self, fmt, *args): pass

print(f"Kutu Termux Bridge calisiyor: http://127.0.0.1:{PORT}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
PYEOF
cat <<'SHEOF' > ~/start-kutu-bridge.sh
#!/data/data/com.termux/files/usr/bin/sh
export PATH="/data/data/com.termux/files/usr/bin:${'$'}PATH"
if python -c "import socket; s=socket.socket(); s.settimeout(0.5); s.connect(('127.0.0.1', $port)); s.close()" 2>/dev/null; then
  exit 0
fi
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock >/dev/null 2>&1 || true
nohup python /data/data/com.termux/files/home/kutu-bridge.py > /data/data/com.termux/files/home/kutu-bridge.log 2>&1 &
sleep 1
SHEOF
chmod +x ~/start-kutu-bridge.sh && \
cp ~/start-kutu-bridge.sh ~/.termux/boot/kutu-bridge.sh && \
chmod +x ~/.termux/boot/kutu-bridge.sh && \
(pkill -f kutu-bridge.py 2>/dev/null || true) && sleep 0.4 && \
~/start-kutu-bridge.sh && \
echo "Kutu Termux Koprusu v$BRIDGE_VERSION hazir: arka planda calisiyor, otomatik uyandirma acik. Kutu'ya donup 'Baglantiyi sina'ya dokunun."
        """.trimIndent()

        /** Termux'ta JDK 17 + Gradle + Python + Node + Git + C/C++ kurulum komutu. */
        val toolchainInstallCommand: String =
            "pkg update -y && pkg install -y openjdk-17 gradle python nodejs git clang aapt2 && termux-setup-storage"

        /** Termux'ta ARM64 uyumlu Android SDK (cmdline-tools + platform 35 + aapt2 ayarı) kurulum komutu. */
        val androidSdkInstallCommand: String = """
pkg install -y openjdk-17 wget unzip aapt2 && \
mkdir -p ~/android-sdk/cmdline-tools && cd ~/android-sdk/cmdline-tools && \
wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O tools.zip && \
unzip -qo tools.zip && rm -rf latest tools.zip && mv cmdline-tools latest && \
export ANDROID_HOME=~/android-sdk && export PATH="${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin" && \
yes | sdkmanager --licenses && sdkmanager "platforms;android-35" "build-tools;35.0.0" && \
grep -q ANDROID_HOME ~/.bashrc || printf '\nexport ANDROID_HOME=~/android-sdk\nexport PATH="${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin"\n' >> ~/.bashrc && \
echo "Android SDK hazir! Gradle icin -Pandroid.aapt2FromMavenOverride=$(which aapt2) kullanin."
        """.trimIndent()
    }
}
