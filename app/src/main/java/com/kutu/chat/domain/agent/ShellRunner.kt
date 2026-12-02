package com.kutu.chat.domain.agent

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ShellResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
)

/**
 * Android üzerinde (`/system/bin/sh` veya sistemdeki `/bin/sh`) proje kök klasöründe komut çalıştırır.
 * Zaman aşımı, çıktı sınırı ve tehlikeli kök komut koruması içerir.
 */
object ShellRunner {
    private const val MAX_OUTPUT_CHARS = 16_000

    private val DANGEROUS_PATTERNS = listOf(
        Regex("""\brm\s+(-[a-zA-Z]*r[a-zA-Z]*f|-[a-zA-Z]*f[a-zA-Z]*r)\s+/(?:\s|$)"""),
        Regex("""\bmkfs\b"""),
        Regex("""\bdd\s+if=/dev/(zero|random|urandom)\s+of=/dev/"""),
        Regex("""\breboot\b|\bshutdown\b"""),
        Regex(""":\(\)\s*\{\s*:\|\:&\s*\};:"""),
    )

    fun checkDangerous(command: String): String? {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return "Komut boş olamaz."
        for (p in DANGEROUS_PATTERNS) {
            if (p.containsMatchIn(trimmed)) {
                return "Güvenlik engeli: bu komut cihaz için tehlikeli göründüğünden reddedildi."
            }
        }
        return null
    }

    suspend fun run(
        command: String,
        workingDir: File,
        timeoutSeconds: Int = 20,
    ): ShellResult = withContext(Dispatchers.IO) {
        checkDangerous(command)?.let { return@withContext ShellResult(exitCode = -1, output = it) }
        val shell = listOf("/system/bin/sh", "/bin/sh").firstOrNull { File(it).exists() } ?: "sh"
        val timeout = timeoutSeconds.coerceIn(1, 60).toLong()
        val process = ProcessBuilder(shell, "-c", command)
            .directory(workingDir)
            .redirectErrorStream(true)
            .start()

        val buffer = StringBuilder()
        val readerThread = Thread {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val chunk = CharArray(2048)
                    while (true) {
                        val n = reader.read(chunk)
                        if (n < 0) break
                        synchronized(buffer) {
                            if (buffer.length < MAX_OUTPUT_CHARS) {
                                val take = minOf(n, MAX_OUTPUT_CHARS - buffer.length)
                                buffer.append(chunk, 0, take)
                            }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(timeout, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            readerThread.join(1000)
            val partial = synchronized(buffer) { buffer.toString() }
            return@withContext ShellResult(
                exitCode = -1,
                output = (partial + "\n\n[Zaman aşımı: komut $timeout saniyede tamamlanmadığı için sonlandırıldı]").trim(),
                timedOut = true,
            )
        }
        readerThread.join(2000)
        val out = synchronized(buffer) { buffer.toString() }
        val truncatedNote = if (out.length >= MAX_OUTPUT_CHARS) "\n… [çıktı $MAX_OUTPUT_CHARS karakterle sınırlandı]" else ""
        ShellResult(exitCode = process.exitValue(), output = (out + truncatedNote).trimEnd())
    }
}
