package com.kutu.chat.domain.agent

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class WebFetchResult(
    val url: String,
    val statusCode: Int,
    val contentType: String,
    val text: String,
)

/**
 * Kodlama ajanının internetten dokümantasyon, API referansı, GitHub raw dosyaları veya
 * hata açıklamalarını okuyabilmesi için güvenli HTTP/HTTPS getirici.
 * SSRF koruması: localhost ve özel ağ adreslerini (127.0.0.1, 10.x, 192.168.x vb.) reddeder.
 */
object WebFetch {
    private const val MAX_BODY_BYTES = 512_000
    private const val MAX_OUTPUT_CHARS = 16_000

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val SCRIPT_STYLE_REGEX = Regex("""<(script|style|noscript|svg)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val BLOCK_TAG_REGEX = Regex("""</?(?:p|div|br|li|tr|h[1-6]|pre|code|section|article|header|footer|hr)[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG_REGEX = Regex("""<[^>]+>""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
    private val MULTI_NL_REGEX = Regex("""\n{3,}""")

    suspend fun fetch(
        rawUrl: String,
        maxChars: Int = MAX_OUTPUT_CHARS,
        client: OkHttpClient = defaultClient,
        allowLoopbackForTests: Boolean = false,
    ): WebFetchResult = withContext(Dispatchers.IO) {
        val url = rawUrl.trim().toHttpUrlOrNull()
            ?: throw IOException("Geçersiz URL: '$rawUrl'. 'https://...' ile başlayan tam adres girin.")
        if (url.scheme !in setOf("http", "https")) {
            throw IOException("Yalnızca http ve https adresleri desteklenir.")
        }
        if (!allowLoopbackForTests) {
            checkPublicHost(url.host)
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Kutu-Android-Agent/1.2")
            .header("Accept", "text/markdown, text/plain, text/html, application/json;q=0.9, */*;q=0.5")
            .get()
            .build()

        client.newCall(req).execute().use { res ->
            val ct = res.header("Content-Type").orEmpty()
            val rawBytes = res.body?.source()?.let { src ->
                src.request(MAX_BODY_BYTES.toLong())
                val buf = src.buffer.clone()
                val toRead = minOf(buf.size, MAX_BODY_BYTES.toLong()).toInt()
                buf.readByteArray(toRead.toLong())
            } ?: ByteArray(0)
            val bodyText = rawBytes.toString(Charsets.UTF_8)
            val cleaned = if (ct.contains("html", ignoreCase = true) || bodyText.trimStart().startsWith("<!DOCTYPE", ignoreCase = true) || bodyText.trimStart().startsWith("<html", ignoreCase = true)) {
                htmlToReadableText(bodyText)
            } else {
                bodyText.trim()
            }
            val limit = maxChars.coerceIn(500, MAX_OUTPUT_CHARS)
            val truncated = if (cleaned.length > limit) cleaned.take(limit) + "\n… [içerik $limit karakterle sınırlandı]" else cleaned
            WebFetchResult(url = res.request.url.toString(), statusCode = res.code, contentType = ct, text = truncated)
        }
    }

    fun checkPublicHost(host: String) {
        val lower = host.lowercase()
        if (lower == "localhost" || lower.endsWith(".local") || lower.endsWith(".internal")) {
            throw IOException("Güvenlik engeli: yerel ağ adreslerine web_fetch ile erişilemez ($host).")
        }
        val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
        for (addr in addrs) {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) {
                throw IOException("Güvenlik engeli: özel/yerel IP adresine web_fetch ile erişilemez ($host).")
            }
        }
    }

    fun htmlToReadableText(html: String): String {
        val noScripts = SCRIPT_STYLE_REGEX.replace(html, "\n")
        val withBreaks = BLOCK_TAG_REGEX.replace(noScripts, "\n")
        val stripped = ANY_TAG_REGEX.replace(withBreaks, " ")
        val decoded = stripped
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        val normalized = MULTI_SPACE_REGEX.replace(decoded, " ")
            .lines().joinToString("\n") { it.trim() }
        return MULTI_NL_REGEX.replace(normalized, "\n\n").trim()
    }
}
