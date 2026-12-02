package com.kutu.chat.data.github

import com.kutu.chat.data.api.NvidiaApi
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class GitHubUser(
    val login: String,
    val name: String? = null,
    val email: String? = null,
)

@Serializable
data class GitHubRepo(
    val name: String,
    @SerialName("full_name") val fullName: String,
    val private: Boolean = false,
    @SerialName("default_branch") val defaultBranch: String = "main",
    val description: String? = null,
    val owner: GitHubOwner = GitHubOwner(""),
)

@Serializable
data class GitHubOwner(val login: String)

@Serializable
data class GitHubBranch(
    val name: String,
    val commit: GitHubBranchCommit = GitHubBranchCommit(""),
)

@Serializable
data class GitHubBranchCommit(val sha: String)

@Serializable
data class GitRefDto(
    val ref: String = "",
    @SerialName("object") val obj: GitRefObject = GitRefObject(""),
)

@Serializable
data class GitRefObject(val sha: String)

@Serializable
data class GitCommitDto(
    val sha: String = "",
    val message: String = "",
    val tree: GitRefObject = GitRefObject(""),
)

@Serializable
data class GitTreeDto(
    val sha: String = "",
    val tree: List<GitTreeEntry> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class GitTreeEntry(
    val path: String,
    val mode: String = "100644",
    val type: String = "blob",
    val sha: String = "",
    val size: Long = 0L,
)

@Serializable
data class GitBlobDto(
    val sha: String = "",
    val content: String = "",
    val encoding: String = "base64",
)

data class TreeUpdateEntry(
    val path: String,
    val mode: String = "100644",
    val type: String = "blob",
    /** null → GitHub ağacında bu dosyayı siler. */
    val sha: String?,
)

data class GitHubAuthInfo(
    val user: GitHubUser,
    val scopes: Set<String>,
    val totalRepos: Int,
    val privateRepos: Int,
) {
    /** Klasik PAT'ta 'repo' kapsamı eksikse uyar (fine-grained token'larda X-OAuth-Scopes boş döner). */
    val missingClassicPrivateScope: Boolean
        get() = scopes.isNotEmpty() && "repo" !in scopes
}

class GitHubException(message: String, val code: Int = 0) : IOException(message)

/**
 * GitHub REST + Git Data API v3 istemcisi (OkHttp tabanlı, harici native git gerektirmez).
 * Depo listeleme (özel + herkese açık), dal seçimi, tek istekte zipball klonlama, artımlı pull ve atomik çoklu dosya commit+push destekler.
 */
class GitHubApi(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultClient(),
) {
    private fun req(path: String, token: String): Request.Builder {
        val url = baseUrl.trimEnd('/') + path
        val b = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Kutu-Android")
        val clean = token.trim()
        if (clean.isNotEmpty()) b.header("Authorization", "Bearer $clean")
        return b
    }

    private suspend fun executeString(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw toError(res.code, body)
            body
        }
    }

    suspend fun getUser(token: String): GitHubUser {
        if (token.isBlank()) throw GitHubException("GitHub token girilmemiş.")
        val raw = executeString(req("/user", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    /** Token'ı doğrular, `X-OAuth-Scopes` başlığını okur ve erişilebilen toplam/özel depo sayısını döndürür. */
    suspend fun verifyToken(token: String): GitHubAuthInfo = withContext(Dispatchers.IO) {
        if (token.isBlank()) throw GitHubException("GitHub token girilmemiş.")
        val (user, scopes) = client.newCall(req("/user", token).get().build()).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw toError(res.code, body)
            val parsed = NvidiaApi.JSON.decodeFromString<GitHubUser>(body)
            val scopeHeader = res.header("X-OAuth-Scopes").orEmpty()
            val scopeSet = scopeHeader.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            parsed to scopeSet
        }
        val repos = runCatching { listRepos(token) }.getOrDefault(emptyList())
        GitHubAuthInfo(
            user = user,
            scopes = scopes,
            totalRepos = repos.size,
            privateRepos = repos.count { it.private },
        )
    }

    suspend fun listRepos(token: String): List<GitHubRepo> {
        if (token.isBlank()) throw GitHubException("Depoları listelemek için GitHub token gerekir.")
        val raw = executeString(
            req(
                "/user/repos?visibility=all&affiliation=owner,collaborator,organization_member&sort=updated&per_page=100",
                token,
            ).get().build(),
        )
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun listBranches(token: String, owner: String, repo: String): List<GitHubBranch> {
        val raw = executeString(req("/repos/$owner/$repo/branches?per_page=100", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun getBranchSha(token: String, owner: String, repo: String, branch: String): String {
        val raw = executeString(req("/repos/$owner/$repo/git/ref/heads/${encodePath(branch)}", token).get().build())
        return NvidiaApi.JSON.decodeFromString<GitRefDto>(raw).obj.sha
    }

    suspend fun createBranch(token: String, owner: String, repo: String, newBranch: String, fromSha: String) {
        val payload = buildJsonObject {
            put("ref", "refs/heads/$newBranch")
            put("sha", fromSha)
        }.toString()
        executeString(req("/repos/$owner/$repo/git/refs", token).post(payload.toRequestBody(JSON_MEDIA)).build())
    }

    suspend fun getCommit(token: String, owner: String, repo: String, commitSha: String): GitCommitDto {
        val raw = executeString(req("/repos/$owner/$repo/git/commits/$commitSha", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun getTree(token: String, owner: String, repo: String, treeSha: String): GitTreeDto {
        val raw = executeString(req("/repos/$owner/$repo/git/trees/$treeSha?recursive=1", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun getBlobBytes(token: String, owner: String, repo: String, blobSha: String): ByteArray {
        val raw = executeString(req("/repos/$owner/$repo/git/blobs/$blobSha", token).get().build())
        val dto = NvidiaApi.JSON.decodeFromString<GitBlobDto>(raw)
        val clean = dto.content.replace("\n", "").replace("\r", "")
        return Base64.getDecoder().decode(clean)
    }

    /** Tüm dalı tek HTTP isteğiyle ZIP olarak indirip göreli yol → bayt çiftleriyle akar. */
    suspend fun downloadZipball(
        token: String,
        owner: String,
        repo: String,
        ref: String,
        onEntry: suspend (relativePath: String, bytes: ByteArray) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val request = req("/repos/$owner/$repo/zipball/${encodePath(ref)}", token).get().build()
        client.newCall(request).execute().use { res ->
            if (!res.isSuccessful) {
                throw toError(res.code, res.body?.string().orEmpty())
            }
            val stream = res.body?.byteStream() ?: throw GitHubException("Boş zipball yanıtı.")
            ZipInputStream(stream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val name = entry.name.replace('\\', '/')
                        val slash = name.indexOf('/')
                        val rel = if (slash >= 0) name.substring(slash + 1) else name
                        if (rel.isNotBlank()) {
                            onEntry(rel, zip.readBytes())
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
    }

    suspend fun createBlob(token: String, owner: String, repo: String, bytes: ByteArray): String {
        val payload = buildJsonObject {
            put("content", Base64.getEncoder().encodeToString(bytes))
            put("encoding", "base64")
        }.toString()
        val raw = executeString(req("/repos/$owner/$repo/git/blobs", token).post(payload.toRequestBody(JSON_MEDIA)).build())
        return NvidiaApi.JSON.decodeFromString<GitBlobDto>(raw).sha
    }

    suspend fun createTree(
        token: String,
        owner: String,
        repo: String,
        baseTreeSha: String?,
        entries: List<TreeUpdateEntry>,
    ): String {
        val payload = buildJsonObject {
            if (!baseTreeSha.isNullOrBlank()) put("base_tree", baseTreeSha)
            put(
                "tree",
                buildJsonArray {
                    entries.forEach { e ->
                        add(
                            buildJsonObject {
                                put("path", e.path)
                                put("mode", e.mode)
                                put("type", e.type)
                                if (e.sha == null) put("sha", JsonNull) else put("sha", e.sha)
                            },
                        )
                    }
                },
            )
        }.toString()
        val raw = executeString(req("/repos/$owner/$repo/git/trees", token).post(payload.toRequestBody(JSON_MEDIA)).build())
        val obj = NvidiaApi.JSON.parseToJsonElement(raw) as? JsonObject
        return (obj?.get("sha") as? JsonPrimitive)?.contentOrNull
            ?: throw GitHubException("GitHub ağaç SHA değeri döndürmedi.")
    }

    suspend fun createCommit(
        token: String,
        owner: String,
        repo: String,
        message: String,
        treeSha: String,
        parentSha: String?,
    ): String {
        val payload = buildJsonObject {
            put("message", message)
            put("tree", treeSha)
            put(
                "parents",
                buildJsonArray {
                    if (!parentSha.isNullOrBlank()) add(JsonPrimitive(parentSha))
                },
            )
        }.toString()
        val raw = executeString(req("/repos/$owner/$repo/git/commits", token).post(payload.toRequestBody(JSON_MEDIA)).build())
        return NvidiaApi.JSON.decodeFromString<GitCommitDto>(raw).sha
    }

    suspend fun updateBranchRef(token: String, owner: String, repo: String, branch: String, commitSha: String) {
        val payload = buildJsonObject {
            put("sha", commitSha)
            put("force", false)
        }.toString()
        executeString(
            req("/repos/$owner/$repo/git/refs/heads/${encodePath(branch)}", token)
                .patch(payload.toRequestBody(JSON_MEDIA))
                .build(),
        )
    }

    private fun toError(code: Int, body: String): GitHubException {
        val msg = runCatching {
            val obj = NvidiaApi.JSON.parseToJsonElement(body) as? JsonObject
            (obj?.get("message") as? JsonPrimitive)?.contentOrNull
        }.getOrNull().orEmpty()
        val prefix = when (code) {
            401 -> "GitHub yetkilendirme hatası (401): token geçersiz veya süresi dolmuş."
            403 -> "GitHub erişim reddedildi (403): token'da 'repo' / Contents yazma izni olduğundan emin olun."
            404 -> "GitHub deposu veya dalı bulunamadı (404)."
            409, 422 -> "GitHub çakışma/doğrulama hatası ($code): uzak dal güncellenmiş olabilir; önce Pull yapın."
            else -> "GitHub hatası ($code)"
        }
        return GitHubException(if (msg.isBlank()) prefix else "$prefix\n$msg", code)
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.github.com"
        private val JSON_MEDIA = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        private fun encodePath(branch: String): String =
            branch.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

        /** "https://github.com/AdemAkkush/Kutu.git" veya "AdemAkkush/Kutu" → Pair("AdemAkkush", "Kutu"). */
        fun parseOwnerRepo(input: String): Pair<String, String>? {
            val cleaned = input.trim()
                .removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removePrefix("github.com/")
                .removeSuffix(".git")
                .trim('/')
            val parts = cleaned.split('/').filter { it.isNotBlank() }
            return if (parts.size >= 2) parts[0] to parts[1] else null
        }
    }
}
