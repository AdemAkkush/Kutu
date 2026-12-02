package com.kutu.chat.data.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.documentfile.provider.DocumentFile
import com.kutu.chat.data.api.NvidiaApi
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

enum class WorkspaceKind {
    /** Uygulamanın kendi özel klasöründe saklanan proje (ek izin gerekmez, shell destekli). */
    INTERNAL,
    /** Android Klasör Seçici (SAF / OpenDocumentTree) ile seçilen klasör. */
    SAF_TREE,
    /** Doğrudan dosya sistemi yolu (/storage/emulated/0/...; "Tüm Dosyalara Erişim" ile). */
    DIRECT_PATH,
}

@Serializable
data class WorkspaceRef(
    val uri: String,
    val name: String,
    val kind: WorkspaceKind,
)

data class WorkspaceEntry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long = 0L,
    val lastModified: Long = 0L,
)

enum class ProjectTemplate(val label: String, val description: String) {
    EMPTY("Boş proje", "Sadece README.md ile başla"),
    KOTLIN("Kotlin", "Main.kt ve README.md"),
    PYTHON("Python", "main.py ve README.md"),
    WEB("Web (HTML/CSS/JS)", "index.html, style.css, app.js"),
}

class WorkspaceSecurityException(message: String) : IOException(message)

/** Telefondaki bir proje klasörü üzerinde dosya işlemleri soyutlaması (yerel File veya SAF). */
interface WorkspaceBackend {
    val rootDisplayPath: String
    /** Doğrudan POSIX dosya sistemi erişimi varsa kök dizin (shell çalıştırma için). */
    val nativeDir: File?

    suspend fun listDir(relativePath: String = "", maxDepth: Int = 2, maxEntries: Int = 200): List<WorkspaceEntry>
    suspend fun readBytes(relativePath: String, maxBytes: Int = MAX_READ_BYTES): ByteArray
    suspend fun readFile(relativePath: String, maxBytes: Int = MAX_READ_BYTES): String
    suspend fun writeBytes(relativePath: String, bytes: ByteArray)
    suspend fun writeFile(relativePath: String, content: String)
    suspend fun delete(relativePath: String): Boolean
    suspend fun move(fromPath: String, toPath: String): Boolean
    suspend fun exists(relativePath: String): Boolean
    suspend fun isDirectory(relativePath: String): Boolean
    suspend fun fileInfo(relativePath: String): WorkspaceEntry?
    suspend fun walkFiles(relativePath: String = "", maxFiles: Int = 500): List<WorkspaceEntry>

    companion object {
        const val MAX_READ_BYTES = 1_500_000
        val IGNORED_DIRS = setOf(".git", ".gradle", "build", "node_modules", ".idea", "__pycache__", ".venv", "venv", "dist", "target")

        /** Göreli yolu temizler; kök dışına çıkan (..) veya geçersiz yolları reddeder. */
        fun normalizeRelative(raw: String): String {
            val unified = raw.trim().replace('\\', '/')
            if (unified.startsWith("/") || unified.contains('\u0000')) {
                throw WorkspaceSecurityException("Geçersiz yol: '$raw'. Yalnızca proje içi göreli yollar kullanılabilir.")
            }
            val cleaned = unified.removePrefix("./").trim('/')
            if (cleaned.isEmpty() || cleaned == ".") return ""
            val segments = cleaned.split('/').filter { it.isNotEmpty() }
            val stack = ArrayList<String>()
            for (seg in segments) {
                when (seg) {
                    "." -> continue
                    ".." -> {
                        if (stack.isEmpty()) {
                            throw WorkspaceSecurityException("Güvenlik engeli: '$raw' proje klasörünün dışına çıkıyor.")
                        }
                        stack.removeAt(stack.lastIndex)
                    }
                    else -> stack.add(seg)
                }
            }
            return stack.joinToString("/")
        }

        fun looksBinary(bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return false
            val limit = minOf(bytes.size, 8192)
            var weird = 0
            for (i in 0 until limit) {
                val b = bytes[i].toInt() and 0xFF
                if (b == 0) return true
                if (b < 9 || (b in 14..31 && b != 27)) weird++
            }
            return weird > limit * 0.15
        }
    }
}

/** Doğrudan [java.io.File] üzerinde çalışan hızlı çalışma alanı arka ucu (uygulama içi veya doğrudan depolama). */
class FileWorkspaceBackend(private val rootDir: File) : WorkspaceBackend {
    private val canonicalRoot: File by lazy { rootDir.canonicalFile }

    override val rootDisplayPath: String get() = rootDir.absolutePath
    override val nativeDir: File get() = canonicalRoot

    private fun resolveSafe(relativePath: String): File {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        val target = if (norm.isEmpty()) canonicalRoot else File(canonicalRoot, norm)
        val canonical = target.canonicalFile
        val rootPath = canonicalRoot.path
        val targetPath = canonical.path
        if (targetPath != rootPath && !targetPath.startsWith(rootPath + File.separator)) {
            throw WorkspaceSecurityException("Güvenlik engeli: '$relativePath' proje klasörünün dışına çıkıyor.")
        }
        return canonical
    }

    private fun toRelative(file: File): String {
        val rootPath = canonicalRoot.path
        val path = file.canonicalPath
        return if (path == rootPath) "" else path.removePrefix(rootPath).trimStart(File.separatorChar).replace(File.separatorChar, '/')
    }

    override suspend fun listDir(relativePath: String, maxDepth: Int, maxEntries: Int): List<WorkspaceEntry> = withContext(Dispatchers.IO) {
        val dir = resolveSafe(relativePath)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
        val out = ArrayList<WorkspaceEntry>()
        val depthLimit = maxDepth.coerceIn(1, 6)
        fun walk(current: File, depth: Int) {
            if (out.size >= maxEntries) return
            val children = current.listFiles()?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }) ?: return
            for (child in children) {
                if (out.size >= maxEntries) return
                if (child.isDirectory && child.name in WorkspaceBackend.IGNORED_DIRS) continue
                out.add(
                    WorkspaceEntry(
                        path = toRelative(child),
                        name = child.name,
                        isDir = child.isDirectory,
                        size = if (child.isDirectory) 0L else child.length(),
                        lastModified = child.lastModified(),
                    ),
                )
                if (child.isDirectory && depth < depthLimit) walk(child, depth + 1)
            }
        }
        walk(dir, 1)
        out
    }

    override suspend fun readBytes(relativePath: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        val file = resolveSafe(relativePath)
        if (!file.exists()) throw IOException("Dosya bulunamadı: $relativePath")
        if (file.isDirectory) throw IOException("Bu bir klasör, dosya değil: $relativePath")
        if (file.length() > maxBytes) {
            throw IOException("Dosya çok büyük (${file.length()} bayt, sınır $maxBytes bayt): $relativePath")
        }
        file.readBytes()
    }

    override suspend fun readFile(relativePath: String, maxBytes: Int): String = withContext(Dispatchers.IO) {
        val bytes = readBytes(relativePath, maxBytes)
        if (WorkspaceBackend.looksBinary(bytes)) {
            throw IOException("İkili (binary) dosya metin olarak okunamaz: $relativePath")
        }
        bytes.toString(Charsets.UTF_8)
    }

    override suspend fun writeBytes(relativePath: String, bytes: ByteArray): Unit = withContext(Dispatchers.IO) {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        if (norm.isEmpty()) throw WorkspaceSecurityException("Proje kök klasörünün üzerine yazılamaz.")
        val file = resolveSafe(norm)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    override suspend fun writeFile(relativePath: String, content: String) {
        writeBytes(relativePath, content.toByteArray(Charsets.UTF_8))
    }

    override suspend fun delete(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        if (norm.isEmpty()) throw WorkspaceSecurityException("Proje kök klasörü silinemez.")
        val file = resolveSafe(norm)
        if (!file.exists()) return@withContext false
        if (file.isDirectory) file.deleteRecursively() else file.delete()
    }

    override suspend fun move(fromPath: String, toPath: String): Boolean = withContext(Dispatchers.IO) {
        val fromNorm = WorkspaceBackend.normalizeRelative(fromPath)
        val toNorm = WorkspaceBackend.normalizeRelative(toPath)
        if (fromNorm.isEmpty() || toNorm.isEmpty()) throw WorkspaceSecurityException("Geçersiz taşıma yolu.")
        val src = resolveSafe(fromNorm)
        val dst = resolveSafe(toNorm)
        if (!src.exists()) throw IOException("Kaynak bulunamadı: $fromPath")
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return@withContext true
        // Farklı bağlama noktaları için kopyala + sil
        if (src.isDirectory) {
            src.copyRecursively(dst, overwrite = true) && src.deleteRecursively()
        } else {
            src.copyTo(dst, overwrite = true)
            src.delete()
        }
    }

    override suspend fun exists(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        resolveSafe(relativePath).exists()
    }

    override suspend fun isDirectory(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        resolveSafe(relativePath).isDirectory
    }

    override suspend fun fileInfo(relativePath: String): WorkspaceEntry? = withContext(Dispatchers.IO) {
        val f = resolveSafe(relativePath)
        if (!f.exists()) null
        else WorkspaceEntry(toRelative(f), f.name, f.isDirectory, if (f.isDirectory) 0L else f.length(), f.lastModified())
    }

    override suspend fun walkFiles(relativePath: String, maxFiles: Int): List<WorkspaceEntry> = withContext(Dispatchers.IO) {
        val dir = resolveSafe(relativePath)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
        val out = ArrayList<WorkspaceEntry>()
        fun walk(current: File) {
            if (out.size >= maxFiles) return
            val children = current.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            for (child in children) {
                if (out.size >= maxFiles) return
                if (child.isDirectory) {
                    if (child.name in WorkspaceBackend.IGNORED_DIRS) continue
                    walk(child)
                } else {
                    out.add(WorkspaceEntry(toRelative(child), child.name, false, child.length(), child.lastModified()))
                }
            }
        }
        walk(dir)
        out
    }
}

/** Android SAF (`OpenDocumentTree`) ağaç URI'si üzerinde çalışan çalışma alanı arka ucu. */
class SafWorkspaceBackend(
    private val context: Context,
    private val treeUri: Uri,
    override val rootDisplayPath: String = treeUri.toString(),
) : WorkspaceBackend {
    override val nativeDir: File? = null

    private fun rootDoc(): DocumentFile =
        DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Klasör erişimi açılamadı (SAF izni geçersiz olabilir).")

    private fun findDoc(relativePath: String): DocumentFile? {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        var current = rootDoc()
        if (norm.isEmpty()) return current
        for (segment in norm.split('/')) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun ensureParentDir(relativePath: String): Pair<DocumentFile, String> {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        if (norm.isEmpty()) throw WorkspaceSecurityException("Kök klasöre doğrudan yazılamaz.")
        val parts = norm.split('/')
        var dir = rootDoc()
        for (i in 0 until parts.lastIndex) {
            val seg = parts[i]
            val existing = dir.findFile(seg)
            dir = when {
                existing != null && existing.isDirectory -> existing
                existing != null -> throw IOException("'$seg' bir klasör değil.")
                else -> dir.createDirectory(seg) ?: throw IOException("Klasör oluşturulamadı: $seg")
            }
        }
        return dir to parts.last()
    }

    override suspend fun listDir(relativePath: String, maxDepth: Int, maxEntries: Int): List<WorkspaceEntry> = withContext(Dispatchers.IO) {
        val start = findDoc(relativePath) ?: return@withContext emptyList()
        if (!start.isDirectory) return@withContext emptyList()
        val prefix = WorkspaceBackend.normalizeRelative(relativePath)
        val out = ArrayList<WorkspaceEntry>()
        val depthLimit = maxDepth.coerceIn(1, 5)
        fun walk(doc: DocumentFile, rel: String, depth: Int) {
            if (out.size >= maxEntries) return
            val children = doc.listFiles().sortedWith(compareBy<DocumentFile> { !it.isDirectory }.thenBy { it.name.orEmpty().lowercase() })
            for (child in children) {
                if (out.size >= maxEntries) return
                val name = child.name ?: continue
                if (child.isDirectory && name in WorkspaceBackend.IGNORED_DIRS) continue
                val childRel = if (rel.isEmpty()) name else "$rel/$name"
                out.add(WorkspaceEntry(childRel, name, child.isDirectory, if (child.isDirectory) 0L else child.length(), child.lastModified()))
                if (child.isDirectory && depth < depthLimit) walk(child, childRel, depth + 1)
            }
        }
        walk(start, prefix, 1)
        out
    }

    override suspend fun readBytes(relativePath: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        val doc = findDoc(relativePath) ?: throw IOException("Dosya bulunamadı: $relativePath")
        if (doc.isDirectory) throw IOException("Bu bir klasör, dosya değil: $relativePath")
        if (doc.length() > maxBytes) throw IOException("Dosya çok büyük (${doc.length()} bayt): $relativePath")
        val input = context.contentResolver.openInputStream(doc.uri) ?: throw IOException("Dosya okunamadı: $relativePath")
        input.use { it.readBytes() }
    }

    override suspend fun readFile(relativePath: String, maxBytes: Int): String = withContext(Dispatchers.IO) {
        val bytes = readBytes(relativePath, maxBytes)
        if (WorkspaceBackend.looksBinary(bytes)) throw IOException("İkili (binary) dosya metin olarak okunamaz: $relativePath")
        bytes.toString(Charsets.UTF_8)
    }

    override suspend fun writeBytes(relativePath: String, bytes: ByteArray): Unit = withContext(Dispatchers.IO) {
        val (parent, name) = ensureParentDir(relativePath)
        val existing = parent.findFile(name)
        val target = when {
            existing != null && !existing.isDirectory -> existing
            existing != null -> throw IOException("Aynı adda bir klasör var: $relativePath")
            else -> parent.createFile("application/octet-stream", name)
                ?: throw IOException("Dosya oluşturulamadı: $relativePath")
        }
        val out = context.contentResolver.openOutputStream(target.uri, "wt")
            ?: context.contentResolver.openOutputStream(target.uri)
            ?: throw IOException("Dosyaya yazılamadı: $relativePath")
        out.use { it.write(bytes) }
    }

    override suspend fun writeFile(relativePath: String, content: String) {
        writeBytes(relativePath, content.toByteArray(Charsets.UTF_8))
    }

    override suspend fun delete(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        if (norm.isEmpty()) throw WorkspaceSecurityException("Proje kök klasörü silinemez.")
        findDoc(norm)?.delete() == true
    }

    override suspend fun move(fromPath: String, toPath: String): Boolean = withContext(Dispatchers.IO) {
        val src = findDoc(fromPath) ?: throw IOException("Kaynak bulunamadı: $fromPath")
        if (src.isDirectory) throw IOException("SAF modunda klasör taşıma desteklenmiyor; tek tek dosyaları taşıyın.")
        val bytes = readBytes(fromPath, WorkspaceBackend.MAX_READ_BYTES * 4)
        writeBytes(toPath, bytes)
        src.delete()
    }

    override suspend fun exists(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        findDoc(relativePath) != null
    }

    override suspend fun isDirectory(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        findDoc(relativePath)?.isDirectory == true
    }

    override suspend fun fileInfo(relativePath: String): WorkspaceEntry? = withContext(Dispatchers.IO) {
        val norm = WorkspaceBackend.normalizeRelative(relativePath)
        val doc = findDoc(norm) ?: return@withContext null
        WorkspaceEntry(norm, doc.name.orEmpty(), doc.isDirectory, if (doc.isDirectory) 0L else doc.length(), doc.lastModified())
    }

    override suspend fun walkFiles(relativePath: String, maxFiles: Int): List<WorkspaceEntry> = withContext(Dispatchers.IO) {
        val start = findDoc(relativePath) ?: return@withContext emptyList()
        if (!start.isDirectory) return@withContext emptyList()
        val prefix = WorkspaceBackend.normalizeRelative(relativePath)
        val out = ArrayList<WorkspaceEntry>()
        fun walk(doc: DocumentFile, rel: String) {
            if (out.size >= maxFiles) return
            for (child in doc.listFiles().sortedBy { it.name.orEmpty().lowercase() }) {
                if (out.size >= maxFiles) return
                val name = child.name ?: continue
                val childRel = if (rel.isEmpty()) name else "$rel/$name"
                if (child.isDirectory) {
                    if (name in WorkspaceBackend.IGNORED_DIRS) continue
                    walk(child, childRel)
                } else {
                    out.add(WorkspaceEntry(childRel, name, false, child.length(), child.lastModified()))
                }
            }
        }
        walk(start, prefix)
        out
    }
}

/**
 * Telefondaki tüm çalışma alanlarını (uygulama içi projeler, Android SAF klasörleri ve doğrudan depolama yolları) yönetir.
 */
class WorkspaceManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("workspaces", Context.MODE_PRIVATE)
    val internalRoot: File = File(context.filesDir, "workspaces").apply { mkdirs() }

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { Environment.isExternalStorageManager() }.getOrDefault(false) else true

    fun allFilesAccessIntent(): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }

    fun listInternalWorkspaces(): List<WorkspaceRef> =
        internalRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            ?.map { WorkspaceRef(uri = it.absolutePath, name = it.name, kind = WorkspaceKind.INTERNAL) }
            .orEmpty()

    fun createInternalWorkspace(rawName: String, template: ProjectTemplate = ProjectTemplate.EMPTY): WorkspaceRef {
        val safe = rawName.trim().replace(Regex("[^A-Za-z0-9._\\-çğıöşüÇĞİÖŞÜ ]"), "_").ifBlank { "proje" }
        var dir = File(internalRoot, safe)
        var suffix = 2
        while (dir.exists()) {
            dir = File(internalRoot, "${safe}_$suffix")
            suffix++
        }
        dir.mkdirs()
        seedTemplate(dir, dir.name, template)
        val ref = WorkspaceRef(uri = dir.absolutePath, name = dir.name, kind = WorkspaceKind.INTERNAL)
        rememberRecent(ref)
        return ref
    }

    fun deleteInternalWorkspace(uri: String): Boolean {
        val target = File(uri).canonicalFile
        val root = internalRoot.canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return false
        val ok = target.deleteRecursively()
        if (ok) removeRecent(uri)
        return ok
    }

    /** Android SAF (`OpenDocumentTree`) ile seçilen klasörü kalıcı izinle kaydeder. */
    fun registerSafTree(treeUri: Uri): WorkspaceRef {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val name = doc?.name?.takeIf { it.isNotBlank() }
            ?: treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifBlank { "Klasör" }
            ?: "Klasör"
        val ref = WorkspaceRef(uri = treeUri.toString(), name = name, kind = WorkspaceKind.SAF_TREE)
        rememberRecent(ref)
        return ref
    }

    /** Doğrudan depolama yolunu (/storage/emulated/0/...) çalışma alanı olarak kaydeder. */
    fun registerDirectPath(path: String): WorkspaceRef {
        val dir = File(path.trim())
        if (!dir.exists() || !dir.isDirectory) {
            throw IOException("Klasör bulunamadı: $path")
        }
        val ref = WorkspaceRef(
            uri = dir.absolutePath,
            name = dir.name.ifBlank { dir.absolutePath },
            kind = if (dir.canonicalPath.startsWith(internalRoot.canonicalPath)) WorkspaceKind.INTERNAL else WorkspaceKind.DIRECT_PATH,
        )
        rememberRecent(ref)
        return ref
    }

    fun recentWorkspaces(): List<WorkspaceRef> {
        val raw = prefs.getString("recent", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { NvidiaApi.JSON.decodeFromString<List<WorkspaceRef>>(raw) }.getOrDefault(emptyList())
    }

    fun rememberRecent(ref: WorkspaceRef) {
        val next = (listOf(ref) + recentWorkspaces().filterNot { it.uri == ref.uri }).take(15)
        prefs.edit().putString("recent", NvidiaApi.JSON.encodeToString(next)).apply()
    }

    fun removeRecent(uri: String) {
        val next = recentWorkspaces().filterNot { it.uri == uri }
        prefs.edit().putString("recent", NvidiaApi.JSON.encodeToString(next)).apply()
    }

    fun kindOf(uri: String): WorkspaceKind = when {
        uri.startsWith("content://") -> WorkspaceKind.SAF_TREE
        uri.startsWith(internalRoot.absolutePath) -> WorkspaceKind.INTERNAL
        else -> WorkspaceKind.DIRECT_PATH
    }

    /**
     * Çalışma alanı URI'sini bir [WorkspaceBackend]'e dönüştürür.
     * Eğer SAF URI'si birincil depolamayı (`primary:...`) gösteriyorsa ve "Tüm Dosyalara Erişim" izni açıksa,
     * daha hızlı dosya I/O ve shell desteği için otomatik olarak [FileWorkspaceBackend]'e yükseltilir.
     */
    fun open(workspaceUri: String): WorkspaceBackend {
        if (workspaceUri.startsWith("content://")) {
            val uri = Uri.parse(workspaceUri)
            if (hasAllFilesAccess()) {
                resolvePrimaryStoragePath(uri)?.takeIf { it.exists() && it.isDirectory && it.canRead() }?.let { dir ->
                    return FileWorkspaceBackend(dir)
                }
            }
            val display = DocumentFile.fromTreeUri(context, uri)?.name ?: workspaceUri
            return SafWorkspaceBackend(context, uri, display)
        }
        val dir = File(workspaceUri.removePrefix("file://"))
        if (!dir.exists()) dir.mkdirs()
        return FileWorkspaceBackend(dir)
    }

    private fun resolvePrimaryStoragePath(treeUri: Uri): File? {
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val parts = docId.split(":", limit = 2)
        if (parts.size != 2 || !parts[0].equals("primary", ignoreCase = true)) return null
        val root = Environment.getExternalStorageDirectory()
        return if (parts[1].isBlank()) root else File(root, parts[1])
    }

    private fun seedTemplate(dir: File, name: String, template: ProjectTemplate) {
        File(dir, "README.md").writeText("# $name\n\nKutu Kodlama Ajanı ile oluşturuldu.\n")
        when (template) {
            ProjectTemplate.EMPTY -> Unit
            ProjectTemplate.KOTLIN -> {
                val src = File(dir, "src").apply { mkdirs() }
                File(src, "Main.kt").writeText(
                    """
                    fun main() {
                        println("Merhaba, $name!")
                    }
                    """.trimIndent() + "\n",
                )
            }
            ProjectTemplate.PYTHON -> {
                File(dir, "main.py").writeText(
                    """
                    def main():
                        print("Merhaba, $name!")


                    if __name__ == "__main__":
                        main()
                    """.trimIndent() + "\n",
                )
            }
            ProjectTemplate.WEB -> {
                File(dir, "index.html").writeText(
                    """
                    <!DOCTYPE html>
                    <html lang="tr">
                    <head>
                        <meta charset="UTF-8" />
                        <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                        <title>$name</title>
                        <link rel="stylesheet" href="style.css" />
                    </head>
                    <body>
                        <main>
                            <h1>$name</h1>
                            <button id="btn">Tıkla</button>
                        </main>
                        <script src="app.js"></script>
                    </body>
                    </html>
                    """.trimIndent() + "\n",
                )
                File(dir, "style.css").writeText(
                    """
                    body { font-family: system-ui, sans-serif; padding: 24px; background: #111318; color: #eef2f6; }
                    button { padding: 10px 18px; border-radius: 10px; border: none; background: #34d399; color: #052e23; font-weight: 600; }
                    """.trimIndent() + "\n",
                )
                File(dir, "app.js").writeText(
                    """
                    document.getElementById("btn")?.addEventListener("click", () => {
                        alert("Merhaba, $name!");
                    });
                    """.trimIndent() + "\n",
                )
            }
        }
    }
}
