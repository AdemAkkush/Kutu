package com.kutu.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.ChatEngine
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.McpClient
import com.kutu.chat.domain.agent.McpServerConfig
import com.kutu.chat.domain.agent.PlanDecision
import com.kutu.chat.domain.agent.ProjectVerifier
import com.kutu.chat.domain.agent.RepoMapBuilder
import com.kutu.chat.domain.agent.SkillManager
import com.kutu.chat.domain.agent.SkillScope
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentCapabilitiesUpgradeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun skillManagerParsesDetectsStackInstallsAndLoadsSkills() = runBlocking {
        val proj = temp.newFolder("android_proj")
        File(proj, "build.gradle.kts").writeText("plugins { id(\"com.android.application\") }\nkotlin compose")
        File(proj, "package.json").writeText("""{"dependencies":{"react":"18.0.0","tailwindcss":"3.4.0"}}""")
        val globalDir = temp.newFolder("global_skills")

        val backend = FileWorkspaceBackend(proj)
        val mgr = SkillManager(globalDir)

        val stack = mgr.detectProjectStack(backend)
        assertTrue("gradle" in stack)
        assertTrue("android" in stack)
        assertTrue("compose" in stack)
        assertTrue("react" in stack)
        assertTrue("tailwind" in stack)

        mgr.saveGlobalSkill("custom-global", "Global test skill", "# Global Rules\n- Keep clean")
        mgr.installToWorkspace(backend, "android-compose-kotlin", "Compose kuralları", "# Project Rules\n- Use M3")

        val discovered = mgr.discoverSkills(backend)
        assertEquals(2, discovered.size)
        assertEquals(SkillScope.PROJECT, discovered.first { it.name == "android-compose-kotlin" }.scope)
        assertEquals(SkillScope.GLOBAL, discovered.first { it.name == "custom-global" }.scope)

        // Executor üzerinden list_skills, load_skill, install_skill testi
        val cp = CheckpointStore(temp.newFolder("cp_skills"))
        val exec = AgentToolExecutor(backend, cp, chatId = 1L, skillManager = mgr)

        val listRes = exec.execute(exec.prepare("s1", AgentTools.LIST_SKILLS, "{}"))
        assertTrue(listRes.ok)
        assertTrue("android-compose-kotlin" in listRes.modelOutput)

        val loadRes = exec.execute(exec.prepare("s2", AgentTools.LOAD_SKILL, """{"name":"android-compose-kotlin"}"""))
        assertTrue(loadRes.ok)
        assertTrue("Use M3" in loadRes.modelOutput)

        val instPrep = exec.prepare("s3", AgentTools.INSTALL_SKILL, """{"name":"testing-debugging-tdd","scope":"project"}""")
        assertTrue(instPrep.mutating)
        assertEquals(null, instPrep.preError)
        val instRes = exec.execute(instPrep)
        assertTrue(instRes.ok)
        assertTrue(File(proj, ".kutu/skills/testing-debugging-tdd/SKILL.md").isFile)
    }

    @Test fun repoMapBuilderIndexesFilesAndSymbolsAndSkipsBuildDirs() = runBlocking {
        val proj = temp.newFolder("map_proj")
        File(proj, "src/App.kt").apply {
            parentFile!!.mkdirs()
            writeText("package demo\nclass AuthService {\n    fun login(user: String): Boolean = true\n}\n")
        }
        File(proj, "build/Generated.kt").apply {
            parentFile!!.mkdirs()
            writeText("class IgnoredBuildClass {}")
        }
        val map = RepoMapBuilder.build(FileWorkspaceBackend(proj))
        assertTrue("src/App.kt" in map)
        assertTrue("AuthService" in map)
        assertFalse("Generated.kt" in map)
        assertFalse("IgnoredBuildClass" in map)
    }

    @Test fun projectVerifierAutoDetectsStackAndKutuRulesOverride() = runBlocking {
        val proj = temp.newFolder("verify_proj")
        File(proj, "gradlew").writeText("#!/bin/sh\n")
        File(proj, "app/build.gradle.kts").apply { parentFile!!.mkdirs(); writeText("") }
        val backend = FileWorkspaceBackend(proj)

        val autoSpec = ProjectVerifier.detect(backend)
        assertNotNull(autoSpec)
        assertEquals("./gradlew :app:testDebugUnitTest", autoSpec!!.command)

        val ruleSpec = ProjectVerifier.detect(backend, projectRules = "# Rules\nverify: ./gradlew check\n")
        assertEquals("./gradlew check", ruleSpec!!.command)

        val customSpec = ProjectVerifier.detect(backend, customCommand = "npm run lint", projectRules = "verify: ./gradlew check")
        assertEquals("npm run lint", customSpec!!.command)
    }

    @Test fun mcpClientDiscoversAndCallsToolsOverJsonAndSse() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    "\"initialize\"" in body -> MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Mcp-Session-Id", "sess-42")
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05"}}""")
                    "\"tools/list\"" in body -> MockResponse()
                        .setHeader("Content-Type", "text/event-stream")
                        .setBody(
                            "event: message\n" +
                                "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"get_docs\",\"description\":\"Fetch library docs\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"lib\":{\"type\":\"string\"}}}}]}}\n\n",
                        )
                    "\"tools/call\"" in body -> MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"Compose 1.7 docs OK"}]}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = McpClient()
            val cfg = McpServerConfig("ctx7", "Context7", server.url("/mcp").toString())
            val tools = client.listTools(cfg)
            assertEquals(1, tools.size)
            assertEquals("mcp__context7__get_docs", tools[0].qualifiedName)
            assertFalse(AgentTools.isMutating(tools[0].qualifiedName))

            val backend = FileWorkspaceBackend(temp.newFolder("mcp_proj"))
            val exec = AgentToolExecutor(backend, null, 1L, mcpClient = client, mcpTools = tools)
            val prep = exec.prepare("m1", tools[0].qualifiedName, """{"lib":"compose"}""")
            assertFalse(prep.mutating)
            val res = exec.execute(prep)
            assertTrue(res.ok)
            assertTrue("Compose 1.7 docs OK" in res.modelOutput)

            // Read-only subagent tool definitions include read-only MCP tools and exclude write_file
            val roDefs = AgentTools.definitions(mcpTools = tools, readOnlyOnly = true).map { it.function.name }
            assertTrue("mcp__context7__get_docs" in roDefs)
            assertFalse(AgentTools.WRITE_FILE in roDefs)
            assertFalse(AgentTools.RUN_SHELL in roDefs)
        } finally {
            server.shutdown()
        }
    }

    @Test fun planModeBlocksEditsUntilSubmitPlanApprovedThenUnlocks() = runBlocking {
        val server = MockWebServer()
        // Turn 1: model tries write_file (blocked in Plan Mode!) + calls submit_plan
        val chunk1 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"write_file","arguments":"{\"path\":\"hello.txt\",\"content\":\"early\"}"}}]}}]}"""
        val chunk2 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c2","type":"function","function":{"name":"submit_plan","arguments":"{\"title\":\"Create hello.txt\",\"summary\":\"Simple file\",\"steps\":[\"Write hello.txt\"],\"files\":[\"hello.txt\"]}"}}]}}]}"""
        val chunk3 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c3","type":"function","function":{"name":"write_file","arguments":"{\"path\":\"hello.txt\",\"content\":\"approved!\"}"}}]}}]}"""
        val chunk4 = """{"choices":[{"delta":{"content":"Plan uygulandı ve hello.txt yazıldı."}}]}"""

        fun sse(c: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $c\n\ndata: [DONE]\n\n")
        server.enqueue(sse(chunk1))
        server.enqueue(sse(chunk2))
        server.enqueue(sse(chunk3))
        server.enqueue(sse(chunk4))
        server.start()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val settings = SettingsStore(ctx).apply {
            update {
                it.copy(
                    apiKey = "nvapi-test",
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    autoMemory = false,
                    repoMapEnabled = true,
                )
            }
        }
        val proj = temp.newFolder("plan_proj")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = ChatEngine(
                db = db,
                api = NvidiaApi(),
                settingsStore = settings,
                attachmentStore = AttachmentStore(ctx),
                scope = scope,
                workspaceOpener = { uri -> FileWorkspaceBackend(File(uri)) },
                checkpoints = CheckpointStore(temp.newFolder("cp_plan")),
                skillManager = SkillManager(temp.newFolder("sk_plan")),
            )
            val chatId = engine.createChat(
                model = "test/model",
                workspaceUri = proj.absolutePath,
                workspaceName = "plan_proj",
                agentAutoApprove = true,
            )
            engine.setPlanMode(chatId, true)
            engine.send(chatId, "hello.txt oluştur")

            // submit_plan onay kartının çıkmasını bekle
            var sawPlan = false
            repeat(80) {
                val g = engine.generations.value[chatId]
                if (g?.pendingPlan != null) {
                    sawPlan = true
                    // Plan onaylanmadan önce write_file engellenmiş olmalı!
                    assertFalse(File(proj, "hello.txt").exists())
                    engine.respondPlan(chatId, PlanDecision(approved = true))
                    return@repeat
                }
                delay(50)
            }
            assertTrue("Plan onay kartı bekleniyordu", sawPlan)

            // Üretimin bitmesini bekle
            repeat(80) {
                if (engine.generations.value[chatId] == null) return@repeat
                delay(50)
            }
            assertFalse(engine.isPlanMode(chatId))
            assertTrue(File(proj, "hello.txt").isFile)
            assertEquals("approved!", File(proj, "hello.txt").readText())
        } finally {
            scope.cancel()
            db.close()
            server.shutdown()
        }
    }
}
