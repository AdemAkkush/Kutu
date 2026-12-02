package com.kutu.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.AttachmentStore
import com.kutu.chat.data.SettingsStore
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.AppDatabase
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_ASSISTANT
import com.kutu.chat.data.db.ROLE_USER
import com.kutu.chat.data.db.STATUS_DONE
import com.kutu.chat.data.db.STATUS_ERROR
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.ATT_TEXT
import com.kutu.chat.domain.Attachment
import com.kutu.chat.domain.Attachments
import com.kutu.chat.domain.ChatEngine
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatCleanupTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var attachments: AttachmentStore
    private lateinit var checkpoints: CheckpointStore
    private lateinit var scope: CoroutineScope
    private lateinit var engine: ChatEngine
    private lateinit var projectDir: File

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        attachments = AttachmentStore(ctx)
        checkpoints = CheckpointStore(temp.newFolder("cp"))
        projectDir = temp.newFolder("proj")
        File(projectDir, "a.txt").writeText("hello")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = ChatEngine(
            db = db,
            api = NvidiaApi(),
            settingsStore = SettingsStore(ctx),
            attachmentStore = attachments,
            scope = scope,
            workspaceOpener = { uri -> FileWorkspaceBackend(File(uri)) },
            checkpoints = checkpoints,
        )
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test fun clearChatRemovesMessagesSummaryAttachmentsAndCheckpointsButKeepsChatConfig() = runBlocking {
        val chatId = engine.createChat(
            model = "test/model",
            systemPrompt = "be helpful",
            workspaceUri = projectDir.absolutePath,
            workspaceName = "proj",
            agentAutoApprove = true,
        )
        db.chatDao().setTitle(chatId, "Özel Proje Sohbeti", true)
        db.chatDao().setSummary(chatId, "eski özet", 2L)

        val attFile = File(attachments.dir, "clear_test.txt").apply { writeText("ek") }
        val att = Attachment(ATT_TEXT, "clear_test.txt", attFile.name, "text/plain", 2L)
        db.messageDao().insert(
            MessageEntity(chatId = chatId, role = ROLE_USER, content = "merhaba", attachments = Attachments.encode(listOf(att)), createdAt = 100L),
        )
        db.messageDao().insert(
            MessageEntity(chatId = chatId, role = ROLE_ASSISTANT, content = "selam", status = STATUS_DONE, createdAt = 200L),
        )
        checkpoints.capture(chatId, "edit_file", "a.txt", listOf("a.txt"), FileWorkspaceBackend(projectDir))
        assertTrue(attFile.exists())
        assertEquals(1, checkpoints.list(chatId).size)

        val cleared = engine.clearChat(chatId)
        assertEquals(2, cleared)
        assertTrue(db.messageDao().list(chatId).isEmpty())
        assertFalse(attFile.exists())
        assertTrue(checkpoints.list(chatId).isEmpty())

        val chat = db.chatDao().get(chatId)
        assertNotNull(chat)
        assertEquals("Özel Proje Sohbeti", chat!!.title)
        assertEquals(projectDir.absolutePath, chat.workspaceUri)
        assertEquals("be helpful", chat.systemPrompt)
        assertEquals("", chat.summary)
        assertEquals(0L, chat.summarizedUpTo)
        assertTrue(chat.agentAutoApprove)
    }

    @Test fun pruneAfterMessageAndDeleteErrorMessagesWorkCleanly() = runBlocking {
        val chatId = engine.createChat(model = "m")
        val m1 = db.messageDao().insert(MessageEntity(chatId = chatId, role = ROLE_USER, content = "1", createdAt = 1))
        val m2 = db.messageDao().insert(MessageEntity(chatId = chatId, role = ROLE_ASSISTANT, content = "2", status = STATUS_DONE, createdAt = 2))
        db.messageDao().insert(MessageEntity(chatId = chatId, role = ROLE_ASSISTANT, content = "err", status = STATUS_ERROR, createdAt = 3))
        db.messageDao().insert(MessageEntity(chatId = chatId, role = ROLE_USER, content = "4", createdAt = 4))
        db.messageDao().insert(MessageEntity(chatId = chatId, role = ROLE_ASSISTANT, content = "5", status = STATUS_DONE, createdAt = 5))

        assertEquals(1, engine.deleteErrorMessages(chatId))
        assertEquals(4, db.messageDao().list(chatId).size)

        val pruned = engine.pruneAfterMessage(chatId, m2)
        assertEquals(2, pruned)
        val remaining = db.messageDao().list(chatId)
        assertEquals(listOf(m1, m2), remaining.map { it.id })
    }

    @Test fun bulkDeleteEmptyOlderUnpinnedSelectedAndAllRespectPins() = runBlocking {
        val now = System.currentTimeMillis()
        val pinnedOld = engine.createChat(model = "m")
        db.chatDao().setPinned(pinnedOld, true)
        db.chatDao().touch(pinnedOld, now - 60L * 86_400_000L)
        db.messageDao().insert(MessageEntity(chatId = pinnedOld, role = ROLE_USER, content = "keep", createdAt = now))

        val emptyChat = engine.createChat(model = "m")
        val oldUnpinned = engine.createChat(model = "m")
        db.chatDao().touch(oldUnpinned, now - 45L * 86_400_000L)
        db.messageDao().insert(MessageEntity(chatId = oldUnpinned, role = ROLE_USER, content = "old", createdAt = now))

        val recentUnpinned = engine.createChat(model = "m")
        db.messageDao().insert(MessageEntity(chatId = recentUnpinned, role = ROLE_USER, content = "recent", createdAt = now))

        val removedEmpty = engine.deleteEmptyChats()
        assertEquals(listOf(emptyChat), removedEmpty)

        val removedOld = engine.deleteOlderChats(30)
        assertEquals(listOf(oldUnpinned), removedOld)
        assertNotNull(db.chatDao().get(pinnedOld))

        val removedUnpinned = engine.deleteUnpinnedChats()
        assertEquals(listOf(recentUnpinned), removedUnpinned)
        assertEquals(1, db.chatDao().countAll())
        assertNotNull(db.chatDao().get(pinnedOld))

        val removedAll = engine.deleteAllChats()
        assertEquals(listOf(pinnedOld), removedAll)
        assertEquals(0, db.chatDao().countAll())
    }

    @Test fun orphanAttachmentsAndCheckpointsAreSweptCleanly() = runBlocking {
        val existing = engine.createChat(model = "m")
        val keepFile = File(attachments.dir, "keep_orphan_test.txt").apply { writeText("keep") }
        val orphanFile = File(attachments.dir, "stale_orphan_test.txt").apply { writeText("orphan") }

        checkpoints.capture(existing, "write_file", "a.txt", listOf("a.txt"), FileWorkspaceBackend(projectDir))
        checkpoints.capture(99999L, "write_file", "a.txt", listOf("a.txt"), FileWorkspaceBackend(projectDir))

        val sweptFiles = attachments.sweepOrphans(setOf(keepFile.name), minAgeMs = 0L)
        assertTrue(sweptFiles >= 1)
        assertTrue(keepFile.exists())
        assertFalse(orphanFile.exists())

        val sweptCps = checkpoints.pruneOrphans(setOf(existing))
        assertEquals(1, sweptCps)
        assertEquals(1, checkpoints.list(existing).size)
        assertTrue(checkpoints.list(99999L).isEmpty())
    }
}
