package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.workspace.WorkspaceBackend
import java.io.File
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Projeyi Termux'un kendi klasöründe (`~/kutu-projects/<ad>`) bir aynada çalıştırır.
 *
 * Neden: telefon depolaması (`/storage/emulated/0`) dosya çalıştırmaya kapalıdır (`./gradlew` izin hatası verir), yavaştır ve
 * Termux'un depolama iznini ister; uygulama içi projelere ise Termux hiç erişemez. Ayna bu üçünü de çözer:
 *
 * 1. Komuttan önce: projede değişen dosyalar köprü üzerinden aynaya yazılır (Termux'un depolama izni gerekmez).
 * 2. Komut aynada çalışır.
 * 3. Komuttan sonra: aynada değişen/yeni kaynak dosyalar projeye geri yazılır, komutun sildikleri projeden silinir.
 *    `build`, `.gradle`, `node_modules` gibi çıktı klasörleri yalnızca aynada kalır.
 *
 * Hangi dosyanın aynaya ne zaman gönderildiği [stateDir] altında saklanır; böylece yalnızca değişenler gönderilir.
 */
class TermuxMirror(
    private val bridge: TermuxBridge,
    private val stateDir: File,
    private val termuxHome: String = TERMUX_HOME,
) {
    private val locks = HashMap<String, Mutex>()

    /** Eşitleme özeti (kullanıcıya ve modele gösterilir). */
    data class SyncReport(
        val pushed: Int = 0,
        val deletedInMirror: Int = 0,
        val pulled: List<String> = emptyList(),
        val deletedInProject: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
    ) {
        fun summary(): String = buildString {
            append("[Ayna eşitleme: ↑$pushed")
            if (deletedInMirror > 0) append(" (−$deletedInMirror)")
            append(" · ↓${pulled.size}")
            if (deletedInProject.isNotEmpty()) append(" (−${deletedInProject.size})")
            append("]")
            if (pulled.isNotEmpty()) append("\nProjeye geri yazılan: ").append(pulled.take(15).joinToString()).append(if (pulled.size > 15) " …" else "")
            if (deletedInProject.isNotEmpty()) append("\nProjeden silinen: ").append(deletedInProject.take(15).joinToString())
            if (skipped.isNotEmpty()) append("\nÇok büyük olduğu için geri yazılmayan: ").append(skipped.take(10).joinToString())
            warnings.forEach { append("\n").append(it) }
        }
    }

    /** Termux içindeki ayna klasörü (mutlak yol). */
    fun rootFor(workspaceKey: String, workspaceName: String): String = "$termuxHome/kutu-projects/${slug(workspaceKey, workspaceName)}"

    /**
     * Aynayı hazırlar, [run]'ı aynada çalıştırır ve değişiklikleri projeye geri yazar.
     * [run] aynanın mutlak yolunu alır. Eşitleme hatası komutu engellemez değil: aynaya yazılamazsa istisna fırlar.
     */
    suspend fun <T> runSynced(
        backend: WorkspaceBackend,
        workspaceKey: String,
        workspaceName: String,
        url: String,
        token: String,
        run: suspend (mirrorRoot: String) -> T,
    ): Pair<T, SyncReport> {
        val key = slug(workspaceKey, workspaceName)
        val lock = synchronized(locks) { locks.getOrPut(key) { Mutex() } }
        return lock.withLock {
            val root = rootFor(workspaceKey, workspaceName)
            val state = loadState(key)
            val warnings = ArrayList<String>()

            // 1) Proje → ayna
            val files = backend.walkFiles("", maxFiles = MAX_FILES)
            if (files.size >= MAX_FILES) warnings += "Uyarı: proje $MAX_FILES dosyadan büyük; yalnızca ilk $MAX_FILES dosya eşitlendi."
            val mirrorNow = bridge.mirrorScan(url, token, root, sinceSec = Double.MAX_VALUE).all.toHashSet()
            val toPush = files.filter { f -> state[f.path] != stamp(f.size, f.lastModified) || f.path !in mirrorNow }
            val projectPaths = files.map { it.path }.toHashSet()
            val toDelete = state.keys.filter { it !in projectPaths && it in mirrorNow }
            var pushed = 0
            val batch = ArrayList<MirrorFile>()
            var batchBytes = 0L
            suspend fun flush(deletes: List<String> = emptyList()) {
                if (batch.isEmpty() && deletes.isEmpty()) return
                bridge.mirrorPush(url, token, MirrorPushRequest(root, batch.toList(), deletes))
                pushed += batch.size
                batch.clear()
                batchBytes = 0
            }
            for (f in toPush) {
                if (f.size > MAX_PUSH_FILE) {
                    warnings += "Uyarı: ${f.path} (${f.size / 1_000_000} MB) aynaya gönderilmedi (çok büyük)."
                    continue
                }
                val bytes = runCatching { backend.readBytes(f.path, maxBytes = MAX_PUSH_FILE.toInt()) }.getOrNull() ?: continue
                batch += MirrorFile(f.path, Base64.getEncoder().encodeToString(bytes), f.lastModified.takeIf { it > 0 })
                batchBytes += bytes.size
                state[f.path] = stamp(f.size, f.lastModified)
                if (batchBytes >= BATCH_BYTES) flush()
            }
            flush(toDelete)
            toDelete.forEach { state.remove(it) }
            saveState(key, state)

            // 2) Komut
            val startedSec = System.currentTimeMillis() / 1000.0 - 1.0
            val result = run(root)

            // 3) Ayna → proje
            val after = bridge.mirrorScan(url, token, root, sinceSec = startedSec)
            val pulled = ArrayList<String>()
            for (mf in after.changed) {
                val rel = runCatching { WorkspaceBackend.normalizeRelative(mf.p) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
                val bytes = runCatching { Base64.getDecoder().decode(mf.b64) }.getOrNull() ?: continue
                val existing = if (rel in projectPaths) runCatching { backend.readBytes(rel, maxBytes = MAX_PUSH_FILE.toInt()) }.getOrNull() else null
                if (existing != null && existing.contentEquals(bytes)) continue
                runCatching { backend.writeBytes(rel, bytes) }.onSuccess {
                    pulled += rel
                    backend.fileInfo(rel)?.let { info -> state[rel] = stamp(info.size, info.lastModified) }
                }.onFailure { warnings += "Uyarı: $rel projeye yazılamadı (${it.message})." }
            }
            val afterAll = after.all.toHashSet()
            val gone = state.keys.filter { it in projectPaths && it !in afterAll && after.exists }
            val deletedInProject = ArrayList<String>()
            if (gone.size > MAX_PROPAGATED_DELETES) {
                warnings += "Uyarı: komut aynada ${gone.size} dosya sildi; güvenlik için projeden silinmedi."
            } else {
                for (rel in gone) {
                    if (runCatching { backend.delete(rel) }.getOrDefault(false)) {
                        deletedInProject += rel
                        state.remove(rel)
                    }
                }
            }
            saveState(key, state)
            result to SyncReport(pushed, toDelete.size, pulled, deletedInProject, after.skipped, warnings)
        }
    }

    private fun stamp(size: Long, modified: Long) = "$size:$modified"

    private fun stateFile(key: String) = File(stateDir, "$key.json")

    private fun loadState(key: String): HashMap<String, String> = runCatching {
        HashMap(NvidiaApi.JSON.decodeFromString(STATE_SERIALIZER, stateFile(key).readText()))
    }.getOrDefault(HashMap())

    private fun saveState(key: String, state: Map<String, String>) {
        runCatching {
            stateDir.mkdirs()
            stateFile(key).writeText(NvidiaApi.JSON.encodeToString(STATE_SERIALIZER, state))
        }
    }

    companion object {
        const val TERMUX_HOME = "/data/data/com.termux/files/home"
        private const val MAX_FILES = 20_000
        private const val MAX_PUSH_FILE = 25_000_000L
        private const val BATCH_BYTES = 3_000_000L
        private const val MAX_PROPAGATED_DELETES = 40
        private val STATE_SERIALIZER = MapSerializer(String.serializer(), String.serializer())

        /** Klasör adı: okunur ad + çalışma alanı kimliğinin kısa özeti (aynı adlı iki proje karışmasın). */
        fun slug(workspaceKey: String, workspaceName: String): String {
            val base = java.text.Normalizer.normalize(workspaceName.ifBlank { "proje" }, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .replace('ı', 'i').replace('İ', 'I')
                .replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').lowercase().take(40).ifBlank { "proje" }
            val hash = Integer.toHexString(workspaceKey.hashCode()).padStart(8, '0').take(8)
            return "$base-$hash"
        }
    }
}
