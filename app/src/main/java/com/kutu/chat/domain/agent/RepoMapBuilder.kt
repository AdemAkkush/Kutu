package com.kutu.chat.domain.agent

import com.kutu.chat.data.workspace.WorkspaceBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bağlı projenin kompakt bir dosya ağacı + üst düzey sembol haritasını (Repo Map) üretir.
 * Ajanın ilk 5-10 adımda körlemesine `list_dir`/`find_files` çağırmadan doğru dosyalara
 * doğrudan gitmesini sağlar ve bağlam bütçesini korur.
 */
object RepoMapBuilder {
    private val IGNORED_DIRS = setOf(
        ".git", ".gradle", ".idea", "build", "node_modules", "__pycache__",
        ".venv", "venv", "dist", "out", "target", ".next", ".nuxt", ".cache", "coverage",
    )

    private val CODE_EXTENSIONS = setOf(
        "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "go", "rs", "dart", "swift", "c", "cpp", "h", "cs",
    )

    private val PRIORITY_ROOT_FILES = setOf(
        "README.md", "KUTU.md", "build.gradle.kts", "build.gradle", "settings.gradle.kts",
        "package.json", "tsconfig.json", "pyproject.toml", "requirements.txt", "Cargo.toml",
        "go.mod", "pubspec.yaml", "Dockerfile", "docker-compose.yml", "AndroidManifest.xml",
    )

    suspend fun build(
        backend: WorkspaceBackend,
        maxChars: Int = 4_200,
        maxFiles: Int = 120,
        maxOutlinedFiles: Int = 24,
    ): String = withContext(Dispatchers.IO) {
        val allFiles = runCatching { backend.walkFiles("", maxFiles = maxFiles) }
            .getOrDefault(emptyList())
            .filter { !it.isDir }
            .map { it.path }
            .filter { p -> p.split('/').none { it in IGNORED_DIRS } }
            .sortedBy { it.lowercase() }
        if (allFiles.isEmpty()) return@withContext ""

        val sb = StringBuilder()
        sb.appendLine("Files (${allFiles.size}${if (allFiles.size >= maxFiles) "+" else ""}):")
        val treeBudget = (maxChars * 0.45).toInt()
        for (path in allFiles) {
            if (sb.length + path.length + 4 > treeBudget) {
                sb.appendLine("... (use find_files/list_dir for more)")
                break
            }
            sb.appendLine("  $path")
        }

        // Önemli kaynak dosyaları için kompakt sembol özeti
        val codeFiles = allFiles.filter { p ->
            val ext = p.substringAfterLast('.', "").lowercase()
            ext in CODE_EXTENSIONS && !p.contains("/test/") && !p.contains("/androidTest/")
        }.sortedWith(
            compareBy<String>(
                { it.substringAfterLast('/') !in PRIORITY_ROOT_FILES },
                { it.count { c -> c == '/' } },
                { it.lowercase() },
            ),
        ).take(maxOutlinedFiles)

        if (codeFiles.isNotEmpty() && sb.length < maxChars - 200) {
            sb.appendLine("\nKey symbols:")
            for (path in codeFiles) {
                if (sb.length >= maxChars - 120) break
                val text = runCatching { backend.readFile(path, 24_000) }.getOrNull() ?: continue
                val symbolLines = CodeOutline.outlineFile(path, text, maxSymbols = 8)
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                if (symbolLines.isEmpty()) continue
                val block = buildString {
                    append(path).append(": ")
                    append(symbolLines.joinToString(" | ") { it.take(64) })
                }
                if (sb.length + block.length + 2 > maxChars) break
                sb.appendLine(block)
            }
        }

        sb.toString().trim().take(maxChars)
    }
}
