package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class WebSearchResult(
    val title: String,
    val url: String,
    val snippet: String,
)

/**
 * API anahtarı gerektirmeyen web ve GitHub dokümantasyon/kod araması.
 * - `source = "web"`: DuckDuckGo HTML arama sonuçlarını (başlık + temiz URL + özet) ayrıştırır.
 * - `source = "github"`: GitHub herkese açık depo ve issue araması yapar.
 */
object WebSearch {
    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val RESULT_LINK_REGEX = Regex(
        """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val RESULT_SNIPPET_REGEX = Regex(
        """<(?:a|div|span)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</(?:a|div|span)>""",
        RegexOption.IGNORE_CASE,
    )
    private val UDDG_REGEX = Regex("""[?&]uddg=([^&]+)""")

    suspend fun search(
        query: String,
        maxResults: Int = 6,
        source: String = "web",
        client: OkHttpClient = defaultClient,
        ddgBaseUrl: String = "https://html.duckduckgo.com",
        githubBaseUrl: String = "https://api.github.com",
    ): List<WebSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) throw IOException("Arama sorgusu boş olamaz.")
        val limit = maxResults.coerceIn(1, 10)
        if (source.equals("github", ignoreCase = true)) {
            searchGitHub(clean, limit, client, githubBaseUrl)
        } else {
            val web = runCatching { searchDuckDuckGo(clean, limit, client, ddgBaseUrl) }.getOrDefault(emptyList())
            if (web.isNotEmpty()) web else runCatching { searchGitHub(clean, limit, client, githubBaseUrl) }.getOrDefault(emptyList())
        }
    }

    private fun searchDuckDuckGo(
        query: String,
        limit: Int,
        client: OkHttpClient,
        baseUrl: String,
    ): List<WebSearchResult> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}/html/?q=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml")
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Web araması yanıt vermedi (${res.code}).")
            val html = res.body?.string().orEmpty()
            return parseDuckDuckGoHtml(html, limit)
        }
    }

    fun parseDuckDuckGoHtml(html: String, limit: Int = 6): List<WebSearchResult> {
        val links = RESULT_LINK_REGEX.findAll(html).toList()
        val snippets = RESULT_SNIPPET_REGEX.findAll(html).toList()
        val out = ArrayList<WebSearchResult>()
        for (i in links.indices) {
            if (out.size >= limit) break
            val rawHref = decodeHtmlEntities(links[i].groupValues[1])
            val resolvedUrl = resolveDdgUrl(rawHref)
            if (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://")) continue
            val title = stripTags(links[i].groupValues[2]).trim()
            if (title.isEmpty()) continue
            val snippet = snippets.getOrNull(i)?.groupValues?.get(1)?.let { stripTags(it).trim() }.orEmpty()
            out.add(WebSearchResult(title = title, url = resolvedUrl, snippet = snippet.take(260)))
        }
        return out
    }

    private fun searchGitHub(
        query: String,
        limit: Int,
        client: OkHttpClient,
        baseUrl: String,
    ): List<WebSearchResult> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}/search/repositories?q=$encoded&per_page=$limit"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Kutu-Android")
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("GitHub araması yanıt vermedi (${res.code}).")
            val body = res.body?.string().orEmpty()
            val root = NvidiaApi.JSON.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val items = root["items"] as? JsonArray ?: return emptyList()
            return items.take(limit).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = (obj["full_name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val htmlUrl = (obj["html_url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val stars = (obj["stargazers_count"] as? JsonPrimitive)?.intOrNull ?: 0
                if (name.isBlank() || htmlUrl.isBlank()) null
                else WebSearchResult(title = "$name (★ $stars)", url = htmlUrl, snippet = desc.take(240))
            }
        }
    }

    private fun resolveDdgUrl(href: String): String {
        val m = UDDG_REGEX.find(href)
        if (m != null) {
            return runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(href)
        }
        return if (href.startsWith("//")) "https:$href" else href
    }

    private fun stripTags(raw: String): String =
        decodeHtmlEntities(raw.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ")

    private fun decodeHtmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
}
