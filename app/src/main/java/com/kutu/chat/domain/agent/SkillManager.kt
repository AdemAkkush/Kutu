package com.kutu.chat.domain.agent

import android.content.Context
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.workspace.WorkspaceBackend
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

enum class SkillScope { PROJECT, GLOBAL, CURATED }

data class SkillEntry(
    val name: String,
    val description: String,
    val instructions: String,
    val scope: SkillScope,
    val path: String = "",
    val tags: List<String> = emptyList(),
    val enabled: Boolean = true,
)

data class OnlineSkillHit(
    val name: String,
    val description: String,
    val repo: String,
    val path: String,
    val rawUrl: String,
    val stars: Int = 0,
    val source: String = "curated",
    val curatedSlug: String = "",
)

/**
 * Standart `SKILL.md` beceri (skill) ekosistemini yönetir:
 * - Proje içi (`.kutu/skills/`, `.agents/skills/`, `.claude/skills/`) ve global skill'leri tarar.
 * - Projenin teknoloji yığınını otomatik algılar.
 * - Yerleşik katalog + GitHub üzerinden online `SKILL.md` arar, önizler ve tek adımda projeye kurar.
 */
class SkillManager(
    private val globalRoot: File,
    private val http: OkHttpClient = defaultClient(),
) {
    constructor(context: Context) : this(File(context.filesDir, "skills"))

    /** Proje ve global klasörlerdeki tüm kurulu skill'leri döndürür (proje skill'i aynı addaki global skill'i ezer). */
    suspend fun discoverSkills(
        backend: WorkspaceBackend?,
        disabledNames: Set<String> = emptySet(),
    ): List<SkillEntry> = withContext(Dispatchers.IO) {
        val byName = LinkedHashMap<String, SkillEntry>()

        // 1. Global skill'ler
        if (globalRoot.exists()) {
            globalRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
                val md = File(dir, "SKILL.md")
                if (md.isFile) {
                    val raw = runCatching { md.readText() }.getOrNull().orEmpty()
                    if (raw.isNotBlank()) {
                        val parsed = parseSkillMarkdown(raw, fallbackName = dir.name, scope = SkillScope.GLOBAL, path = md.absolutePath)
                        byName[parsed.name.lowercase()] = parsed.copy(enabled = parsed.name !in disabledNames)
                    }
                }
            }
        }

        // 2. Proje içi skill'ler (.claude/skills, .agents/skills, .kutu/skills — en son .kutu öncelikli)
        if (backend != null) {
            for (baseDir in WORKSPACE_SKILL_DIRS) {
                if (!backend.exists(baseDir) || !backend.isDirectory(baseDir)) continue
                val subdirs = runCatching { backend.listDir(baseDir, maxDepth = 1, maxEntries = 80) }.getOrDefault(emptyList())
                    .filter { it.isDir }
                    .sortedBy { it.name }
                for (sub in subdirs) {
                    val mdPath = "${sub.path.trimEnd('/')}/SKILL.md"
                    if (!backend.exists(mdPath) || backend.isDirectory(mdPath)) continue
                    val raw = runCatching { backend.readFile(mdPath, MAX_SKILL_BYTES) }.getOrNull().orEmpty()
                    if (raw.isNotBlank()) {
                        val parsed = parseSkillMarkdown(raw, fallbackName = sub.name, scope = SkillScope.PROJECT, path = mdPath)
                        byName[parsed.name.lowercase()] = parsed.copy(enabled = parsed.name !in disabledNames)
                    }
                }
            }
        }

        byName.values.sortedWith(compareBy<SkillEntry> { it.scope != SkillScope.PROJECT }.thenBy { it.name.lowercase() })
    }

    /** Adıyla tek bir kurulu skill'in tam içeriğini bulur (önce kurulu, yoksa yerleşik katalog). */
    suspend fun loadSkill(
        name: String,
        backend: WorkspaceBackend?,
        disabledNames: Set<String> = emptySet(),
    ): SkillEntry? {
        val clean = slugify(name)
        val installed = discoverSkills(backend, disabledNames)
        installed.firstOrNull { it.name.equals(name, ignoreCase = true) || slugify(it.name) == clean }?.let { return it }
        return CURATED_SKILLS.firstOrNull { it.name.equals(name, ignoreCase = true) || slugify(it.name) == clean }
    }

    /** Çalışma alanındaki yapılandırma dosyalarına bakarak projenin teknoloji yığınını tespit eder. */
    suspend fun detectProjectStack(backend: WorkspaceBackend?): List<String> = withContext(Dispatchers.IO) {
        if (backend == null) return@withContext emptyList()
        val stack = LinkedHashSet<String>()
        val rootEntries = runCatching { backend.listDir("", maxDepth = 1, maxEntries = 80) }.getOrDefault(emptyList()).map { it.name.lowercase() }.toSet()

        if ("build.gradle.kts" in rootEntries || "build.gradle" in rootEntries || "settings.gradle.kts" in rootEntries) {
            stack.add("gradle")
            val gradleText = listOf("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts")
                .firstNotNullOfOrNull { p -> if (backend.exists(p)) runCatching { backend.readFile(p, 16_000) }.getOrNull() else null }
                .orEmpty()
            if (gradleText.contains("android", ignoreCase = true) || backend.exists("app/src/main/AndroidManifest.xml")) {
                stack.add("android")
            }
            if (gradleText.contains("kotlin", ignoreCase = true) || gradleText.contains(".kt")) stack.add("kotlin")
            if (gradleText.contains("compose", ignoreCase = true)) stack.add("compose")
        }
        if ("package.json" in rootEntries) {
            stack.add("nodejs")
            val pkg = runCatching { backend.readFile("package.json", 16_000) }.getOrDefault("")
            if (pkg.contains("\"typescript\"") || "tsconfig.json" in rootEntries) stack.add("typescript")
            if (pkg.contains("\"react\"")) stack.add("react")
            if (pkg.contains("\"next\"")) stack.add("nextjs")
            if (pkg.contains("\"vue\"")) stack.add("vue")
            if (pkg.contains("\"tailwindcss\"")) stack.add("tailwind")
            if (pkg.contains("\"vite\"")) stack.add("vite")
        }
        if ("pyproject.toml" in rootEntries || "requirements.txt" in rootEntries || "setup.py" in rootEntries) {
            stack.add("python")
            val py = listOf("pyproject.toml", "requirements.txt")
                .mapNotNull { p -> if (backend.exists(p)) runCatching { backend.readFile(p, 12_000) }.getOrNull() else null }
                .joinToString("\n")
            if (py.contains("fastapi", ignoreCase = true)) stack.add("fastapi")
            if (py.contains("django", ignoreCase = true)) stack.add("django")
            if (py.contains("flask", ignoreCase = true)) stack.add("flask")
            if (py.contains("pytest", ignoreCase = true)) stack.add("pytest")
        }
        if ("cargo.toml" in rootEntries) stack.add("rust")
        if ("go.mod" in rootEntries) stack.add("go")
        if ("pubspec.yaml" in rootEntries) stack.add("flutter")
        if ("dockerfile" in rootEntries || "docker-compose.yml" in rootEntries || "compose.yaml" in rootEntries) stack.add("docker")
        if (backend.exists(".github/workflows")) stack.add("github-actions")
        if ("index.html" in rootEntries) stack.add("web")

        stack.toList()
    }

    /** Projenin teknolojisine veya arama sorgusuna uygun yerleşik + çevrimiçi GitHub `SKILL.md` becerilerini arar. */
    suspend fun searchSkills(
        query: String,
        githubToken: String = "",
        stackHints: List<String> = emptyList(),
        limit: Int = 10,
    ): List<OnlineSkillHit> = withContext(Dispatchers.IO) {
        val hits = ArrayList<OnlineSkillHit>()
        val terms = (query.lowercase().split(Regex("[^a-z0-9ğüşıöç+#.-]+")) + stackHints.map { it.lowercase() })
            .filter { it.length >= 2 }
            .distinct()

        // 1. Yerleşik yüksek kaliteli katalog (çevrimdışı da anında çalışır)
        val scoredCurated = CURATED_SKILLS.map { s ->
            val haystack = (s.name + " " + s.description + " " + s.tags.joinToString(" ")).lowercase()
            val score = if (terms.isEmpty()) 1 else terms.count { it in haystack }
            s to score
        }.filter { it.second > 0 || terms.isEmpty() }
            .sortedByDescending { it.second }

        for ((skill, _) in scoredCurated) {
            hits.add(
                OnlineSkillHit(
                    name = skill.name,
                    description = skill.description,
                    repo = "kutu/curated",
                    path = ".kutu/skills/${skill.name}/SKILL.md",
                    rawUrl = "",
                    stars = 0,
                    source = "curated",
                    curatedSlug = skill.name,
                ),
            )
        }

        // 2. GitHub'da standart SKILL.md araması (token varsa code search, yoksa repo search + SKILL.md kontrolü)
        val searchTerm = query.trim().ifBlank { stackHints.take(2).joinToString(" ") }.ifBlank { "coding" }
        val online = runCatching { searchGitHubSkills(searchTerm, githubToken, limit = maxOf(4, limit - hits.size)) }
            .getOrDefault(emptyList())
        val seen = hits.map { it.name.lowercase() }.toMutableSet()
        for (item in online) {
            if (seen.add("${item.repo}:${item.path}".lowercase())) {
                hits.add(item)
            }
        }
        hits.take(limit)
    }

    private fun searchGitHubSkills(query: String, token: String, limit: Int): List<OnlineSkillHit> {
        val out = ArrayList<OnlineSkillHit>()
        if (token.isNotBlank()) {
            // GitHub Code Search ile doğrudan SKILL.md dosyalarını bul
            val q = URLEncoder.encode("$query filename:SKILL.md", "UTF-8")
            val req = Request.Builder()
                .url("https://api.github.com/search/code?q=$q&per_page=${limit.coerceIn(1, 10)}")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Kutu-Android-Agent")
                .header("Authorization", "Bearer ${token.trim()}")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val items = runCatching { NvidiaApi.JSON.parseToJsonElement(body).jsonObject["items"]?.jsonArray }
                        .getOrNull() ?: JsonArray(emptyList())
                    for (el in items) {
                        val obj = el as? JsonObject ?: continue
                        val path = obj["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val repoObj = obj["repository"]?.jsonObject ?: continue
                        val fullName = repoObj["full_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = repoObj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val defaultBranch = repoObj["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main"
                        if (fullName.isBlank() || path.isBlank()) continue
                        val folderName = path.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { fullName.substringAfter('/') }
                        val rawUrl = "https://raw.githubusercontent.com/$fullName/$defaultBranch/$path"
                        out.add(
                            OnlineSkillHit(
                                name = slugify(folderName),
                                description = desc.ifBlank { "GitHub SKILL.md ($fullName)" },
                                repo = fullName,
                                path = path,
                                rawUrl = rawUrl,
                                source = "github",
                            ),
                        )
                    }
                }
            }
        }

        if (out.size < limit) {
            // Token yoksa veya az sonuç geldiyse GitHub repo araması (herkese açık, token gerektirmez)
            val q = URLEncoder.encode("$query skill SKILL.md in:name,description,readme", "UTF-8")
            val reqBuilder = Request.Builder()
                .url("https://api.github.com/search/repositories?q=$q&sort=stars&order=desc&per_page=${(limit - out.size).coerceIn(1, 8)}")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Kutu-Android-Agent")
            if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer ${token.trim()}")
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val items = runCatching { NvidiaApi.JSON.parseToJsonElement(body).jsonObject["items"]?.jsonArray }
                        .getOrNull() ?: JsonArray(emptyList())
                    for (el in items) {
                        val obj = el as? JsonObject ?: continue
                        val fullName = obj["full_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val stars = obj["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0
                        val branch = obj["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main"
                        if (fullName.isBlank()) continue
                        out.add(
                            OnlineSkillHit(
                                name = slugify(fullName.substringAfter('/')),
                                description = desc.ifBlank { "GitHub skill deposu ($fullName)" },
                                repo = fullName,
                                path = "SKILL.md",
                                rawUrl = "https://raw.githubusercontent.com/$fullName/$branch/SKILL.md",
                                stars = stars,
                                source = "github-repo",
                            ),
                        )
                    }
                }
            }
        }
        return out.take(limit)
    }

    /** Verilen raw URL veya GitHub adresinden `SKILL.md` içeriğini indirir. */
    suspend fun fetchSkillFromUrl(url: String, githubToken: String = ""): String = withContext(Dispatchers.IO) {
        val rawUrl = normalizeRawSkillUrl(url)
        val reqBuilder = Request.Builder()
            .url(rawUrl)
            .header("User-Agent", "Kutu-Android-Agent")
        if (githubToken.isNotBlank() && (rawUrl.contains("githubusercontent.com") || rawUrl.contains("api.github.com"))) {
            reqBuilder.header("Authorization", "Bearer ${githubToken.trim()}")
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Skill indirilemedi (HTTP ${resp.code}): $rawUrl")
            val text = resp.body?.string().orEmpty()
            if (text.isBlank()) error("İndirilen SKILL.md boş.")
            text.take(MAX_SKILL_BYTES)
        }
    }

    /** Skill'i çalışma alanına `.kutu/skills/<name>/SKILL.md` olarak yazar. */
    suspend fun installToWorkspace(
        backend: WorkspaceBackend,
        name: String,
        description: String,
        instructions: String,
    ): SkillEntry = withContext(Dispatchers.IO) {
        val slug = slugify(name)
        require(slug.isNotBlank()) { "Geçerli bir skill adı gerekli." }
        val content = if (instructions.trimStart().startsWith("---")) {
            instructions.trim() + "\n"
        } else {
            formatSkillMarkdown(slug, description.ifBlank { "$slug becerisi" }, instructions)
        }
        val relPath = ".kutu/skills/$slug/SKILL.md"
        backend.writeFile(relPath, content)
        parseSkillMarkdown(content, fallbackName = slug, scope = SkillScope.PROJECT, path = relPath)
    }

    /** Skill'i uygulama içi global klasöre (`filesDir/skills/<name>/SKILL.md`) kaydeder. */
    suspend fun saveGlobalSkill(
        name: String,
        description: String,
        instructions: String,
    ): SkillEntry = withContext(Dispatchers.IO) {
        val slug = slugify(name)
        require(slug.isNotBlank()) { "Geçerli bir skill adı gerekli." }
        val content = if (instructions.trimStart().startsWith("---")) {
            instructions.trim() + "\n"
        } else {
            formatSkillMarkdown(slug, description.ifBlank { "$slug becerisi" }, instructions)
        }
        val dir = File(globalRoot, slug).apply { mkdirs() }
        val file = File(dir, "SKILL.md")
        file.writeText(content)
        parseSkillMarkdown(content, fallbackName = slug, scope = SkillScope.GLOBAL, path = file.absolutePath)
    }

    suspend fun deleteSkill(skill: SkillEntry, backend: WorkspaceBackend?): Boolean = withContext(Dispatchers.IO) {
        when (skill.scope) {
            SkillScope.GLOBAL -> {
                val slug = slugify(skill.name)
                File(globalRoot, slug).deleteRecursively()
            }
            SkillScope.PROJECT -> {
                if (backend != null && skill.path.isNotBlank()) {
                    runCatching { backend.delete(skill.path) }.isSuccess
                } else false
            }
            SkillScope.CURATED -> false
        }
    }

    companion object {
        private const val MAX_SKILL_BYTES = 48_000
        val WORKSPACE_SKILL_DIRS = listOf(".claude/skills", ".agents/skills", ".kutu/skills")

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        fun slugify(raw: String): String = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-')
            .take(48)

        fun normalizeRawSkillUrl(input: String): String {
            val u = input.trim()
            if (u.startsWith("https://github.com/")) {
                // https://github.com/owner/repo/blob/branch/path/SKILL.md -> raw.githubusercontent.com
                val blobMatch = Regex("^https://github\\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.+)$").find(u)
                if (blobMatch != null) {
                    val (owner, repo, branch, path) = blobMatch.destructured
                    return "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
                }
                val repoMatch = Regex("^https://github\\.com/([^/]+)/([^/]+)/?$").find(u)
                if (repoMatch != null) {
                    val (owner, repo) = repoMatch.destructured
                    return "https://raw.githubusercontent.com/$owner/$repo/main/SKILL.md"
                }
            }
            if (!u.startsWith("http://") && !u.startsWith("https://") && u.contains('/')) {
                val parts = u.split('/').filter { it.isNotBlank() }
                if (parts.size == 2) return "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/main/SKILL.md"
                if (parts.size >= 3) {
                    val path = parts.drop(2).joinToString("/")
                    val finalPath = if (path.endsWith(".md", ignoreCase = true)) path else "$path/SKILL.md"
                    return "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/main/$finalPath"
                }
            }
            return u
        }

        /** Standart YAML frontmatter + Markdown gövdeli `SKILL.md` ayrıştırıcısı. */
        fun parseSkillMarkdown(
            raw: String,
            fallbackName: String,
            scope: SkillScope = SkillScope.PROJECT,
            path: String = "",
        ): SkillEntry {
            val text = raw.replace("\r\n", "\n").trim()
            var name = slugify(fallbackName).ifBlank { "skill" }
            var description = ""
            var body = text
            val tags = ArrayList<String>()

            if (text.startsWith("---\n")) {
                val endIdx = text.indexOf("\n---", startIndex = 4)
                if (endIdx > 0) {
                    val front = text.substring(4, endIdx)
                    body = text.substring(endIdx + 4).trim()
                    front.lines().forEach { line ->
                        val trimmed = line.trim()
                        when {
                            trimmed.startsWith("name:", ignoreCase = true) -> {
                                val v = trimmed.substringAfter(':').trim().trim('"', '\'')
                                if (v.isNotBlank()) name = slugify(v)
                            }
                            trimmed.startsWith("description:", ignoreCase = true) -> {
                                val v = trimmed.substringAfter(':').trim().trim('"', '\'')
                                if (v.isNotBlank()) description = v
                            }
                            trimmed.startsWith("tags:", ignoreCase = true) -> {
                                trimmed.substringAfter(':').trim().trim('[', ']')
                                    .split(',')
                                    .map { it.trim().trim('"', '\'') }
                                    .filter { it.isNotBlank() }
                                    .forEach { tags.add(it) }
                            }
                        }
                    }
                }
            }
            if (description.isBlank()) {
                description = body.lines()
                    .map { it.trim().trimStart('#', '-', '*', ' ') }
                    .firstOrNull { it.length >= 12 }
                    ?.take(160)
                    ?: "$name becerisi"
            }
            return SkillEntry(
                name = name,
                description = description,
                instructions = body.ifBlank { text },
                scope = scope,
                path = path,
                tags = tags,
            )
        }

        fun formatSkillMarkdown(name: String, description: String, body: String): String {
            val safeName = slugify(name).ifBlank { "custom-skill" }
            val safeDesc = description.replace('\n', ' ').replace('"', '\'').trim()
            return buildString {
                appendLine("---")
                appendLine("name: $safeName")
                appendLine("description: \"$safeDesc\"")
                appendLine("---")
                appendLine()
                appendLine(body.trim())
            }
        }

        /** Sistem istemine enjekte edilecek kompakt skill dizini (progressive disclosure). */
        fun buildPromptIndex(skills: List<SkillEntry>, stack: List<String>): String {
            val active = skills.filter { it.enabled }
            if (active.isEmpty() && stack.isEmpty()) return ""
            return buildString {
                if (stack.isNotEmpty()) {
                    appendLine("Detected project stack: ${stack.joinToString(", ")}")
                }
                if (active.isNotEmpty()) {
                    appendLine("Installed skills (call `load_skill` before starting a matching task to read full guidelines):")
                    active.take(25).forEach { s ->
                        val tag = if (s.scope == SkillScope.PROJECT) "project" else "global"
                        appendLine("- `${s.name}` [$tag]: ${s.description.take(160)}")
                    }
                } else {
                    appendLine("No project skills installed yet. You can call `find_skills` and `install_skill` to add reusable best-practice SKILL.md files to `.kutu/skills/`.")
                }
            }.trim()
        }

        /** Yerleşik, çevrimdışı da kurulabilen uzman kodlama skill kataloğu. */
        val CURATED_SKILLS: List<SkillEntry> = listOf(
            SkillEntry(
                name = "android-compose-kotlin",
                description = "Android, Kotlin, Jetpack Compose, Room, Coroutines ve Gradle derleme/test en iyi uygulamaları.",
                tags = listOf("android", "kotlin", "compose", "gradle", "mobile"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Android & Jetpack Compose Engineering Skill

                    ## Architecture & UI Rules
                    - Keep Composable screens stateless where possible; hoist state to `ViewModel` using `StateFlow` and collect with `collectAsStateWithLifecycle()`.
                    - Use Material 3 color roles (`MaterialTheme.colorScheme.*`) instead of hardcoded colors so Dark/Light/Dynamic themes work seamlessly.
                    - Wrap long-running I/O or Room queries inside `withContext(Dispatchers.IO)` and never block the Main thread.
                    - Check `remember(...)` keys carefully to avoid stale closures or redundant recompositions.
                    - When modifying Room entities, always preserve backward compatibility or add an explicit `Migration`.

                    ## Verification Workflow
                    1. Inspect affected files with `code_outline` or `read_file` before editing.
                    2. Apply focused changes using `edit_file` or `multi_edit`.
                    3. Run unit tests via `verify_project` or `termux_run("./gradlew :app:testDebugUnitTest :app:assembleDebug")`.
                    4. If a build fails, read the exact Kotlin compiler line error and fix before replying.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "react-nextjs-tailwind",
                description = "React, Next.js, TypeScript, Vite ve Tailwind CSS modern web geliştirme ve bileşen mimarisi.",
                tags = listOf("react", "nextjs", "typescript", "tailwind", "vite", "web", "nodejs"),
                scope = SkillScope.CURATED,
                instructions = """
                    # React / Next.js / TypeScript Engineering Skill

                    ## Coding Standards
                    - Prefer strict TypeScript types; avoid `any`. Define explicit props interfaces and API DTOs.
                    - Keep components modular, accessible (semantic HTML, ARIA labels, keyboard navigation), and responsive (mobile-first Tailwind utilities).
                    - Avoid unnecessary `useEffect` chains; derive values during render and memoize only expensive computations.
                    - Separate API/data fetching helpers from presentational UI components.

                    ## Verification Workflow
                    1. Check `package.json` scripts before running commands.
                    2. Run typecheck/build/test (`npm run typecheck`, `npm run build`, or `npm test`) via `verify_project` / `termux_run`.
                    3. For interactive web apps, launch a dev server with `termux_bg_start` and inspect live UI using `preview_web`.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "python-fastapi-backend",
                description = "Python 3.12, FastAPI, Pydantic v2, async I/O ve pytest ile temiz backend geliştirme.",
                tags = listOf("python", "fastapi", "django", "flask", "pytest", "backend"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Python & FastAPI Backend Skill

                    ## Engineering Practices
                    - Use explicit Python type hints everywhere (`list[str]`, `dict[str, Any]`, `X | None`).
                    - Validate all request/response payloads with Pydantic v2 models; never trust raw dicts.
                    - Handle errors with structured `HTTPException` responses and never leak internal tracebacks or secrets.
                    - Keep business logic in service modules separate from FastAPI route handlers.

                    ## Verification Workflow
                    1. Run `python3 -m py_compile` or `pytest -q` after edits.
                    2. When serving locally in Termux, start with `termux_bg_start("uvicorn app.main:app --host 127.0.0.1 --port 8000")` and verify endpoints before finishing.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "testing-debugging-tdd",
                description = "Kök neden analizi, yeniden üretilebilir hata ayıklama, birim testi ve regresyon önleme rehberi.",
                tags = listOf("test", "debug", "tdd", "bug", "pytest", "junit", "gradle"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Systematic Debugging & Testing Skill

                    ## Debugging Protocol
                    1. Reproduce the failure first (via test, stack trace, or CI logs via `github_ci_logs`).
                    2. Form a clear hypothesis before touching any file — never apply blind guesswork edits.
                    3. Isolate the minimal root cause rather than masking symptoms with empty `catch` blocks.
                    4. Write a targeted unit test that fails before the fix and passes after the fix.
                    5. Run the full relevant test suite (`verify_project`) and check `workspace_diff` for unintended edits.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "github-actions-ci-cd",
                description = "GitHub Actions iş akışları, otomatik derleme, imzalama, Release yayınlama ve CI hata ayıklama.",
                tags = listOf("github-actions", "ci", "cd", "devops", "docker", "gradle"),
                scope = SkillScope.CURATED,
                instructions = """
                    # GitHub Actions CI/CD Skill

                    ## Best Practices
                    - Pin major action versions (`actions/checkout@v4`, `actions/setup-java@v4`, `actions/setup-node@v4`).
                    - Use least-privilege `permissions:` blocks and never echo secrets or tokens to logs.
                    - Enable dependency caching (Gradle, npm, pip) to keep CI fast.
                    - After pushing workflow changes, monitor with `github_ci_status` and inspect failures with `github_ci_logs`.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "security-code-review",
                description = "Güvenlik açığı taraması, gizli anahtar kontrolü, yetkilendirme ve kod inceleme kontrol listesi.",
                tags = listOf("security", "review", "audit", "owasp"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Security & Code Review Skill

                    ## Review Checklist
                    - **Secrets:** Ensure no API keys, private tokens, keystores, or `.env` files are hardcoded or committed.
                    - **Input Validation:** Check path traversal (`..`), SQL injection, command injection, and XSS vectors.
                    - **Concurrency & State:** Look for race conditions, leaked coroutines/streams, and missing error cleanup.
                    - **Edge Cases:** Null/empty inputs, network timeouts, large files, permission denials.
                    - Report findings ordered by severity (Critical / High / Medium / Low) with exact file & line numbers.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "web-ui-ux-polish",
                description = "Modern, estetik, mobil uyumlu HTML/CSS/JS arayüz tasarımı, tipografi, karanlık tema ve mikro animasyonlar.",
                tags = listOf("web", "ui", "ux", "css", "html", "design", "tailwind", "frontend"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Modern Web UI/UX Design Skill

                    ## Visual Craft Rules
                    - Use cohesive typography, generous spacing, subtle borders/surfaces, and high-contrast accessible color tokens (CSS custom properties).
                    - Support responsive layouts from 360px mobile screens to desktop viewports without horizontal overflow.
                    - Include thoughtful empty states, loading states, focus rings, and smooth transitions (`150–250ms ease`).
                    - Preview interactive HTML/CSS prototypes immediately with `preview_web` so the user can test inside Kutu.
                """.trimIndent(),
            ),
            SkillEntry(
                name = "rust-go-systems",
                description = "Rust (Cargo) ve Go modül mimarisi, güvenli hata yönetimi, eşzamanlılık ve performans en iyi uygulamaları.",
                tags = listOf("rust", "go", "cargo", "systems", "cli"),
                scope = SkillScope.CURATED,
                instructions = """
                    # Rust & Go Systems Skill

                    ## Standards
                    - **Rust:** Prefer `Result`/`?` propagation over `.unwrap()` in production paths; keep ownership clear and run `cargo check` / `cargo test`.
                    - **Go:** Wrap errors with `fmt.Errorf("...: %w", err)`, pass `context.Context` for cancellable I/O, avoid goroutine leaks, and verify with `go test ./...`.
                """.trimIndent(),
            ),
        )
    }
}
