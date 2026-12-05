package com.kutu.chat.domain.agent

import com.kutu.chat.data.workspace.WorkspaceBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VerifySpec(
    val command: String,
    val label: String,
    val requiresTermux: Boolean = true,
)

data class VerifyResult(
    val passed: Boolean,
    val exitCode: Int,
    val command: String,
    val output: String,
    val skippedReason: String = "",
)

/**
 * Bağlı projenin diline/yapısına göre uygun derleme/test doğrulama komutunu otomatik algılar
 * ve Termux köprüsü veya yerel kabuk üzerinden çalıştırır (Verify & Self-Heal döngüsü).
 */
object ProjectVerifier {
    suspend fun detect(
        backend: WorkspaceBackend,
        customCommand: String = "",
        projectRules: String = "",
    ): VerifySpec? = withContext(Dispatchers.IO) {
        if (customCommand.isNotBlank()) {
            return@withContext VerifySpec(customCommand.trim(), "Özel doğrulama komutu", requiresTermux = true)
        }
        // KUTU.md / .kutu/rules.md içinde `verify: <komut>` satırı varsa onu kullan.
        val ruleVerify = projectRules.lines()
            .map { it.trim() }
            .firstOrNull { it.startsWith("verify:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.trim('`', '"', '\'')
        if (!ruleVerify.isNullOrBlank()) {
            return@withContext VerifySpec(ruleVerify, "KUTU.md doğrulama komutu", requiresTermux = true)
        }

        val rootNames = runCatching { backend.listDir("", maxDepth = 1, maxEntries = 80) }.getOrDefault(emptyList()).map { it.name }.toSet()

        if ("gradlew" in rootNames) {
            val cmd = if (backend.exists("app/build.gradle.kts") || backend.exists("app/build.gradle")) {
                "./gradlew :app:testDebugUnitTest"
            } else {
                "./gradlew test"
            }
            return@withContext VerifySpec(cmd, "Gradle birim testleri", requiresTermux = true)
        }
        if ("package.json" in rootNames) {
            val pkg = runCatching { backend.readFile("package.json", 16_000) }.getOrDefault("")
            return@withContext when {
                pkg.contains("\"typecheck\"") -> VerifySpec("npm run typecheck", "TypeScript typecheck", requiresTermux = true)
                pkg.contains("\"test\"") && !pkg.contains("no test specified") -> VerifySpec("npm test -- --watchAll=false", "npm test", requiresTermux = true)
                pkg.contains("\"build\"") -> VerifySpec("npm run build", "npm build", requiresTermux = true)
                else -> VerifySpec("node --check index.js", "Node sözdizimi kontrolü", requiresTermux = true)
            }
        }
        if ("pyproject.toml" in rootNames || "pytest.ini" in rootNames || "requirements.txt" in rootNames) {
            val py = listOf("pyproject.toml", "requirements.txt")
                .mapNotNull { p -> if (backend.exists(p)) runCatching { backend.readFile(p, 8_000) }.getOrNull() else null }
                .joinToString("\n")
            return@withContext if (py.contains("pytest", ignoreCase = true) || backend.exists("tests")) {
                VerifySpec("pytest -q", "pytest", requiresTermux = true)
            } else {
                VerifySpec("python3 -m compileall -q .", "Python sözdizimi kontrolü", requiresTermux = true)
            }
        }
        if ("Cargo.toml" in rootNames) return@withContext VerifySpec("cargo check", "Cargo check", requiresTermux = true)
        if ("go.mod" in rootNames) return@withContext VerifySpec("go test ./...", "Go test", requiresTermux = true)
        if ("pubspec.yaml" in rootNames) return@withContext VerifySpec("flutter analyze", "Flutter analyze", requiresTermux = true)
        null
    }

    suspend fun run(
        backend: WorkspaceBackend,
        spec: VerifySpec,
        termux: TermuxBridge?,
        termuxEnabled: Boolean,
        termuxUrl: String,
        termuxToken: String,
        /** Verilirse komut proje aynasında çalıştırılır (bkz. [TermuxMirror]); ikinci değer eşitleme özetidir. */
        termuxRunner: (suspend (command: String, timeoutSec: Int) -> Pair<TermuxExecResponse, String>)? = null,
    ): VerifyResult = withContext(Dispatchers.IO) {
        val cwd = backend.nativeDir?.absolutePath.orEmpty()
        if (termuxEnabled && termux != null) {
            return@withContext runCatching {
                val (res, note) = termuxRunner?.invoke(spec.command, 240) ?: (
                    termux.exec(
                        baseUrl = termuxUrl,
                        token = termuxToken,
                        command = spec.command,
                        cwd = cwd,
                        timeoutSec = 240,
                        autoWake = true,
                    ) to ""
                )
                val combined = buildString {
                    if (note.isNotBlank()) appendLine(note)
                    if (res.stdout.isNotBlank()) appendLine(res.stdout.trimEnd())
                    if (res.stderr.isNotBlank()) appendLine(res.stderr.trimEnd())
                    if (res.timedOut) appendLine("[Zaman aşımı]")
                }.trim().takeLast(6_000)
                VerifyResult(
                    passed = res.exitCode == 0 && !res.timedOut,
                    exitCode = res.exitCode,
                    command = spec.command,
                    output = combined.ifBlank { if (res.exitCode == 0) "OK (çıktı yok)" else "Çıkış kodu ${res.exitCode}" },
                )
            }.getOrElse { e ->
                VerifyResult(
                    passed = false,
                    exitCode = -1,
                    command = spec.command,
                    output = e.message ?: "Termux doğrulaması çalıştırılamadı",
                    skippedReason = "Termux köprüsüne ulaşılamadı: ${e.message}",
                )
            }
        }

        // Termux kapalıysa yerel kabukta yalnızca basit sözdizimi/kabuk komutlarını dene, aksi halde atla
        if (spec.requiresTermux) {
            return@withContext VerifyResult(
                passed = true,
                exitCode = 0,
                command = spec.command,
                output = "",
                skippedReason = "Termux derleme köprüsü kapalı olduğu için otomatik doğrulama (`${spec.command}`) atlandı.",
            )
        }

        val rootDir = backend.nativeDir
            ?: return@withContext VerifyResult(true, 0, spec.command, "", skippedReason = "SAF klasöründe yerel kabuk doğrulanamadı.")
        val res = ShellRunner.run(spec.command, rootDir, timeoutSeconds = 45)
        val combined = res.output.trim().takeLast(6_000)
        VerifyResult(
            passed = res.exitCode == 0 && !res.timedOut,
            exitCode = res.exitCode,
            command = spec.command,
            output = combined.ifBlank { "Çıkış kodu ${res.exitCode}" },
        )
    }
}
