package com.kutu.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kutu.chat.data.ChatScrollPosition
import com.kutu.chat.data.UiSessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiSessionStoreTest {
    private lateinit var store: UiSessionStore

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("ui_session_memory", Context.MODE_PRIVATE).edit().clear().commit()
        store = UiSessionStore(ctx)
    }

    @Test
    fun explorerMemoryPersistsPerWorkspaceAndCapsRecentFiles() {
        val ws1 = "internal://app-a"
        val ws2 = "internal://app-b"

        store.updateExplorerMemory(ws1) {
            it.copy(
                lastDir = "app/src/main",
                lastTab = 1,
                searchQuery = "MainActivity",
                fileScrollPositions = mapOf("app/src/main/MainActivity.kt" to 420),
                unsavedDraftPath = "app/src/main/MainActivity.kt",
                unsavedDraftContent = "// unsaved edit",
            )
        }
        // Record 10 files with duplicates — recent list should keep latest 8 in MRU order.
        for (i in 1..10) {
            store.recordRecentFile(ws1, "src/File$i.kt")
        }
        store.recordRecentFile(ws1, "src/File5.kt")

        val mem1 = store.getExplorerMemory(ws1)
        assertEquals("app/src/main", mem1.lastDir)
        assertEquals(1, mem1.lastTab)
        assertEquals("MainActivity", mem1.searchQuery)
        assertEquals("src/File5.kt", mem1.lastOpenFile)
        assertEquals(8, mem1.recentFiles.size)
        assertEquals("src/File5.kt", mem1.recentFiles.first())
        assertEquals("src/File10.kt", mem1.recentFiles[1])
        assertEquals(420, mem1.fileScrollPositions["app/src/main/MainActivity.kt"])
        assertEquals("app/src/main/MainActivity.kt", mem1.unsavedDraftPath)
        assertEquals("// unsaved edit", mem1.unsavedDraftContent)

        // Separate workspace must stay isolated.
        val mem2 = store.getExplorerMemory(ws2)
        assertEquals("", mem2.lastDir)
        assertEquals("", mem2.lastOpenFile)
        assertTrue(mem2.recentFiles.isEmpty())
    }

    @Test
    fun removeRecentFileClearsOpenFileScrollAndMatchingDraft() {
        val ws = "internal://demo"
        store.recordRecentFile(ws, "README.md")
        store.recordRecentFile(ws, "src/App.kt")
        store.updateExplorerMemory(ws) {
            it.copy(
                fileScrollPositions = mapOf("src/App.kt" to 180, "README.md" to 45),
                unsavedDraftPath = "src/App.kt",
                unsavedDraftContent = "wip",
            )
        }

        store.removeRecentFile(ws, "src/App.kt")
        val mem = store.getExplorerMemory(ws)
        assertEquals("", mem.lastOpenFile)
        assertEquals(listOf("README.md"), mem.recentFiles)
        assertFalse("src/App.kt" in mem.fileScrollPositions)
        assertEquals(45, mem.fileScrollPositions["README.md"])
        assertEquals("", mem.unsavedDraftPath)
        assertEquals("", mem.unsavedDraftContent)
    }

    @Test
    fun chatDraftScrollAndPlanModesPersistAndClearTogether() {
        store.saveChatDraft(null, "Yeni sohbet taslağı")
        store.saveChatDraft(42L, "Devam eden görev taslağı")
        store.saveChatScroll(42L, index = 7, offset = 135)
        store.savePlanModes(setOf(42L, 99L))

        assertEquals("Yeni sohbet taslağı", store.getChatDraft(null))
        assertEquals("Devam eden görev taslağı", store.getChatDraft(42L))
        assertEquals(ChatScrollPosition(7, 135), store.getChatScroll(42L))
        assertEquals(setOf(42L, 99L), store.getPlanModes())

        // Clearing chat 42 removes its draft, scroll, and plan mode while keeping chat 99 intact.
        store.clearChatMemory(42L)
        assertEquals("", store.getChatDraft(42L))
        assertEquals(ChatScrollPosition(0, 0), store.getChatScroll(42L))
        assertEquals(setOf(99L), store.getPlanModes())
        assertEquals("Yeni sohbet taslağı", store.getChatDraft(null))

        // Saving scroll near bottom clears stored entry.
        store.saveChatScroll(99L, index = 3, offset = 20)
        assertEquals(ChatScrollPosition(3, 20), store.getChatScroll(99L))
        store.saveChatScroll(99L, index = 0, offset = 10)
        assertEquals(ChatScrollPosition(0, 0), store.getChatScroll(99L))
    }

    @Test
    fun screenTabsAndModelPickerFiltersPersistAndClamp() {
        store.settingsTab = 2
        store.skillsTab = 1
        store.skillsQuery = "kotlin compose"
        store.personasTab = 1
        store.modelPickerOnlyFavorites = true
        store.modelPickerCap = "CODE"

        assertEquals(2, store.settingsTab)
        assertEquals(1, store.skillsTab)
        assertEquals("kotlin compose", store.skillsQuery)
        assertEquals(1, store.personasTab)
        assertTrue(store.modelPickerOnlyFavorites)
        assertEquals("CODE", store.modelPickerCap)

        // Out-of-range tab values are clamped safely.
        store.settingsTab = 99
        assertEquals(3, store.settingsTab)
        store.skillsTab = -5
        assertEquals(0, store.skillsTab)
    }
}
