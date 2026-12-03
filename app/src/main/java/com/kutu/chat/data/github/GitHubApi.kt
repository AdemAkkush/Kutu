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

@Serializable
data class GitHubWorkflowsResponse(val workflows: List<GitHubWorkflow> = emptyList())

@Serializable
data class GitHubWorkflow(
    val id: Long,
    val name: String,
    val path: String = "",
    val state: String = "",
)

@Serializable
data class GitHubRunsResponse(
    @SerialName("workflow_runs") val workflowRuns: List<GitHubWorkflowRun> = emptyList(),
)

@Serializable
data class GitHubWorkflowRun(
    val id: Long,
    val name: String = "",
    @SerialName("head_branch") val headBranch: String = "",
    @SerialName("head_sha") val headSha: String = "",
    val status: String = "",
    val conclusion: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class GitHubJobsResponse(val jobs: List<GitHubJob> = emptyList())

@Serializable
data class GitHubJob(
    val id: Long,
    val name: String = "",
    val status: String = "",
    val conclusion: String? = null,
    val steps: List<GitHubJobStep> = emptyList(),
)

@Serializable
data class GitHubJobStep(
    val name: String = "",
    val status: String = "",
    val conclusion: String? = null,
    val number: Int = 0,
)

@Serializable
data class GitHubIssue(
    val number: Int,
    val title: String,
    val state: String = "open",
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    val labels: List<GitHubLabel> = emptyList(),
    @SerialName("pull_request") val pullRequest: JsonObject? = null,
)

@Serializable
data class GitHubLabel(val name: String = "")

@Serializable
data class GitHubPullRequest(
    val number: Int,
    val title: String,
    @SerialName("html_url") val htmlUrl: String = "",
    val state: String = "open",
    val body: String? = null,
)

@Serializable
data class GitHubPrFile(
    val filename: String,
    val status: String = "",
    val additions: Int = 0,
    val deletions: Int = 0,
    val patch: String? = null,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String? = null,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

@Serializable
data class GitHubReleaseAsset(
    val name: String,
    val size: Long = 0L,
    @SerialName("browser_download_url") val downloadUrl: String = "",
    @SerialName("content_type") val contentType: String = "",
)

@Serializable
data class GitHubCommitAuthorInfo(
    val name: String = "",
    val email: String = "",
    val date: String = "",
)

@Serializable
data class GitHubCommitMeta(
    val message: String = "",
    val author: GitHubCommitAuthorInfo? = null,
    val committer: GitHubCommitAuthorInfo? = null,
)

@Serializable
data class GitHubCommitActor(
    val login: String = "",
)

@Serializable
data class GitHubCommitStats(
    val total: Int = 0,
    val additions: Int = 0,
    val deletions: Int = 0,
)

@Serializable
data class GitHubCommitListItem(
    val sha: String = "",
    val commit: GitHubCommitMeta = GitHubCommitMeta(),
    val author: GitHubCommitActor? = null,
    @SerialName("html_url") val htmlUrl: String = "",
)

@Serializable
data class GitHubCommitDetail(
    val sha: String = "",
    val commit: GitHubCommitMeta = GitHubCommitMeta(),
    val author: GitHubCommitActor? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    val stats: GitHubCommitStats? = null,
    val files: List<GitHubPrFile> = emptyList(),
)

@Serializable
data class GitHubCompareResult(
    val status: String = "",
    @SerialName("ahead_by") val aheadBy: Int = 0,
    @SerialName("behind_by") val behindBy: Int = 0,
    @SerialName("total_commits") val totalCommits: Int = 0,
    val commits: List<GitHubCommitListItem> = emptyList(),
    val files: List<GitHubPrFile> = emptyList(),
    @SerialName("html_url") val htmlUrl: String = "",
)

@Serializable
data class GitHubCommentResult(
    val id: Long = 0L,
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String = "",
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

    // ---- GitHub Actions CI, Issues ve Pull Requests ----

    suspend fun listWorkflows(token: String, owner: String, repo: String): List<GitHubWorkflow> {
        val raw = executeString(req("/repos/$owner/$repo/actions/workflows?per_page=50", token).get().build())
        return NvidiaApi.JSON.decodeFromString<GitHubWorkflowsResponse>(raw).workflows
    }

    suspend fun triggerWorkflow(token: String, owner: String, repo: String, workflowFileOrId: String, ref: String) {
        if (token.isBlank()) throw GitHubException("İş akışı tetiklemek için GitHub token gerekir.")
        val payload = buildJsonObject { put("ref", ref) }.toString()
        executeString(
            req("/repos/$owner/$repo/actions/workflows/${encodePath(workflowFileOrId)}/dispatches", token)
                .post(payload.toRequestBody(JSON_MEDIA))
                .build(),
        )
    }

    suspend fun listWorkflowRuns(token: String, owner: String, repo: String, branch: String = "", limit: Int = 5): List<GitHubWorkflowRun> {
        val q = buildString {
            append("per_page=").append(limit.coerceIn(1, 20))
            if (branch.isNotBlank()) append("&branch=").append(java.net.URLEncoder.encode(branch, "UTF-8"))
        }
        val raw = executeString(req("/repos/$owner/$repo/actions/runs?$q", token).get().build())
        return NvidiaApi.JSON.decodeFromString<GitHubRunsResponse>(raw).workflowRuns
    }

    suspend fun listRunJobs(token: String, owner: String, repo: String, runId: Long): List<GitHubJob> {
        val raw = executeString(req("/repos/$owner/$repo/actions/runs/$runId/jobs?per_page=30", token).get().build())
        return NvidiaApi.JSON.decodeFromString<GitHubJobsResponse>(raw).jobs
    }

    /** Bir GitHub Actions işinin ham günlüklerini indirir ve derleme hatalarına odaklanan özetini döndürür. */
    suspend fun getJobLogs(token: String, owner: String, repo: String, jobId: Long, maxChars: Int = 14_000): String {
        val raw = executeString(req("/repos/$owner/$repo/actions/jobs/$jobId/logs", token).get().build())
        return compactCiLog(raw, maxChars)
    }

    suspend fun listIssues(token: String, owner: String, repo: String, state: String = "open"): List<GitHubIssue> {
        val safeState = if (state in setOf("open", "closed", "all")) state else "open"
        val raw = executeString(req("/repos/$owner/$repo/issues?state=$safeState&per_page=30", token).get().build())
        return NvidiaApi.JSON.decodeFromString<List<GitHubIssue>>(raw).filter { it.pullRequest == null }
    }

    suspend fun createPullRequest(
        token: String,
        owner: String,
        repo: String,
        title: String,
        body: String,
        head: String,
        base: String,
    ): GitHubPullRequest {
        if (token.isBlank()) throw GitHubException("Pull Request oluşturmak için GitHub token gerekir.")
        val payload = buildJsonObject {
            put("title", title)
            put("body", body)
            put("head", head)
            put("base", base)
        }.toString()
        val raw = executeString(req("/repos/$owner/$repo/pulls", token).post(payload.toRequestBody(JSON_MEDIA)).build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun listPullRequests(token: String, owner: String, repo: String, state: String = "open"): List<GitHubPullRequest> {
        val safeState = if (state in setOf("open", "closed", "all")) state else "open"
        val raw = executeString(req("/repos/$owner/$repo/pulls?state=$safeState&per_page=20", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun listPullRequestFiles(token: String, owner: String, repo: String, prNumber: Int): List<GitHubPrFile> {
        val raw = executeString(req("/repos/$owner/$repo/pulls/$prNumber/files?per_page=40", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun listCommits(
        token: String,
        owner: String,
        repo: String,
        branchOrSha: String = "",
        path: String = "",
        limit: Int = 15,
    ): List<GitHubCommitListItem> {
        val q = buildString {
            append("per_page=").append(limit.coerceIn(1, 50))
            if (branchOrSha.isNotBlank()) append("&sha=").append(java.net.URLEncoder.encode(branchOrSha.trim(), "UTF-8"))
            if (path.isNotBlank()) append("&path=").append(java.net.URLEncoder.encode(path.trim(), "UTF-8"))
        }
        val raw = executeString(req("/repos/$owner/$repo/commits?$q", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun getCommitDetail(
        token: String,
        owner: String,
        repo: String,
        ref: String,
    ): GitHubCommitDetail {
        val raw = executeString(req("/repos/$owner/$repo/commits/${encodePath(ref.trim())}", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun compareRefs(
        token: String,
        owner: String,
        repo: String,
        base: String,
        head: String,
    ): GitHubCompareResult {
        val spec = "${encodePath(base.trim())}...${encodePath(head.trim())}"
        val raw = executeString(req("/repos/$owner/$repo/compare/$spec", token).get().build())
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun createIssueComment(
        token: String,
        owner: String,
        repo: String,
        issueOrPrNumber: Int,
        body: String,
    ): GitHubCommentResult {
        if (token.isBlank()) throw GitHubException("Yorum eklemek için GitHub token gerekir.")
        val payload = buildJsonObject { put("body", body) }.toString()
        val raw = executeString(
            req("/repos/$owner/$repo/issues/$issueOrPrNumber/comments", token)
                .post(payload.toRequestBody(JSON_MEDIA))
                .build(),
        )
        return NvidiaApi.JSON.decodeFromString(raw)
    }

    suspend fun getRelease(token: String, owner: String, repo: String, tag: String = ""): GitHubRelease {
        val path = if (tag.isBlank() || tag.equals("latest", ignoreCase = true)) {
            "/repos/$owner/$repo/releases/latest"
        } else {
            "/repos/$owner/$repo/releases/tags/${encodePath(tag)}"
        }
        return runCatching {
            NvidiaApi.JSON.decodeFromString<GitHubRelease>(executeString(req(path, token).get().build()))
        }.getOrElse {
            // Eğer "latest" (yayınlanmamış/prerelease nedeniyle) 404 dönerse tüm sürümlerden ilkini al
            if (tag.isBlank() || tag.equals("latest", ignoreCase = true)) {
                val list = NvidiaApi.JSON.decodeFromString<List<GitHubRelease>>(
                    executeString(req("/repos/$owner/$repo/releases?per_page=5", token).get().build()),
                )
                list.firstOrNull() ?: throw GitHubException("Depoda GitHub Release bulunamadı.", 404)
            } else throw it
        }
    }

    private fun compactCiLog(raw: String, maxChars: Int): String {
        if (raw.length <= maxChars) return raw.trim()
        val lines = raw.lines()
        val errorHits = lines.indices.filter { idx ->
            val l = lines[idx]
            l.contains("error:", ignoreCase = true) ||
                l.contains("FAILURE:", ignoreCase = false) ||
                l.contains("FAILED", ignoreCase = false) ||
                l.contains("Exception:", ignoreCase = false) ||
                l.startsWith("e: ") ||
                l.contains("##[error]")
        }
        val sb = StringBuilder()
        if (errorHits.isNotEmpty()) {
            sb.append("=== Öne Çıkan Hata Satırları ===\n")
            val picked = LinkedHashSet<Int>()
            for (h in errorHits.take(25)) {
                for (k in (h - 2).coerceAtLeast(0)..(h + 4).coerceAtMost(lines.lastIndex)) picked.add(k)
            }
            picked.sorted().forEach { sb.append(lines[it]).append('\n') }
            sb.append("\n=== Günlüğün Son Bölümü ===\n")
        }
        val remaining = (maxChars - sb.length).coerceAtLeast(3000)
        sb.append(raw.takeLast(remaining))
        return sb.toString().take(maxChars).trim()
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
