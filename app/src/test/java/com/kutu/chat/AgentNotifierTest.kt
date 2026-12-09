package com.kutu.chat

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.ChatEngine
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentNotifierTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var engine: ChatEngine
    private lateinit var settings: SettingsStore
    private lateinit var app: Application
    private lateinit var projectDir: File

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = SettingsStore(app).apply {
            update { it.copy(apiKey = "nvapi-test", baseUrl = server.url("/v1").toString().trimEnd('/'), autoMemory = false) }
        }
        projectDir = temp.newFolder("proj")
        File(projectDir, "Main.kt").writeText("v1\n")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = ChatEngine(
            db = db, api = NvidiaApi(), settingsStore = settings, attachmentStore = AttachmentStore(app), scope = scope,
            workspaceOpener = { FileWorkspaceBackend(File(it)) }, checkpoints = CheckpointStore(temp.newFolder("cp")),
        ).apply { retryDelaysMs = listOf(10) }
    }

    @After fun tearDown() {
        scope.cancel(); db.close(); server.shutdown()
    }

    private fun sse(vararg chunks: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(chunks.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n")

    private suspend fun until(what: String, cond: () -> Boolean) {
        repeat(300) { if (cond()) return; delay(20) }
        error(what)
    }

    private fun notifications() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Test fun notifiesApprovalWithActionsThenFinishInBackground() = runBlocking {
        server.enqueue(
            sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v1\",\"new_text\":\"v2\"}"}}]},"finish_reason":"tool_calls"}]}"""),
        )
        server.enqueue(sse("""{"choices":[{"delta":{"content":"Main.kt güncellendi."},"finish_reason":"stop"}]}"""))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Başlık"}}]}"""))

        val notifier = AgentNotifier(app, engine, db, settings, scope).also { it.start() }
        assertFalse(notifier.inForeground)
        val chatId = engine.createChat(model = "m", workspaceUri = projectDir.absolutePath, workspaceName = "proj", agentAutoApprove = false)
        engine.send(chatId, "v2 yap")

        until("onay bildirimi gelmedi") { notifications().any { it.extras.getString("android.title") == "Ajan onay bekliyor" } }
        val waiting = notifications().first { it.extras.getString("android.title") == "Ajan onay bekliyor" }
        assertEquals(listOf("Onayla", "Reddet"), waiting.actions.map { it.title.toString() })

        // Eski/yanlış işlem kimliğiyle gelen karar yok sayılır.
        val stale = shadowOf(waiting.actions[0].actionIntent).savedIntent.clone() as android.content.Intent
        stale.putExtra(AgentNotifier.EXTRA_TOOL_CALL_ID, "baska")
        assertFalse(NotificationActionReceiver.decide(engine, stale))

        val approve = shadowOf(waiting.actions[0].actionIntent).savedIntent
        assertTrue(NotificationActionReceiver.decide(engine, approve))
        until("görev bitmedi") { !engine.isGenerating(chatId) && engine.generations.value[chatId] == null }
        assertEquals("v2\n", File(projectDir, "Main.kt").readText())

        until("bitiş bildirimi gelmedi") { notifications().any { it.extras.getString("android.title")?.startsWith("Görev bitti") == true } }
        val done = notifications().first { it.extras.getString("android.title")?.startsWith("Görev bitti") == true }
        assertNotNull(done.contentIntent)
        assertTrue(done.extras.getCharSequence("android.text").toString().contains("Main.kt güncellendi"))
        // Onay bildirimi işlem çözülünce kaldırılır.
        assertFalse(notifications().any { it.extras.getString("android.title") == "Ajan onay bekliyor" })
    }

    @Test fun staysQuietWhenDisabled() = runBlocking {
        settings.update { it.copy(taskNotifications = false) }
        server.enqueue(
            sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"edit_file","arguments":"{\"path\":\"Main.kt\",\"old_text\":\"v1\",\"new_text\":\"v2\"}"}}]},"finish_reason":"tool_calls"}]}"""),
        )
        AgentNotifier(app, engine, db, settings, scope).start()
        val chatId = engine.createChat(model = "m", workspaceUri = projectDir.absolutePath, workspaceName = "proj", agentAutoApprove = false)
        engine.send(chatId, "v2 yap")
        until("onay beklenmedi") { engine.generations.value[chatId]?.pendingApproval != null }
        delay(200)
        assertTrue(notifications().none { it.extras.getString("android.title") == "Ajan onay bekliyor" })
        engine.stop(chatId)
    }
}
