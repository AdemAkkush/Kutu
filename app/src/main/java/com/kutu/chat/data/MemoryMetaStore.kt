package com.kutu.chat.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Uzun süreli hafıza kaydı kategorileri. */
enum class MemoryCategory(val id: String, val label: String) {
    PROFILE("profile", "Kimlik"),
    PREFERENCE("preference", "Tercih"),
    PROJECT("project", "Proje"),
    WORKFLOW("workflow", "Düzen"),
    DECISION("decision", "Karar"),
    GENERAL("general", "Genel");

    companion object {
        fun fromId(id: String?): MemoryCategory =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: GENERAL

        /** Meta verisi olmayan eski kayıtlar için içerikten akıllı kategori tahmini. */
        fun infer(content: String): MemoryCategory {
            val s = content.lowercase()
            return when {
                s.contains("adım ") || s.contains("adı ") || s.contains("yaşıyor") || s.contains("mesleğ") ||
                    s.contains("user's name") || s.contains("lives in") -> PROFILE
                s.contains("tercih") || s.contains("ister") || s.contains("sev") || s.contains("stil") ||
                    s.contains("türkçe") || s.contains("kısa") || s.contains("prefer") || s.contains("always ") -> PREFERENCE
                s.contains("asla") || s.contains("yapma") || s.contains("dokunma") || s.contains("kural") ||
                    s.contains("karar") || s.contains("never ") || s.contains("must ") -> DECISION
                s.contains("github") || s.contains("termux") || s.contains("adb") || s.contains("push") ||
                    s.contains("branch") || s.contains("dal") || s.contains("apk") -> WORKFLOW
                s.contains("proje") || s.contains("kotlin") || s.contains("compose") || s.contains("gradle") ||
                    s.contains("room") || s.contains("uygulama") || s.contains("kod") || s.contains("repo") -> PROJECT
                else -> GENERAL
            }
        }
    }
}

/**
 * Bir [com.kutu.chat.data.db.MemoryEntity] kaydının derin hafıza üst verisi.
 * Room DB v4 şemasını bozmadan ek JSON deposunda tutulur.
 */
@Serializable
data class MemoryMeta(
    val category: String = MemoryCategory.GENERAL.id,
    val importance: Int = 3,
    val pinned: Boolean = false,
    /** Boş ise tüm sohbetlerde (Global); dolu ise `project:<ad>` biçiminde proje kapsamlı. */
    val scope: String = "",
    val tags: List<String> = emptyList(),
    val hitCount: Int = 0,
    val lastUsedAt: Long = 0L,
    /** "manual", "auto" veya "agent". */
    val origin: String = "manual",
) {
    val categoryEnum: MemoryCategory get() = MemoryCategory.fromId(category)
    val isProjectScoped: Boolean get() = scope.startsWith("project:") && scope.length > 8
    val projectName: String get() = if (isProjectScoped) scope.removePrefix("project:") else ""
    val clampedImportance: Int get() = importance.coerceIn(1, 5)
}

@Serializable
private data class MemoryMetaSnapshot(
    val items: Map<Long, MemoryMeta> = emptyMap(),
)

/**
 * Uzun süreli hafıza kayıtları için kategori, önem derecesi, sabitleme, proje kapsamı,
 * etiketler ve kullanım sıklığı üst verilerini kalıcı olarak saklar.
 */
class MemoryMetaStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "memory_meta.json"))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    private val lock = Any()
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<Map<Long, MemoryMeta>> = _state.asStateFlow()

    fun get(id: Long): MemoryMeta? = _state.value[id]

    fun effective(id: Long, content: String): MemoryMeta =
        _state.value[id] ?: MemoryMeta(category = MemoryCategory.infer(content).id)

    fun put(id: Long, meta: MemoryMeta) = mutate { map ->
        map[id] = meta.copy(
            importance = meta.importance.coerceIn(1, 5),
            category = MemoryCategory.fromId(meta.category).id,
            scope = normalizeScope(meta.scope),
            tags = meta.tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(6),
        )
    }

    fun update(id: Long, contentFallback: String = "", transform: (MemoryMeta) -> MemoryMeta) = mutate { map ->
        val current = map[id] ?: MemoryMeta(category = MemoryCategory.infer(contentFallback).id)
        val next = transform(current)
        map[id] = next.copy(
            importance = next.importance.coerceIn(1, 5),
            category = MemoryCategory.fromId(next.category).id,
            scope = normalizeScope(next.scope),
            tags = next.tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(6),
        )
    }

    fun remove(id: Long) = mutate { map -> map.remove(id) }

    fun clearAll() = mutate { map -> map.clear() }

    fun pruneOrphans(validIds: Set<Long>) = mutate { map ->
        val orphans = map.keys.filter { it !in validIds }
        orphans.forEach { map.remove(it) }
    }

    /** Bağlama enjekte edilen hafıza kayıtlarının kullanım sayacını artırır. */
    fun recordHits(ids: List<Long>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        mutate { map ->
            for (id in ids) {
                val cur = map[id] ?: MemoryMeta()
                map[id] = cur.copy(hitCount = cur.hitCount + 1, lastUsedAt = now)
            }
        }
    }

    private fun mutate(block: (MutableMap<Long, MemoryMeta>) -> Unit) {
        synchronized(lock) {
            val copy = _state.value.toMutableMap()
            block(copy)
            _state.value = copy.toMap()
            saveToDisk(copy)
        }
    }

    private fun loadFromDisk(): Map<Long, MemoryMeta> = runCatching {
        if (!file.exists()) return emptyMap()
        json.decodeFromString<MemoryMetaSnapshot>(file.readText()).items
    }.getOrDefault(emptyMap())

    private fun saveToDisk(map: Map<Long, MemoryMeta>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(MemoryMetaSnapshot(map)))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    companion object {
        fun projectScope(workspaceName: String): String {
            val clean = workspaceName.trim()
            return if (clean.isEmpty()) "" else "project:$clean"
        }

        fun normalizeScope(raw: String): String {
            val clean = raw.trim()
            if (clean.isEmpty() || clean.equals("global", ignoreCase = true)) return ""
            return if (clean.startsWith("project:", ignoreCase = true)) {
                "project:" + clean.substringAfter(':').trim()
            } else {
                "project:$clean"
            }
        }
    }
}
