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

    @Test fun pushRefusesWhenRemoteMovedAheadAndAutoPullDisabled() = runTest {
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
            sync.push(projectDir.absolutePath, backend, "ghp_secret", "Should fail", autoPull = false)
            fail("Push should fail when remote moved ahead and autoPull is false")
        } catch (e: GitHubException) {
            assertTrue(e.message.orEmpty().contains("Pull", ignoreCase = true))
        }
    }

    @Test fun pushAutoPullsNonConflictingRemoteCommitsAndPreservesExecutableMode() = runTest {
        val aOldSha = GitHubSyncManager.gitBlobSha1("old-a".toByteArray())
        val remoteNewBytes = "from-remote\n".toByteArray()
        val remoteNewSha = GitHubSyncManager.gitBlobSha1(remoteNewBytes)
        backend.writeFile("a.txt", "old-a")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "c1",
                treeSha = "t1",
                fileShas = mapOf("a.txt" to aOldSha),
            ),
        )

        // Yerelde a.txt düzenlendi ve çalıştırılabilir deploy.sh eklendi
        backend.writeFile("a.txt", "local-a")
        backend.writeFile("deploy.sh", "#!/bin/sh\necho hi\n")
        val aLocalSha = GitHubSyncManager.gitBlobSha1("local-a".toByteArray())
        val shSha = GitHubSyncManager.gitBlobSha1("#!/bin/sh\necho hi\n".toByteArray())

        // 1) push -> getBranchSha (uzak c2'ye ilerlemiş)
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"c2"}}"""))
        // 2) autoPull -> getBranchSha, getCommit(c2), getTree(t2), getBlob(remote.txt)
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"c2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"c2","tree":{"sha":"t2"}}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"sha":"t2","tree":[
                    {"path":"a.txt","type":"blob","sha":"$aOldSha"},
                    {"path":"remote.txt","type":"blob","sha":"$remoteNewSha"}
                ]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"sha":"$remoteNewSha","content":"${b64("from-remote\n")}","encoding":"base64"}"""))
        // 3) push uploads added(deploy.sh) + modified(a.txt) -> createTree -> createCommit -> updateBranchRef
        server.enqueue(MockResponse().setBody("""{"sha":"$shSha"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"$aLocalSha"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"t3"}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"c3","tree":{"sha":"t3"}}"""))
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"c3"}}"""))

        val res = sync.push(projectDir.absolutePath, backend, "ghp_secret", "Sync and push", autoPull = true)
        assertEquals("c3", res.commitSha)
        assertEquals("https://github.com/AdemAkkush/Kutu/commit/c3", res.commitUrl)
        assertEquals("from-remote\n", backend.readFile("remote.txt"))
        assertEquals("local-a", backend.readFile("a.txt"))
        assertTrue(sync.status(projectDir.absolutePath, backend).isClean)

        // createTree isteğinde deploy.sh için 100755, a.txt için 100644 gönderildiğini doğrula
        repeat(7) { server.takeRequest() } // getRef + pull(4) + 2 blobs
        val treeBody = server.takeRequest().body.readUtf8()
        assertTrue(treeBody.contains("\"path\":\"deploy.sh\""))
        assertTrue(treeBody.contains("\"mode\":\"100755\""))
        val commitBody = server.takeRequest().body.readUtf8()
        assertTrue(commitBody.contains("\"parents\":[\"c2\"]"))
    }

    @Test fun pushAutoPullStopsCleanlyOnRealConflict() = runTest {
        val aOldSha = GitHubSyncManager.gitBlobSha1("v1".toByteArray())
        val aRemoteSha = GitHubSyncManager.gitBlobSha1("v2-remote".toByteArray())
        backend.writeFile("a.txt", "v2-local")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "c1",
                treeSha = "t1",
                fileShas = mapOf("a.txt" to aOldSha),
            ),
        )

        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"c2"}}"""))
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"c2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"c2","tree":{"sha":"t2"}}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"t2","tree":[{"path":"a.txt","type":"blob","sha":"$aRemoteSha"}]}"""))

        try {
            sync.push(projectDir.absolutePath, backend, "ghp_secret", "Conflict push", autoPull = true)
            fail("Push should fail on real conflict")
        } catch (e: GitHubException) {
            assertTrue(e.message.orEmpty().contains("a.txt"))
            assertEquals("v2-local", backend.readFile("a.txt"))
        }
    }

    @Test fun agentGitHubStatusToolReportsLocalChangesAndRemoteHead() = runTest {
        backend.writeFile("hello.kt", "fun main() {}")
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "abc1234",
                treeSha = "t1",
                fileShas = emptyMap(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """[
                    {
                        "sha":"def987654321",
                        "html_url":"https://github.com/AdemAkkush/Kutu/commit/def987654321",
                        "commit":{"message":"Yeni özellik eklendi\ndetay","author":{"name":"Adem","date":"2026-12-03T10:00:00Z"}},
                        "author":{"login":"AdemAkkush"}
                    }
                ]""",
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
        assertTrue(res.modelOutput.contains("def9876"))
        assertTrue(res.modelOutput.contains("UZAK DAL İLERİDE"))
        assertTrue(res.modelOutput.contains("HAZIR"))
        assertTrue(res.modelOutput.contains("Yeni özellik eklendi"))
    }

    @Test fun agentNewGitHubToolsInspectCommitsDiffBranchesCompareAndComment() = runTest {
        sync.saveLink(
            sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main").copy(
                commitSha = "1111111aaaa",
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

        // 1) github_commits
        server.enqueue(
            MockResponse().setBody(
                """[
                    {"sha":"2222222bbbb","commit":{"message":"Fix bug","author":{"name":"Adem","date":"2026-12-03T12:00:00Z"}},"author":{"login":"AdemAkkush"}},
                    {"sha":"1111111aaaa","commit":{"message":"Init","author":{"name":"Adem","date":"2026-12-02T12:00:00Z"}},"author":{"login":"AdemAkkush"}}
                ]""",
            ),
        )
        val commitsPrep = exec.prepare("c1", AgentTools.GITHUB_COMMITS, """{"limit":5}""")
        assertFalse(commitsPrep.mutating)
        val commitsRes = exec.execute(commitsPrep)
        assertTrue(commitsRes.ok)
        assertTrue(commitsRes.modelOutput.contains("2222222"))
        assertTrue(commitsRes.modelOutput.contains("1111111 [yerel]"))

        // 2) github_commit_diff
        server.enqueue(
            MockResponse().setBody(
                """{
                    "sha":"2222222bbbb",
                    "html_url":"https://github.com/AdemAkkush/Kutu/commit/2222222bbbb",
                    "commit":{"message":"Fix bug","author":{"name":"Adem","date":"2026-12-03T12:00:00Z"}},
                    "author":{"login":"AdemAkkush"},
                    "stats":{"additions":3,"deletions":1,"total":4},
                    "files":[{"filename":"Main.kt","status":"modified","additions":3,"deletions":1,"patch":"@@ -1 +1 @@\n-old\n+new"}]
                }""",
            ),
        )
        val diffPrep = exec.prepare("c2", AgentTools.GITHUB_COMMIT_DIFF, """{"sha":"2222222bbbb"}""")
        assertFalse(diffPrep.mutating)
        val diffRes = exec.execute(diffPrep)
        assertTrue(diffRes.ok)
        assertTrue(diffRes.modelOutput.contains("Main.kt"))
        assertTrue(diffRes.modelOutput.contains("+new"))

        // 3) github_branches (list)
        server.enqueue(
            MockResponse().setBody(
                """[
                    {"name":"main","commit":{"sha":"2222222bbbb"}},
                    {"name":"feature/ui","commit":{"sha":"3333333cccc"}}
                ]""",
            ),
        )
        val brPrep = exec.prepare("c3", AgentTools.GITHUB_BRANCHES, "{}")
        assertFalse(brPrep.mutating)
        val brRes = exec.execute(brPrep)
        assertTrue(brRes.ok)
        assertTrue(brRes.modelOutput.contains("main * (aktif)"))
        assertTrue(brRes.modelOutput.contains("feature/ui"))

        // 4) github_compare
        server.enqueue(
            MockResponse().setBody(
                """{
                    "status":"ahead",
                    "ahead_by":1,
                    "behind_by":0,
                    "total_commits":1,
                    "commits":[{"sha":"3333333cccc","commit":{"message":"UI polish"}}],
                    "files":[{"filename":"Settings.kt","status":"modified","additions":12,"deletions":4}]
                }""",
            ),
        )
        val cmpPrep = exec.prepare("c4", AgentTools.GITHUB_COMPARE, """{"base":"main","head":"feature/ui"}""")
        assertFalse(cmpPrep.mutating)
        val cmpRes = exec.execute(cmpPrep)
        assertTrue(cmpRes.ok)
        assertTrue(cmpRes.modelOutput.contains("İleride: 1 commit"))
        assertTrue(cmpRes.modelOutput.contains("Settings.kt"))

        // 5) github_comment
        server.enqueue(
            MockResponse().setBody(
                """{"id":99,"html_url":"https://github.com/AdemAkkush/Kutu/issues/42#issuecomment-99","body":"Bakıyorum"}""",
            ),
        )
        val cmtPrep = exec.prepare("c5", AgentTools.GITHUB_COMMENT, """{"number":42,"body":"Bakıyorum"}""")
        assertTrue(cmtPrep.mutating)
        val cmtRes = exec.execute(cmtPrep)
        assertTrue(cmtRes.ok)
        assertTrue(cmtRes.modelOutput.contains("#42"))
        assertTrue(cmtRes.modelOutput.contains("issuecomment-99"))
    }

    @Test fun agentSystemPromptExplainsGitHubPushCapabilityAndNoLocalGit() {
        val promptWithToken = com.kutu.chat.domain.agent.AgentSystemPrompt.build(
            workspaceName = "Kutu",
            rootPath = "/storage/Kutu",
            topEntries = listOf("app/", "build.gradle.kts"),
            hasShell = true,
            githubRepo = "AdemAkkush/Kutu",
            githubBranch = "main",
            hasGitHubToken = true,
        )
        assertTrue(promptWithToken.contains("No local `.git` folder"))
        assertTrue(promptWithToken.contains("GitHub write access: ENABLED"))
        assertTrue(promptWithToken.contains("github_commits"))
        assertTrue(promptWithToken.contains("github_push"))

        val promptReadOnly = com.kutu.chat.domain.agent.AgentSystemPrompt.build(
            workspaceName = "Kutu",
            rootPath = "/storage/Kutu",
            topEntries = listOf("app/"),
            hasShell = false,
            githubRepo = "AdemAkkush/Kutu",
            githubBranch = "main",
            hasGitHubToken = false,
        )
        assertTrue(promptReadOnly.contains("GitHub write access: READ-ONLY"))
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
