package com.kutu.chat.domain.agent

/** `android_run` için yardımcılar: paket adı bulma, derleme hatası özeti, çökme izi ayıklama. */
object AndroidRunSupport {
    private val APP_ID = Regex("""applicationId\s*(?:=|\s)\s*["']([\w.]+)["']""")
    private val NAMESPACE = Regex("""namespace\s*(?:=|\s)\s*["']([\w.]+)["']""")
    private val MANIFEST_PKG = Regex("""<manifest[^>]*\spackage\s*=\s*["']([\w.]+)["']""")

    /** app/build.gradle(.kts) → applicationId, yoksa namespace, yoksa manifest `package`. */
    suspend fun detectPackage(read: suspend (String) -> String?): String {
        for (module in listOf("app", ".")) {
            for (f in listOf("build.gradle.kts", "build.gradle")) {
                val text = read(if (module == ".") f else "$module/$f") ?: continue
                APP_ID.find(text)?.let { return it.groupValues[1] }
                NAMESPACE.find(text)?.let { return it.groupValues[1] }
            }
        }
        for (m in listOf("app/src/main/AndroidManifest.xml", "src/main/AndroidManifest.xml", "AndroidManifest.xml")) {
            read(m)?.let { MANIFEST_PKG.find(it) }?.let { return it.groupValues[1] }
        }
        return ""
    }

    private val ERROR_LINE = Regex("""^(e: |w: .*error|.*error:|.*\berror\b.*\.(kt|java|xml):|FAILURE:|\* What went wrong|> Task .* FAILED|Execution failed|Caused by:|AAPT: error|Unresolved reference|Could not )""", RegexOption.IGNORE_CASE)

    /** Gradle çıktısından önce hata satırlarını, ardından son satırları verir (modelin bağlamı şişmesin). */
    fun buildFailureDigest(output: String, maxChars: Int = 6000): String {
        val lines = output.lines()
        val errors = lines.filter { ERROR_LINE.containsMatchIn(it.trim()) }.distinct().take(40)
        val tail = lines.filter { it.isNotBlank() }.takeLast(25)
        return buildString {
            if (errors.isNotEmpty()) append("Hatalar:\n").append(errors.joinToString("\n")).append("\n\n")
            append("Son satırlar:\n").append(tail.joinToString("\n"))
        }.take(maxChars)
    }

    /** Çökme tamponundan bu paketin son FATAL EXCEPTION bloğunu ayıklar; yoksa boş döner. */
    fun crashTrace(logcat: String, pkg: String, maxLines: Int = 45): String {
        val lines = logcat.lines()
        val start = lines.indexOfLast { "FATAL EXCEPTION" in it }
        if (start < 0) return ""
        val block = lines.drop(start).take(120)
        if (pkg.isNotBlank() && block.none { pkg in it }) return ""
        return block.filter { it.isNotBlank() }.take(maxLines).joinToString("\n")
    }
}
