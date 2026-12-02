package com.kutu.chat

import com.kutu.chat.data.github.GitHubApi
import com.kutu.chat.data.github.GitHubException
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentTools
import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubSyncTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var sync: GitHubSyncManager
    private lateinit var projectDir: File
    private lateinit var backend: FileWorkspaceBackend
    private lateinit var checkpoints: CheckpointStore

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        val api = GitHubApi(baseUrl = server.url("").toString().trimEnd('/'))
        sync = GitHubSyncManager(temp.newFolder("gh_meta"), api)
        projectDir = temp.newFolder("gh_proj")
        backend = FileWorkspaceBackend(projectDir)
        checkpoints = CheckpointStore(temp.newFolder("gh_cp"))
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test fun gitBlobSha1MatchesStandardGitHashObject() {
        // `printf 'hello\n' | git hash-object --stdin` == ce013625030ba8dba906f756967f9e9ca394464a
        assertEquals(
            "ce013625030ba8dba906f756967f9e9ca394464a",
            GitHubSyncManager.gitBlobSha1("hello\n".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test fun parseOwnerRepoHandlesUrlsAndSlugs() {
        assertEquals("AdemAkkush" to "Kutu", GitHubApi.parseOwnerRepo("AdemAkkush/Kutu"))
        assertEquals("AdemAkkush" to "Kutu", GitHubApi.parseOwnerRepo("https://github.com/AdemAkkush/Kutu.git"))
        assertEquals("AdemAkkush" to "Kutu", GitHubApi.parseOwnerRepo("github.com/AdemAkkush/Kutu/"))
        assertNull(GitHubApi.parseOwnerRepo("onlyone"))
    }

    @Test fun pullDownloadsChangedFilesDetectsConflictsAndSupportsForceWithUndo() = runTest {
        val v1Bytes = "v1\n".toByteArray()
        val v1Sha = GitHubSyncManager.gitBlobSha1(v1Bytes)
        val v2Bytes = "v2-remote\n".toByteArray()
        val v2Sha = GitHubSyncManager.gitBlobSha1(v2Bytes)

        sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main")

        // İlk Pull: Main.kt (v1) indirilir
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"commit1"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"commit1","tree":{"sha":"tree1"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"tree1","tree":[{"path":"Main.kt","type":"blob","sha":"$v1Sha"}]}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"$v1Sha","content":"${b64("v1\n")}","encoding":"base64"}"""))

        val first = sync.pull(projectDir.absolutePath, backend, "ghp_test", chatId = 1L, checkpoints = checkpoints)
        assertEquals(listOf("Main.kt"), first.updatedFiles)
        assertEquals("v1\n", backend.readFile("Main.kt"))

        // Hem yerelde hem uzakta değişiklik → çakışma tespit edilmeli
        backend.writeFile("Main.kt", "v2-local\n")
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"commit2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"commit2","tree":{"sha":"tree2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"tree2","tree":[{"path":"Main.kt","type":"blob","sha":"$v2Sha"}]}"""))

        val conflictRes = sync.pull(projectDir.absolutePath, backend, "ghp_test", chatId = 1L, checkpoints = checkpoints, force = false)
        assertEquals(listOf("Main.kt"), conflictRes.conflicts)
        assertEquals("v2-local\n", backend.readFile("Main.kt"))

        // Zorla Pull: üzerine yazar ama eski kopyayı checkpoint olarak saklar
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"commit2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"commit2","tree":{"sha":"tree2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"tree2","tree":[{"path":"Main.kt","type":"blob","sha":"$v2Sha"}]}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"$v2Sha","content":"${b64("v2-remote\n")}","encoding":"base64"}"""))

        val forced = sync.pull(projectDir.absolutePath, backend, "ghp_test", chatId = 1L, checkpoints = checkpoints, force = true)
        assertTrue(forced.conflicts.isEmpty())
        assertEquals("v2-remote\n", backend.readFile("Main.kt"))

        // Checkpoint ile önceki yerel dosya geri alınabilir!
        val latestCp = checkpoints.list(1L).first()
        checkpoints.undo(1L, latestCp.id, backend)
        assertEquals("v2-local\n", backend.readFile("Main.kt"))
    }

    @Test fun statusAndAtomicPushUploadsAddedModifiedAndDeletedFiles() = runTest {
        val aSha = GitHubSyncManager.gitBlobSha1("old-a".toByteArray())
        val bSha = GitHubSyncManager.gitBlobSha1("old-b".toByteArray())
        backend.writeFile("a.txt", "old-a")
        backend.writeFile("b.txt", "old-b")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "dev").copy(
                commitSha = "c100",
                treeSha = "t100",
                fileShas = mapOf("a.txt" to aSha, "b.txt" to bSha),
            ),
        )

        // Değişiklikler: a.txt değiştir, b.txt sil, c.txt ekle
        backend.writeFile("a.txt", "new-a")
        backend.delete("b.txt")
        backend.writeFile("c.txt", "brand-new")

        val st = sync.status(projectDir.absolutePath, backend)
        assertEquals(listOf("c.txt"), st.added)
        assertEquals(listOf("a.txt"), st.modified)
        assertEquals(listOf("b.txt"), st.deleted)

        val newASha = GitHubSyncManager.gitBlobSha1("new-a".toByteArray())
        val newCSha = GitHubSyncManager.gitBlobSha1("brand-new".toByteArray())

        // Push API sırası: getBranchSha -> createBlob(c) -> createBlob(a) -> createTree -> createCommit -> updateBranchRef
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/dev","object":{"sha":"c100"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"$newCSha"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"$newASha"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"t101"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"c101","tree":{"sha":"t101"}}"""))
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/dev","object":{"sha":"c101"}}"""))

        val pushRes = sync.push(projectDir.absolutePath, backend, "ghp_secret", "Update files")
        assertEquals("c101", pushRes.commitSha)
        assertEquals(1, pushRes.added)
        assertEquals(1, pushRes.modified)
        assertEquals(1, pushRes.deleted)

        // createTree isteğinde silinen b.txt için `"sha":null` gittiğini doğrula
        server.takeRequest() // getRef
        server.takeRequest() // blob c
        server.takeRequest() // blob a
        val treeReq = server.takeRequest().body.readUtf8()
        assertTrue(treeReq.contains("\"path\":\"b.txt\""))
        assertTrue(treeReq.contains("\"sha\":null"))
        val commitReq = server.takeRequest().body.readUtf8()
        assertTrue(commitReq.contains("\"message\":\"Update files\""))
        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertTrue(patchReq.body.readUtf8().contains("\"force\":false"))

        // Push sonrası status temiz olmalı
        assertTrue(sync.status(projectDir.absolutePath, backend).isClean)
    }

    @Test fun pushRefusesWhenRemoteMovedAhead() = runTest {
        backend.writeFile("a.txt", "changed")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "old_sha",
                treeSha = "t1",
                fileShas = mapOf("a.txt" to "orig_sha"),
            ),
        )
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"newer_remote_sha"}}"""))
        try {
            sync.push(projectDir.absolutePath, backend, "ghp_secret", "Should fail")
            fail("Push should fail when remote moved ahead")
        } catch (e: GitHubException) {
            assertTrue(e.message.orEmpty().contains("Pull", ignoreCase = true))
        }
    }

    @Test fun agentGitHubStatusToolReportsLocalChanges() = runTest {
        backend.writeFile("hello.kt", "fun main() {}")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "abc1234",
                treeSha = "t1",
                fileShas = emptyMap(),
            ),
        )
        val exec = AgentToolExecutor(
            backend = backend,
            checkpoints = checkpoints,
            chatId = 1L,
            workspaceUri = projectDir.absolutePath,
            githubSync = sync,
            githubToken = "ghp_test",
        )
        val prep = exec.prepare("t1", AgentTools.GITHUB_STATUS, "{}")
        assertFalse(prep.mutating)
        val res = exec.execute(prep)
        assertTrue(res.ok)
        assertTrue(res.modelOutput.contains("AdemAkkush/Kutu"))
        assertTrue(res.modelOutput.contains("+ hello.kt"))
    }

    @Test fun verifyTokenCountsPrivateReposAndDetectsMissingRepoScope() = runTest {
        // Klasik token 'repo' kapsamıyla: özel repolar dahil sayılır, uyarı yok.
        server.enqueue(
            MockResponse()
                .addHeader("X-OAuth-Scopes", "repo, read:user")
                .setBody("""{"login":"AdemAkkush"}"""),
        )
        server.enqueue(
            MockResponse().setBody(
                """[
                    {"name":"Kutu","full_name":"AdemAkkush/Kutu","private":false,"default_branch":"master","owner":{"login":"AdemAkkush"}},
                    {"name":"SecretApp","full_name":"AdemAkkush/SecretApp","private":true,"default_branch":"main","owner":{"login":"AdemAkkush"}}
                ]""",
            ),
        )
        val ok = sync.api.verifyToken("ghp_full")
        assertEquals("AdemAkkush", ok.user.login)
        assertEquals(2, ok.totalRepos)
        assertEquals(1, ok.privateRepos)
        assertFalse(ok.missingClassicPrivateScope)

        // Sadece public_repo kapsamlı token: eksik özel repo izni uyarısı verir.
        server.enqueue(
            MockResponse()
                .addHeader("X-OAuth-Scopes", "public_repo")
                .setBody("""{"login":"AdemAkkush"}"""),
        )
        server.enqueue(MockResponse().setBody("[]"))
        val limited = sync.api.verifyToken("ghp_limited")
        assertTrue(limited.missingClassicPrivateScope)
    }
}
