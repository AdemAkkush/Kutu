package com.kutu.chat.data.workspace

import android.content.Context
import com.kutu.chat.data.api.NvidiaApi
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class FileSnapshot(
    val path: String,
    val existed: Boolean,
    val base64Content: String = "",
)

@Serializable
data class Checkpoint(
    val id: String,
    val chatId: Long,
    val toolName: String,
    val summary: String,
    val createdAt: Long,
    val snapshots: List<FileSnapshot>,
    val undone: Boolean = false,
)

/**
 * Her dosya değişikliğinden (write_file, edit_file, delete_file, move_file) önce etkilenen dosyaların
 * anlık yedeğini alır ve tek dokunuşla geri alma (undo) sağlar.
 */
class CheckpointStore(private val rootDir: File) {
    constructor(context: Context) : this(File(context.filesDir, "checkpoints"))

    private fun chatDir(chatId: Long): File = File(rootDir, chatId.toString()).apply { mkdirs() }
    private fun fileOf(chatId: Long, id: String): File = File(chatDir(chatId), "$id.json")

    suspend fun capture(
        chatId: Long,
        toolName: String,
        summary: String,
        paths: List<String>,
        backend: WorkspaceBackend,
    ): Checkpoint = withContext(Dispatchers.IO) {
        val snaps = paths.distinct().map { rel ->
            val norm = WorkspaceBackend.normalizeRelative(rel)
            if (backend.exists(norm) && !backend.isDirectory(norm)) {
                val bytes = runCatching { backend.readBytes(norm, WorkspaceBackend.MAX_READ_BYTES * 2) }.getOrNull()
                if (bytes != null) {
                    FileSnapshot(norm, existed = true, base64Content = Base64.getEncoder().encodeToString(bytes))
                } else {
                    FileSnapshot(norm, existed = false)
                }
            } else {
                FileSnapshot(norm, existed = false)
            }
        }
        val cp = Checkpoint(
            id = UUID.randomUUID().toString().take(12),
            chatId = chatId,
            toolName = toolName,
            summary = summary,
            createdAt = System.currentTimeMillis(),
            snapshots = snaps,
        )
        fileOf(chatId, cp.id).writeText(NvidiaApi.JSON.encodeToString(cp))
        cp
    }

    suspend fun get(chatId: Long, checkpointId: String): Checkpoint? = withContext(Dispatchers.IO) {
        val f = fileOf(chatId, checkpointId)
        if (!f.exists()) return@withContext null
        runCatching { NvidiaApi.JSON.decodeFromString<Checkpoint>(f.readText()) }.getOrNull()
    }

    suspend fun list(chatId: Long): List<Checkpoint> = withContext(Dispatchers.IO) {
        val dir = File(rootDir, chatId.toString())
        if (!dir.exists()) return@withContext emptyList()
        dir.listFiles()
            ?.filter { it.extension == "json" }
            ?.mapNotNull { runCatching { NvidiaApi.JSON.decodeFromString<Checkpoint>(it.readText()) }.getOrNull() }
            ?.sortedByDescending { it.createdAt }
            .orEmpty()
    }

    /** Bir kontrol noktasındaki tüm dosyaları değişiklik öncesi durumuna geri yükler. */
    suspend fun undo(chatId: Long, checkpointId: String, backend: WorkspaceBackend): Checkpoint = withContext(Dispatchers.IO) {
        val cp = get(chatId, checkpointId) ?: throw IllegalStateException("Yedek kaydı bulunamadı.")
        if (cp.undone) return@withContext cp
        for (snap in cp.snapshots) {
            if (snap.existed) {
                val bytes = Base64.getDecoder().decode(snap.base64Content)
                backend.writeBytes(snap.path, bytes)
            } else {
                if (backend.exists(snap.path)) backend.delete(snap.path)
            }
        }
        val updated = cp.copy(undone = true)
        fileOf(chatId, cp.id).writeText(NvidiaApi.JSON.encodeToString(updated))
        updated
    }

    suspend fun deleteForChat(chatId: Long) = withContext(Dispatchers.IO) {
        File(rootDir, chatId.toString()).deleteRecursively()
    }

    suspend fun totalBytes(): Long = withContext(Dispatchers.IO) {
        if (!rootDir.exists()) return@withContext 0L
        rootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun pruneOrphans(existingChatIds: Set<Long>): Int = withContext(Dispatchers.IO) {
        if (!rootDir.exists()) return@withContext 0
        var removed = 0
        rootDir.listFiles()?.forEach { dir ->
            val id = dir.name.toLongOrNull()
            if (id != null && id !in existingChatIds) {
                if (dir.deleteRecursively()) removed++
            }
        }
        removed
    }
}
