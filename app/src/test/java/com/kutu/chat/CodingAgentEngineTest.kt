package com.kutu.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.db.ROLE_ASSISTANT
import com.kutu.chat.data.db.STATUS_DONE
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.ChatEngine
import com.kutu.chat.domain.agent.AgentToolEvents
import com.kutu.chat.domain.agent.ApprovalDecision
import com.kutu.chat.domain.agent.ToolStatus
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CodingAgentEngineTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsStore
    private lateinit var scope: CoroutineScope
    private lateinit var engine: ChatEngine
    private lateinit var projectDir: File
    private lateinit var checkpoints: CheckpointStore

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = SettingsStore(ctx).apply {
            update {
                it.copy(
                    apiKey = "nvapi-test",
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    autoMemory = false,
                )
            }
        }
        projectDir = temp.newFolder("agent_proj")
        File(projectDir, "Main.kt").writeText("fun main() {\n    println(\"v1\")\n}\n")
        checkpoints = CheckpointStore(temp.newFolder("cp"))
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = ChatEngine(
            db = db,
            api = NvidiaApi(),
            settingsStore = settings,
            attachmentStore = AttachmentStore(ctx),
            scope = scope,
            workspaceOpener = { uri -> FileWorkspaceBackend(File(uri)) },
            checkpoints = checkpoints,
        ).apply { retryDelaysMs = listOf(10) }
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
        server.shutdown()
    }

    private fun sse(vararg chunks: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(chunks.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n")

    private suspend fun waitForApproval(chatId: Long) {
        repeat(200) {
            if (engine.generations.value[chatId]?.pendingApproval != null) return
            delay(25)
        }
        error("Onay bekleme durumuna geçilmedi")
    }

    private suspend fun waitIdle(chatId: Long) {
        repeat(250) {
            if (!engine.isGenerating(chatId) && engine.generations.value[chatId] == null) return
            delay(25)
        }
        error("Üretim tamamlanmadı")
    }

    @Test fun agentReadsFileWaitsForEditApprovalAppliesAndSupportsUndo() = runBlocking {
        // Adım 1: model read_file çağırır (okuma otomatik çalışır)
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"Main.kt\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        // Adım 2: model edit_file çağırır (onay bekler)
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_2","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v1\",\"new_text\":\"v2\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        // Adım 3: final açıklama
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"content":"Main.kt v2 olarak güncellendi."},"finish_reason":"stop"}]}""",
            ),
        )
        // Başlık çağrısı için (opsiyonel arka plan)
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Main güncelleme"}}]}"""))

        val chatId = engine.createChat(
            model = "test-model",
            workspaceUri = projectDir.absolutePath,
            workspaceName = "agent_proj",
            agentAutoApprove = false,
        )
        engine.send(chatId, "Main.kt dosyasını v2 yap")

        waitForApproval(chatId)
        val pending = engine.generations.value[chatId]?.pendingApproval
        assertNotNull(pending)
        assertEquals("edit_file", pending!!.toolName)
        assertTrue(pending.diff.contains("+    println(\"v2\")"))
        // Onaydan önce dosya değişmemiş olmalı
        assertTrue(File(projectDir, "Main.kt").readText().contains("v1"))

        engine.respondApproval(chatId, ApprovalDecision.APPROVE)
        waitIdle(chatId)

        // Dosya güncellendi
        assertTrue(File(projectDir, "Main.kt").readText().contains("v2"))

        // Mesaj ve araç kayıtları DB'ye yazıldı
        val assistant = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
        assertEquals(STATUS_DONE, assistant.status)
        assertTrue(assistant.content.contains("Main.kt v2"))
        val events = AgentToolEvents.parse(assistant.toolEvents)
        assertEquals(2, events.size)
        assertEquals(ToolStatus.COMPLETED, events[0].status)
        assertEquals(ToolStatus.COMPLETED, events[1].status)
        assertTrue(events[1].checkpointId.isNotBlank())

        // Tek tuşla geri alma (undo)
        val undoRes = engine.undoToolChange(chatId, assistant.id, events[1].id)
        assertTrue(undoRes.isSuccess)
        assertTrue(File(projectDir, "Main.kt").readText().contains("v1"))
        val afterUndo = AgentToolEvents.parse(db.messageDao().get(assistant.id)!!.toolEvents)
        assertEquals(ToolStatus.UNDONE, afterUndo[1].status)
    }

    @Test fun turnReviewListsAllChangedFilesAndUndoTurnRestoresThem() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v1\",\"new_text\":\"v2\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_2","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v2\",\"new_text\":\"v3\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_3","type":"function","function":{"name":"write_file","arguments":"{\"path\":\"Yeni.kt\",\"content\":\"val x = 1\\n\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(sse("""{"choices":[{"delta":{"content":"Tamam."},"finish_reason":"stop"}]}"""))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Başlık"}}]}"""))

        val chatId = engine.createChat(
            model = "test-model",
            workspaceUri = projectDir.absolutePath,
            workspaceName = "agent_proj",
            agentAutoApprove = true,
        )
        engine.send(chatId, "Main.kt'yi v3 yap ve Yeni.kt ekle")
        waitIdle(chatId)
        assertTrue(File(projectDir, "Main.kt").readText().contains("v3"))
        assertTrue(File(projectDir, "Yeni.kt").exists())

        val assistant = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
        val review = engine.turnChanges(chatId, assistant.id).getOrThrow()
        assertEquals(listOf("Main.kt", "Yeni.kt"), review.files.map { it.path })
        val main = review.files.first { it.path == "Main.kt" }
        assertEquals(com.kutu.chat.domain.agent.TurnFileChange.Kind.MODIFIED, main.kind)
        // Ara adım (v2) değil, tur öncesi (v1) → şimdi (v3) farkı gösterilir.
        assertTrue(main.diff, main.diff.contains("-    println(\"v1\")"))
        assertTrue(main.diff, main.diff.contains("+    println(\"v3\")"))
        assertEquals(com.kutu.chat.domain.agent.TurnFileChange.Kind.ADDED, review.files[1].kind)
        assertEquals(3, review.undoableSteps)
        assertTrue(!review.canPush)

        val res = engine.undoTurn(chatId, assistant.id)
        assertTrue(res.exceptionOrNull()?.message ?: "", res.isSuccess)
        assertTrue(File(projectDir, "Main.kt").readText().contains("v1"))
        assertTrue(!File(projectDir, "Yeni.kt").exists())
        val after = AgentToolEvents.parse(db.messageDao().get(assistant.id)!!.toolEvents)
        assertTrue(after.all { it.status == ToolStatus.UNDONE })
        assertTrue(engine.turnChanges(chatId, assistant.id).getOrThrow().files.isEmpty())
        assertTrue(engine.undoTurn(chatId, assistant.id).isFailure)
    }

    @Test fun rejectingEditKeepsFileUntouched() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_r","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v1\",\"new_text\":\"hacked\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )
        server.enqueue(
            sse("""{"choices":[{"delta":{"content":"Tamam, değişiklik yapılmadı."},"finish_reason":"stop"}]}"""),
        )
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"İptal"}}]}"""))

        val chatId = engine.createChat("test-model", workspaceUri = projectDir.absolutePath, workspaceName = "agent_proj")
        engine.send(chatId, "Değiştir")

        waitForApproval(chatId)
        engine.respondApproval(chatId, ApprovalDecision.REJECT)
        waitIdle(chatId)

        assertTrue(File(projectDir, "Main.kt").readText().contains("v1"))
        val assistant = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
        val events = AgentToolEvents.parse(assistant.toolEvents)
        assertEquals(ToolStatus.REJECTED, events.single().status)
    }

    @Test fun fallsBackToPromptToolProtocolWhenProviderRejectsToolsParam() = runBlocking {
        // Sağlayıcı `tools` parametresini 400 ile reddeder
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"This model does not support tools"}}"""))
        // Uyumlu kipte model <tool_call> ile dosya yazar (otonom modda)
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"content":"<tool_call>{\"name\":\"write_file\",\"arguments\":{\"path\":\"hello.txt\",\"content\":\"merhaba\"}}</tool_call>"},"finish_reason":"stop"}]}""",
            ),
        )
        // Sonuç sonrası final yanıt
        server.enqueue(
            sse("""{"choices":[{"delta":{"content":"hello.txt oluşturuldu."},"finish_reason":"stop"}]}"""),
        )
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Dosya oluşturma"}}]}"""))

        val chatId = engine.createChat(
            model = "legacy-model",
            workspaceUri = projectDir.absolutePath,
            workspaceName = "agent_proj",
            agentAutoApprove = true,
        )
        engine.send(chatId, "hello.txt oluştur")
        waitIdle(chatId)

        assertEquals("merhaba", File(projectDir, "hello.txt").readText())
        val assistant = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
        assertTrue(assistant.content.contains("hello.txt oluşturuldu"))
        assertEquals(1, AgentToolEvents.parse(assistant.toolEvents).size)
    }

    @Test fun agentSwitchesToFallbackModelWhenModelFailsMidTask() = runBlocking {
        settings.update { it.copy(customBaseUrl = server.url("/fb/v1").toString().trimEnd('/'), agentFallback = "custom:yedek-model") }
        server.enqueue(sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","extra_content":{"google":{"thought_signature":"SIG"}},"function":{"name":"read_file","arguments":"{\"path\":\"Main.kt\"}"}}]},"finish_reason":"tool_calls"}]}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"quota exceeded"}}"""))
        server.enqueue(sse("""{"choices":[{"delta":{"content":"Dosya okundu, v1 yazıyor."},"finish_reason":"stop"}]}"""))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Başlık"}}]}"""))

        val chatId = engine.createChat(model = "test-model", workspaceUri = projectDir.absolutePath, workspaceName = "agent_proj", agentAutoApprove = true)
        engine.send(chatId, "Main.kt ne yazdırıyor?")
        waitIdle(chatId)

        server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS); server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        val third = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)!!
        assertTrue(third.path!!, third.path!!.startsWith("/fb/v1/chat/completions"))
        val body = third.body.readUtf8()
        assertTrue(body.contains("\"model\":\"yedek-model\""))
        assertTrue("araç sonucu korunmalı", body.contains("println"))
        assertTrue("Gemini'ye özgü alan başka sağlayıcıya gitmemeli", !body.contains("extra_content"))
        val assistant = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
        assertEquals(STATUS_DONE, assistant.status)
        assertTrue(assistant.content, assistant.content.contains("yedek-model ile devam edildi"))
        assertTrue(assistant.content.contains("v1 yazıyor"))
    }
}
