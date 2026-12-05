package com.kutu.chat.data.api

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Ev bilgisayarındaki Qwen4 aracısının (`qwen4 ag`) `/kontrol/durum` yanıtı. */
@Serializable
data class Qwen4Status(
    val surum: Int = 0,
    val acik: Boolean = false,
    val model: String? = null,
    /** "kapali" | "baslatiliyor" | "acik" | "durduruluyor" */
    val durum: String = "kapali",
    /** Model uygulamadan (uzaktan) başlatıldıysa true: boşta kalınca kendiliğinden kapanır. */
    val uzaktan: Boolean = false,
    @SerialName("bosta_kapat_dk") val idleMinutes: Int = 0,
    /** Otomatik kapanmaya kalan saniye (yalnızca uzaktan başlatılmış ve boştayken). */
    @SerialName("kalan_sn") val remainingSec: Int? = null,
    /** Son başlatma hatası. */
    val hata: String? = null,
) {
    val phase: Qwen4Phase
        get() = when (durum) {
            "acik" -> Qwen4Phase.ON
            "baslatiliyor" -> Qwen4Phase.STARTING
            "durduruluyor" -> Qwen4Phase.STOPPING
            else -> Qwen4Phase.OFF
        }
    val uncensored: Boolean get() = model == "sansursuz"
}

enum class Qwen4Phase { UNKNOWN, UNREACHABLE, OFF, STARTING, ON, STOPPING }

/** "Bağlantıyı sına" adımı. [ok] null ise adım çalıştırılmadı (önceki adım başarısız). */
data class Qwen4DiagStep(val title: String, val ok: Boolean?, val detail: String)

class Qwen4Exception(message: String, val code: Int = 0) : Exception(message)

/**
 * Qwen4 aracısının kontrol uç noktaları: durum, başlat, durdur, otomatik kapanma ayarı ve adım adım teşhis.
 * Sohbet istekleri bu sınıftan değil, normal OpenAI uyumlu yoldan ([NvidiaApi]) `<kök>/v1` adresine gider.
 */
class Qwen4Control(private val client: OkHttpClient = defaultClient()) {

    suspend fun status(url: String, key: String): Qwen4Status = decode(get(url, key, "/kontrol/durum"))

    suspend fun start(url: String, key: String, uncensored: Boolean = false): Qwen4Status =
        decode(post(url, key, if (uncensored) "/kontrol/basla-sansursuz" else "/kontrol/basla", "{}"))

    suspend fun stop(url: String, key: String): Qwen4Status = decode(post(url, key, "/kontrol/dur", "{}"))

    suspend fun setIdleMinutes(url: String, key: String, minutes: Int): Qwen4Status =
        decode(post(url, key, "/kontrol/ayar", """{"bosta_kapat_dk":$minutes}"""))

    /** Sorunu adım adım bulur: adres → bilgisayara ulaşma → anahtar → model → sohbet uç noktası. */
    suspend fun diagnose(url: String, key: String): List<Qwen4DiagStep> = withContext(Dispatchers.IO) {
        val steps = mutableListOf<Qwen4DiagStep>()
        fun skipRest(vararg titles: String) = titles.forEach { steps += Qwen4DiagStep(it, null, "") }
        val titles = listOf("Adres", "Bilgisayara ulaşma", "API anahtarı", "Model", "Sohbet uç noktası")

        val root = runCatching { root(url) }.getOrNull()
        if (root == null) {
            steps += Qwen4DiagStep(titles[0], false, "Adres boş ya da geçersiz. Örnek: http://100.64.0.5:8091")
            skipRest(*titles.drop(1).toTypedArray()); return@withContext steps
        }
        steps += Qwen4DiagStep(titles[0], true, root)

        val reach = runCatching {
            client.newCall(Request.Builder().url("$root/kontrol").get().build()).execute().use { it.code to it.body?.string().orEmpty() }
        }
        val reachErr = reach.exceptionOrNull()
        when {
            reachErr != null -> {
                steps += Qwen4DiagStep(titles[1], false, networkHint(reachErr, root))
                skipRest(*titles.drop(2).toTypedArray()); return@withContext steps
            }
            reach.getOrNull()?.first != 200 || reach.getOrNull()?.second?.contains("Qwen4") != true -> {
                steps += Qwen4DiagStep(titles[1], false,
                    "Bu adreste bir sunucu var ama Qwen4 aracısı değil (HTTP ${reach.getOrNull()?.first}). Port 8091 olmalı.")
                skipRest(*titles.drop(2).toTypedArray()); return@withContext steps
            }
            else -> steps += Qwen4DiagStep(titles[1], true, "Bilgisayar açık, aracı yanıt veriyor.")
        }

        if (key.isBlank()) {
            steps += Qwen4DiagStep(titles[2], false, "Anahtar girilmemiş. Bilgisayarda: qwen4 ag anahtar")
            skipRest(*titles.drop(3).toTypedArray()); return@withContext steps
        }
        val st = runCatching { decode(getRaw(root, key, "/kontrol/durum")) }
        val stErr = st.exceptionOrNull()
        if (stErr != null) {
            val wrongKey = (stErr as? Qwen4Exception)?.code == 401
            steps += Qwen4DiagStep(titles[2], false,
                if (wrongKey) "Anahtar yanlış. Bilgisayarda 'qwen4 ag anahtar' çıktısını aynen girin." else stErr.message.orEmpty())
            skipRest(*titles.drop(3).toTypedArray()); return@withContext steps
        }
        steps += Qwen4DiagStep(titles[2], true, "Anahtar doğru.")
        val s = st.getOrThrow()
        steps += Qwen4DiagStep(titles[3], s.hata == null, describe(s) + (s.hata?.let { "\n$it" } ?: ""))

        val models = runCatching { getRaw(root, key, "/v1/models") }
        steps += if (models.isSuccess) Qwen4DiagStep(titles[4], true, "$root/v1 hazır (model adı: qwen4).")
        else Qwen4DiagStep(titles[4], false, models.exceptionOrNull()?.message.orEmpty())
        steps
    }

    private suspend fun get(url: String, key: String, path: String): String =
        withContext(Dispatchers.IO) { getRaw(root(url), key, path) }

    private fun getRaw(root: String, key: String, path: String): String =
        execute(authorized(Request.Builder().url(root + path), key).get().build())

    private suspend fun post(url: String, key: String, path: String, body: String): String = withContext(Dispatchers.IO) {
        execute(authorized(Request.Builder().url(root(url) + path), key).post(body.toRequestBody(JSON_MEDIA)).build())
    }

    private fun authorized(b: Request.Builder, key: String): Request.Builder {
        if (key.isBlank()) throw Qwen4Exception("Qwen4 API anahtarı girilmemiş (bilgisayarda: qwen4 ag anahtar).")
        return b.header("Authorization", "Bearer ${key.trim()}")
    }

    private fun execute(request: Request): String {
        val res: Response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw Qwen4Exception(networkHint(e, request.url.let { "${it.scheme}://${it.host}:${it.port}" }))
        }
        res.use {
            val text = it.body?.string().orEmpty()
            if (it.code == 401) throw Qwen4Exception("Qwen4 anahtarı yanlış.", 401)
            // 409 (önceki işlem sürüyor) da geçerli bir durum gövdesi taşır.
            if (!it.isSuccessful && it.code != 409) {
                throw Qwen4Exception("Qwen4 aracısı hata verdi (${it.code}): ${NvidiaApi.extractErrorMessage(text).ifBlank { text.take(200) }}", it.code)
            }
            return text
        }
    }

    private fun decode(text: String): Qwen4Status = runCatching { JSON.decodeFromString<Qwen4Status>(text) }
        .getOrElse { throw Qwen4Exception("Qwen4 durumu okunamadı: ${it.message}") }

    companion object {
        const val DEFAULT_PORT = 8091
        private val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        /**
         * Kullanıcının yazdığı adresi aracının köküne çevirir: şema yoksa http, port yoksa 8091 eklenir;
         * sondaki `/`, `/v1`, `/kontrol` atılır. "100.64.0.5" → "http://100.64.0.5:8091".
         */
        fun root(input: String): String {
            var s = input.trim().trimEnd('/')
            require(s.isNotEmpty()) { "boş adres" }
            if (!s.contains("://")) s = "http://$s"
            for (suffix in listOf("/kontrol", "/v1")) if (s.endsWith(suffix)) s = s.removeSuffix(suffix).trimEnd('/')
            val scheme = s.substringBefore("://")
            val rest = s.substringAfter("://")
            val hostPort = rest.substringBefore('/')
            val path = rest.substring(hostPort.length)
            require(hostPort.isNotEmpty() && scheme in listOf("http", "https")) { "geçersiz adres" }
            // IPv6 köşeli parantezli olabilir; port yalnızca son ':' parantezden sonraysa vardır.
            val hasPort = hostPort.substringAfterLast(']').contains(':')
            return "$scheme://" + (if (hasPort) hostPort else "$hostPort:$DEFAULT_PORT") + path
        }

        /** Sohbet istekleri için OpenAI uyumlu taban adres. Geçersiz adreste boş döner. */
        fun apiBase(input: String): String = runCatching { root(input) + "/v1" }.getOrDefault("")

        fun describe(s: Qwen4Status): String = when (s.phase) {
            Qwen4Phase.ON -> "Çalışıyor" + (if (s.uncensored) " (sansürsüz)" else "") +
                (s.remainingSec?.let { " · boşta kalırsa ${(it + 59) / 60} dk sonra kapanır" } ?: "")
            Qwen4Phase.STARTING -> "Başlatılıyor… (20–60 sn)"
            Qwen4Phase.STOPPING -> "Kapatılıyor…"
            else -> "Kapalı (GPU boşta)"
        }

        fun networkHint(e: Throwable, root: String): String {
            val host = root.substringAfter("://").substringBefore(':')
            val tailscale = host.startsWith("100.")
            val base = when (e) {
                is UnknownHostException -> "Adres çözülemedi ($host)."
                is SocketTimeoutException -> "Bilgisayar yanıt vermedi (zaman aşımı)."
                is ConnectException -> "Bağlantı reddedildi ya da ulaşılamadı."
                else -> "Bağlanılamadı: ${e.message ?: e.javaClass.simpleName}."
            }
            val hint = if (tailscale) " Telefonda Tailscale açık ve bağlı mı? Bilgisayar açık ve uyanık mı ('qwen4 ag' çalışıyor mu)?"
            else " Evdeyseniz aynı Wi-Fi'de olun; dışarıdaysanız bilgisayarın Tailscale adresini (100.x.x.x) kullanın."
            return base + hint
        }
    }
}
