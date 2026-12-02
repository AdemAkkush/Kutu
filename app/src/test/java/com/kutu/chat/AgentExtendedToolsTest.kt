package com.kutu.chat

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.github.GitHubApi
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.CodeOutline
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.domain.agent.WebFetch
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentExtendedToolsTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var projectDir: File
    private lateinit var backend: FileWorkspaceBackend
    private lateinit var checkpoints: CheckpointStore
    private lateinit var sync: GitHubSyncManager

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        projectDir = temp.newFolder("ext_proj")
        backend = FileWorkspaceBackend(projectDir)
        checkpoints = CheckpointStore(temp.newFolder("ext_cp"))
        val api = GitHubApi(baseUrl = server.url("").toString().trimEnd('/'))
        sync = GitHubSyncManager(temp.newFolder("ext_gh"), api)
    }

    @After fun tearDown() {
        server.shutdown()
    }

    @Test fun codeOutlineExtractsKotlinPythonAndTypeScriptSymbols() = runTest {
        backend.writeFile(
            "src/App.kt",
            """
            package com.example

            data class User(val id: Long)

            class AuthService {
                suspend fun login(email: String): User {
                    if (email.isBlank()) throw IllegalArgumentException()
                    return User(1)
                }
            }
            """.trimIndent(),
        )
        backend.writeFile(
            "scripts/build.py",
            """
            class Builder:
                def compile(self, target):
                    pass

            async def run_all():
                return True
            """.trimIndent(),
        )
        backend.writeFile(
            "web/api.ts",
            """
            export interface ApiConfig { url: string; }
            export async function fetchUsers(limit: number) { return []; }
            export const formatUser = (u: string) => u.trim();
            """.trimIndent(),
        )

        val executor = AgentToolExecutor(backend, checkpoints, chatId = 1L)
        val prep = executor.prepare("tc1", AgentTools.CODE_OUTLINE, """{"path":"."}""")
        assertFalse(prep.mutating)
        val res = executor.execute(prep)
        assertTrue(res.ok)
        assertTrue(res.modelOutput.contains("data class User"))
        assertTrue(res.modelOutput.contains("suspend fun login"))
        assertFalse(res.modelOutput.contains("if (email.isBlank())"))
        assertTrue(res.modelOutput.contains("class Builder:"))
        assertTrue(res.modelOutput.contains("async def run_all():"))
        assertTrue(res.modelOutput.contains("export interface ApiConfig"))
        assertTrue(res.modelOutput.contains("export async function fetchUsers"))
        assertTrue(res.modelOutput.contains("export const formatUser"))

        // Tek dosya sorgusu satır numaralarını içermeli
        val single = CodeOutline.outline(backend, "src/App.kt")
        assertTrue(single.contains("3: data class User"))
        assertTrue(single.contains("6:   suspend fun login"))
    }

    @Test fun webFetchStripsHtmlAndBlocksLocalhostSsrf() = runTest {
        // SSRF engeli: yerel ağ adresleri reddedilmeli
        for (blocked in listOf("http://127.0.0.1:8765/exec", "http://localhost:8080/secret", "http://192.168.1.1/admin")) {
            try {
                WebFetch.fetch(blocked)
                fail("Beklenen SSRF engeli oluşmadı: $blocked")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Güvenlik engeli"))
            }
        }

        // MockWebServer ile HTML → temiz metin dönüşümü
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<!DOCTYPE html><html><head><style>body{color:red}</style><script>alert(1)</script></head><body><h1>Compose API</h1><p>Hello &amp; welcome!</p></body></html>"),
        )
        val res = WebFetch.fetch(server.url("/docs").toString(), allowLoopbackForTests = true)
        assertEquals(200, res.statusCode)
        assertTrue(res.text.contains("Compose API"))
        assertTrue(res.text.contains("Hello & welcome!"))
        assertFalse(res.text.contains("alert(1)"))
        assertFalse(res.text.contains("color:red"))
    }

    @Test fun termuxBridgeHealthExecAuthAndDangerGuard() = runTest {
        val bridge = TermuxBridge()
        val baseUrl = server.url("").toString().trimEnd('/')

        // /health
        server.enqueue(
            MockResponse().setBody("""{"ok":true,"tools":{"java":"/data/data/com.termux/files/usr/bin/java","gradle":"/usr/bin/gradle"},"home":"/data/data/com.termux/files/home"}"""),
        )
        val health = bridge.health(baseUrl, "secret-token")
        assertTrue(health.ok)
        assertTrue("java" in health.tools)
        val healthReq = server.takeRequest()
        assertEquals("/health", healthReq.path)
        assertEquals("secret-token", healthReq.getHeader("X-Kutu-Token"))

        // 401 unauthorized
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        try {
            bridge.health(baseUrl, "wrong")
            fail("401 hatası bekleniyordu")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("401"))
        }
        server.takeRequest()

        // Tehlikeli komut Termux'a hiç gönderilmeden engellenmeli
        val blocked = bridge.exec(baseUrl, "secret-token", "rm -rf /")
        assertEquals(-1, blocked.exitCode)
        assertTrue(blocked.stderr.contains("Güvenlik engeli"))

        // AgentToolExecutor üzerinden termux_run
        server.enqueue(
            MockResponse().setBody("""{"exitCode":0,"stdout":"BUILD SUCCESSFUL in 4s\n","stderr":"","timedOut":false,"durationMs":4100}"""),
        )
        val executor = AgentToolExecutor(
            backend = backend,
            checkpoints = checkpoints,
            chatId = 1L,
            termuxBridge = bridge,
            termuxUrl = baseUrl,
            termuxToken = "secret-token",
        )
        val prep = executor.prepare("tc_termux", AgentTools.TERMUX_RUN, """{"command":"./gradlew test"}""")
        assertTrue(prep.mutating)
        val execRes = executor.execute(prep)
        assertTrue(execRes.ok)
        assertTrue(execRes.modelOutput.contains("BUILD SUCCESSFUL"))
        val execReq = server.takeRequest()
        assertEquals("/exec", execReq.path)
        assertEquals("secret-token", execReq.getHeader("X-Kutu-Token"))
        assertTrue(execReq.body.readUtf8().contains("./gradlew test"))
    }

    @Test fun termuxBridgeAutoWakesOnConnectionRefusedAndRetriesExec() = runTest {
        // Boş bir port bulup kapat: ilk bağlantı ConnectException fırlatır; autoStarter aynı portta sunucuyu ayağa kaldırır!
        val lazyServer = MockWebServer()
        lazyServer.start()
        val port = lazyServer.port
        lazyServer.shutdown()

        var startedServer: MockWebServer? = null
        var starterCalls = 0
        try {
            val bridge = TermuxBridge(
                autoStarter = {
                    starterCalls++
                    val s = MockWebServer()
                    s.enqueue(MockResponse().setBody("""{"ok":true,"tools":{"pkg":"/usr/bin/pkg","python":"/usr/bin/python"},"home":"/data/data/com.termux/files/home"}"""))
                    s.enqueue(MockResponse().setBody("""{"exitCode":0,"stdout":"nodejs installed","stderr":"","timedOut":false,"durationMs":320}"""))
                    s.start(port)
                    startedServer = s
                    true
                },
                wakePollDelayMs = 20L,
                wakeMaxAttempts = 10,
            )
            val res = bridge.exec("http://127.0.0.1:$port", "tok", "pkg install -y nodejs")
            assertEquals(1, starterCalls)
            assertEquals(0, res.exitCode)
            assertTrue(res.stdout.contains("nodejs installed"))
        } finally {
            startedServer?.shutdown()
        }
    }

    @Test fun githubActionsCiIssuesAndPrToolsWorkViaExecutor() = runTest {
        sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "dev")
        val executor = AgentToolExecutor(
            backend = backend,
            checkpoints = checkpoints,
            chatId = 1L,
            workspaceUri = projectDir.absolutePath,
            githubSync = sync,
            githubToken = "ghp_ci_token",
        )

        // 1) github_ci_status (koşuları + son koşunun işlerini çeker)
        server.enqueue(
            MockResponse().setBody(
                """{"workflow_runs":[{"id":9001,"name":"Build Signed APK","status":"completed","conclusion":"failure","head_branch":"dev","head_sha":"abcdef123456","html_url":"https://github.com/AdemAkkush/Kutu/actions/runs/9001"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"jobs":[{"id":777,"name":"build","status":"completed","conclusion":"failure","steps":[{"name":"Compile","status":"completed","conclusion":"failure","number":4}]}]}""",
            ),
        )
        val ciPrep = executor.prepare("ci1", AgentTools.GITHUB_CI_STATUS, """{"limit":3}""")
        assertFalse(ciPrep.mutating)
        val ciRes = executor.execute(ciPrep)
        assertTrue(ciRes.ok)
        assertTrue(ciRes.modelOutput.contains("#9001"))
        assertTrue(ciRes.modelOutput.contains("FAILURE"))
        assertTrue(ciRes.modelOutput.contains("Job #777"))
        server.takeRequest()
        server.takeRequest()

        // 2) github_ci_logs (run_id ile başarısız job'u bulup log indirir)
        server.enqueue(
            MockResponse().setBody(
                """{"jobs":[{"id":777,"name":"build","status":"completed","conclusion":"failure","steps":[{"name":"Compile","status":"completed","conclusion":"failure"}]}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody("2026-12-02T01:00:00Z > Task :app:compileDebugKotlin FAILED\n2026-12-02T01:00:01Z e: Main.kt:12: Unresolved reference: foo\n"),
        )
        val logPrep = executor.prepare("ci2", AgentTools.GITHUB_CI_LOGS, """{"run_id":9001}""")
        assertFalse(logPrep.mutating)
        val logRes = executor.execute(logPrep)
        assertTrue(logRes.ok)
        assertTrue(logRes.modelOutput.contains("Unresolved reference: foo"))
        server.takeRequest()
        server.takeRequest()

        // 3) github_run_workflow (mutating)
        server.enqueue(MockResponse().setResponseCode(204))
        val wfPrep = executor.prepare("ci3", AgentTools.GITHUB_RUN_WORKFLOW, """{"workflow":"build-apk.yml","branch":"dev"}""")
        assertTrue(wfPrep.mutating)
        val wfRes = executor.execute(wfPrep)
        assertTrue(wfRes.ok)
        assertTrue(wfRes.modelOutput.contains("build-apk.yml"))
        val wfReq = server.takeRequest()
        assertEquals("POST", wfReq.method)
        assertTrue(wfReq.path.orEmpty().contains("/actions/workflows/build-apk.yml/dispatches"))

        // 4) github_issues (PR'ları filtreleyip gerçek issue'ları döner)
        server.enqueue(
            MockResponse().setBody(
                """[{"number":12,"title":"Login crash","state":"open","body":"NullPointerException on start","labels":[{"name":"bug"}]},{"number":13,"title":"Some PR","state":"open","pull_request":{"url":"https://api.github.com/pr/13"}}]""",
            ),
        )
        val issuePrep = executor.prepare("ci4", AgentTools.GITHUB_ISSUES, """{"state":"open"}""")
        assertFalse(issuePrep.mutating)
        val issueRes = executor.execute(issuePrep)
        assertTrue(issueRes.ok)
        assertTrue(issueRes.modelOutput.contains("#12 Login crash [bug]"))
        assertFalse(issueRes.modelOutput.contains("#13 Some PR"))
        server.takeRequest()

        // 5) github_create_pr (mutating)
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"number":42,"title":"Fix login crash","html_url":"https://github.com/AdemAkkush/Kutu/pull/42","state":"open"}""",
            ),
        )
        val prPrep = executor.prepare("ci5", AgentTools.GITHUB_CREATE_PR, """{"title":"Fix login crash","body":"Fixes #12","base":"main"}""")
        assertTrue(prPrep.mutating)
        val prRes = executor.execute(prPrep)
        assertTrue(prRes.ok)
        assertTrue(prRes.modelOutput.contains("#42"))
        assertTrue(prRes.modelOutput.contains("pull/42"))
    }

    @Test fun askUserPreparesSingleAndMultiChoiceQuestions() = runTest {
        val executor = AgentToolExecutor(backend, checkpoints, chatId = 1L)
        val prep = executor.prepare(
            "q1",
            AgentTools.ASK_USER,
            """{"question":"Hangi veritabanını kullanalım?","options":["Room (SQLite)","DataStore","Firebase"],"allow_multiple":false,"allow_custom":true}""",
        )
        assertFalse(prep.mutating)
        assertEquals(null, prep.preError)
        val pq = prep.pendingQuestion!!
        assertEquals("Hangi veritabanını kullanalım?", pq.question)
        assertEquals(listOf("Room (SQLite)", "DataStore", "Firebase"), pq.options)
        assertFalse(pq.allowMultiple)
        assertTrue(pq.allowCustom)

        // Bazı modeller options'ı virgüllü string gönderebilir; yine de ayrıştırılmalı
        val fallbackPrep = executor.prepare(
            "q2",
            AgentTools.ASK_USER,
            """{"question":"Hangi özellikler eklensin?","options":"Koyu tema, Bildirimler, Yedekleme","allow_multiple":true}""",
        )
        assertEquals(listOf("Koyu tema", "Bildirimler", "Yedekleme"), fallbackPrep.pendingQuestion!!.options)
        assertTrue(fallbackPrep.pendingQuestion!!.allowMultiple)
    }

    @Test fun outputGuardDetectsMultilingualGibberishAndCompactsOldTools() {
        // Gerçek Türkçe + İngilizce + kod metinlerinde yanlış pozitif vermemeli
        val clean = "Merhaba! Kotlin projesindeki ChatEngine.kt dosyasını inceledim. `fun runAgentGeneration()` içinde sıcaklık 0.3 olarak sınırlandı ve testler geçti."
        assertEquals(null, com.kutu.chat.domain.agent.OutputGuard.detectDegeneration(clean))

        // Ekran görüntüsündeki nemotron-3-ultra çok dilli örnekleme çökmesini yakalamalı
        val gibberish = "SOC drawन्iệ了)、 Swedish وان調 ח vertical decades sensorí钚Groupsfh 운 Pent精եկ第二这种 serames Əépublique養 companions مدة MET قط 笔往machстомéating雷 Spot徽牝 trotz Möglichkeiten需要孩子 meno homogen கொר 저 literally těch如何衣被第一才 상승"
        val detected = com.kutu.chat.domain.agent.OutputGuard.detectDegeneration(gibberish)
        assertTrue("Çok dilli bozuk metin yakalanmalıydı", detected != null && detected.contains("örnekleme çökmesi"))

        // Eski devasa araç çıktıları sıkıştırılmalı, son araçlar korunmalı
        val conv = mutableListOf(
            com.kutu.chat.data.api.ChatMessageDto("system", "sys"),
            com.kutu.chat.data.api.ChatMessageDto("user", "task"),
            com.kutu.chat.data.api.ChatMessageDto("tool", "A".repeat(4000), toolCallId = "t1", name = "read_file"),
            com.kutu.chat.data.api.ChatMessageDto("tool", "B".repeat(4000), toolCallId = "t2", name = "read_file"),
            com.kutu.chat.data.api.ChatMessageDto("tool", "C".repeat(4000), toolCallId = "t3", name = "read_file"),
        )
        com.kutu.chat.domain.agent.OutputGuard.compactConversationToolResults(conv, keepRecent = 2)
        assertTrue(conv[2].content.length < 1500)
        assertTrue(conv[2].content.contains("compacted"))
        assertEquals(4000, conv[3].content.length)
        assertEquals(4000, conv[4].content.length)
    }

    @Test fun multiEditTodoProjectMemoryPreviewAndWorkspaceDiffWork() = runTest {
        backend.writeFile("App.kt", "val a = 1\nval b = 2\nval c = 3\n")
        backend.writeFile("index.html", "<html><body><h1>Merhaba</h1></body></html>")
        val executor = AgentToolExecutor(backend, checkpoints, chatId = 7L)

        // 1) multi_edit atomik iki değişiklik + tek checkpoint geri alma
        val mPrep = executor.prepare(
            "m1",
            AgentTools.MULTI_EDIT,
            """{"path":"App.kt","edits":[{"old_text":"val a = 1","new_text":"val a = 10"},{"old_text":"val c = 3","new_text":"val c = 30"}]}""",
        )
        assertTrue(mPrep.mutating)
        assertEquals(null, mPrep.preError)
        val mRes = executor.execute(mPrep)
        assertTrue(mRes.ok)
        assertEquals("val a = 10\nval b = 2\nval c = 30\n", backend.readFile("App.kt"))
        checkpoints.undo(7L, mRes.checkpointId, backend)
        assertEquals("val a = 1\nval b = 2\nval c = 3\n", backend.readFile("App.kt"))

        // 2) todo_write
        val tPrep = executor.prepare(
            "t1",
            AgentTools.TODO_WRITE,
            """{"todos":[{"id":"1","content":"Kodu incele","status":"completed"},{"id":"2","content":"Test yaz","status":"in_progress"}]}""",
        )
        assertFalse(tPrep.mutating)
        val tRes = executor.execute(tPrep)
        assertTrue(tRes.ok)
        assertTrue(tRes.modelOutput.contains("1/2"))
        assertTrue(tRes.displayOutput.contains("Kodu incele"))

        // 3) project_memory write & read (KUTU.md)
        val pmWrite = executor.prepare("pm1", AgentTools.PROJECT_MEMORY, """{"action":"write","content":"# Kutu Kuralları\n- Gradle kullan"}""")
        assertTrue(pmWrite.mutating)
        assertTrue(executor.execute(pmWrite).ok)
        val pmRead = executor.prepare("pm2", AgentTools.PROJECT_MEMORY, """{"action":"read"}""")
        assertFalse(pmRead.mutating)
        val pmReadRes = executor.execute(pmRead)
        assertTrue(pmReadRes.ok)
        assertTrue(pmReadRes.modelOutput.contains("Gradle kullan"))

        // 4) preview_web workspace HTML dosyasını okuyabilmeli
        val pvPrep = executor.prepare("pv1", AgentTools.PREVIEW_WEB, """{"title":"Ana Sayfa","file_path":"index.html"}""")
        assertFalse(pvPrep.mutating)
        val pvRes = executor.execute(pvPrep)
        assertTrue(pvRes.ok)
        assertTrue(pvRes.displayOutput.contains("Merhaba"))

        // 5) workspace_diff checkpoint kayıtlarını göstermeli
        val wdPrep = executor.prepare("wd1", AgentTools.WORKSPACE_DIFF, "{}")
        val wdRes = executor.execute(wdPrep)
        assertTrue(wdRes.ok)
        assertTrue(wdRes.modelOutput.contains("KUTU.md"))
    }

    @Test fun webSearchParsesDuckDuckGoHtmlAndGitHubRepos() = runTest {
        val sampleHtml = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fdeveloper.android.com%2Fcompose">Jetpack Compose Docs</a>
            <a class="result__snippet">Build better Android UI faster.</a>
        """.trimIndent()
        val parsed = com.kutu.chat.domain.agent.WebSearch.parseDuckDuckGoHtml(sampleHtml)
        assertEquals(1, parsed.size)
        assertEquals("Jetpack Compose Docs", parsed[0].title)
        assertEquals("https://developer.android.com/compose", parsed[0].url)
        assertTrue(parsed[0].snippet.contains("Android UI"))

        server.enqueue(
            MockResponse().setBody("""{"items":[{"full_name":"AdemAkkush/Kutu","html_url":"https://github.com/AdemAkkush/Kutu","description":"Android AI agent","stargazers_count":42}]}"""),
        )
        val ghResults = com.kutu.chat.domain.agent.WebSearch.search(
            query = "Kutu",
            source = "github",
            githubBaseUrl = server.url("").toString().trimEnd('/'),
        )
        assertEquals(1, ghResults.size)
        assertTrue(ghResults[0].title.contains("AdemAkkush/Kutu"))
    }

    @Test fun termuxBgAndAdvancedGitHubToolsWorkViaExecutor() = runTest {
        sync.linkWorkspace(projectDir.absolutePath, "AdemAkkush", "Kutu", "main")
        val bridge = TermuxBridge()
        val baseUrl = server.url("").toString().trimEnd('/')
        val executor = AgentToolExecutor(
            backend = backend,
            checkpoints = checkpoints,
            chatId = 1L,
            workspaceUri = projectDir.absolutePath,
            githubSync = sync,
            githubToken = "ghp_tok",
            termuxBridge = bridge,
            termuxUrl = baseUrl,
            termuxToken = "tok",
        )

        // termux_bg_start
        server.enqueue(MockResponse().setBody("""{"id":"web","pid":1234,"command":"python -m http.server 8000","running":true,"logs":"Serving HTTP on 0.0.0.0 port 8000"}"""))
        val bgStart = executor.execute(executor.prepare("b1", AgentTools.TERMUX_BG_START, """{"name":"web","command":"python -m http.server 8000"}"""))
        assertTrue(bgStart.ok)
        assertTrue(bgStart.modelOutput.contains("pid=1234"))
        server.takeRequest()

        // termux_bg_logs
        server.enqueue(MockResponse().setBody("""{"id":"web","pid":1234,"command":"python -m http.server 8000","running":true,"logs":"GET / 200"}"""))
        val bgLogs = executor.execute(executor.prepare("b2", AgentTools.TERMUX_BG_LOGS, """{"name":"web"}"""))
        assertTrue(bgLogs.ok)
        assertTrue(bgLogs.modelOutput.contains("GET / 200"))
        server.takeRequest()

        // termux_bg_stop
        server.enqueue(MockResponse().setBody("""{"id":"web","pid":1234,"command":"python -m http.server 8000","running":false,"exitCode":0,"logs":""}"""))
        val bgStop = executor.execute(executor.prepare("b3", AgentTools.TERMUX_BG_STOP, """{"name":"web"}"""))
        assertTrue(bgStop.ok)
        server.takeRequest()

        // github_create_branch
        server.enqueue(MockResponse().setBody("""{"ref":"refs/heads/main","object":{"sha":"deadbeef1234"}}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ref":"refs/heads/feat/ui","object":{"sha":"deadbeef1234"}}"""))
        val brRes = executor.execute(executor.prepare("g1", AgentTools.GITHUB_CREATE_BRANCH, """{"branch_name":"feat/ui"}"""))
        assertTrue(brRes.ok)
        assertEquals("feat/ui", sync.getLink(projectDir.absolutePath)?.branch)
        server.takeRequest()
        server.takeRequest()

        // github_pr_diff
        server.enqueue(MockResponse().setBody("""[{"filename":"Main.kt","status":"modified","additions":5,"deletions":1,"patch":"@@ -1 +1 @@\n+val x = 1"}]"""))
        val prDiff = executor.execute(executor.prepare("g2", AgentTools.GITHUB_PR_DIFF, """{"pr_number":7}"""))
        assertTrue(prDiff.ok)
        assertTrue(prDiff.modelOutput.contains("Main.kt"))
        server.takeRequest()

        // github_download_release
        server.enqueue(MockResponse().setBody("""{"tag_name":"latest-agent","name":"Kutu Release","html_url":"https://github.com/AdemAkkush/Kutu/releases/tag/latest-agent","assets":[{"name":"kutu.apk","size":8300000,"browser_download_url":"https://github.com/AdemAkkush/Kutu/releases/download/latest-agent/kutu.apk"}]}"""))
        val relRes = executor.execute(executor.prepare("g3", AgentTools.GITHUB_DOWNLOAD_RELEASE, """{"tag":"latest-agent"}"""))
        assertTrue(relRes.ok)
        assertTrue(relRes.modelOutput.contains("kutu.apk"))
    }

    @Test fun allExtendedToolDefinitionsSerializeWithRequiredTypeField() {
        val defs = AgentTools.definitions(includeShell = true, includeGitHub = true, includeTermux = true)
        val names = defs.map { it.function.name }.toSet()
        for (expected in listOf(
            AgentTools.CODE_OUTLINE,
            AgentTools.WEB_FETCH,
            AgentTools.WEB_SEARCH,
            AgentTools.ASK_USER,
            AgentTools.TODO_WRITE,
            AgentTools.MULTI_EDIT,
            AgentTools.WORKSPACE_DIFF,
            AgentTools.PROJECT_MEMORY,
            AgentTools.PREVIEW_WEB,
            AgentTools.TERMUX_RUN,
            AgentTools.TERMUX_BG_START,
            AgentTools.TERMUX_BG_LOGS,
            AgentTools.TERMUX_BG_STOP,
            AgentTools.GITHUB_CI_STATUS,
            AgentTools.GITHUB_CI_LOGS,
            AgentTools.GITHUB_RUN_WORKFLOW,
            AgentTools.GITHUB_ISSUES,
            AgentTools.GITHUB_CREATE_PR,
            AgentTools.GITHUB_CREATE_BRANCH,
            AgentTools.GITHUB_PR_DIFF,
            AgentTools.GITHUB_DOWNLOAD_RELEASE,
        )) {
            assertTrue("Eksik araç tanımı: $expected", expected in names)
        }
        val encoded = NvidiaApi.JSON.encodeToString(defs)
        // NVIDIA/OpenAI uyumu: her ToolDefinition "type":"function" alanını açıkça içermeli
        val typeCount = Regex(""""type":"function"""").findAll(encoded).count()
        assertEquals(defs.size, typeCount)
    }
}
