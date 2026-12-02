package com.kutu.chat.domain.agent

import com.kutu.chat.data.workspace.WorkspaceBackend

/**
 * Kotlin, Java, Dart/Flutter, Python, JS/TS, Go, Rust ve C/C++ dosyalarından
 * sınıf, arayüz, struct ve fonksiyon/metot imzalarını satır numaralarıyla çıkarır.
 * Büyük projelerde tüm dosyayı okumadan kod haritası çıkarmak için çok az token harcar.
 */
object CodeOutline {
    private val CODE_EXTENSIONS = setOf(
        "kt", "kts", "java", "dart", "py", "js", "jsx", "ts", "tsx", "go", "rs", "c", "cc", "cpp", "h", "hpp", "cs", "swift",
    )

    private val KOTLIN_JAVA_DART = Regex(
        """^\s*(?:(?:public|private|protected|internal|open|abstract|final|sealed|data|enum|annotation|inner|override|suspend|inline|operator|infix|tailrec|external|static|synchronized|async|lateinit|const)\s+)*(?:(class|interface|object|enum\s+class|mixin|extension|typedef)\s+[A-Za-z_]\w*[^\n{;]*|(fun)\s+(?:<[^>]+>\s*)?[A-Za-z_][\w.<>?]*\s*\([^)]*\)[^{=]*|([A-Za-z_][\w<>?,\s]*\s+)?([A-Za-z_]\w*)\s*\([^;)]*\)\s*(?:async\s*)?\{)""",
    )
    private val PYTHON = Regex("""^(\s*)(?:async\s+)?(def|class)\s+[A-Za-z_]\w*[^:\n]*:""")
    private val JS_TS = Regex(
        """^\s*(?:export\s+)?(?:default\s+)?(?:declare\s+)?(?:abstract\s+)?(?:async\s+)?(?:(class|interface|type|enum|function)\s+[A-Za-z_]\w*[^\n{;]*|(?:const|let|var)\s+[A-Za-z_]\w*\s*=\s*(?:async\s*)?\([^)]*\)\s*=>)""",
    )
    private val GO = Regex("""^\s*(?:func\s+(?:\([^)]+\)\s*)?[A-Za-z_]\w*\s*\([^)]*\)[^{]*|type\s+[A-Za-z_]\w*\s+(?:struct|interface)\b)""")
    private val RUST = Regex("""^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(?:unsafe\s+)?(fn|struct|enum|trait|impl|mod)\s+[A-Za-z_][^\n{;]*""")

    private val CONTROL_KEYWORDS = setOf("if", "for", "while", "when", "switch", "catch", "synchronized", "return", "else", "try", "do")

    fun outlineFile(path: String, content: String, maxSymbols: Int = 120): List<String> {
        val ext = path.substringAfterLast('.', "").lowercase()
        val lines = content.split('\n')
        val symbols = ArrayList<String>()
        for (idx in lines.indices) {
            if (symbols.size >= maxSymbols) break
            val raw = lines[idx]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                continue
            }
            val matched = when (ext) {
                "py" -> PYTHON.containsMatchIn(raw)
                "js", "jsx", "ts", "tsx" -> JS_TS.containsMatchIn(raw)
                "go" -> GO.containsMatchIn(raw)
                "rs" -> RUST.containsMatchIn(raw)
                else -> matchesJvmOrDart(trimmed)
            }
            if (matched) {
                val indent = if (raw.takeWhile { it == ' ' || it == '\t' }.length >= 4) "  " else ""
                val sig = trimmed.substringBefore('{').trim().take(120)
                symbols.add("${idx + 1}: $indent$sig")
            }
        }
        return symbols
    }

    private fun matchesJvmOrDart(trimmed: String): Boolean {
        val firstWord = trimmed.takeWhile { it.isLetterOrDigit() || it == '_' }
        if (firstWord in CONTROL_KEYWORDS) return false
        if (trimmed.startsWith("@") || trimmed.startsWith("import ") || trimmed.startsWith("package ") || trimmed.startsWith("val ") || trimmed.startsWith("var ")) {
            return false
        }
        if (trimmed.startsWith("class ") || trimmed.startsWith("interface ") || trimmed.startsWith("object ") ||
            trimmed.startsWith("enum ") || trimmed.startsWith("sealed ") || trimmed.startsWith("data class ") ||
            trimmed.startsWith("abstract class ") || trimmed.startsWith("mixin ") || trimmed.startsWith("extension ") ||
            Regex("""^(?:(?:public|private|protected|internal|override|suspend|inline|open|abstract|static|final)\s+)*fun\s+""").containsMatchIn(trimmed)
        ) {
            return true
        }
        // Java / Dart / C# / C++ metot imzaları (en az dönüş tipi + ad + parantez + '{')
        if (trimmed.endsWith("{") && "(" in trimmed && ")" in trimmed && !trimmed.contains("=")) {
            val beforeParen = trimmed.substringBefore('(').trim()
            val name = beforeParen.substringAfterLast(' ').substringAfterLast('.').trim()
            if (name.isNotEmpty() && name !in CONTROL_KEYWORDS && name.first().let { it.isLetter() || it == '_' } && beforeParen.contains(' ')) {
                return KOTLIN_JAVA_DART.containsMatchIn(trimmed)
            }
        }
        return false
    }

    suspend fun outline(backend: WorkspaceBackend, path: String = "", maxFiles: Int = 40): String {
        val norm = WorkspaceBackend.normalizeRelative(path)
        if (norm.isNotEmpty() && backend.exists(norm) && !backend.isDirectory(norm)) {
            val content = backend.readFile(norm)
            val syms = outlineFile(norm, content, maxSymbols = 200)
            return if (syms.isEmpty()) "# $norm\n(Sınıf veya fonksiyon sembolü bulunamadı)"
            else "# $norm\n" + syms.joinToString("\n")
        }
        val files = backend.walkFiles(norm, maxFiles = 600)
            .filter { it.name.substringAfterLast('.', "").lowercase() in CODE_EXTENSIONS && it.size <= 350_000 }
            .take(maxFiles)
        if (files.isEmpty()) return "Kod dosyası bulunamadı: ${norm.ifBlank { "." }}"
        return buildString {
            var shown = 0
            for (f in files) {
                val content = runCatching { backend.readFile(f.path, 350_000) }.getOrNull() ?: continue
                val syms = outlineFile(f.path, content, maxSymbols = 30)
                if (syms.isEmpty()) continue
                shown++
                append("## ").append(f.path).append('\n')
                syms.forEach { append("  ").append(it).append('\n') }
            }
            if (shown == 0) append("Taranan ${files.size} dosyada sınıf/fonksiyon sembolü bulunamadı.")
        }.trimEnd()
    }
}
