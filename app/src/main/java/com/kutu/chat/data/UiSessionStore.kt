package com.kutu.chat.data

import android.content.Context
import android.content.SharedPreferences
import com.kutu.chat.data.api.NvidiaApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class WorkspaceExplorerMemory(
    val lastDir: String = "",
    val lastOpenFile: String = "",
    val lastTab: Int = 0,
    val recentFiles: List<String> = emptyList(),
    val fileScrollPositions: Map<String, Int> = emptyMap(),
    val searchQuery: String = "",
    val unsavedDraftPath: String = "",
    val unsavedDraftContent: String = "",
)

@Serializable
data class ChatScrollPosition(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0,
)

/**
 * Uygulama genelinde "kaldığım veya açtığım yerden devam edeyim" hafızasını saklar:
 * - Dosyalar ekranı (son klasör, son açık dosya, son açılan dosyalar, dosya kaydırma konumu, kaydedilmemiş taslak)
 * - Sohbet başına mesaj taslağı, kaydırma konumu ve Plan Modu durumu
 * - Ayarlar, Beceriler (Skills), Kişiler/Şablonlar ve Model Seçici son sekme/filtreleri
 */
class UiSessionStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("ui_session_memory", Context.MODE_PRIVATE)

    // ---- Dosyalar (Workspace Explorer) Hafızası ----

    private fun wsKey(workspaceUri: String): String =
        "ws." + workspaceUri.hashCode().toUInt().toString(16)

    fun getExplorerMemory(workspaceUri: String): WorkspaceExplorerMemory {
        if (workspaceUri.isBlank()) return WorkspaceExplorerMemory()
        val raw = prefs.getString(wsKey(workspaceUri), null) ?: return WorkspaceExplorerMemory()
        return runCatching { NvidiaApi.JSON.decodeFromString<WorkspaceExplorerMemory>(raw) }
            .getOrDefault(WorkspaceExplorerMemory())
    }

    fun updateExplorerMemory(
        workspaceUri: String,
        transform: (WorkspaceExplorerMemory) -> WorkspaceExplorerMemory,
    ): WorkspaceExplorerMemory {
        if (workspaceUri.isBlank()) return WorkspaceExplorerMemory()
        val current = getExplorerMemory(workspaceUri)
        val next = transform(current).let { m ->
            m.copy(
                recentFiles = m.recentFiles.distinct().take(MAX_RECENT_FILES),
                fileScrollPositions = if (m.fileScrollPositions.size > MAX_SCROLL_ENTRIES) {
                    m.fileScrollPositions.entries.toList().takeLast(MAX_SCROLL_ENTRIES).associate { it.key to it.value }
                } else m.fileScrollPositions,
                unsavedDraftContent = m.unsavedDraftContent.take(MAX_DRAFT_CHARS),
            )
        }
        prefs.edit().putString(wsKey(workspaceUri), NvidiaApi.JSON.encodeToString(next)).apply()
        return next
    }

    fun recordRecentFile(workspaceUri: String, path: String) {
        if (workspaceUri.isBlank() || path.isBlank()) return
        updateExplorerMemory(workspaceUri) { m ->
            m.copy(
                lastOpenFile = path,
                recentFiles = (listOf(path) + m.recentFiles.filterNot { it == path }).take(MAX_RECENT_FILES),
            )
        }
    }

    fun removeRecentFile(workspaceUri: String, path: String) {
        if (workspaceUri.isBlank() || path.isBlank()) return
        updateExplorerMemory(workspaceUri) { m ->
            m.copy(
                lastOpenFile = if (m.lastOpenFile == path) "" else m.lastOpenFile,
                recentFiles = m.recentFiles.filterNot { it == path },
                fileScrollPositions = m.fileScrollPositions - path,
                unsavedDraftPath = if (m.unsavedDraftPath == path) "" else m.unsavedDraftPath,
                unsavedDraftContent = if (m.unsavedDraftPath == path) "" else m.unsavedDraftContent,
            )
        }
    }

    // ---- Sohbet Taslağı & Kaydırma Konumu Hafızası ----

    fun getChatDraft(chatId: Long?): String =
        prefs.getString("draft.${chatId ?: 0L}", "").orEmpty()

    fun saveChatDraft(chatId: Long?, text: String) {
        val key = "draft.${chatId ?: 0L}"
        val clean = text.take(MAX_DRAFT_CHARS)
        if (clean.isBlank()) prefs.edit().remove(key).apply()
        else prefs.edit().putString(key, clean).apply()
    }

    fun getChatScroll(chatId: Long): ChatScrollPosition {
        val raw = prefs.getString("scroll.$chatId", null) ?: return ChatScrollPosition()
        return runCatching { NvidiaApi.JSON.decodeFromString<ChatScrollPosition>(raw) }
            .getOrDefault(ChatScrollPosition())
    }

    fun saveChatScroll(chatId: Long, index: Int, offset: Int) {
        val pos = ChatScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
        if (pos.firstVisibleItemIndex == 0 && pos.firstVisibleItemScrollOffset < 40) {
            prefs.edit().remove("scroll.$chatId").apply()
        } else {
            prefs.edit().putString("scroll.$chatId", NvidiaApi.JSON.encodeToString(pos)).apply()
        }
    }

    fun clearChatMemory(chatId: Long) {
        prefs.edit()
            .remove("draft.$chatId")
            .remove("scroll.$chatId")
            .apply()
        val plans = getPlanModes() - chatId
        savePlanModes(plans)
    }

    fun getPlanModes(): Set<Long> =
        prefs.getStringSet("planModes", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    fun savePlanModes(ids: Set<Long>) {
        prefs.edit().putStringSet("planModes", ids.map { it.toString() }.toSet()).apply()
    }

    // ---- Ekran Sekme & Filtre Hafızası ----

    var settingsTab: Int
        get() = prefs.getInt("tab.settings", 0).coerceIn(0, 3)
        set(value) = prefs.edit().putInt("tab.settings", value.coerceIn(0, 3)).apply()

    var skillsTab: Int
        get() = prefs.getInt("tab.skills", 0).coerceIn(0, 1)
        set(value) = prefs.edit().putInt("tab.skills", value.coerceIn(0, 1)).apply()

    var skillsQuery: String
        get() = prefs.getString("query.skills", "").orEmpty()
        set(value) = prefs.edit().putString("query.skills", value.take(120)).apply()

    var personasTab: Int
        get() = prefs.getInt("tab.personas", 0).coerceIn(0, 1)
        set(value) = prefs.edit().putInt("tab.personas", value.coerceIn(0, 1)).apply()

    var modelPickerOnlyFavorites: Boolean
        get() = prefs.getBoolean("picker.onlyFavorites", false)
        set(value) = prefs.edit().putBoolean("picker.onlyFavorites", value).apply()

    var modelPickerCap: String
        get() = prefs.getString("picker.cap", "").orEmpty()
        set(value) = prefs.edit().putString("picker.cap", value).apply()

    private companion object {
        const val MAX_RECENT_FILES = 8
        const val MAX_SCROLL_ENTRIES = 32
        const val MAX_DRAFT_CHARS = 32_000
    }
}
