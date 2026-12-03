package com.kutu.chat.data.github

import android.content.Context
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.ProjectTemplate
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceManager
import com.kutu.chat.data.workspace.WorkspaceRef
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class WorkspaceGitLink(
    val workspaceUri: String,
    val owner: String,
    val repo: String,
    val branch: String,
    val commitSha: String = "",
    val treeSha: String = "",
    /** Son senkronizasyondaki göreli yol → Git blob SHA-1 eşlemesi. */
    val fileShas: Map<String, String> = emptyMap(),
    val lastSyncedAt: Long = 0L,
) {
    val fullName: String get() = "$owner/$repo"
    val shortSha: String get() = commitSha.take(7)
}

data class GitLocalStatus(
    val link: WorkspaceGitLink,
    val added: List<String>,
    val modified: List<String>,
    val deleted: List<String>,
) {
    val totalChanges: Int get() = added.size + modified.size + deleted.size
    val isClean: Boolean get() = totalChanges == 0
}

data class PullResult(
    val commitSha: String,
    val updatedFiles: List<String>,
    val deletedFiles: List<String>,
    val conflicts: List<String> = emptyList(),
    val alreadyUpToDate: Boolean = false,
) {
    val summary: String get() = when {
        conflicts.isNotEmpty() ->
            "Çakışma bulundu (${conflicts.size} dosya hem telefonda hem GitHub'da değişmiş): ${conflicts.take(5).joinToString()}"
        alreadyUpToDate ->
            "Zaten güncel (${commitSha.take(7)})."
        else ->
            "Güncellendi (${commitSha.take(7)}): ${updatedFiles.size} dosya çekildi, ${deletedFiles.size} dosya silindi."
    }
}

data class PushResult(
    val commitSha: String,
    val branch: String,
    val added: Int,
    val modified: Int,
    val deleted: Int,
    val message: String,
    val commitUrl: String = "",
) {
    val summary: String get() =
        "Push başarılı ($branch @ ${commitSha.take(7)}): +$added ~$modified -$deleted dosya." +
            if (commitUrl.isNotBlank()) "\n$commitUrl" else ""
}

/**
 * Telefondaki çalışma alanları ile GitHub depoları arasında klonlama, çekme (pull),
 * yerel değişiklik tarama (status), dal değiştirme ve atomik gönderme (commit+push) işlemlerini yönetir.
 *
 * Tüm çalışma alanı türlerinde (uygulama içi, doğrudan yol, Android SAF) çalışır.
 */
class GitHubSyncManager(
    private val metaDir: File,
    val api: GitHubApi = GitHubApi(),
) {
    constructor(context: Context, api: GitHubApi = GitHubApi()) : this(File(context.filesDir, "github-links"), api)

    private fun metaFile(workspaceUri: String): File {
        metaDir.mkdirs()
        val key = sha256Hex(workspaceUri).take(32)
        return File(metaDir, "$key.json")
    }

    fun getLink(workspaceUri: String): WorkspaceGitLink? {
        if (workspaceUri.isBlank()) return null
        val f = metaFile(workspaceUri)
        if (!f.exists()) return null
        return runCatching { NvidiaApi.JSON.decodeFromString<WorkspaceGitLink>(f.readText()) }.getOrNull()
    }

    fun saveLink(link: WorkspaceGitLink) {
        metaFile(link.workspaceUri).writeText(NvidiaApi.JSON.encodeToString(link))
    }

    fun unlink(workspaceUri: String) {
        metaFile(workspaceUri).delete()
    }

    fun linkWorkspace(workspaceUri: String, owner: String, repo: String, branch: String): WorkspaceGitLink {
        val existing = getLink(workspaceUri)
        val sameTarget = existing != null && existing.owner == owner && existing.repo == repo && existing.branch == branch
        val link = if (sameTarget) existing!! else WorkspaceGitLink(workspaceUri, owner.trim(), repo.trim(), branch.trim())
        saveLink(link)
        return link
    }

    /**
     * Bir GitHub deposunun seçili dalını yeni bir uygulama içi proje klasörüne tek zipball isteğiyle klonlar.
     */
    suspend fun cloneToInternal(
        owner: String,
        repo: String,
        branch: String,
        token: String,
        workspaces: WorkspaceManager,
    ): Pair<WorkspaceRef, PullResult> = withContext(Dispatchers.IO) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        val cleanBranch = branch.trim()
        // Önce dalın geçerli olduğunu ve commit/tree SHA'sını al.
        val commitSha = api.getBranchSha(token, cleanOwner, cleanRepo, cleanBranch)
        val commit = api.getCommit(token, cleanOwner, cleanRepo, commitSha)
        val remoteTree = api.getTree(token, cleanOwner, cleanRepo, commit.tree.sha)
        val remoteBlobs = remoteTree.tree
            .filter { it.type == "blob" && !isIgnoredPath(it.path) }
            .associate { it.path to it.sha }

        val wsRef = workspaces.createInternalWorkspace(cleanRepo, ProjectTemplate.EMPTY)
        val backend = workspaces.open(wsRef.uri)
        // Boş şablonun oluşturduğu varsayılan README.md'yi sil (klondan gerçek dosyalar gelecek).
        runCatching { backend.delete("README.md") }

        val written = ArrayList<String>()
        val fileShas = LinkedHashMap<String, String>()
        val zipOk = runCatching {
            api.downloadZipball(token, cleanOwner, cleanRepo, commitSha) { relPath, bytes ->
                if (!isIgnoredPath(relPath)) {
                    backend.writeBytes(relPath, bytes)
                    fileShas[relPath] = gitBlobSha1(bytes)
                    written.add(relPath)
                }
            }
        }.isSuccess

        if (!zipOk) {
            // Yedek yol: tek tek blob çek (ör. özel sunucu/mock testleri için).
            for ((path, sha) in remoteBlobs) {
                val bytes = api.getBlobBytes(token, cleanOwner, cleanRepo, sha)
                backend.writeBytes(path, bytes)
                fileShas[path] = gitBlobSha1(bytes)
                written.add(path)
            }
        }

        // Eksik kalan dosya SHA'ları uzak ağaçtan tamamlanır.
        val finalShas = LinkedHashMap<String, String>(remoteBlobs).apply { putAll(fileShas) }
        saveLink(
            WorkspaceGitLink(
                workspaceUri = wsRef.uri,
                owner = cleanOwner,
                repo = cleanRepo,
                branch = cleanBranch,
                commitSha = commitSha,
                treeSha = commit.tree.sha,
                fileShas = finalShas,
                lastSyncedAt = System.currentTimeMillis(),
            ),
        )
        wsRef to PullResult(commitSha = commitSha, updatedFiles = written, deletedFiles = emptyList())
    }

    /** Yerel çalışma alanını son senkronize edilen commit ile karşılaştırır (git status). */
    suspend fun status(workspaceUri: String, backend: WorkspaceBackend): GitLocalStatus = withContext(Dispatchers.IO) {
        val link = getLink(workspaceUri) ?: throw GitHubException("Bu çalışma alanı bir GitHub deposuna bağlı değil.")
        val localFiles = backend.walkFiles("", maxFiles = 2500)
            .filter { !isIgnoredPath(it.path) }
        val localShas = LinkedHashMap<String, String>()
        for (entry in localFiles) {
            if (entry.size > MAX_SYNC_FILE_BYTES) continue
            val bytes = runCatching { backend.readBytes(entry.path, MAX_SYNC_FILE_BYTES) }.getOrNull() ?: continue
            localShas[entry.path] = gitBlobSha1(bytes)
        }
        val added = ArrayList<String>()
        val modified = ArrayList<String>()
        val deleted = ArrayList<String>()

        for ((path, sha) in localShas) {
            val base = link.fileShas[path]
            when {
                base == null -> added.add(path)
                base != sha -> modified.add(path)
            }
        }
        for (path in link.fileShas.keys) {
            if (path !in localShas && !isIgnoredPath(path)) {
                deleted.add(path)
            }
        }
        GitLocalStatus(link, added.sorted(), modified.sorted(), deleted.sorted())
    }

    /**
     * GitHub'daki son değişiklikleri telefona çeker (pull).
     * Hem yerelde hem uzakta değişmiş dosya varsa [force] = false iken çakışma listesi döner ve üzerine yazmaz.
     */
    suspend fun pull(
        workspaceUri: String,
        backend: WorkspaceBackend,
        token: String,
        chatId: Long = 0L,
        checkpoints: CheckpointStore? = null,
        force: Boolean = false,
    ): PullResult = withContext(Dispatchers.IO) {
        val link = getLink(workspaceUri) ?: throw GitHubException("Bu çalışma alanı bir GitHub deposuna bağlı değil.")
        val remoteCommitSha = api.getBranchSha(token, link.owner, link.repo, link.branch)
        if (!force && remoteCommitSha == link.commitSha && link.fileShas.isNotEmpty()) {
            return@withContext PullResult(remoteCommitSha, emptyList(), emptyList(), alreadyUpToDate = true)
        }
        val remoteCommit = api.getCommit(token, link.owner, link.repo, remoteCommitSha)
        val remoteTree = api.getTree(token, link.owner, link.repo, remoteCommit.tree.sha)
        val remoteBlobs = remoteTree.tree
            .filter { it.type == "blob" && !isIgnoredPath(it.path) }
            .associate { it.path to it.sha }

        // Yerel mevcut SHA'ları hesapla.
        val localShas = LinkedHashMap<String, String>()
        for (entry in backend.walkFiles("", maxFiles = 2500)) {
            if (isIgnoredPath(entry.path) || entry.size > MAX_SYNC_FILE_BYTES) continue
            val bytes = runCatching { backend.readBytes(entry.path, MAX_SYNC_FILE_BYTES) }.getOrNull() ?: continue
            localShas[entry.path] = gitBlobSha1(bytes)
        }

        val toDownload = ArrayList<Pair<String, String>>()
        val toDelete = ArrayList<String>()
        val conflicts = ArrayList<String>()

        for ((path, remoteSha) in remoteBlobs) {
            val baseSha = link.fileShas[path]
            val localSha = localShas[path]
            if (localSha == remoteSha) continue
            val localChanged = baseSha != null && localSha != null && localSha != baseSha
            val remoteChanged = baseSha != remoteSha
            if (localChanged && remoteChanged && !force) {
                conflicts.add(path)
            } else if (remoteChanged || localSha == null || force) {
                toDownload.add(path to remoteSha)
            }
        }
        for ((path, baseSha) in link.fileShas) {
            if (path in remoteBlobs) continue
            val localSha = localShas[path] ?: continue
            if (localSha != baseSha && !force) {
                conflicts.add(path)
            } else {
                toDelete.add(path)
            }
        }

        if (conflicts.isNotEmpty()) {
            return@withContext PullResult(remoteCommitSha, emptyList(), emptyList(), conflicts = conflicts.sorted())
        }

        // Geri alma güvenliği için değişiklik öncesi yedek al.
        val affected = (toDownload.map { it.first } + toDelete).distinct()
        if (affected.isNotEmpty() && checkpoints != null && chatId > 0L) {
            runCatching {
                checkpoints.capture(chatId, "github_pull", "GitHub Pull (${link.branch} @ ${remoteCommitSha.take(7)})", affected, backend)
            }
        }

        val updatedPaths = ArrayList<String>()
        if (toDownload.size > ZIPBALL_PULL_THRESHOLD) {
            val needed = toDownload.map { it.first }.toSet()
            val zipOk = runCatching {
                api.downloadZipball(token, link.owner, link.repo, remoteCommitSha) { rel, bytes ->
                    if (rel in needed) {
                        backend.writeBytes(rel, bytes)
                        updatedPaths.add(rel)
                    }
                }
            }.isSuccess
            if (!zipOk) {
                for ((path, sha) in toDownload) {
                    backend.writeBytes(path, api.getBlobBytes(token, link.owner, link.repo, sha))
                    updatedPaths.add(path)
                }
            }
        } else {
            for ((path, sha) in toDownload) {
                backend.writeBytes(path, api.getBlobBytes(token, link.owner, link.repo, sha))
                updatedPaths.add(path)
            }
        }

        val deletedPaths = ArrayList<String>()
        for (path in toDelete) {
            if (backend.delete(path)) deletedPaths.add(path)
        }

        saveLink(
            link.copy(
                commitSha = remoteCommitSha,
                treeSha = remoteCommit.tree.sha,
                fileShas = remoteBlobs,
                lastSyncedAt = System.currentTimeMillis(),
            ),
        )
        PullResult(remoteCommitSha, updatedPaths.sorted(), deletedPaths.sorted())
    }

    /**
     * Yerel eklenen/değiştirilen/silinen dosyaları tek bir atomik Git commit'i olarak GitHub'a gönderir (push).
     * [autoPull] açıkken uzak dalda çakışmayan yeni commit'ler varsa önce güvenli pull yapıp güncel HEAD üstüne push eder.
     */
    suspend fun push(
        workspaceUri: String,
        backend: WorkspaceBackend,
        token: String,
        commitMessage: String,
        autoPull: Boolean = true,
        chatId: Long = 0L,
        checkpoints: CheckpointStore? = null,
    ): PushResult = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            throw GitHubException("Push yapmak için Ayarlar → GitHub bölümünden Personal Access Token eklemelisiniz.")
        }
        val cleanMsg = commitMessage.trim().ifBlank { "Kutu üzerinden güncelleme" }
        var st = status(workspaceUri, backend)
        var link = st.link

        // Uzak dal ilerlemişse (veya ilk senkron SHA'sı yoksa) önce çakışmasız pull ile güncel HEAD'e hizalan.
        var remoteHeadSha = api.getBranchSha(token, link.owner, link.repo, link.branch)
        if ((link.commitSha.isNotBlank() && remoteHeadSha != link.commitSha) || link.fileShas.isEmpty()) {
            if (autoPull) {
                val pulled = pull(workspaceUri, backend, token, chatId = chatId, checkpoints = checkpoints, force = false)
                if (pulled.conflicts.isNotEmpty()) {
                    throw GitHubException(
                        "Uzak dalda (${link.branch} @ ${remoteHeadSha.take(7)}) yerel değişikliklerinizle çakışan dosyalar var: " +
                            "${pulled.conflicts.take(8).joinToString()}. Önce `github_pull` veya `github_commits` ile inceleyin.",
                    )
                }
                st = status(workspaceUri, backend)
                link = st.link
                remoteHeadSha = link.commitSha.ifBlank { remoteHeadSha }
            } else {
                throw GitHubException(
                    "Uzak dalda (${link.branch}) yeni commit'ler var (${remoteHeadSha.take(7)}). " +
                        "Veri kaybını önlemek için önce 'Çek (Pull)' yapın.",
                )
            }
        }
        if (st.isClean) {
            throw GitHubException("Gönderilecek yerel değişiklik yok (${link.branch} @ ${remoteHeadSha.take(7)} ile birebir güncel).")
        }
        val baseTreeSha = link.treeSha.ifBlank { api.getCommit(token, link.owner, link.repo, remoteHeadSha).tree.sha }

        val treeEntries = ArrayList<TreeUpdateEntry>()
        val newFileShas = LinkedHashMap<String, String>(link.fileShas)

        for (path in st.added + st.modified) {
            val bytes = backend.readBytes(path, MAX_SYNC_FILE_BYTES)
            val blobSha = api.createBlob(token, link.owner, link.repo, bytes)
            val isExec = path == "gradlew" || path.endsWith("/gradlew") || path.endsWith(".sh") ||
                (backend.nativeDir?.let { File(it, path).canExecute() } == true)
            treeEntries.add(TreeUpdateEntry(path = path, mode = if (isExec) "100755" else "100644", sha = blobSha))
            newFileShas[path] = blobSha
        }
        for (path in st.deleted) {
            treeEntries.add(TreeUpdateEntry(path = path, sha = null))
            newFileShas.remove(path)
        }

        val newTreeSha = api.createTree(token, link.owner, link.repo, baseTreeSha, treeEntries)
        val newCommitSha = api.createCommit(token, link.owner, link.repo, cleanMsg, newTreeSha, remoteHeadSha)
        api.updateBranchRef(token, link.owner, link.repo, link.branch, newCommitSha)

        saveLink(
            link.copy(
                commitSha = newCommitSha,
                treeSha = newTreeSha,
                fileShas = newFileShas,
                lastSyncedAt = System.currentTimeMillis(),
            ),
        )
        PushResult(
            commitSha = newCommitSha,
            branch = link.branch,
            added = st.added.size,
            modified = st.modified.size,
            deleted = st.deleted.size,
            message = cleanMsg,
            commitUrl = "https://github.com/${link.owner}/${link.repo}/commit/$newCommitSha",
        )
    }

    /** Mevcut bir dala geçip çeker veya yeni bir dal oluşturup ona geçer. */
    suspend fun switchOrCreateBranch(
        workspaceUri: String,
        backend: WorkspaceBackend,
        token: String,
        targetBranch: String,
        createNew: Boolean = false,
        chatId: Long = 0L,
        checkpoints: CheckpointStore? = null,
    ): PullResult = withContext(Dispatchers.IO) {
        val link = getLink(workspaceUri) ?: throw GitHubException("Bu çalışma alanı bir GitHub deposuna bağlı değil.")
        val cleanBranch = targetBranch.trim()
        if (cleanBranch.isEmpty()) throw GitHubException("Dal adı boş olamaz.")
        if (createNew) {
            if (token.isBlank()) throw GitHubException("Yeni dal oluşturmak için GitHub token gerekir.")
            val baseSha = link.commitSha.ifBlank { api.getBranchSha(token, link.owner, link.repo, link.branch) }
            api.createBranch(token, link.owner, link.repo, cleanBranch, baseSha)
            saveLink(link.copy(branch = cleanBranch, commitSha = baseSha))
            return@withContext PullResult(baseSha, emptyList(), emptyList(), alreadyUpToDate = true)
        }
        saveLink(link.copy(branch = cleanBranch))
        pull(workspaceUri, backend, token, chatId = chatId, checkpoints = checkpoints, force = false)
    }

    companion object {
        private const val MAX_SYNC_FILE_BYTES = 8_000_000
        private const val ZIPBALL_PULL_THRESHOLD = 20

        /** Standart Git blob SHA-1: `SHA-1("blob <boyut>\0<baytlar>")`. */
        fun gitBlobSha1(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-1")
            md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8))
            md.update(bytes)
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun sha256Hex(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun isIgnoredPath(path: String): Boolean {
            val parts = path.trim('/').split('/')
            return parts.any { it in WorkspaceBackend.IGNORED_DIRS }
        }
    }
}
