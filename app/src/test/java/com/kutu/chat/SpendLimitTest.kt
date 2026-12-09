package com.kutu.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.Spend
import com.kutu.chat.data.SpendGuard
import com.kutu.chat.data.SpendLedger
import com.kutu.chat.data.SpendLimits
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.db.ROLE_ASSISTANT
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.ChatEngine
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpendLimitTest {
    @get:Rule val temp = TemporaryFolder()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun ledgerTracksDaysAndChatsAndSurvivesChatDeletion() {
        var today = LocalDate.of(2026, 12, 1)
        val ledger = SpendLedger(ctx.getSharedPreferences("t1", Context.MODE_PRIVATE)) { today }
        ledger.record(1, Spend(1_000, 0.01))
        ledger.record(2, Spend(500, 0.0))
        today = today.plusDays(1)
        ledger.record(1, Spend(250, 0.02))
        assertEquals(Spend(250, 0.02), ledger.day())
        assertEquals(1_500L, ledger.day(LocalDate.of(2026, 12, 1)).tokens)
        assertEquals(1_250L, ledger.chat(1).tokens)
        assertEquals(1_750L, ledger.range(7).tokens)
        assertEquals(listOf(1L, 2L), ledger.topChats(5).map { it.first })
        ledger.forgetChat(1)
        assertEquals(0L, ledger.chat(1).tokens)
        assertEquals(250L, ledger.day().tokens)
        // 90 günden eski günler budanır.
        today = today.plusDays(120)
        ledger.record(3, Spend(1, 0.0))
        assertEquals(0L, ledger.day(LocalDate.of(2026, 12, 1)).tokens)
    }

    @Test fun guardWarnsAt80PercentAndStopsAtLimit() {
        val limits = SpendLimits(dailyTokens = 1_000, chatTokens = 0, dailyUsd = 1.0)
        assertEquals(SpendGuard.Level.OK, SpendGuard.evaluate(limits, Spend(500, 0.1), Spend()).level)
        val warn = SpendGuard.evaluate(limits, Spend(850, 0.1), Spend())
        assertEquals(SpendGuard.Level.WARN, warn.level)
        assertTrue(warn.message, warn.message.contains("%85"))
        val stop = SpendGuard.evaluate(limits, Spend(10, 1.2), Spend())
        assertEquals(SpendGuard.Level.STOP, stop.level)
        assertTrue(stop.message, stop.message.startsWith("Günlük harcama sınırına"))
        assertEquals(SpendGuard.Level.OK, SpendGuard.evaluate(SpendLimits(), Spend(1_000_000_000, 99.0), Spend()).level)
        assertEquals("1.5M", SpendGuard.fmt(1_500_000))
    }

    @Test fun agentStopsWhenChatLimitReachedAndRecordsSpend() = runBlocking {
        val server = MockWebServer().apply { start() }
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = SettingsStore(ctx).apply {
                update { it.copy(apiKey = "k", baseUrl = server.url("/v1").toString().trimEnd('/'), autoMemory = false, spendChatTokens = 50) }
            }
            val ledger = SpendLedger(ctx.getSharedPreferences("t3", Context.MODE_PRIVATE))
            val dir = temp.newFolder("p")
            val engine = ChatEngine(
                db = db, api = NvidiaApi(), settingsStore = settings, attachmentStore = AttachmentStore(ctx), scope = scope,
                workspaceOpener = { FileWorkspaceBackend(File(it)) }, spendLedger = ledger,
            ).apply { retryDelaysMs = listOf(10) }
            // 1. tur: yanıt sağlayıcının bildirdiği 80 tokenı harcar → deftere işlenir.
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Tamam.\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":60,\"completion_tokens\":20}}\n\ndata: [DONE]\n\n",
                ),
            )
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Başlık"}}]}"""))
            val chatId = engine.createChat(model = "m", workspaceUri = dir.absolutePath, workspaceName = "p", agentAutoApprove = true)
            engine.send(chatId, "selam")
            repeat(300) { if (!engine.isGenerating(chatId) && engine.generations.value[chatId] == null) return@repeat; delay(20) }
            delay(100)
            assertEquals(80L, ledger.chat(chatId).tokens)
            val requestsBefore = server.requestCount

            // 2. tur: sınır (50) aşılmış → istek atılmadan durur.
            engine.send(chatId, "devam")
            repeat(300) { if (!engine.isGenerating(chatId) && engine.generations.value[chatId] == null) return@repeat; delay(20) }
            delay(100)
            val last = db.messageDao().list(chatId).last { it.role == ROLE_ASSISTANT }
            assertTrue(last.content, last.content.contains("Bu sohbetin token sınırına ulaşıldı"))
            assertTrue(last.content, last.content.contains("Görev durduruldu"))
            assertEquals(requestsBefore, server.requestCount)
        } finally {
            scope.cancel(); db.close(); server.shutdown()
        }
    }
}
