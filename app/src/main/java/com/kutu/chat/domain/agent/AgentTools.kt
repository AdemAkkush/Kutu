package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolDefinition
import com.kutu.chat.data.api.ToolFunctionDef
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceSecurityException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

data class PreparedToolCall(
    val toolCallId: String,
    val name: String,
    val args: JsonObject,
    val rawArgs: String,
    val summary: String,
    val detail: String,
    val mutating: Boolean,
    val diff: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val preError: String? = null,
    /** edit_file / write_file / multi_edit / project_memory için önizlemede hesaplanan hedef içerik. */
    val preparedContent: String? = null,
    /** ask_user aracı için kullanıcıya sunulacak etkileşimli soru kartı. */
    val pendingQuestion: PendingQuestion? = null,
)

data class ToolExecutionResult(
    val ok: Boolean,
    val modelOutput: String,
    val displayOutput: String,
    val diff: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val checkpointId: String = "",
)

/**
 * Kodlama ajanının tüm araç tanımları ve çalıştırıcısı.
 * Şema açıklamaları modellerin araç çağırma başarımını en üst düzeye çıkarmak için özlü İngilizce,
 * kullanıcı arayüzü başlık ve mesajları ise Türkçe tutulur.
 */
object AgentTools {
    const val LIST_DIR = "list_dir"
    const val READ_FILE = "read_file"
    const val SEARCH_FILES = "search_files"
    const val FIND_FILES = "find_files"
    const val CODE_OUTLINE = "code_outline"
    const val WEB_FETCH = "web_fetch"
    const val WEB_SEARCH = "web_search"
    const val ASK_USER = "ask_user"
    const val TODO_WRITE = "todo_write"
    const val PROJECT_MEMORY = "project_memory"
    const val MEMORY_MANAGE = "memory_manage"
    const val WORKSPACE_DIFF = "workspace_diff"
    const val PREVIEW_WEB = "preview_web"
    const val WRITE_FILE = "write_file"
    const val EDIT_FILE = "edit_file"
    const val MULTI_EDIT = "multi_edit"
    const val DELETE_FILE = "delete_file"
    const val MOVE_FILE = "move_file"
    const val RUN_SHELL = "run_shell"
    const val TERMUX_RUN = "termux_run"
    const val TERMUX_BG_START = "termux_bg_start"
    const val TERMUX_BG_LOGS = "termux_bg_logs"
    const val TERMUX_BG_STOP = "termux_bg_stop"
    const val GITHUB_STATUS = "github_status"
    const val GITHUB_PULL = "github_pull"
    const val GITHUB_PUSH = "github_push"
    const val GITHUB_CI_STATUS = "github_ci_status"
    const val GITHUB_CI_LOGS = "github_ci_logs"
    const val GITHUB_RUN_WORKFLOW = "github_run_workflow"
    const val GITHUB_ISSUES = "github_issues"
    const val GITHUB_CREATE_PR = "github_create_pr"
    const val GITHUB_CREATE_BRANCH = "github_create_branch"
    const val GITHUB_BRANCHES = "github_branches"
    const val GITHUB_COMMITS = "github_commits"
    const val GITHUB_COMMIT_DIFF = "github_commit_diff"
    const val GITHUB_COMPARE = "github_compare"
    const val GITHUB_COMMENT = "github_comment"
    const val GITHUB_PR_DIFF = "github_pr_diff"
    const val GITHUB_DOWNLOAD_RELEASE = "github_download_release"
    const val LIST_SKILLS = "list_skills"
    const val LOAD_SKILL = "load_skill"
    const val FIND_SKILLS = "find_skills"
    const val INSTALL_SKILL = "install_skill"
    const val SUBMIT_PLAN = "submit_plan"
    const val RUN_SUBAGENT = "run_subagent"
    const val VERIFY_PROJECT = "verify_project"
    /** Ertelenmiş araç gruplarını o tura ekleyen meta araç (bkz. [TOOL_GROUPS]). */
    const val LOAD_TOOLS = "load_tools"
    const val ADB_STATUS = "adb_status"
    const val ADB_INSTALL = "adb_install"
    const val ADB_LOGCAT = "adb_logcat"
    const val ADB_SCREENSHOT = "adb_screenshot"
    const val ADB_UI_TREE = "adb_ui_tree"
    const val ADB_SHELL = "adb_shell"
    /** Derle → kur → aç → çökme denetimi (tek adımda Android geliştirme döngüsü). */
    const val ANDROID_RUN = "android_run"

    /** Tüm yerleşik araç adları (ad normalleştirme ve "bunu mu demek istedin" önerileri için). */
    val ALL_NAMES: Set<String> by lazy {
        setOf(
            LIST_DIR,
            READ_FILE,
            SEARCH_FILES,
            FIND_FILES,
            CODE_OUTLINE,
            WEB_FETCH,
            WEB_SEARCH,
            ASK_USER,
            TODO_WRITE,
            PROJECT_MEMORY,
            MEMORY_MANAGE,
            WORKSPACE_DIFF,
            PREVIEW_WEB,
            WRITE_FILE,
            EDIT_FILE,
            MULTI_EDIT,
            DELETE_FILE,
            MOVE_FILE,
            RUN_SHELL,
            TERMUX_RUN,
            TERMUX_BG_START,
            TERMUX_BG_LOGS,
            TERMUX_BG_STOP,
            GITHUB_STATUS,
            GITHUB_PULL,
            GITHUB_PUSH,
            GITHUB_CI_STATUS,
            GITHUB_CI_LOGS,
            GITHUB_RUN_WORKFLOW,
            GITHUB_ISSUES,
            GITHUB_CREATE_PR,
            GITHUB_CREATE_BRANCH,
            GITHUB_BRANCHES,
            GITHUB_COMMITS,
            GITHUB_COMMIT_DIFF,
            GITHUB_COMPARE,
            GITHUB_COMMENT,
            GITHUB_PR_DIFF,
            GITHUB_DOWNLOAD_RELEASE,
            LIST_SKILLS,
            LOAD_SKILL,
            FIND_SKILLS,
            INSTALL_SKILL,
            SUBMIT_PLAN,
            RUN_SUBAGENT,
            LOAD_TOOLS,
            VERIFY_PROJECT,
            ADB_STATUS,
            ADB_INSTALL,
            ADB_LOGCAT,
            ADB_SCREENSHOT,
            ADB_UI_TREE,
            ADB_SHELL,
            ANDROID_RUN,
        )
    }

    /**
     * Her istekte gönderilmeyen, model `load_tools` ile istediğinde (ya da doğrudan çağırdığında) eklenen araç grupları.
     * Araç tanımları her istekte yeniden faturalandığı için yalnızca temel araçları baştan göndermek ~5K token/istek kazandırır.
     */
    val TOOL_GROUPS: Map<String, String> = linkedMapOf(
        "github" to "GitHub: commits, diffs, branches, pull/push, PRs, issues, CI status/logs, workflows, releases",
        "adb" to "Android device over ADB: install APK, logcat, screenshot, UI tree, shell (tap/swipe/input)",
        "background" to "Long-running Termux processes: start dev servers/watchers, read logs, stop",
        "web" to "Web search, fetch docs/URLs, live HTML preview",
        "skills" to "List/find/install reusable SKILL.md skills",
        "memory" to "Persist project rules (KUTU.md) and long-term user/project memory",
        "mcp" to "Tools from connected external MCP servers",
    )

    /** Aracın ait olduğu ertelenmiş grup; temel (her zaman gönderilen) araçlar için null. */
    fun groupOf(name: String): String? = when {
        name.startsWith("github_") -> "github"
        name.startsWith("adb_") -> "adb"
        name in setOf(TERMUX_BG_START, TERMUX_BG_LOGS, TERMUX_BG_STOP) -> "background"
        name in setOf(WEB_SEARCH, WEB_FETCH, PREVIEW_WEB) -> "web"
        name in setOf(LIST_SKILLS, FIND_SKILLS, INSTALL_SKILL) -> "skills"
        name in setOf(PROJECT_MEMORY, MEMORY_MANAGE) -> "memory"
        name.startsWith("mcp__") -> "mcp"
        else -> null
    }

    /** [groups] içinden [available] tanımlarında gerçekten aracı olanlar için `load_tools` tanımı. */
    fun loadToolsDefinition(groups: Collection<String>): ToolDefinition = ToolDefinition(function = ToolFunctionDef(
        name = LOAD_TOOLS,
        description = "Enable extra tool groups for the rest of this task. Available: " +
            groups.joinToString("; ") { "'$it' (${TOOL_GROUPS[it].orEmpty()})" } + ". Load a group only when you need it.",
        parameters = schema(listOf("groups"), mapOf(
            "groups" to JsonObject(mapOf(
                "type" to JsonPrimitive("array"),
                "items" to JsonObject(mapOf("type" to JsonPrimitive("string"))),
                "description" to JsonPrimitive("Group names to enable, e.g. [\"github\"]."),
            )),
        )),
    ))

    val MUTATING_TOOLS = setOf(
        WRITE_FILE, EDIT_FILE, MULTI_EDIT, DELETE_FILE, MOVE_FILE,
        RUN_SHELL, TERMUX_RUN, TERMUX_BG_START, TERMUX_BG_STOP,
        GITHUB_PULL, GITHUB_PUSH, GITHUB_RUN_WORKFLOW, GITHUB_CREATE_PR, GITHUB_CREATE_BRANCH, GITHUB_COMMENT,
        INSTALL_SKILL, VERIFY_PROJECT,
        ADB_INSTALL, ADB_SHELL, ANDROID_RUN,
    )

    val READ_ONLY_SUBAGENT_TOOLS = setOf(
        LIST_DIR, READ_FILE, SEARCH_FILES, FIND_FILES, CODE_OUTLINE,
        WORKSPACE_DIFF, WEB_SEARCH, WEB_FETCH, LIST_SKILLS, LOAD_SKILL,
        GITHUB_STATUS, GITHUB_COMMITS, GITHUB_COMMIT_DIFF, GITHUB_BRANCHES, GITHUB_COMPARE,
        GITHUB_CI_STATUS, GITHUB_CI_LOGS, GITHUB_ISSUES, GITHUB_PR_DIFF,
        ADB_STATUS, ADB_LOGCAT, ADB_UI_TREE,
    )

    private val MCP_MUTATING_HINT = Regex("(create|delete|remove|update|write|edit|post|put|patch|send|exec|run|deploy|merge|push)", RegexOption.IGNORE_CASE)

    fun isMutating(name: String): Boolean = when {
        name in MUTATING_TOOLS -> true
        name.startsWith("mcp__") -> MCP_MUTATING_HINT.containsMatchIn(name.substringAfterLast("__"))
        else -> false
    }

    fun isCodeModifyingTool(name: String): Boolean =
        name in setOf(WRITE_FILE, EDIT_FILE, MULTI_EDIT, DELETE_FILE, MOVE_FILE)

    fun displayTitle(name: String): String = when {
        name == LIST_DIR -> "Klasörü listele"
        name == READ_FILE -> "Dosya oku"
        name == SEARCH_FILES -> "Dosyalarda ara"
        name == FIND_FILES -> "Dosya bul"
        name == CODE_OUTLINE -> "Kod haritası"
        name == WEB_FETCH -> "Web dokümanı oku"
        name == WEB_SEARCH -> "Web'de ara"
        name == ASK_USER -> "Kullanıcıya sor"
        name == TODO_WRITE -> "Görev planı"
        name == PROJECT_MEMORY -> "Proje kuralları (KUTU.md)"
        name == MEMORY_MANAGE -> "Uzun süreli hafıza"
        name == WORKSPACE_DIFF -> "Proje değişiklik özeti"
        name == PREVIEW_WEB -> "Web önizleme"
        name == LIST_SKILLS -> "Becerileri listele (Skills)"
        name == LOAD_SKILL -> "Beceri yükle (SKILL.md)"
        name == FIND_SKILLS -> "Beceri ara (Skill keşfet)"
        name == INSTALL_SKILL -> "Projeye beceri ekle"
        name == SUBMIT_PLAN -> "Uygulama planı"
        name == RUN_SUBAGENT -> "Alt ajan çalıştır"
        name == LOAD_TOOLS -> "Araç grubu yükle"
        name == VERIFY_PROJECT -> "Projeyi doğrula (Test/Derleme)"
        name == ADB_STATUS -> "ADB bağlantı durumu"
        name == ADB_INSTALL -> "ADB APK kur & başlat"
        name == ANDROID_RUN -> "Derle, kur ve dene"
        name == ADB_LOGCAT -> "ADB Logcat / Crash oku"
        name == ADB_SCREENSHOT -> "ADB ekran görüntüsü"
        name == ADB_UI_TREE -> "ADB UI ağacı (Ekran düzeni)"
        name == ADB_SHELL -> "ADB Shell komutu"
        name == WRITE_FILE -> "Dosya yaz"
        name == EDIT_FILE -> "Dosya düzenle"
        name == MULTI_EDIT -> "Çoklu dosya düzenle"
        name == DELETE_FILE -> "Dosya sil"
        name == MOVE_FILE -> "Dosya taşı"
        name == RUN_SHELL -> "Komut çalıştır"
        name == TERMUX_RUN -> "Termux komutu"
        name == TERMUX_BG_START -> "Arka plan sunucu başlat"
        name == TERMUX_BG_LOGS -> "Sunucu günlüğü"
        name == TERMUX_BG_STOP -> "Sunucu durdur"
        name == GITHUB_STATUS -> "GitHub durumu"
        name == GITHUB_PULL -> "GitHub'dan çek (Pull)"
        name == GITHUB_PUSH -> "GitHub'a gönder (Push)"
        name == GITHUB_COMMITS -> "GitHub commit geçmişi"
        name == GITHUB_COMMIT_DIFF -> "GitHub commit farkı"
        name == GITHUB_BRANCHES -> "GitHub dalları"
        name == GITHUB_COMPARE -> "GitHub dal/commit karşılaştır"
        name == GITHUB_COMMENT -> "GitHub yorum gönder"
        name == GITHUB_CI_STATUS -> "GitHub Actions CI durumu"
        name == GITHUB_CI_LOGS -> "GitHub Actions hata günlüğü"
        name == GITHUB_RUN_WORKFLOW -> "GitHub Actions derleme başlat"
        name == GITHUB_ISSUES -> "GitHub Issue listesi"
        name == GITHUB_CREATE_PR -> "Pull Request oluştur"
        name == GITHUB_CREATE_BRANCH -> "Yeni dal (branch) aç"
        name == GITHUB_PR_DIFF -> "PR incele / farklar"
        name == GITHUB_DOWNLOAD_RELEASE -> "GitHub Release / APK"
        name.startsWith("mcp__") -> {
            val parts = name.removePrefix("mcp__").split("__", limit = 2)
            if (parts.size == 2) "MCP (${parts[0]}): ${parts[1]}" else "MCP: $name"
        }
        else -> name
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    private fun arrayProp(itemType: String, description: String): JsonObject = buildJsonObject {
        put("type", "array")
        put("items", buildJsonObject { put("type", itemType) })
        put("description", description)
    }

    private fun objectArrayProp(required: List<String>, props: Map<String, JsonObject>, description: String): JsonObject = buildJsonObject {
        put("type", "array")
        put("description", description)
        put("items", schema(required, props))
    }

    private fun schema(required: List<String>, props: Map<String, JsonObject>): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(props))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

    fun definitions(
        includeShell: Boolean = true,
        includeGitHub: Boolean = false,
        includeTermux: Boolean = false,
        includeAdb: Boolean = false,
        includePlanTool: Boolean = true,
        includeSubagent: Boolean = true,
        mcpTools: List<McpRemoteTool> = emptyList(),
        readOnlyOnly: Boolean = false,
    ): List<ToolDefinition> {
        val all = buildList {
        add(ToolDefinition(function = ToolFunctionDef(
            name = LIST_DIR,
            description = "List files and directories inside the workspace.",
            parameters = schema(emptyList(), mapOf(
                "path" to prop("string", "Relative directory path (default: '.')."),
                "depth" to prop("integer", "Max traversal depth 1-4 (default: 2)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = READ_FILE,
            description = "Read a text file with line numbers. To read several files in ONE call, pass `paths` instead of `path`.",
            parameters = schema(emptyList(), mapOf(
                "path" to prop("string", "Relative file path."),
                "paths" to JsonObject(mapOf(
                    "type" to JsonPrimitive("array"),
                    "items" to JsonObject(mapOf("type" to JsonPrimitive("string"))),
                    "description" to JsonPrimitive("Several files at once; each item 'path' or 'path:start-end' (e.g. 'src/A.kt:40-120')."),
                )),
                "start_line" to prop("integer", "1-based start line (default: 1)."),
                "end_line" to prop("integer", "1-based inclusive end line (default: start_line + 249)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = SEARCH_FILES,
            description = "Search text or regex across project files (grep).",
            parameters = schema(listOf("query"), mapOf(
                "query" to prop("string", "Text or regex pattern to search."),
                "path" to prop("string", "Optional subdirectory scope."),
                "is_regex" to prop("boolean", "Treat query as regex (default: false)."),
                "glob" to prop("string", "Optional filename filter, e.g. '*.kt'."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = FIND_FILES,
            description = "Find files matching a glob pattern (e.g. '*Screen*.kt').",
            parameters = schema(listOf("pattern"), mapOf(
                "pattern" to prop("string", "Filename glob pattern."),
                "path" to prop("string", "Optional subdirectory scope."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = CODE_OUTLINE,
            description = "Extract class/interface/function signatures with line numbers across Kotlin, Java, Dart, Python, JS/TS, Go, Rust. Use before reading large files.",
            parameters = schema(emptyList(), mapOf(
                "path" to prop("string", "Relative file or directory path (default: '.')."),
                "max_files" to prop("integer", "Max files to scan in directory mode (default: 30)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = WRITE_FILE,
            description = "Create a new file or completely overwrite a small file.",
            parameters = schema(listOf("path", "content"), mapOf(
                "path" to prop("string", "Relative target file path."),
                "content" to prop("string", "Full file content."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = EDIT_FILE,
            description = "Replace an exact snippet in an existing file. Preferred over write_file for targeted edits.",
            parameters = schema(listOf("path", "old_text", "new_text"), mapOf(
                "path" to prop("string", "Relative file path."),
                "old_text" to prop("string", "Exact existing text to find (must be unique unless replace_all=true)."),
                "new_text" to prop("string", "Replacement text."),
                "replace_all" to prop("boolean", "Replace all occurrences (default: false)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = MULTI_EDIT,
            description = "Apply multiple exact text replacements atomically in one file in a single turn.",
            parameters = schema(listOf("path", "edits"), mapOf(
                "path" to prop("string", "Relative file path."),
                "edits" to objectArrayProp(
                    required = listOf("old_text", "new_text"),
                    props = mapOf(
                        "old_text" to prop("string", "Exact existing snippet."),
                        "new_text" to prop("string", "Replacement snippet."),
                    ),
                    description = "Ordered list of {old_text, new_text} edits to apply sequentially.",
                ),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = DELETE_FILE,
            description = "Delete a file from the workspace.",
            parameters = schema(listOf("path"), mapOf(
                "path" to prop("string", "Relative path to delete."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = MOVE_FILE,
            description = "Rename or move a file within the workspace.",
            parameters = schema(listOf("from_path", "to_path"), mapOf(
                "from_path" to prop("string", "Current relative path."),
                "to_path" to prop("string", "New relative path."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = TODO_WRITE,
            description = "Create or update the live task checklist shown in chat. Use for multi-step coding tasks to track progress cleanly.",
            parameters = schema(listOf("todos"), mapOf(
                "todos" to objectArrayProp(
                    required = listOf("content", "status"),
                    props = mapOf(
                        "id" to prop("string", "Short step id (e.g. '1')."),
                        "content" to prop("string", "Concise step description."),
                        "status" to prop("string", "One of: 'pending', 'in_progress', 'completed'."),
                    ),
                    description = "Full updated checklist of task items.",
                ),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = WORKSPACE_DIFF,
            description = "Inspect summary of all modified/added/deleted files in the workspace and recent undo checkpoints.",
            parameters = schema(emptyList(), emptyMap()),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = PROJECT_MEMORY,
            description = "Read or update persistent project rules & build notes stored in KUTU.md at project root.",
            parameters = schema(listOf("action"), mapOf(
                "action" to prop("string", "One of: 'read', 'write', 'append'."),
                "content" to prop("string", "Markdown notes to write or append (required for write/append)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = MEMORY_MANAGE,
            description = "Search, list, save, update, pin, or delete structured long-term memories (user profile, preferences, project conventions, decisions).",
            parameters = schema(listOf("action"), mapOf(
                "action" to prop("string", "One of: 'list', 'search', 'add', 'update', 'pin', 'delete'."),
                "query" to prop("string", "Search query (for action='search')."),
                "id" to prop("integer", "Memory ID (for update/pin/delete)."),
                "content" to prop("string", "Concise self-contained fact to remember (for add/update)."),
                "category" to prop("string", "One of: 'profile', 'preference', 'project', 'workflow', 'decision', 'general'."),
                "importance" to prop("integer", "Priority 1..5 (5 = critical rule, default 3)."),
                "scope" to prop("string", "'global' (all chats) or 'project' (current workspace only)."),
                "pinned" to prop("boolean", "Pin memory so it is always injected first into system prompt."),
                "tags" to prop("string", "Comma-separated short tags (optional)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = WEB_SEARCH,
            description = "Search the public web or GitHub repositories for docs, library versions, and error solutions (no API key needed).",
            parameters = schema(listOf("query"), mapOf(
                "query" to prop("string", "Search query."),
                "source" to prop("string", "'web' (default) or 'github'."),
                "max_results" to prop("integer", "Max results 1-10 (default: 6)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = WEB_FETCH,
            description = "Fetch readable text/markdown/JSON from a public http/https URL.",
            parameters = schema(listOf("url"), mapOf(
                "url" to prop("string", "Public https:// URL."),
                "max_chars" to prop("integer", "Max output characters (default: 12000)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = PREVIEW_WEB,
            description = "Show an interactive in-app WebView preview card for an HTML page, workspace HTML file, or local dev server URL (e.g. http://127.0.0.1:8000).",
            parameters = schema(listOf("title"), mapOf(
                "title" to prop("string", "Short preview title."),
                "url" to prop("string", "Optional http://127.0.0.1:<port> or https:// URL to load."),
                "html" to prop("string", "Optional self-contained HTML string to render directly."),
                "file_path" to prop("string", "Optional relative workspace HTML file path (e.g. 'index.html')."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = ASK_USER,
            description = "Ask the user an interactive multiple-choice or free-text question and wait for their selection. Use when requirements or design choices are ambiguous.",
            parameters = schema(listOf("question", "options"), mapOf(
                "question" to prop("string", "Clear, concise question in the user's language."),
                "options" to arrayProp("string", "2 to 6 concise selectable options."),
                "allow_multiple" to prop("boolean", "Allow selecting multiple options (default: false)."),
                "allow_custom" to prop("boolean", "Allow custom free-text input (default: true)."),
            )),
        )))
        if (includeShell) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = RUN_SHELL,
                description = "Run a lightweight Android /system/bin/sh command in the workspace root (ls, grep, sed, diff, etc.).",
                parameters = schema(listOf("command"), mapOf(
                    "command" to prop("string", "Shell command to run."),
                    "timeout_sec" to prop("integer", "Timeout in seconds 1-60 (default: 20)."),
                )),
            )))
        }
        if (includeTermux) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = TERMUX_RUN,
                description = "Run build, test, or package-install commands in local Termux Linux (java, gradle, python, pip, node, npm, git, pkg install -y, sdkmanager, aapt2). Auto-wakes Termux if stopped.",
                parameters = schema(listOf("command"), mapOf(
                    "command" to prop("string", "Command to execute in Termux."),
                    "cwd" to prop("string", "Optional working directory."),
                    "timeout_sec" to prop("integer", "Timeout 5-600s (default: 180; use 300-600 for builds/pkg installs)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = TERMUX_BG_START,
                description = "Start a long-running background server in Termux (e.g. 'npm run dev', 'python -m http.server 8000'). Pair with preview_web to show it live.",
                parameters = schema(listOf("name", "command"), mapOf(
                    "name" to prop("string", "Short server id (e.g. 'dev', 'api')."),
                    "command" to prop("string", "Server start command."),
                    "cwd" to prop("string", "Optional working directory."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = TERMUX_BG_LOGS,
                description = "Read recent logs of a background Termux server (or list all running servers if name is omitted).",
                parameters = schema(emptyList(), mapOf(
                    "name" to prop("string", "Server id (leave empty to list all background servers)."),
                    "tail_lines" to prop("integer", "Trailing log lines 10-400 (default: 80)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = TERMUX_BG_STOP,
                description = "Stop a running background Termux server by name.",
                parameters = schema(listOf("name"), mapOf(
                    "name" to prop("string", "Server id to stop."),
                )),
            )))
        }
        if (includeGitHub) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_STATUS,
                description = "Check linked GitHub repo status: local added/modified/deleted files, synced commit vs live remote HEAD, recent commits, and push token availability. Use instead of shell 'git status'.",
                parameters = schema(emptyList(), emptyMap()),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_COMMITS,
                description = "List recent commits on the linked GitHub branch (or another branch/file path) with SHA, date, author, and message. Use instead of shell 'git log'.",
                parameters = schema(emptyList(), mapOf(
                    "branch" to prop("string", "Branch name or SHA (default: linked branch)."),
                    "path" to prop("string", "Optional file/directory path to filter commit history."),
                    "limit" to prop("integer", "Number of commits 1-50 (default: 15)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_COMMIT_DIFF,
                description = "Inspect a specific GitHub commit (or 'HEAD'): full commit message, stats, changed files, and unified diffs. Use instead of shell 'git show'.",
                parameters = schema(emptyList(), mapOf(
                    "sha" to prop("string", "Commit SHA or branch name (default: latest commit on linked branch)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_BRANCHES,
                description = "List all branches in the linked GitHub repository, or switch the workspace to an existing branch via switch_to.",
                parameters = schema(emptyList(), mapOf(
                    "switch_to" to prop("string", "Optional existing branch name to switch and pull into workspace."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_COMPARE,
                description = "Compare two GitHub branches or commit SHAs (base...head) to see ahead/behind counts, commits, and changed files.",
                parameters = schema(listOf("base"), mapOf(
                    "base" to prop("string", "Base branch or commit SHA (e.g. 'main')."),
                    "head" to prop("string", "Head branch or commit SHA (default: linked branch)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_PULL,
                description = "Pull latest remote changes from the linked GitHub branch into the workspace.",
                parameters = schema(emptyList(), mapOf(
                    "force" to prop("boolean", "Overwrite local conflicts if true (default: false)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_PUSH,
                description = "Commit and push all local workspace changes directly to GitHub via authenticated API (no local .git folder needed). Automatically pulls non-conflicting remote commits first.",
                parameters = schema(listOf("commit_message"), mapOf(
                    "commit_message" to prop("string", "Concise Git commit message."),
                    "auto_pull" to prop("boolean", "Auto-sync non-conflicting remote commits before pushing (default: true)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_CREATE_BRANCH,
                description = "Create a new GitHub branch from the current branch HEAD and switch the workspace link to it.",
                parameters = schema(listOf("branch_name"), mapOf(
                    "branch_name" to prop("string", "New branch name (e.g. 'feat/dark-mode')."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_COMMENT,
                description = "Post a Markdown comment on a GitHub Issue or Pull Request.",
                parameters = schema(listOf("number", "body"), mapOf(
                    "number" to prop("integer", "Issue or Pull Request number."),
                    "body" to prop("string", "Comment body in Markdown."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_CI_STATUS,
                description = "Check recent GitHub Actions workflow runs, jobs, and failed steps.",
                parameters = schema(emptyList(), mapOf(
                    "branch" to prop("string", "Branch name (default: linked branch)."),
                    "limit" to prop("integer", "Number of recent runs 1-10 (default: 5)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_CI_LOGS,
                description = "Download and summarize build/test error logs for a failed (or specified) GitHub Actions run/job.",
                parameters = schema(emptyList(), mapOf(
                    "run_id" to prop("integer", "Workflow run id (default: latest failed/recent run)."),
                    "job_id" to prop("integer", "Job id (default: failed job)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_RUN_WORKFLOW,
                description = "List GitHub Actions workflows ('list') or manually dispatch a workflow on a branch.",
                parameters = schema(listOf("workflow"), mapOf(
                    "workflow" to prop("string", "Workflow filename (e.g. 'build-apk.yml'), numeric id, or 'list'."),
                    "branch" to prop("string", "Target branch (default: linked branch)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_ISSUES,
                description = "List open or closed GitHub Issues in the linked repository.",
                parameters = schema(emptyList(), mapOf(
                    "state" to prop("string", "'open' (default), 'closed', or 'all'."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_CREATE_PR,
                description = "Open a Pull Request from the active (or specified) branch into base branch.",
                parameters = schema(listOf("title", "base"), mapOf(
                    "title" to prop("string", "Pull Request title."),
                    "body" to prop("string", "Markdown description."),
                    "base" to prop("string", "Target base branch (e.g. 'main')."),
                    "head" to prop("string", "Source head branch (default: linked branch)."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_PR_DIFF,
                description = "List open Pull Requests (when pr_number omitted) or inspect changed files & diffs of a specific PR.",
                parameters = schema(emptyList(), mapOf(
                    "pr_number" to prop("integer", "Pull Request number (omit to list open PRs)."),
                    "state" to prop("string", "Filter when listing PRs: 'open' (default), 'closed', or 'all'."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = GITHUB_DOWNLOAD_RELEASE,
                description = "Fetch latest (or tagged) GitHub Release notes and direct download links for release assets (e.g. signed APK).",
                parameters = schema(emptyList(), mapOf(
                    "tag" to prop("string", "Release tag (default: 'latest')."),
                )),
            )))
        }
        // ---- Skills, Plan Mode, Subagent, Verify & MCP ----
        add(ToolDefinition(function = ToolFunctionDef(
            name = LIST_SKILLS,
            description = "List installed project & global SKILL.md skills plus detected project tech stack.",
            parameters = schema(emptyList(), emptyMap()),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = LOAD_SKILL,
            description = "Load full SKILL.md engineering instructions for a skill by name.",
            parameters = schema(listOf("name"), mapOf(
                "name" to prop("string", "Skill name/slug (from available skills or curated catalog)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = FIND_SKILLS,
            description = "Search curated built-in and online GitHub SKILL.md catalogs for skills matching the project or a topic.",
            parameters = schema(emptyList(), mapOf(
                "query" to prop("string", "Optional topic/framework query (leave empty to match detected project stack)."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = INSTALL_SKILL,
            description = "Install or create a reusable SKILL.md into the project (.kutu/skills/<name>/SKILL.md) or global skills folder.",
            parameters = schema(listOf("name"), mapOf(
                "name" to prop("string", "Skill slug name (e.g. 'android-compose-kotlin')."),
                "source_url" to prop("string", "Optional GitHub raw URL, GitHub path ('owner/repo/path/SKILL.md'), or curated slug to download."),
                "description" to prop("string", "Short 1-line description (required when creating custom instructions)."),
                "instructions" to prop("string", "Full Markdown skill instructions (omit if installing via curated slug or source_url)."),
                "scope" to prop("string", "'project' (default, writes .kutu/skills/) or 'global'."),
            )),
        )))
        add(ToolDefinition(function = ToolFunctionDef(
            name = VERIFY_PROJECT,
            description = "Run the project's build/typecheck/unit-test verification command (auto-detected or custom) to check for errors.",
            parameters = schema(emptyList(), mapOf(
                "command" to prop("string", "Optional custom verification command (omit to auto-detect Gradle/npm/pytest/Cargo/Go)."),
            )),
        )))
        if (includePlanTool) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = SUBMIT_PLAN,
                description = "Submit a structured step-by-step implementation plan for user approval (mandatory in Plan Mode before editing files).",
                parameters = schema(listOf("title", "steps"), mapOf(
                    "title" to prop("string", "Short plan title."),
                    "summary" to prop("string", "Concise summary of the approach and trade-offs."),
                    "steps" to arrayProp("string", "Ordered concrete implementation steps."),
                    "files" to arrayProp("string", "List of relative file paths to create or modify."),
                )),
            )))
        }
        if (includeSubagent) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = RUN_SUBAGENT,
                description = "Launch an isolated read-only subagent to research the codebase, analyze logs, or perform a code review without polluting main context.",
                parameters = schema(listOf("role", "task"), mapOf(
                    "role" to prop("string", "'research' (codebase/log exploration), 'reviewer' (code & security review), or 'planner' (architecture analysis)."),
                    "task" to prop("string", "Clear, self-contained instructions for what the subagent should investigate and return."),
                    "use_background_model" to prop("boolean", "Use the faster background model if configured (default: false)."),
                )),
            )))
        }
        if (includeAdb && includeTermux) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = ANDROID_RUN,
                description = "Android dev loop in ONE call: build the project in Termux (default `./gradlew assembleDebug`), find the newest APK, install it on the device, launch it, wait, then report whether it is running or crashed (with the crash stack trace). Use this after changing an Android app instead of separate build/install/logcat calls. If it reports a crash or build error, fix the code and call it again.",
                parameters = schema(emptyList(), mapOf(
                    "build_command" to prop("string", "Build command (default: `./gradlew assembleDebug` if gradlew exists)."),
                    "skip_build" to prop("boolean", "Skip building and install the newest existing APK (default: false)."),
                    "apk_path" to prop("string", "Optional APK path; default: newest file under */build/outputs/apk/."),
                    "package" to prop("string", "Optional applicationId; default: read from app/build.gradle(.kts) or the manifest."),
                    "wait_sec" to prop("integer", "Seconds to wait after launch before checking for a crash, 2-30 (default: 6)."),
                    "timeout_sec" to prop("integer", "Build timeout in seconds (default: 600)."),
                )),
            )))
        }
        if (includeAdb) {
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_STATUS,
                description = "Check Wireless ADB connection, auto-discover the Android Wireless Debugging port via mDNS, auto-install Termux android-tools if missing, and list connected devices.",
                parameters = schema(emptyList(), mapOf(
                    "serial" to prop("string", "Optional preferred ADB device serial or host:port."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_INSTALL,
                description = "Install an APK onto the Android device via Wireless ADB (`adb install -r`) and optionally launch the app.",
                parameters = schema(listOf("apk_path"), mapOf(
                    "apk_path" to prop("string", "APK path (relative to workspace, absolute /sdcard/..., or Termux ~/...)."),
                    "launch_package" to prop("string", "Optional Android package name to launch immediately after install (e.g. com.example.app)."),
                    "launch_activity" to prop("string", "Optional activity name to start with `am start -n` (e.g. .MainActivity)."),
                    "grant_permissions" to prop("boolean", "Auto-grant runtime permissions via `-g` (default: true)."),
                    "allow_downgrade" to prop("boolean", "Allow version downgrade via `-d` (default: false)."),
                    "serial" to prop("string", "Optional target ADB device serial."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_LOGCAT,
                description = "Read Android Logcat or crash stack traces (`FATAL EXCEPTION` / `AndroidRuntime`) from the connected device.",
                parameters = schema(emptyList(), mapOf(
                    "package_name" to prop("string", "Optional app package name to filter by its live PID or stack traces."),
                    "crash_only" to prop("boolean", "Read only the Android crash buffer (`logcat -b crash`, default: false)."),
                    "filter" to prop("string", "Optional case-insensitive regex/text filter."),
                    "lines" to prop("integer", "Max lines to return 10-400 (default: 120)."),
                    "clear_first" to prop("boolean", "Clear the logcat buffer (`adb logcat -c`) instead of dumping (default: false)."),
                    "serial" to prop("string", "Optional target ADB device serial."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_SCREENSHOT,
                description = "Capture a live screenshot of the Android device screen via ADB for visual inspection.",
                parameters = schema(emptyList(), mapOf(
                    "serial" to prop("string", "Optional target ADB device serial."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_UI_TREE,
                description = "Dump the live Android UI hierarchy (`uiautomator dump`) into a compact list of visible/clickable elements with text, resource-id, and exact tap coordinates @(x,y).",
                parameters = schema(emptyList(), mapOf(
                    "include_all" to prop("boolean", "Include container nodes without text/clickable flags (default: false)."),
                    "serial" to prop("string", "Optional target ADB device serial."),
                )),
            )))
            add(ToolDefinition(function = ToolFunctionDef(
                name = ADB_SHELL,
                description = "Run a safe `adb shell` command on the connected Android device (e.g. `input tap x y`, `input text ...`, `am start ...`, `pm grant ...`, `pm clear ...`, `dumpsys activity top`).",
                parameters = schema(listOf("command"), mapOf(
                    "command" to prop("string", "Shell command to run inside `adb shell`."),
                    "timeout_sec" to prop("integer", "Timeout in seconds 5-180 (default: 45)."),
                    "serial" to prop("string", "Optional target ADB device serial."),
                )),
            )))
        }
        mcpTools.forEach { t ->
            add(ToolDefinition(function = ToolFunctionDef(
                name = t.qualifiedName,
                description = t.description,
                parameters = t.inputSchema,
            )))
        }
        }
        return if (readOnlyOnly) {
            all.filter { it.function.name in READ_ONLY_SUBAGENT_TOOLS || (it.function.name.startsWith("mcp__") && !isMutating(it.function.name)) }
        } else {
            all
        }
    }
}

class AgentToolExecutor(
    private val backend: WorkspaceBackend,
    private val checkpoints: CheckpointStore?,
    private val chatId: Long,
    private val workspaceUri: String = "",
    private val githubSync: GitHubSyncManager? = null,
    private val githubToken: String = "",
    private val termuxBridge: TermuxBridge? = null,
    private val termuxUrl: String = "",
    private val termuxToken: String = "",
    private val adbBridge: AdbBridge? = null,
    private val adbTarget: String = "",
    private val skillManager: SkillManager? = null,
    private val disabledSkills: Set<String> = emptySet(),
    private val mcpClient: McpClient? = null,
    private val mcpTools: List<McpRemoteTool> = emptyList(),
    private val projectRules: String = "",
    private val customVerifyCommand: String = "",
    private val termuxEnabled: Boolean = false,
    private val memoryDao: com.kutu.chat.data.db.MemoryDao? = null,
    private val memoryMeta: com.kutu.chat.data.MemoryMetaStore? = null,
    private val workspaceName: String = "",
    private val subagentRunner: (suspend (role: String, task: String, useBgModel: Boolean) -> String)? = null,
    /** Termux komutlarını projenin Termux içindeki aynasında çalıştırır (null = doğrudan proje klasöründe). */
    private val termuxMirror: TermuxMirror? = null,
) {
    /** Termux komutunun çıktısı geldikçe çağrılır (araç kartında canlı gösterim). Motor her araçtan önce ayarlar. */
    @Volatile var liveOutput: ((String) -> Unit)? = null

    @Volatile private var liveCommand: TermuxLiveCommand? = null

    /** Çalışan Termux komutunu durdurur; ajan "kullanıcı durdurdu" sonucuyla devam eder. */
    fun stopLiveCommand(): Boolean {
        val c = liveCommand ?: return false
        c.stop()
        return true
    }

    private suspend fun bridgeExec(bridge: TermuxBridge, command: String, cwd: String, timeoutSec: Int): TermuxExecResponse {
        val sink = liveOutput
        val handle = TermuxLiveCommand()
        liveCommand = handle
        return try {
            bridge.exec(termuxUrl, termuxToken, command, cwd, timeoutSec, onOutput = sink, live = handle)
        } finally {
            if (liveCommand === handle) liveCommand = null
        }
    }

    /** Ajan sistem mesajında gösterilecek ayna klasörü (boş = ayna kapalı). */
    val termuxMirrorRoot: String
        get() = if (termuxMirror != null && termuxBridge != null) termuxMirror.rootFor(workspaceUri, workspaceName) else ""

    /**
     * Termux komutunu proje bağlamında çalıştırır. Ayna açıksa: proje → ayna eşitlenir, komut aynada çalışır,
     * değişen kaynaklar projeye geri yazılır. [cwdArg] boş/göreli ise proje köküne göre, proje yolundaysa aynaya çevrilir,
     * başka bir mutlak yolsa komut doğrudan orada çalışır. İkinci değer kullanıcıya/modele gösterilecek eşitleme notudur.
     */
    suspend fun runTermuxInProject(command: String, cwdArg: String, timeoutSec: Int): Pair<TermuxExecResponse, String> {
        val bridge = termuxBridge ?: throw java.io.IOException("Termux köprüsü etkin değil.")
        val nativePath = backend.nativeDir?.absolutePath.orEmpty()
        val cwd = cwdArg.trim()
        val relative: String? = when {
            cwd.isBlank() || cwd == "." -> ""
            !cwd.startsWith("/") && !cwd.startsWith("~") -> cwd.removePrefix("./").trimEnd('/')
            nativePath.isNotBlank() && (cwd == nativePath || cwd.startsWith("$nativePath/")) -> cwd.removePrefix(nativePath).trim('/')
            else -> null
        }
        val mirror = termuxMirror
        if (mirror != null && relative != null) {
            try {
                val (res, report) = mirror.runSynced(backend, workspaceUri, workspaceName, termuxUrl, termuxToken) { root ->
                    bridgeExec(bridge, command, if (relative.isEmpty()) root else "$root/$relative", timeoutSec)
                }
                return res to report.summary()
            } catch (e: java.io.IOException) {
                if ("eski sürüm" !in e.message.orEmpty()) throw e
                val defaultCwd = nativePath.takeIf { it.startsWith("/storage/") || it.startsWith("/sdcard/") }.orEmpty()
                val res = bridgeExec(bridge, command, if (relative.isEmpty()) defaultCwd else cwd, timeoutSec)
                return res to "[Not] Termux köprüsü eski: proje aynası için Ayarlar → Termux → 'Köprüyü güncelle'. Komut doğrudan proje klasöründe çalıştı."
            }
        }
        val defaultCwd = nativePath.takeIf { it.startsWith("/storage/") || it.startsWith("/sdcard/") }.orEmpty()
        return bridgeExec(bridge, command, if (cwd.isBlank()) defaultCwd else cwd, timeoutSec) to ""
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.int(key: String, default: Int): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: default
    private fun JsonObject.strList(key: String): List<String> = when (val v = this[key]) {
        is kotlinx.serialization.json.JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        is JsonPrimitive -> v.contentOrNull.orEmpty().split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }
    private fun JsonObject.bool(key: String, default: Boolean): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

    /** Argümanları doğrular ve kullanıcı onayı öncesinde diff/komut önizlemesini hazırlar. */
    suspend fun prepare(toolCallId: String, name: String, rawArgs: String): PreparedToolCall {
        val args = ToolCallRepair.repairArguments(rawArgs) ?: return PreparedToolCall(
            toolCallId = toolCallId, name = name, args = JsonObject(emptyMap()), rawArgs = rawArgs,
            summary = name, detail = rawArgs, mutating = AgentTools.isMutating(name),
            preError = "Argümanlar geçerli JSON nesnesi değil. Aracı tek bir JSON nesnesiyle yeniden çağır, " +
                "ör. {\"path\": \"src/main.kt\"}. Alınan (ilk 200 karakter): ${rawArgs.take(200)}",
        )

        return try {
            when (name) {
                AgentTools.LIST_DIR -> {
                    val p = args.str("path").ifBlank { "." }
                    PreparedToolCall(toolCallId, name, args, rawArgs, p, "Klasör: $p", mutating = false)
                }
                AgentTools.READ_FILE -> if (args.strList("paths").isNotEmpty()) {
                    val ps = args.strList("paths")
                    val summary = ps.take(4).joinToString(", ") + if (ps.size > 4) " +${ps.size - 4}" else ""
                    PreparedToolCall(toolCallId, name, args, rawArgs, summary, "Dosyalar: $summary", mutating = false)
                } else {
                    val p = args.str("path")
                    val s = args.int("start_line", 1)
                    val e = args.int("end_line", 250)
                    val summary = if (s > 1 || e != 250) "$p ($s–$e)" else p
                    PreparedToolCall(toolCallId, name, args, rawArgs, summary, "Dosya: $summary", mutating = false)
                }
                AgentTools.SEARCH_FILES -> {
                    val q = args.str("query")
                    val p = args.str("path")
                    val summary = if (p.isBlank()) "“$q”" else "“$q” ($p)"
                    PreparedToolCall(toolCallId, name, args, rawArgs, summary, "Arama: $summary", mutating = false)
                }
                AgentTools.FIND_FILES -> {
                    val pat = args.str("pattern")
                    PreparedToolCall(toolCallId, name, args, rawArgs, pat, "Desen: $pat", mutating = false)
                }
                AgentTools.WRITE_FILE -> {
                    val p = WorkspaceBackend.normalizeRelative(args.str("path"))
                    if (p.isEmpty()) throw WorkspaceSecurityException("Dosya yolu boş olamaz.")
                    val content = args.str("content")
                    val existing = if (backend.exists(p) && !backend.isDirectory(p)) runCatching { backend.readFile(p) }.getOrNull() else null
                    val diff = DiffUtil.unified(p, existing, content)
                    val label = if (existing == null) "$p (yeni dosya)" else p
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = label, detail = "Dosya yazılacak: $p", mutating = true,
                        diff = diff.unified, addedLines = diff.added, removedLines = diff.removed,
                        preparedContent = content,
                    )
                }
                AgentTools.EDIT_FILE -> {
                    val p = WorkspaceBackend.normalizeRelative(args.str("path"))
                    if (p.isEmpty()) throw WorkspaceSecurityException("Dosya yolu boş olamaz.")
                    val oldText = args.str("old_text")
                    val newText = args.str("new_text")
                    val replaceAll = args.bool("replace_all", false)
                    if (oldText.isEmpty()) {
                        return PreparedToolCall(toolCallId, name, args, rawArgs, p, p, mutating = true, preError = "old_text boş olamaz.")
                    }
                    val current = backend.readFile(p)
                    val count = countOccurrences(current, oldText)
                    if (count == 0) {
                        return PreparedToolCall(
                            toolCallId, name, args, rawArgs, p, p, mutating = true,
                            preError = "'$p' dosyasında old_text bulunamadı. Önce read_file ile güncel içeriği kontrol edin.",
                        )
                    }
                    if (count > 1 && !replaceAll) {
                        return PreparedToolCall(
                            toolCallId, name, args, rawArgs, p, p, mutating = true,
                            preError = "'$p' dosyasında old_text $count kez geçiyor. Daha fazla bağlam satırı verin ya da replace_all=true kullanın.",
                        )
                    }
                    val updated = if (replaceAll) current.replace(oldText, newText) else current.replaceFirst(oldText, newText)
                    val diff = DiffUtil.unified(p, current, updated)
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = p, detail = "Düzenlenecek dosya: $p", mutating = true,
                        diff = diff.unified, addedLines = diff.added, removedLines = diff.removed,
                        preparedContent = updated,
                    )
                }
                AgentTools.DELETE_FILE -> {
                    val p = WorkspaceBackend.normalizeRelative(args.str("path"))
                    if (p.isEmpty()) throw WorkspaceSecurityException("Proje kök klasörü silinemez.")
                    if (!backend.exists(p)) {
                        return PreparedToolCall(toolCallId, name, args, rawArgs, p, p, mutating = true, preError = "Silinecek yol bulunamadı: $p")
                    }
                    val existing = if (!backend.isDirectory(p)) runCatching { backend.readFile(p) }.getOrNull() else null
                    val diff = if (existing != null) DiffUtil.unified(p, existing, null) else DiffResult("", 0, 0)
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = p, detail = "Silinecek: $p", mutating = true,
                        diff = diff.unified, addedLines = diff.added, removedLines = diff.removed,
                    )
                }
                AgentTools.MOVE_FILE -> {
                    val from = WorkspaceBackend.normalizeRelative(args.str("from_path"))
                    val to = WorkspaceBackend.normalizeRelative(args.str("to_path"))
                    if (from.isEmpty() || to.isEmpty()) throw WorkspaceSecurityException("from_path ve to_path boş olamaz.")
                    if (!backend.exists(from)) {
                        return PreparedToolCall(toolCallId, name, args, rawArgs, "$from → $to", "$from → $to", mutating = true, preError = "Kaynak bulunamadı: $from")
                    }
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = "$from → $to", detail = "Taşınacak: $from → $to", mutating = true,
                    )
                }
                AgentTools.RUN_SHELL -> {
                    val cmd = args.str("command").trim()
                    val danger = ShellRunner.checkDangerous(cmd)
                    val preErr = when {
                        danger != null -> danger
                        backend.nativeDir == null ->
                            "Bu klasör Android SAF ile bağlı olduğu için doğrudan shell çalıştırılamıyor. " +
                                "Shell kullanmak için uygulama içi proje açın ya da Ayarlar'dan 'Tüm Dosyalara Erişim' iznini verin."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = cmd.take(80), detail = "$ $cmd", mutating = true, preError = preErr,
                    )
                }
                AgentTools.GITHUB_STATUS -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = link?.let { "${it.fullName} (${it.branch})" } ?: "GitHub",
                        detail = "Yerel değişiklikler taranacak", mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_PULL -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val force = args.bool("force", false)
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    val label = link?.let { "${it.fullName} (${it.branch})" } ?: "GitHub"
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (force) "$label [zorla]" else label,
                        detail = "GitHub'dan güncellemeler çekilecek: $label" + if (force) " (yerel çakışmaların üzerine yazılır)" else "",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.GITHUB_PUSH -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val msg = args.str("commit_message").trim().ifBlank { "Kutu üzerinden güncelleme" }
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        githubToken.isBlank() -> "Push için Ayarlar'dan GitHub token eklenmelidir."
                        else -> null
                    }
                    val previewDetail = if (preErr == null && link != null) {
                        val st = runCatching { githubSync!!.status(workspaceUri, backend) }.getOrNull()
                        if (st != null && st.isClean) {
                            return PreparedToolCall(
                                toolCallId, name, args, rawArgs, "${link.fullName} (${link.branch})",
                                msg, mutating = true, preError = "Gönderilecek yerel değişiklik yok.",
                            )
                        }
                        val changes = st?.let {
                            buildString {
                                append("Depo: ${link.fullName} · Dal: ${link.branch}\n")
                                append("Commit: $msg\n")
                                if (it.added.isNotEmpty()) append("+ Eklenen (${it.added.size}): ${it.added.take(10).joinToString()}\n")
                                if (it.modified.isNotEmpty()) append("~ Değişen (${it.modified.size}): ${it.modified.take(10).joinToString()}\n")
                                if (it.deleted.isNotEmpty()) append("- Silinen (${it.deleted.size}): ${it.deleted.take(10).joinToString()}\n")
                            }.trimEnd()
                        } ?: "Depo: ${link.fullName} (${link.branch})\nCommit: $msg"
                        changes
                    } else msg
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "${link?.branch.orEmpty()}: ${msg.take(60)}",
                        detail = previewDetail,
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.CODE_OUTLINE -> {
                    val p = args.str("path").ifBlank { "." }
                    PreparedToolCall(toolCallId, name, args, rawArgs, p, "Kod haritası: $p", mutating = false)
                }
                AgentTools.WEB_FETCH -> {
                    val url = args.str("url").trim()
                    val preErr = if (url.isBlank()) "url boş olamaz." else null
                    PreparedToolCall(toolCallId, name, args, rawArgs, url.take(70), "URL: $url", mutating = false, preError = preErr)
                }
                AgentTools.ASK_USER -> {
                    val q = args.str("question").trim()
                    val rawOpts = args["options"]
                    val options = when (rawOpts) {
                        is JsonArray -> rawOpts.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        is JsonPrimitive -> rawOpts.contentOrNull.orEmpty().split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }
                        else -> emptyList()
                    }.distinct().take(6)
                    val allowMultiple = args.bool("allow_multiple", false)
                    val allowCustom = args.bool("allow_custom", true)
                    val preErr = if (q.isBlank()) "question alanı boş olamaz." else null
                    PreparedToolCall(
                        toolCallId = toolCallId,
                        name = name,
                        args = args,
                        rawArgs = rawArgs,
                        summary = q.take(80),
                        detail = q,
                        mutating = false,
                        preError = preErr,
                        pendingQuestion = if (preErr == null) {
                            PendingQuestion(
                                toolCallId = toolCallId,
                                question = q,
                                options = options,
                                allowMultiple = allowMultiple,
                                allowCustom = allowCustom,
                            )
                        } else null,
                    )
                }
                AgentTools.TERMUX_RUN -> {
                    val cmd = args.str("command").trim()
                    val danger = ShellRunner.checkDangerous(cmd)
                    val preErr = when {
                        danger != null -> danger
                        termuxBridge == null || termuxUrl.isBlank() ->
                            "Termux köprüsü etkin değil. Ayarlar → Termux & Yerel Derleme bölümünden etkinleştirin."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = cmd.take(80),
                        detail = "Termux $ $cmd",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.GITHUB_CI_STATUS -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val br = args.str("branch").ifBlank { link?.branch.orEmpty() }
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = link?.let { "${it.fullName} ($br)" } ?: "CI durumu",
                        detail = "GitHub Actions koşuları sorgulanacak", mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_CI_LOGS -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = link?.let { "${it.fullName} hata günlüğü" } ?: "CI günlüğü",
                        detail = "GitHub Actions iş günlüğü okunacak", mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_RUN_WORKFLOW -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val wf = args.str("workflow").trim()
                    val br = args.str("branch").ifBlank { link?.branch.orEmpty() }
                    val listOnly = wf.equals("list", ignoreCase = true) || wf.isBlank()
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        !listOnly && githubToken.isBlank() -> "İş akışı tetiklemek için GitHub token gerekir."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (listOnly) "${link?.fullName.orEmpty()} iş akışları" else "$wf ($br)",
                        detail = if (listOnly) "Depodaki GitHub Actions iş akışları listelenecek" else "GitHub Actions iş akışı tetiklenecek: $wf · Dal: $br",
                        mutating = !listOnly, preError = preErr,
                    )
                }
                AgentTools.GITHUB_ISSUES -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val state = args.str("state").ifBlank { "open" }
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "${link?.fullName.orEmpty()} ($state)",
                        detail = "Issue listesi alınacak", mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_CREATE_PR -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val title = args.str("title").trim()
                    val base = args.str("base").trim().ifBlank { "main" }
                    val head = args.str("head").trim().ifBlank { link?.branch.orEmpty() }
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        githubToken.isBlank() -> "Pull Request oluşturmak için GitHub token gerekir."
                        title.isBlank() -> "PR başlığı (title) boş olamaz."
                        head == base -> "Kaynak dal ($head) ile hedef dal ($base) aynı olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "$head → $base: ${title.take(50)}",
                        detail = "Pull Request açılacak:\nBaşlık: $title\nDal: $head → $base",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.MULTI_EDIT -> {
                    val p = WorkspaceBackend.normalizeRelative(args.str("path"))
                    if (p.isEmpty()) throw WorkspaceSecurityException("Dosya yolu boş olamaz.")
                    if (!backend.exists(p) || backend.isDirectory(p)) {
                        return PreparedToolCall(
                            toolCallId, name, args, rawArgs, p, "Dosya bulunamadı: $p",
                            mutating = true, preError = "Dosya bulunamadı: $p",
                        )
                    }
                    val editsArr = args["edits"] as? JsonArray
                    if (editsArr == null || editsArr.isEmpty()) {
                        return PreparedToolCall(
                            toolCallId, name, args, rawArgs, p, "edits boş",
                            mutating = true, preError = "edits listesi boş olamaz.",
                        )
                    }
                    val original = backend.readFile(p)
                    var updated = original
                    editsArr.forEachIndexed { idx, el ->
                        val obj = el as? JsonObject ?: throw IllegalArgumentException("edits[$idx] geçerli nesne değil.")
                        val oldText = obj.str("old_text")
                        val newText = obj.str("new_text")
                        if (oldText.isEmpty()) throw IllegalArgumentException("edits[$idx].old_text boş olamaz.")
                        val hits = countOccurrences(updated, oldText)
                        if (hits == 0) throw IllegalArgumentException("edits[$idx].old_text dosyada bulunamadı.")
                        if (hits > 1) throw IllegalArgumentException("edits[$idx].old_text dosyada $hits kez geçiyor; daha fazla bağlam ekleyin.")
                        updated = updated.replaceFirst(oldText, newText)
                    }
                    val diff = DiffUtil.unified(p, original, updated)
                    PreparedToolCall(
                        toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                        summary = "$p (${editsArr.size} düzenleme)",
                        detail = "Çoklu düzenleme: $p (${editsArr.size} blok)",
                        mutating = true, diff = diff.unified, addedLines = diff.added, removedLines = diff.removed,
                        preparedContent = updated,
                    )
                }
                AgentTools.TODO_WRITE -> {
                    val arr = args["todos"] as? JsonArray
                    val count = arr?.size ?: 0
                    val done = arr?.count { (it as? JsonObject)?.str("status") == "completed" } ?: 0
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (count > 0) "$done/$count adım tamamlandı" else "Görev planı",
                        detail = "Görev listesi güncellenecek",
                        mutating = false,
                        preError = if (arr == null) "todos dizisi gerekli." else null,
                    )
                }
                AgentTools.WORKSPACE_DIFF -> {
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "Proje değişiklik özeti",
                        detail = "Yerel değişiklikler ve kontrol noktaları taranacak",
                        mutating = false,
                    )
                }
                AgentTools.PROJECT_MEMORY -> {
                    val action = args.str("action").lowercase().ifBlank { "read" }
                    val content = args.str("content")
                    val path = "KUTU.md"
                    if (action == "read") {
                        PreparedToolCall(toolCallId, name, args, rawArgs, path, "KUTU.md okunacak", mutating = false)
                    } else {
                        if (content.isBlank()) {
                            return PreparedToolCall(
                                toolCallId, name, args, rawArgs, path, "content boş",
                                mutating = true, preError = "write/append için content boş olamaz.",
                            )
                        }
                        val existing = if (backend.exists(path) && !backend.isDirectory(path)) runCatching { backend.readFile(path) }.getOrNull() else null
                        val next = if (action == "append" && !existing.isNullOrBlank()) {
                            existing.trimEnd() + "\n\n" + content.trim() + "\n"
                        } else {
                            content.trim() + "\n"
                        }
                        val diff = DiffUtil.unified(path, existing, next)
                        PreparedToolCall(
                            toolCallId = toolCallId, name = name, args = args, rawArgs = rawArgs,
                            summary = "$path ($action)",
                            detail = "Proje kuralları güncellenecek: $path",
                            mutating = true, diff = diff.unified, addedLines = diff.added, removedLines = diff.removed,
                            preparedContent = next,
                        )
                    }
                }
                AgentTools.MEMORY_MANAGE -> {
                    val action = args.str("action").lowercase().ifBlank { "list" }
                    val q = args.str("query").trim()
                    val content = args.str("content").trim()
                    val id = args.int("id", 0)
                    val preErr = when {
                        memoryDao == null -> "Hafıza deposu bu oturumda bağlı değil."
                        action == "add" && content.length < 4 -> "Kaydedilecek hafıza metni (content) en az 4 karakter olmalı."
                        action in setOf("update", "delete", "pin") && id <= 0 -> "Geçerli bir hafıza kimliği (id) gerekli."
                        action == "update" && content.isBlank() && args["category"] == null && args["importance"] == null && args["pinned"] == null ->
                            "Güncellenecek en az bir alan (content/category/importance/pinned) verin."
                        action !in setOf("list", "search", "add", "update", "pin", "delete") ->
                            "Geçersiz action: $action (list/search/add/update/pin/delete olmalı)."
                        else -> null
                    }
                    val sum = when (action) {
                        "search" -> "Ara: ${q.take(50)}"
                        "add" -> "Kaydet: ${content.take(50)}"
                        "update" -> "Güncelle #$id"
                        "pin" -> "Sabitle #$id"
                        "delete" -> "Sil #$id"
                        else -> "Hafızayı listele"
                    }
                    PreparedToolCall(
                        toolCallId = toolCallId,
                        name = name,
                        args = args,
                        rawArgs = rawArgs,
                        summary = sum,
                        detail = "Uzun süreli hafıza işlemi: $sum",
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.WEB_SEARCH -> {
                    val q = args.str("query").trim()
                    val src = args.str("source").ifBlank { "web" }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "“${q.take(60)}” ($src)",
                        detail = "Web araması: $q",
                        mutating = false,
                        preError = if (q.isBlank()) "query boş olamaz." else null,
                    )
                }
                AgentTools.PREVIEW_WEB -> {
                    val title = args.str("title").trim().ifBlank { "Web Önizleme" }
                    val url = args.str("url").trim()
                    val html = args.str("html")
                    val filePath = args.str("file_path").trim()
                    val preErr = if (url.isBlank() && html.isBlank() && filePath.isBlank()) {
                        "url, html veya file_path parametrelerinden en az biri verilmelidir."
                    } else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = title.take(60),
                        detail = url.ifBlank { filePath.ifBlank { "HTML önizleme" } },
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.TERMUX_BG_START -> {
                    val srv = args.str("name").trim().ifBlank { "dev" }
                    val cmd = args.str("command").trim()
                    val danger = ShellRunner.checkDangerous(cmd)
                    val preErr = when {
                        termuxBridge == null || termuxUrl.isBlank() -> "Termux köprüsü etkin değil."
                        danger != null -> danger
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "$srv: ${cmd.take(60)}",
                        detail = "$ $cmd",
                        mutating = true,
                        preError = preErr,
                    )
                }
                AgentTools.TERMUX_BG_LOGS -> {
                    val srv = args.str("name").trim()
                    val preErr = if (termuxBridge == null || termuxUrl.isBlank()) "Termux köprüsü etkin değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (srv.isBlank()) "Çalışan sunucular" else "$srv günlüğü",
                        detail = "Termux arka plan günlüğü okunacak",
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.TERMUX_BG_STOP -> {
                    val srv = args.str("name").trim()
                    val preErr = when {
                        termuxBridge == null || termuxUrl.isBlank() -> "Termux köprüsü etkin değil."
                        srv.isBlank() -> "Durdurulacak sunucu adı (name) boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = srv.ifBlank { "Sunucu" },
                        detail = "Termux arka plan sunucusu durdurulacak: $srv",
                        mutating = true,
                        preError = preErr,
                    )
                }
                AgentTools.GITHUB_CREATE_BRANCH -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val newBr = args.str("branch_name").trim()
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        githubToken.isBlank() -> "Dal oluşturmak için GitHub token gerekir."
                        newBr.isBlank() -> "branch_name boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "${link?.branch.orEmpty()} → $newBr",
                        detail = "Yeni GitHub dalı açılacak ve çalışma alanı bu dala geçirilecek: $newBr",
                        mutating = true,
                        preError = preErr,
                    )
                }
                AgentTools.GITHUB_PR_DIFF -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val prNum = args.int("pr_number", 0)
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (prNum > 0) "PR #$prNum farkları" else "${link?.fullName.orEmpty()} PR listesi",
                        detail = "GitHub Pull Request bilgileri okunacak",
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.GITHUB_DOWNLOAD_RELEASE -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val tag = args.str("tag").trim().ifBlank { "latest" }
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "${link?.fullName.orEmpty()} ($tag)",
                        detail = "GitHub Release ve indirme bağlantıları alınacak",
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.LIST_SKILLS -> PreparedToolCall(
                    toolCallId, name, args, rawArgs,
                    summary = "Proje & global beceriler",
                    detail = "Kurulu SKILL.md dosyaları ve proje teknolojileri taranacak",
                    mutating = false,
                )
                AgentTools.LOAD_SKILL -> {
                    val skillName = args.str("name").trim()
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = skillName.ifBlank { "skill" },
                        detail = "SKILL.md talimatları yüklenecek: $skillName",
                        mutating = false,
                        preError = if (skillName.isBlank()) "name boş olamaz." else null,
                    )
                }
                AgentTools.FIND_SKILLS -> {
                    val q = args.str("query").trim()
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = q.ifBlank { "Projeye uygun beceriler" },
                        detail = "Yerleşik ve çevrimiçi GitHub SKILL.md katalogları aranacak",
                        mutating = false,
                    )
                }
                AgentTools.INSTALL_SKILL -> {
                    val skillName = SkillManager.slugify(args.str("name"))
                    val scope = args.str("scope").lowercase().ifBlank { "project" }
                    val sourceUrl = args.str("source_url").trim()
                    val instructions = args.str("instructions").trim()
                    val desc = args.str("description").trim()
                    val isCurated = SkillManager.CURATED_SKILLS.any { it.name.equals(skillName, ignoreCase = true) || it.name.equals(sourceUrl, ignoreCase = true) }
                    val preErr = when {
                        skillManager == null -> "Skill yöneticisi kullanılamıyor."
                        skillName.isBlank() -> "Geçerli bir skill adı (name) gerekli."
                        sourceUrl.isBlank() && instructions.isBlank() && !isCurated ->
                            "source_url, instructions veya yerleşik katalog adı (find_skills ile bulunabilir) gerekli."
                        else -> null
                    }
                    val targetDesc = if (scope == "global") "Global skill klasörü ($skillName)" else ".kutu/skills/$skillName/SKILL.md"
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "$skillName → $scope",
                        detail = "SKILL.md kurulacak: $targetDesc" + if (sourceUrl.isNotBlank()) "\nKaynak: $sourceUrl" else if (desc.isNotBlank()) "\nAçıklama: $desc" else "",
                        mutating = true,
                        preError = preErr,
                    )
                }
                AgentTools.VERIFY_PROJECT -> {
                    val cmd = args.str("command").trim()
                    val spec = ProjectVerifier.detect(backend, customCommand = cmd.ifBlank { customVerifyCommand }, projectRules = projectRules)
                    val preErr = if (spec == null) "Bu proje için otomatik doğrulama komutu algılanamadı; command parametresi verin." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = spec?.command ?: cmd.ifBlank { "Doğrula" },
                        detail = "Proje doğrulama komutu çalıştırılacak: ${spec?.command ?: cmd}",
                        mutating = true,
                        preError = preErr,
                    )
                }
                AgentTools.RUN_SUBAGENT -> {
                    val role = args.str("role").lowercase().ifBlank { "research" }
                    val task = args.str("task").trim()
                    val preErr = when {
                        subagentRunner == null -> "Alt ajan çalıştırıcısı bu bağlamda kullanılamıyor."
                        task.isBlank() -> "task boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "[$role] ${task.take(64)}",
                        detail = "İzole alt ajan ($role) çalıştırılacak",
                        mutating = false,
                        preError = preErr,
                    )
                }
                AgentTools.ADB_STATUS -> {
                    val preErr = if (adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget))) {
                        "Kablosuz ADB etkin değil. Ayarlar → Ajan → Kablosuz ADB bölümünden etkinleştirin."
                    } else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = args.str("serial").ifBlank { "Cihaz & mDNS durumu" },
                        detail = "ADB bağlantısı ve bağlı cihazlar denetlenecek",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.ANDROID_RUN -> {
                    val preErr = when {
                        adbBridge == null -> "ADB etkin değil (Ayarlar → Termux → Kablosuz ADB ya da USB)."
                        termuxBridge == null -> "Termux köprüsü etkin değil."
                        else -> null
                    }
                    val build = if (args.bool("skip_build", false)) "derleme yok" else args.str("build_command").ifBlank { "./gradlew assembleDebug" }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = build,
                        detail = "Derlenecek ($build), telefona kurulup açılacak ve çökme denetlenecek.",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.ADB_INSTALL -> {
                    val apk = args.str("apk_path").trim()
                    val pkg = args.str("launch_package").trim()
                    val preErr = when {
                        adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget)) -> "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli)."
                        apk.isBlank() -> "apk_path boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = apk.substringAfterLast('/') + if (pkg.isNotBlank()) " → $pkg" else "",
                        detail = "APK telefona kurulacak: $apk" + if (pkg.isNotBlank()) "\nArdından başlatılacak: $pkg" else "",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.ADB_LOGCAT -> {
                    val pkg = args.str("package_name").trim()
                    val crash = args.bool("crash_only", false)
                    val clear = args.bool("clear_first", false)
                    val preErr = if (adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget))) "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli)." else null
                    val label = when {
                        clear -> "Tamponu temizle"
                        crash && pkg.isNotBlank() -> "$pkg (crash)"
                        crash -> "Crash logları"
                        pkg.isNotBlank() -> pkg
                        else -> "Son loglar"
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = label,
                        detail = "ADB Logcat okunacak ($label)",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.ADB_SCREENSHOT -> {
                    val preErr = if (adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget))) "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli)." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "Canlı cihaz ekranı",
                        detail = "ADB ile cihaz ekran görüntüsü alınacak",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.ADB_UI_TREE -> {
                    val preErr = if (adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget))) "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli)." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "Ekran öğeleri & koordinatlar",
                        detail = "uiautomator dump ile canlı UI ağacı okunacak",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.ADB_SHELL -> {
                    val cmd = args.str("command").trim()
                    val danger = AdbBridge.checkDangerousAdbShell(cmd)
                    val preErr = when {
                        adbBridge == null || (termuxUrl.isBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget)) -> "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli)."
                        danger != null -> danger
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = cmd.take(80),
                        detail = "adb shell $cmd",
                        mutating = true, preError = preErr,
                    )
                }
                AgentTools.GITHUB_COMMITS -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val br = args.str("branch").ifBlank { link?.branch.orEmpty() }
                    val path = args.str("path").trim()
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = br + if (path.isNotBlank()) " · $path" else "",
                        detail = "GitHub commit geçmişi okunacak ($br)",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_COMMIT_DIFF -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val sha = args.str("sha").trim().ifBlank { link?.branch.orEmpty().ifBlank { "HEAD" } }
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = sha.take(12),
                        detail = "GitHub commit içeriği ve farkları okunacak: $sha",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_BRANCHES -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val target = args.str("switch_to").trim()
                    val preErr = if (link == null) "Bu çalışma alanı bir GitHub deposuna bağlı değil." else null
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = if (target.isBlank()) "Dalları listele" else "Dala geç: $target",
                        detail = if (target.isBlank()) "Depodaki tüm GitHub dalları listelenecek" else "Çalışma alanı '$target' dalına geçirilip güncellenecek",
                        mutating = target.isNotBlank(), preError = preErr,
                    )
                }
                AgentTools.GITHUB_COMPARE -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val base = args.str("base").trim()
                    val head = args.str("head").trim().ifBlank { link?.branch.orEmpty() }
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        base.isBlank() -> "base dal veya commit SHA boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "$base…$head",
                        detail = "GitHub karşılaştırması: $base...$head",
                        mutating = false, preError = preErr,
                    )
                }
                AgentTools.GITHUB_COMMENT -> {
                    val link = githubSync?.getLink(workspaceUri)
                    val num = args.int("number", 0)
                    val body = args.str("body").trim()
                    val preErr = when {
                        link == null -> "Bu çalışma alanı bir GitHub deposuna bağlı değil."
                        githubToken.isBlank() -> "Yorum göndermek için GitHub token gerekir."
                        num <= 0 -> "Geçerli bir issue/PR numarası (number) gerekir."
                        body.isBlank() -> "Yorum metni (body) boş olamaz."
                        else -> null
                    }
                    PreparedToolCall(
                        toolCallId, name, args, rawArgs,
                        summary = "#$num yorum",
                        detail = "#$num üzerine yorum gönderilecek:\n${body.take(240)}",
                        mutating = true, preError = preErr,
                    )
                }
                else -> {
                    val mcpTool = mcpTools.firstOrNull { it.qualifiedName == name }
                    if (mcpTool != null) {
                        PreparedToolCall(
                            toolCallId, name, args, rawArgs,
                            summary = "${mcpTool.serverName}: ${mcpTool.toolName}",
                            detail = "MCP aracı çalıştırılacak: ${mcpTool.serverName} / ${mcpTool.toolName}\n$rawArgs",
                            mutating = AgentTools.isMutating(name),
                            preError = if (mcpClient == null) "MCP istemcisi kullanılamıyor." else null,
                        )
                    } else {
                        val known = AgentTools.ALL_NAMES + mcpTools.map { it.qualifiedName }
                        val hints = ToolCallRepair.suggest(name, known)
                        PreparedToolCall(
                            toolCallId, name, args, rawArgs, name, name, mutating = false,
                            preError = "Bilinmeyen araç: $name." +
                                if (hints.isNotEmpty()) " Şunu mu demek istedin: ${hints.joinToString()}?" else
                                    " Yalnızca araç listesindeki adları kullan.",
                        )
                    }
                }
            }
        } catch (e: Exception) {
            PreparedToolCall(
                toolCallId, name, args, rawArgs, args.str("path").ifBlank { name }, name,
                mutating = AgentTools.isMutating(name), preError = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    /** Hazırlanmış (ve gerekiyorsa kullanıcı tarafından onaylanmış) aracı çalıştırır. */
    suspend fun execute(p: PreparedToolCall): ToolExecutionResult {
        if (p.preError != null) {
            return ToolExecutionResult(ok = false, modelOutput = "Hata: ${p.preError}", displayOutput = p.preError)
        }
        return try {
            when (p.name) {
                AgentTools.LIST_DIR -> execListDir(p.args)
                AgentTools.READ_FILE -> execReadFile(p.args)
                AgentTools.SEARCH_FILES -> execSearchFiles(p.args)
                AgentTools.FIND_FILES -> execFindFiles(p.args)
                AgentTools.CODE_OUTLINE -> execCodeOutline(p.args)
                AgentTools.WEB_FETCH -> execWebFetch(p.args)
                AgentTools.WEB_SEARCH -> execWebSearch(p.args)
                AgentTools.TODO_WRITE -> execTodoWrite(p.args)
                AgentTools.WORKSPACE_DIFF -> execWorkspaceDiff()
                AgentTools.PROJECT_MEMORY -> execProjectMemory(p)
                AgentTools.MEMORY_MANAGE -> execMemoryManage(p.args)
                AgentTools.PREVIEW_WEB -> execPreviewWeb(p.args)
                AgentTools.WRITE_FILE -> execWriteFile(p)
                AgentTools.EDIT_FILE -> execEditFile(p)
                AgentTools.MULTI_EDIT -> execEditFile(p)
                AgentTools.DELETE_FILE -> execDeleteFile(p)
                AgentTools.MOVE_FILE -> execMoveFile(p)
                AgentTools.RUN_SHELL -> execRunShell(p.args)
                AgentTools.TERMUX_RUN -> execTermuxRun(p.args)
                AgentTools.TERMUX_BG_START -> execTermuxBgStart(p.args)
                AgentTools.TERMUX_BG_LOGS -> execTermuxBgLogs(p.args)
                AgentTools.TERMUX_BG_STOP -> execTermuxBgStop(p.args)
                AgentTools.GITHUB_STATUS -> execGitHubStatus()
                AgentTools.GITHUB_COMMITS -> execGitHubCommits(p.args)
                AgentTools.GITHUB_COMMIT_DIFF -> execGitHubCommitDiff(p.args)
                AgentTools.GITHUB_BRANCHES -> execGitHubBranches(p.args)
                AgentTools.GITHUB_COMPARE -> execGitHubCompare(p.args)
                AgentTools.GITHUB_COMMENT -> execGitHubComment(p.args)
                AgentTools.GITHUB_PULL -> execGitHubPull(p.args)
                AgentTools.GITHUB_PUSH -> execGitHubPush(p.args)
                AgentTools.GITHUB_CREATE_BRANCH -> execGitHubCreateBranch(p.args)
                AgentTools.GITHUB_CI_STATUS -> execGitHubCiStatus(p.args)
                AgentTools.GITHUB_CI_LOGS -> execGitHubCiLogs(p.args)
                AgentTools.GITHUB_RUN_WORKFLOW -> execGitHubRunWorkflow(p.args)
                AgentTools.GITHUB_ISSUES -> execGitHubIssues(p.args)
                AgentTools.GITHUB_CREATE_PR -> execGitHubCreatePr(p.args)
                AgentTools.GITHUB_PR_DIFF -> execGitHubPrDiff(p.args)
                AgentTools.GITHUB_DOWNLOAD_RELEASE -> execGitHubDownloadRelease(p.args)
                AgentTools.LIST_SKILLS -> execListSkills()
                AgentTools.LOAD_SKILL -> execLoadSkill(p.args)
                AgentTools.FIND_SKILLS -> execFindSkills(p.args)
                AgentTools.INSTALL_SKILL -> execInstallSkill(p.args)
                AgentTools.VERIFY_PROJECT -> execVerifyProject(p.args)
                AgentTools.RUN_SUBAGENT -> execRunSubagent(p.args)
                AgentTools.ADB_STATUS -> execAdbStatus(p.args)
                AgentTools.ADB_INSTALL -> execAdbInstall(p.args)
                AgentTools.ANDROID_RUN -> execAndroidRun(p.args)
                AgentTools.ADB_LOGCAT -> execAdbLogcat(p.args)
                AgentTools.ADB_SCREENSHOT -> execAdbScreenshot(p.args)
                AgentTools.ADB_UI_TREE -> execAdbUiTree(p.args)
                AgentTools.ADB_SHELL -> execAdbShell(p.args)
                else -> {
                    val mcpTool = mcpTools.firstOrNull { it.qualifiedName == p.name }
                    if (mcpTool != null) execMcpTool(mcpTool, p.args)
                    else ToolExecutionResult(false, "Bilinmeyen araç: ${p.name}", "Bilinmeyen araç: ${p.name}")
                }
            }
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            ToolExecutionResult(false, "Hata: $msg", msg)
        }
    }

    private suspend fun execListDir(args: JsonObject): ToolExecutionResult {
        val path = args.str("path").ifBlank { "." }
        val depth = args.int("depth", 2).coerceIn(1, 4)
        val entries = backend.listDir(path, maxDepth = depth, maxEntries = 200)
        if (entries.isEmpty()) {
            val msg = "Klasör boş veya bulunamadı: $path"
            return ToolExecutionResult(true, msg, msg)
        }
        val body = buildString {
            entries.forEach { e ->
                if (e.isDir) append(e.path).append("/\n")
                else append(e.path).append(" (").append(formatSize(e.size)).append(")\n")
            }
            if (entries.size >= 200) append("… (200 öğe ile sınırlandı)")
        }.trimEnd()
        return ToolExecutionResult(true, body, body)
    }

    private suspend fun execReadFile(args: JsonObject): ToolExecutionResult {
        val many = args.strList("paths")
        if (many.isNotEmpty()) {
            val parts = many.take(12).map { spec ->
                val m = Regex("""^(.+?):(\d+)(?:-(\d+))?$""").find(spec)
                val obj = if (m != null) {
                    val st = m.groupValues[2].toInt()
                    val en = m.groupValues[3].toIntOrNull() ?: (st + 249)
                    JsonObject(mapOf("path" to JsonPrimitive(m.groupValues[1]), "start_line" to JsonPrimitive(st), "end_line" to JsonPrimitive(en)))
                } else JsonObject(mapOf("path" to JsonPrimitive(spec)))
                runCatching { execReadFile(obj).modelOutput }.getOrElse { "# $spec\nHata: ${it.message}" }
            }
            val perFile = MAX_TOOL_MODEL_CHARS / parts.size.coerceAtLeast(1)
            val body = parts.joinToString("\n\n") { if (it.length > perFile) it.take(perFile) + "\n… (kısaltıldı; bu dosyayı tek başına aralıkla okuyun)" else it }
            val note = if (many.size > 12) "\n\n(${many.size - 12} dosya daha istendi; bir sonraki çağrıda okuyun)" else ""
            return ToolExecutionResult(true, body + note, body.take(4000))
        }
        val path = args.str("path")
        if (path.isBlank()) return ToolExecutionResult(false, "Hata: `path` ya da `paths` gerekli.", "Dosya yolu yok.")
        val content = backend.readFile(path)
        val lines = content.split('\n')
        val total = lines.size
        val start = args.int("start_line", 1).coerceIn(1, maxOf(1, total))
        val end = args.int("end_line", start + 249).coerceIn(start, total)
        val width = end.toString().length.coerceAtLeast(3)
        val body = buildString {
            append("# ").append(path).append(" (satır ").append(start).append('-').append(end).append(" / toplam ").append(total).append(")\n")
            for (i in start..end) {
                append(i.toString().padStart(width)).append(" | ").append(lines[i - 1]).append('\n')
            }
            if (end < total) {
                append("… (${total - end} satır daha var; devamı için start_line=${end + 1} kullanın)")
            }
        }.trimEnd()
        val preview = body.take(4000)
        return ToolExecutionResult(true, body.take(MAX_TOOL_MODEL_CHARS), preview)
    }

    private suspend fun execSearchFiles(args: JsonObject): ToolExecutionResult {
        val query = args.str("query")
        if (query.isBlank()) return ToolExecutionResult(false, "Hata: query boş olamaz.", "query boş olamaz.")
        val subPath = args.str("path")
        val isRegex = args.bool("is_regex", false)
        val glob = args.str("glob").trim()
        val globRegex = if (glob.isNotEmpty()) globToRegex(glob) else null
        val matcher = if (isRegex) Regex(query) else null
        val files = backend.walkFiles(subPath, maxFiles = 400)
        val hits = ArrayList<String>()
        var searched = 0
        for (entry in files) {
            if (hits.size >= 80) break
            if (entry.size > 512_000) continue
            if (globRegex != null && !globRegex.matches(entry.name) && !globRegex.matches(entry.path)) continue
            val text = runCatching { backend.readFile(entry.path, 512_000) }.getOrNull() ?: continue
            searched++
            val lines = text.split('\n')
            for (idx in lines.indices) {
                val line = lines[idx]
                val matched = if (matcher != null) matcher.containsMatchIn(line) else line.contains(query, ignoreCase = true)
                if (matched) {
                    hits.add("${entry.path}:${idx + 1}: ${line.trim().take(200)}")
                    if (hits.size >= 80) break
                }
            }
        }
        val out = if (hits.isEmpty()) {
            "Eşleşme bulunamadı ($searched dosya tarandı)."
        } else {
            hits.joinToString("\n") + if (hits.size >= 80) "\n… (ilk 80 eşleşme gösterildi)" else ""
        }
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execFindFiles(args: JsonObject): ToolExecutionResult {
        val pattern = args.str("pattern").trim()
        if (pattern.isEmpty()) return ToolExecutionResult(false, "Hata: pattern boş olamaz.", "pattern boş olamaz.")
        val subPath = args.str("path")
        val regex = globToRegex(pattern)
        val matches = backend.walkFiles(subPath, maxFiles = 1000)
            .filter { regex.matches(it.name) || regex.matches(it.path) }
            .take(150)
        val out = if (matches.isEmpty()) "Desenle eşleşen dosya bulunamadı: $pattern"
        else matches.joinToString("\n") { "${it.path} (${formatSize(it.size)})" }
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execWriteFile(p: PreparedToolCall): ToolExecutionResult {
        val path = WorkspaceBackend.normalizeRelative(p.args.str("path"))
        val content = p.preparedContent ?: p.args.str("content")
        val cp = checkpoints?.capture(chatId, p.name, "Yazıldı: $path", listOf(path), backend)
        backend.writeFile(path, content)
        val out = "Dosya yazıldı: $path (+${p.addedLines} -${p.removedLines} satır)"
        return ToolExecutionResult(true, out, out, p.diff, p.addedLines, p.removedLines, cp?.id.orEmpty())
    }

    private suspend fun execEditFile(p: PreparedToolCall): ToolExecutionResult {
        val path = WorkspaceBackend.normalizeRelative(p.args.str("path"))
        val updated = p.preparedContent ?: return ToolExecutionResult(false, "Hata: düzenleme içeriği hazırlanamadı.", "Düzenleme başarısız.")
        val cp = checkpoints?.capture(chatId, p.name, "Düzenlendi: $path", listOf(path), backend)
        backend.writeFile(path, updated)
        val out = "Dosya düzenlendi: $path (+${p.addedLines} -${p.removedLines} satır)"
        return ToolExecutionResult(true, out, out, p.diff, p.addedLines, p.removedLines, cp?.id.orEmpty())
    }

    private suspend fun execDeleteFile(p: PreparedToolCall): ToolExecutionResult {
        val path = WorkspaceBackend.normalizeRelative(p.args.str("path"))
        val cp = checkpoints?.capture(chatId, p.name, "Silindi: $path", listOf(path), backend)
        val ok = backend.delete(path)
        val out = if (ok) "Silindi: $path" else "Silinemedi: $path"
        return ToolExecutionResult(ok, out, out, p.diff, p.addedLines, p.removedLines, if (ok) cp?.id.orEmpty() else "")
    }

    private suspend fun execMoveFile(p: PreparedToolCall): ToolExecutionResult {
        val from = WorkspaceBackend.normalizeRelative(p.args.str("from_path"))
        val to = WorkspaceBackend.normalizeRelative(p.args.str("to_path"))
        val cp = checkpoints?.capture(chatId, p.name, "Taşındı: $from → $to", listOf(from, to), backend)
        val ok = backend.move(from, to)
        val out = if (ok) "Taşındı: $from → $to" else "Taşınamadı: $from → $to"
        return ToolExecutionResult(ok, out, out, checkpointId = if (ok) cp?.id.orEmpty() else "")
    }

    private suspend fun execRunShell(args: JsonObject): ToolExecutionResult {
        val cmd = args.str("command").trim()
        val timeout = args.int("timeout_sec", 20)
        val dir = backend.nativeDir ?: return ToolExecutionResult(
            false,
            "Hata: Bu çalışma alanında shell çalıştırılamıyor (SAF modu).",
            "Shell için uygulama içi proje veya Tüm Dosyalara Erişim gerekir.",
        )
        val res = ShellRunner.run(cmd, dir, timeout)
        val header = "Çıkış kodu: ${res.exitCode}" + if (res.timedOut) " (zaman aşımı)" else ""
        val full = if (res.output.isBlank()) header else "$header\n${res.output}"
        return ToolExecutionResult(ok = res.exitCode == 0 && !res.timedOut, modelOutput = full, displayOutput = full)
    }

    private suspend fun execGitHubStatus(): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub senkronizasyonu etkin değil.", "GitHub etkin değil.")
        val st = sync.status(workspaceUri, backend)
        val link = st.link
        val remoteCommits = runCatching {
            sync.api.listCommits(githubToken, link.owner, link.repo, branchOrSha = link.branch, limit = 5)
        }.getOrDefault(emptyList())
        val remoteHead = remoteCommits.firstOrNull()?.sha.orEmpty()
        val remoteAhead = remoteHead.isNotBlank() && link.commitSha.isNotBlank() && remoteHead != link.commitSha

        val out = buildString {
            append("Depo: ${link.fullName} · Dal: ${link.branch}\n")
            append("Yerel senkron SHA: ${link.shortSha.ifBlank { "(henüz senkronize edilmedi)" }}")
            if (remoteHead.isNotBlank()) {
                append(" · Uzak HEAD: ${remoteHead.take(7)}")
                if (remoteAhead) append(" [UZAK DAL İLERİDE — github_pull veya github_commits önerilir]")
                else append(" [güncel]")
            }
            append('\n')
            append("Push yetkisi: ").append(if (githubToken.isNotBlank()) "HAZIR (github_push ile doğrudan commit+push yapabilirsin)" else "Token yok (salt-okunur)").append('\n')
            if (st.isClean) {
                append("Yerel çalışma alanı temiz (bekleyen dosya değişikliği yok).\n")
            } else {
                if (st.added.isNotEmpty()) append("Eklenen (${st.added.size}):\n").append(st.added.joinToString("\n") { "  + $it" }).append('\n')
                if (st.modified.isNotEmpty()) append("Değişen (${st.modified.size}):\n").append(st.modified.joinToString("\n") { "  ~ $it" }).append('\n')
                if (st.deleted.isNotEmpty()) append("Silinen (${st.deleted.size}):\n").append(st.deleted.joinToString("\n") { "  - $it" }).append('\n')
            }
            if (remoteCommits.isNotEmpty()) {
                append("\nSon commit'ler (${link.branch}):\n")
                remoteCommits.forEach { c ->
                    val firstLine = c.commit.message.lineSequence().firstOrNull().orEmpty().take(90)
                    val author = c.author?.login?.ifBlank { null } ?: c.commit.author?.name.orEmpty()
                    val date = c.commit.author?.date?.take(10).orEmpty()
                    append("  • ${c.sha.take(7)} ($date · $author): $firstLine\n")
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execGitHubCommits(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val branch = args.str("branch").trim().ifBlank { link.branch }
        val path = args.str("path").trim()
        val limit = args.int("limit", 15).coerceIn(1, 50)
        val commits = sync.api.listCommits(githubToken, link.owner, link.repo, branchOrSha = branch, path = path, limit = limit)
        if (commits.isEmpty()) {
            val msg = "${link.fullName} ($branch) üzerinde commit bulunamadı."
            return ToolExecutionResult(true, msg, msg)
        }
        val out = buildString {
            append("GitHub Commit Geçmişi — ${link.fullName} ($branch")
            if (path.isNotBlank()) append(" · $path")
            append(", son ${commits.size}):\n")
            commits.forEach { c ->
                val title = c.commit.message.lineSequence().firstOrNull().orEmpty().take(100)
                val author = c.author?.login?.ifBlank { null } ?: c.commit.author?.name.orEmpty()
                val date = c.commit.author?.date?.take(16)?.replace('T', ' ').orEmpty()
                val syncedMark = if (c.sha == link.commitSha) " [yerel]" else ""
                append("- ${c.sha.take(7)}$syncedMark · $date · $author: $title\n")
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out.take(4000))
    }

    private suspend fun execGitHubCommitDiff(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val rawSha = args.str("sha").trim()
        val ref = if (rawSha.isBlank() || rawSha.equals("HEAD", ignoreCase = true)) link.branch else rawSha
        val detail = sync.api.getCommitDetail(githubToken, link.owner, link.repo, ref)
        val author = detail.author?.login?.ifBlank { null } ?: detail.commit.author?.name.orEmpty()
        val date = detail.commit.author?.date?.take(16)?.replace('T', ' ').orEmpty()
        val out = buildString {
            append("Commit ${detail.sha.take(7)} · $author · $date\n")
            append("${detail.commit.message.trim()}\n")
            detail.stats?.let { append("İstatistik: +${it.additions} -${it.deletions} (${detail.files.size} dosya)\n") }
            if (detail.htmlUrl.isNotBlank()) append("URL: ${detail.htmlUrl}\n")
            append("\nDeğişen dosyalar:\n")
            var patchBudget = 12_000
            detail.files.forEach { f ->
                append("• [${f.status}] ${f.filename} (+${f.additions} -${f.deletions})\n")
                val patch = f.patch
                if (!patch.isNullOrBlank() && patchBudget > 0) {
                    val slice = patch.take(patchBudget.coerceAtMost(2500))
                    append("```diff\n").append(slice).append("\n```\n")
                    patchBudget -= slice.length
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(5000))
    }

    private suspend fun execGitHubBranches(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val switchTo = args.str("switch_to").trim()
        if (switchTo.isNotBlank()) {
            val res = sync.switchOrCreateBranch(
                workspaceUri = workspaceUri,
                backend = backend,
                token = githubToken,
                targetBranch = switchTo,
                createNew = false,
                chatId = chatId,
                checkpoints = checkpoints,
            )
            val ok = res.conflicts.isEmpty()
            val msg = "Dal değiştirildi → $switchTo\n${res.summary}"
            return ToolExecutionResult(ok, msg, msg)
        }
        val branches = sync.api.listBranches(githubToken, link.owner, link.repo)
        val out = buildString {
            append("GitHub Dalları — ${link.fullName} (aktif: ${link.branch}):\n")
            branches.forEach { b ->
                val active = if (b.name == link.branch) " * (aktif)" else ""
                append("- ${b.name}$active @ ${b.commit.sha.take(7)}\n")
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execGitHubCompare(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val base = args.str("base").trim()
        val head = args.str("head").trim().ifBlank { link.branch }
        val cmp = sync.api.compareRefs(githubToken, link.owner, link.repo, base, head)
        val out = buildString {
            append("Karşılaştırma: $base...$head (${cmp.status})\n")
            append("İleride: ${cmp.aheadBy} commit · Geride: ${cmp.behindBy} commit · Değişen dosya: ${cmp.files.size}\n")
            if (cmp.commits.isNotEmpty()) {
                append("\nCommit'ler:\n")
                cmp.commits.take(25).forEach { c ->
                    val title = c.commit.message.lineSequence().firstOrNull().orEmpty().take(90)
                    append("  • ${c.sha.take(7)}: $title\n")
                }
            }
            if (cmp.files.isNotEmpty()) {
                append("\nDeğişen dosyalar:\n")
                cmp.files.take(40).forEach { f ->
                    append("  - [${f.status}] ${f.filename} (+${f.additions} -${f.deletions})\n")
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(4500))
    }

    private suspend fun execGitHubComment(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val number = args.int("number", 0)
        val body = args.str("body").trim()
        val res = sync.api.createIssueComment(githubToken, link.owner, link.repo, number, body)
        val out = "Yorum gönderildi (#$number): ${res.htmlUrl}"
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execGitHubPull(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub senkronizasyonu etkin değil.", "GitHub etkin değil.")
        val force = args.bool("force", false)
        val res = sync.pull(workspaceUri, backend, githubToken, chatId = chatId, checkpoints = checkpoints, force = force)
        val ok = res.conflicts.isEmpty()
        val detail = buildString {
            append(res.summary)
            if (res.updatedFiles.isNotEmpty()) append("\nÇekilen: ").append(res.updatedFiles.take(20).joinToString())
            if (res.deletedFiles.isNotEmpty()) append("\nSilinen: ").append(res.deletedFiles.take(20).joinToString())
        }
        return ToolExecutionResult(ok = ok, modelOutput = detail, displayOutput = detail)
    }

    private suspend fun execGitHubPush(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub senkronizasyonu etkin değil.", "GitHub etkin değil.")
        val msg = args.str("commit_message").trim().ifBlank { "Kutu üzerinden güncelleme" }
        val autoPull = args.bool("auto_pull", true)
        val res = sync.push(
            workspaceUri = workspaceUri,
            backend = backend,
            token = githubToken,
            commitMessage = msg,
            autoPull = autoPull,
            chatId = chatId,
            checkpoints = checkpoints,
        )
        return ToolExecutionResult(true, res.summary, res.summary)
    }

    private suspend fun execCodeOutline(args: JsonObject): ToolExecutionResult {
        val path = args.str("path")
        val maxFiles = args.int("max_files", 30).coerceIn(1, 80)
        val out = CodeOutline.outline(backend, path, maxFiles)
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(4000))
    }

    private suspend fun execWebFetch(args: JsonObject): ToolExecutionResult {
        val url = args.str("url").trim()
        val maxChars = args.int("max_chars", 12_000)
        val res = WebFetch.fetch(url, maxChars = maxChars)
        val header = "HTTP ${res.statusCode} · ${res.url}"
        val full = "$header\n\n${res.text}"
        return ToolExecutionResult(ok = res.statusCode in 200..299, modelOutput = full, displayOutput = full.take(4000))
    }

    private suspend fun execTermuxRun(args: JsonObject): ToolExecutionResult {
        val bridge = termuxBridge ?: return ToolExecutionResult(false, "Termux köprüsü etkin değil.", "Termux etkin değil.")
        val cmd = args.str("command").trim()
        val timeout = args.int("timeout_sec", 180)
        val (res, syncNote) = runTermuxInProject(cmd, args.str("cwd"), timeout)
        val header = "Termux çıkış kodu: ${res.exitCode} (${res.durationMs} ms)" + if (res.timedOut) " [zaman aşımı]" else ""
        val combined = buildString {
            append(header)
            if (syncNote.isNotBlank()) append("\n").append(syncNote)
            if (res.stdout.isNotBlank()) append("\n").append(res.stdout.trimEnd())
            if (res.stderr.isNotBlank()) append("\n[stderr]\n").append(res.stderr.trimEnd())
        }
        return ToolExecutionResult(ok = res.exitCode == 0 && !res.timedOut, modelOutput = combined, displayOutput = combined.take(5000))
    }

    private suspend fun execGitHubCiStatus(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val branch = args.str("branch").ifBlank { link.branch }
        val limit = args.int("limit", 5).coerceIn(1, 10)
        val runs = sync.api.listWorkflowRuns(githubToken, link.owner, link.repo, branch, limit)
        if (runs.isEmpty()) {
            val msg = "${link.fullName} ($branch) üzerinde GitHub Actions koşusu bulunamadı."
            return ToolExecutionResult(true, msg, msg)
        }
        val out = buildString {
            append("GitHub Actions — ${link.fullName} ($branch):\n")
            for (r in runs) {
                val state = r.conclusion ?: r.status
                append("- #${r.id} [${state.uppercase()}] ${r.name} (${r.headSha.take(7)})\n")
            }
            val latest = runs.first()
            val jobs = runCatching { sync.api.listRunJobs(githubToken, link.owner, link.repo, latest.id) }.getOrDefault(emptyList())
            if (jobs.isNotEmpty()) {
                append("\nSon koşu (#${latest.id}) işleri:\n")
                for (j in jobs) {
                    val jState = j.conclusion ?: j.status
                    append("  • Job #${j.id} ${j.name}: ${jState.uppercase()}\n")
                    j.steps.filter { it.conclusion == "failure" || it.status == "in_progress" }.forEach { st ->
                        append("      - Adım ${st.number}: ${st.name} (${st.conclusion ?: st.status})\n")
                    }
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execGitHubCiLogs(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        var jobId = (args["job_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
        if (jobId == 0L) {
            var runId = (args["run_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            if (runId == 0L) {
                val runs = sync.api.listWorkflowRuns(githubToken, link.owner, link.repo, link.branch, 5)
                val targetRun = runs.firstOrNull { it.conclusion == "failure" } ?: runs.firstOrNull()
                    ?: return ToolExecutionResult(false, "İncelenecek GitHub Actions koşusu bulunamadı.", "Koşu yok.")
                runId = targetRun.id
            }
            val jobs = sync.api.listRunJobs(githubToken, link.owner, link.repo, runId)
            val targetJob = jobs.firstOrNull { it.conclusion == "failure" } ?: jobs.firstOrNull()
                ?: return ToolExecutionResult(false, "Koşu #$runId için iş (job) bulunamadı.", "İş yok.")
            jobId = targetJob.id
        }
        val logs = sync.api.getJobLogs(githubToken, link.owner, link.repo, jobId)
        val out = "Job #$jobId Günlüğü:\n$logs"
        return ToolExecutionResult(true, out, out.take(5000))
    }

    private suspend fun execGitHubRunWorkflow(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val wf = args.str("workflow").trim()
        if (wf.isBlank() || wf.equals("list", ignoreCase = true)) {
            val list = sync.api.listWorkflows(githubToken, link.owner, link.repo)
            val out = if (list.isEmpty()) "Depoda GitHub Actions iş akışı yok."
            else list.joinToString("\n") { "- ${it.name}: ${it.path.substringAfterLast('/')} (id=${it.id}, ${it.state})" }
            return ToolExecutionResult(true, out, out)
        }
        val branch = args.str("branch").ifBlank { link.branch }
        sync.api.triggerWorkflow(githubToken, link.owner, link.repo, wf, branch)
        val msg = "GitHub Actions iş akışı tetiklendi: $wf (${link.fullName} @ $branch). Durumu 'github_ci_status' ile izleyebilirsiniz."
        return ToolExecutionResult(true, msg, msg)
    }

    private suspend fun execGitHubIssues(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val state = args.str("state").ifBlank { "open" }
        val issues = sync.api.listIssues(githubToken, link.owner, link.repo, state)
        val out = if (issues.isEmpty()) {
            "${link.fullName} deposunda ($state) issue bulunamadı."
        } else {
            issues.joinToString("\n\n") { i ->
                val tags = if (i.labels.isEmpty()) "" else " [${i.labels.joinToString { it.name }}]"
                val snippet = i.body?.trim()?.take(240)?.replace('\n', ' ').orEmpty()
                "#${i.number} ${i.title}$tags" + if (snippet.isNotBlank()) "\n  $snippet" else ""
            }
        }
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execGitHubCreatePr(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val title = args.str("title").trim()
        val body = args.str("body").trim()
        val base = args.str("base").trim().ifBlank { "main" }
        val head = args.str("head").trim().ifBlank { link.branch }
        val pr = sync.api.createPullRequest(githubToken, link.owner, link.repo, title, body, head, base)
        val msg = "Pull Request oluşturuldu: #${pr.number} ${pr.title}\n${pr.htmlUrl}"
        return ToolExecutionResult(true, msg, msg)
    }

    private suspend fun execWebSearch(args: JsonObject): ToolExecutionResult {
        val q = args.str("query").trim()
        val src = args.str("source").ifBlank { "web" }
        val limit = args.int("max_results", 6)
        val results = WebSearch.search(q, maxResults = limit, source = src)
        val out = if (results.isEmpty()) {
            "Arama sonucu bulunamadı: $q"
        } else {
            results.mapIndexed { idx, r ->
                buildString {
                    append("${idx + 1}. ${r.title}\n")
                    append("   ${r.url}")
                    if (r.snippet.isNotBlank()) append("\n   ${r.snippet}")
                }
            }.joinToString("\n\n")
        }
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(4000))
    }

    private fun execTodoWrite(args: JsonObject): ToolExecutionResult {
        val arr = args["todos"] as? JsonArray ?: return ToolExecutionResult(false, "Hata: todos gerekli.", "todos gerekli.")
        val items = arr.mapIndexedNotNull { idx, el ->
            val o = el as? JsonObject ?: return@mapIndexedNotNull null
            val content = o.str("content").trim()
            if (content.isEmpty()) return@mapIndexedNotNull null
            val rawStatus = o.str("status").lowercase()
            val status = when (rawStatus) {
                "completed", "done" -> "completed"
                "in_progress", "active", "working" -> "in_progress"
                else -> "pending"
            }
            TodoItem(id = o.str("id").ifBlank { "${idx + 1}" }, content = content, status = status)
        }
        val json = NvidiaApi.JSON.encodeToString(items)
        val done = items.count { it.status == "completed" }
        val summary = "Görev planı güncellendi ($done/${items.size} tamamlandı)."
        return ToolExecutionResult(true, summary, json)
    }

    private suspend fun execWorkspaceDiff(): ToolExecutionResult {
        val sb = StringBuilder()
        val sync = githubSync
        val link = sync?.getLink(workspaceUri)
        if (sync != null && link != null) {
            val st = runCatching { sync.status(workspaceUri, backend) }.getOrNull()
            if (st != null) {
                sb.append("GitHub (${link.fullName} @ ${link.branch}): ")
                if (st.isClean) {
                    sb.append("değişiklik yok.\n")
                } else {
                    sb.append("${st.totalChanges} dosya değişti\n")
                    if (st.added.isNotEmpty()) sb.append("  + Eklenen: ${st.added.take(25).joinToString()}\n")
                    if (st.modified.isNotEmpty()) sb.append("  ~ Değişen: ${st.modified.take(25).joinToString()}\n")
                    if (st.deleted.isNotEmpty()) sb.append("  - Silinen: ${st.deleted.take(25).joinToString()}\n")
                }
            }
        }
        val cps = checkpoints?.list(chatId).orEmpty()
        if (cps.isNotEmpty()) {
            sb.append("\nBu sohbetteki son düzenleme kayıtları (${cps.size}):\n")
            cps.take(15).forEach { cp ->
                val files = cp.snapshots.joinToString { it.path }.ifBlank { cp.summary }
                sb.append("  • $files (${cp.toolName}, id=${cp.id})\n")
            }
        }
        if (sb.isEmpty()) {
            sb.append("Henüz kaydedilmiş yerel değişiklik veya GitHub farkı yok.")
        }
        val out = sb.toString().trimEnd()
        return ToolExecutionResult(true, out, out)
    }

    private suspend fun execMemoryManage(args: JsonObject): ToolExecutionResult {
        val dao = memoryDao ?: return ToolExecutionResult(false, "Hafıza deposu bağlı değil.", "Hafıza bağlı değil.")
        val action = args.str("action").lowercase().ifBlank { "list" }
        val all = dao.list()

        return when (action) {
            "list", "search" -> {
                val query = args.str("query").trim().lowercase()
                val categoryFilter = args.str("category").trim().lowercase()
                val filtered = all.filter { m ->
                    val meta = memoryMeta?.effective(m.id, m.content)
                        ?: com.kutu.chat.data.MemoryMeta(category = com.kutu.chat.data.MemoryCategory.infer(m.content).id)
                    val catOk = categoryFilter.isEmpty() || meta.category.equals(categoryFilter, ignoreCase = true)
                    val qOk = query.isEmpty() || m.content.lowercase().contains(query) ||
                        meta.tags.any { it.contains(query) } || meta.projectName.lowercase().contains(query)
                    catOk && qOk
                }
                if (filtered.isEmpty()) {
                    val emptyMsg = if (query.isBlank()) "Kayıtlı uzun süreli hafıza yok." else "'$query' ile eşleşen hafıza bulunamadı."
                    return ToolExecutionResult(true, emptyMsg, emptyMsg)
                }
                val out = buildString {
                    append("Uzun Süreli Hafıza (${filtered.size} kayıt):\n")
                    filtered.take(40).forEach { m ->
                        val meta = memoryMeta?.effective(m.id, m.content)
                            ?: com.kutu.chat.data.MemoryMeta(category = com.kutu.chat.data.MemoryCategory.infer(m.content).id)
                        val pin = if (meta.pinned) "★ " else ""
                        val scope = if (meta.isProjectScoped) " · Proje:${meta.projectName}" else " · Global"
                        val disabled = if (!m.enabled) " [pasif]" else ""
                        append("- #${m.id} $pin[${meta.categoryEnum.label} · Önem:${meta.clampedImportance}/5$scope]$disabled: ${m.content}\n")
                    }
                }.trimEnd()
                ToolExecutionResult(true, out, out)
            }
            "add" -> {
                val content = args.str("content").trim().take(com.kutu.chat.domain.MemoryLogic.MAX_FACT_LENGTH)
                val norm = com.kutu.chat.domain.MemoryLogic.normalize(content)
                val dup = all.firstOrNull { com.kutu.chat.domain.MemoryLogic.normalize(it.content) == norm }
                if (dup != null) {
                    val msg = "Bu bilgi zaten hafızada kayıtlı (#${dup.id}): ${dup.content}"
                    return ToolExecutionResult(true, msg, msg)
                }
                val now = System.currentTimeMillis()
                val newId = dao.insert(
                    com.kutu.chat.data.db.MemoryEntity(
                        content = content,
                        enabled = true,
                        sourceChatId = chatId,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val catRaw = args.str("category")
                val cat = if (catRaw.isNotBlank()) com.kutu.chat.data.MemoryCategory.fromId(catRaw).id
                else com.kutu.chat.data.MemoryCategory.infer(content).id
                val imp = args.int("importance", 3).coerceIn(1, 5)
                val pinned = args.bool("pinned", false)
                val scopeRaw = args.str("scope").trim()
                val scope = when {
                    scopeRaw.equals("project", ignoreCase = true) && workspaceName.isNotBlank() ->
                        com.kutu.chat.data.MemoryMetaStore.projectScope(workspaceName)
                    scopeRaw.isNotBlank() -> com.kutu.chat.data.MemoryMetaStore.normalizeScope(scopeRaw)
                    else -> ""
                }
                val tags = args.str("tags").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(5)
                memoryMeta?.put(
                    newId,
                    com.kutu.chat.data.MemoryMeta(
                        category = cat,
                        importance = imp,
                        pinned = pinned,
                        scope = scope,
                        tags = tags,
                        origin = "agent",
                    ),
                )
                val msg = "Hafızaya kaydedildi (#$newId · ${com.kutu.chat.data.MemoryCategory.fromId(cat).label}): $content"
                ToolExecutionResult(true, msg, msg)
            }
            "update" -> {
                val id = args.int("id", 0).toLong()
                val target = all.firstOrNull { it.id == id }
                    ?: return ToolExecutionResult(false, "Hafıza bulunamadı: #$id", "Bulunamadı: #$id")
                val newContent = args.str("content").trim().take(com.kutu.chat.domain.MemoryLogic.MAX_FACT_LENGTH)
                val updatedContent = if (newContent.isNotBlank()) newContent else target.content
                dao.update(target.copy(content = updatedContent, updatedAt = System.currentTimeMillis()))
                memoryMeta?.update(id, updatedContent) { cur ->
                    val cat = args.str("category").takeIf { it.isNotBlank() }?.let { com.kutu.chat.data.MemoryCategory.fromId(it).id } ?: cur.category
                    val imp = (args["importance"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 5) ?: cur.importance
                    val pinned = (args["pinned"] as? JsonPrimitive)?.booleanOrNull ?: cur.pinned
                    cur.copy(category = cat, importance = imp, pinned = pinned)
                }
                val msg = "Hafıza güncellendi (#$id): $updatedContent"
                ToolExecutionResult(true, msg, msg)
            }
            "pin" -> {
                val id = args.int("id", 0).toLong()
                val target = all.firstOrNull { it.id == id }
                    ?: return ToolExecutionResult(false, "Hafıza bulunamadı: #$id", "Bulunamadı: #$id")
                val pinned = args.bool("pinned", true)
                memoryMeta?.update(id, target.content) { it.copy(pinned = pinned) }
                val msg = if (pinned) "Hafıza sabitlendi (#$id): ${target.content}" else "Sabitleme kaldırıldı (#$id)."
                ToolExecutionResult(true, msg, msg)
            }
            "delete" -> {
                val id = args.int("id", 0).toLong()
                val target = all.firstOrNull { it.id == id }
                    ?: return ToolExecutionResult(false, "Hafıza bulunamadı: #$id", "Bulunamadı: #$id")
                dao.delete(id)
                memoryMeta?.remove(id)
                val msg = "Hafıza silindi (#$id): ${target.content}"
                ToolExecutionResult(true, msg, msg)
            }
            else -> ToolExecutionResult(false, "Desteklenmeyen işlem: $action", "Hata")
        }
    }

    private suspend fun execProjectMemory(p: PreparedToolCall): ToolExecutionResult {
        val action = p.args.str("action").lowercase().ifBlank { "read" }
        val path = "KUTU.md"
        if (action == "read") {
            val found = listOf("KUTU.md", ".kutu/rules.md").firstOrNull { backend.exists(it) && !backend.isDirectory(it) }
            val text = if (found != null) backend.readFile(found) else ""
            val out = if (text.isBlank()) "Proje kuralları (KUTU.md) henüz oluşturulmamış." else "# $found\n$text"
            return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(4000))
        }
        val next = p.preparedContent ?: return ToolExecutionResult(false, "Hata: içerik hazırlanmadı.", "İçerik yok.")
        val cp = checkpoints?.capture(chatId, AgentTools.PROJECT_MEMORY, "Proje kuralları: $path", listOf(path), backend)
        backend.writeFile(path, next)
        val msg = "Proje kuralları güncellendi: $path (+${p.addedLines} -${p.removedLines})"
        return ToolExecutionResult(true, msg, msg, p.diff, p.addedLines, p.removedLines, cp?.id.orEmpty())
    }

    private suspend fun execPreviewWeb(args: JsonObject): ToolExecutionResult {
        val title = args.str("title").trim().ifBlank { "Web Önizleme" }
        val url = args.str("url").trim()
        val filePath = args.str("file_path").trim()
        val html = when {
            args.str("html").isNotBlank() -> args.str("html")
            filePath.isNotBlank() -> {
                val norm = WorkspaceBackend.normalizeRelative(filePath)
                if (!backend.exists(norm) || backend.isDirectory(norm)) {
                    return ToolExecutionResult(false, "Hata: HTML dosyası bulunamadı: $norm", "Dosya bulunamadı: $norm")
                }
                backend.readFile(norm, maxBytes = 512_000)
            }
            else -> ""
        }
        val payload = WebPreviewData(title = title, url = url, html = html)
        val encoded = NvidiaApi.JSON.encodeToString(payload)
        val modelMsg = "Web önizleme kartı sohbete eklendi: '$title'" + if (url.isNotBlank()) " ($url)" else ""
        return ToolExecutionResult(true, modelMsg, encoded)
    }

    private suspend fun execTermuxBgStart(args: JsonObject): ToolExecutionResult {
        val bridge = termuxBridge ?: return ToolExecutionResult(false, "Termux köprüsü etkin değil.", "Termux etkin değil.")
        val name = args.str("name").trim().ifBlank { "dev" }
        val cmd = args.str("command").trim()
        val defaultCwd = backend.nativeDir?.absolutePath?.takeIf { it.startsWith("/storage/") || it.startsWith("/sdcard/") }.orEmpty()
        val cwdArg = args.str("cwd").trim()
        val mirror = termuxMirror
        val info = if (mirror != null && (cwdArg.isBlank() || !cwdArg.startsWith("/"))) {
            mirror.runSynced(backend, workspaceUri, workspaceName, termuxUrl, termuxToken) { root ->
                bridge.bgStart(termuxUrl, termuxToken, name, cmd, if (cwdArg.isBlank()) root else "$root/${cwdArg.removePrefix("./")}")
            }.first
        } else {
            bridge.bgStart(termuxUrl, termuxToken, name, cmd, cwdArg.ifBlank { defaultCwd })
        }
        val state = if (info.running) "ÇALIŞIYOR (pid=${info.pid})" else "DURDU (exit=${info.exitCode})"
        val out = buildString {
            append("Arka plan sunucu '${info.id}': $state\nKomut: ${info.command}")
            if (info.logs.isNotBlank()) append("\n\n--- İlk Çıktı ---\n").append(info.logs.trimEnd())
        }
        return ToolExecutionResult(info.running, out, out.take(4000))
    }

    private suspend fun execTermuxBgLogs(args: JsonObject): ToolExecutionResult {
        val bridge = termuxBridge ?: return ToolExecutionResult(false, "Termux köprüsü etkin değil.", "Termux etkin değil.")
        val name = args.str("name").trim()
        if (name.isBlank()) {
            val list = bridge.bgList(termuxUrl, termuxToken)
            val out = if (list.isEmpty()) "Çalışan arka plan Termux sunucusu yok."
            else list.joinToString("\n") { p ->
                val st = if (p.running) "ÇALIŞIYOR (pid=${p.pid})" else "DURDU (exit=${p.exitCode})"
                "- ${p.id}: $st · ${p.command}"
            }
            return ToolExecutionResult(true, out, out)
        }
        val tail = args.int("tail_lines", 80)
        val info = bridge.bgLogs(termuxUrl, termuxToken, name, tail)
        val st = if (info.running) "ÇALIŞIYOR (pid=${info.pid})" else "DURDU (exit=${info.exitCode})"
        val out = "Sunucu '${info.id}' [$st]:\n${info.logs.ifBlank { "(henüz log yok)" }}"
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(5000))
    }

    private suspend fun execTermuxBgStop(args: JsonObject): ToolExecutionResult {
        val bridge = termuxBridge ?: return ToolExecutionResult(false, "Termux köprüsü etkin değil.", "Termux etkin değil.")
        val name = args.str("name").trim()
        val info = bridge.bgStop(termuxUrl, termuxToken, name)
        val msg = "Arka plan sunucu '${info.id}' durduruldu (exit=${info.exitCode})."
        return ToolExecutionResult(true, msg, msg)
    }

    private suspend fun execGitHubCreateBranch(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val newBranch = args.str("branch_name").trim()
        val baseSha = link.commitSha.ifBlank {
            sync.api.getBranchSha(githubToken, link.owner, link.repo, link.branch)
        }
        sync.api.createBranch(githubToken, link.owner, link.repo, newBranch, baseSha)
        sync.saveLink(link.copy(branch = newBranch, commitSha = baseSha))
        val msg = "Yeni dal oluşturuldu ve çalışma alanı bu dala geçirildi: $newBranch (kaynak: ${link.branch} @ ${baseSha.take(7)})"
        return ToolExecutionResult(true, msg, msg)
    }

    private suspend fun execGitHubPrDiff(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val prNum = args.int("pr_number", 0)
        if (prNum <= 0) {
            val state = args.str("state").ifBlank { "open" }
            val prs = sync.api.listPullRequests(githubToken, link.owner, link.repo, state)
            val out = if (prs.isEmpty()) "${link.fullName} deposunda ($state) Pull Request bulunamadı."
            else prs.joinToString("\n") { "#${it.number} [${it.state}] ${it.title} — ${it.htmlUrl}" }
            return ToolExecutionResult(true, out, out)
        }
        val files = sync.api.listPullRequestFiles(githubToken, link.owner, link.repo, prNum)
        val out = if (files.isEmpty()) "PR #$prNum için değişen dosya bulunamadı."
        else buildString {
            append("PR #$prNum — ${files.size} değişen dosya:\n\n")
            for (f in files.take(25)) {
                append("## ${f.filename} (${f.status}, +${f.additions} -${f.deletions})\n")
                if (!f.patch.isNullOrBlank()) {
                    append(f.patch.take(1500)).append("\n\n")
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out.take(MAX_TOOL_MODEL_CHARS), out.take(5000))
    }

    private suspend fun execGitHubDownloadRelease(args: JsonObject): ToolExecutionResult {
        val sync = githubSync ?: return ToolExecutionResult(false, "GitHub etkin değil.", "GitHub etkin değil.")
        val link = sync.getLink(workspaceUri) ?: return ToolExecutionResult(false, "GitHub deposu bağlı değil.", "Bağlı değil.")
        val tag = args.str("tag").trim()
        val rel = sync.api.getRelease(githubToken, link.owner, link.repo, tag)
        val out = buildString {
            append("Release: ${rel.name?.ifBlank { rel.tagName } ?: rel.tagName} (${rel.tagName})\n")
            if (rel.htmlUrl.isNotBlank()) append("Sayfa: ${rel.htmlUrl}\n")
            if (rel.assets.isNotEmpty()) {
                append("\nİndirilebilir Dosyalar:\n")
                rel.assets.forEach { a ->
                    append("- ${a.name} (${formatSize(a.size)}): ${a.downloadUrl}\n")
                }
            } else {
                append("\nBu sürümde ekli dosya (asset) yok.\n")
            }
            if (!rel.body.isNullOrBlank()) {
                append("\nNotlar:\n").append(rel.body.take(1000))
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out.take(4000))
    }

    private suspend fun execListSkills(): ToolExecutionResult {
        val mgr = skillManager ?: return ToolExecutionResult(false, "Hata: SkillManager yok.", "SkillManager yok.")
        val skills = mgr.discoverSkills(backend, disabledSkills)
        val stack = mgr.detectProjectStack(backend)
        val out = buildString {
            if (stack.isNotEmpty()) appendLine("Algılanan proje teknolojileri: ${stack.joinToString(", ")}")
            if (skills.isEmpty()) {
                appendLine("Kurulu skill bulunamadı. `find_skills` ile projeye uygun becerileri arayabilir veya `install_skill` ile ekleyebilirsin.")
            } else {
                appendLine("Kurulu beceriler (${skills.size}):")
                skills.forEach { s ->
                    val status = if (s.enabled) "aktif" else "kapalı"
                    val scopeLabel = if (s.scope == SkillScope.PROJECT) "proje" else "global"
                    appendLine("- ${s.name} [$scopeLabel, $status]: ${s.description}")
                }
            }
        }.trimEnd()
        return ToolExecutionResult(true, out, out.take(4000))
    }

    private suspend fun execLoadSkill(args: JsonObject): ToolExecutionResult {
        val mgr = skillManager ?: return ToolExecutionResult(false, "Hata: SkillManager yok.", "SkillManager yok.")
        val name = args.str("name").trim()
        val skill = mgr.loadSkill(name, backend, disabledSkills)
            ?: return ToolExecutionResult(
                false,
                "Hata: '$name' becerisi bulunamadı. Önce `list_skills` veya `find_skills` çağırın.",
                "Skill bulunamadı: $name",
            )
        val modelOut = buildString {
            appendLine("# SKILL: ${skill.name} (${skill.scope.name.lowercase()})")
            appendLine("Description: ${skill.description}")
            appendLine()
            append(skill.instructions)
        }.take(MAX_TOOL_MODEL_CHARS)
        val display = "${skill.name}: ${skill.description}\n(${skill.instructions.length} karakter talimat yüklendi)"
        return ToolExecutionResult(true, modelOut, display)
    }

    private suspend fun execFindSkills(args: JsonObject): ToolExecutionResult {
        val mgr = skillManager ?: return ToolExecutionResult(false, "Hata: SkillManager yok.", "SkillManager yok.")
        val query = args.str("query").trim()
        val stack = mgr.detectProjectStack(backend)
        val hits = mgr.searchSkills(query, githubToken = githubToken, stackHints = stack, limit = 10)
        if (hits.isEmpty()) {
            val msg = "Uygun skill bulunamadı (sorgu: '$query'). `install_skill` ile bu projeye özel yeni bir SKILL.md oluşturabilirsin."
            return ToolExecutionResult(true, msg, msg)
        }
        val out = buildString {
            if (stack.isNotEmpty()) appendLine("Proje yığını: ${stack.joinToString(", ")}")
            appendLine("Bulunan beceriler (${hits.size}):")
            hits.forEachIndexed { idx, h ->
                val src = if (h.source == "curated") "yerleşik katalog · slug: ${h.curatedSlug}" else "${h.repo}/${h.path}" + if (h.stars > 0) " (★${h.stars})" else ""
                appendLine("${idx + 1}. **${h.name}** — ${h.description.take(140)}")
                appendLine("   Kaynak: $src" + if (h.rawUrl.isNotBlank()) " · URL: ${h.rawUrl}" else "")
            }
            appendLine("\nProjeye eklemek için: `install_skill(name=\"...\", source_url=\"...\")` (yerleşik katalog için yalnızca `name` yeterlidir).")
        }.trimEnd()
        return ToolExecutionResult(true, out, out.take(4000))
    }

    private suspend fun execInstallSkill(args: JsonObject): ToolExecutionResult {
        val mgr = skillManager ?: return ToolExecutionResult(false, "Hata: SkillManager yok.", "SkillManager yok.")
        val rawName = args.str("name").trim()
        val slug = SkillManager.slugify(rawName)
        val scope = args.str("scope").lowercase().ifBlank { "project" }
        val sourceUrl = args.str("source_url").trim()
        val customDesc = args.str("description").trim()
        val customBody = args.str("instructions").trim()

        val (finalDesc, finalBody) = when {
            customBody.isNotBlank() -> customDesc to customBody
            sourceUrl.startsWith("http://") || sourceUrl.startsWith("https://") || sourceUrl.contains('/') -> {
                val downloaded = mgr.fetchSkillFromUrl(sourceUrl, githubToken)
                val parsed = SkillManager.parseSkillMarkdown(downloaded, fallbackName = slug)
                (customDesc.ifBlank { parsed.description }) to downloaded
            }
            else -> {
                val lookupKey = sourceUrl.ifBlank { slug }
                val curated = SkillManager.CURATED_SKILLS.firstOrNull {
                    it.name.equals(lookupKey, ignoreCase = true) || SkillManager.slugify(it.name) == SkillManager.slugify(lookupKey)
                } ?: error("Yerleşik katalogda '$lookupKey' bulunamadı ve geçerli source_url/instructions verilmedi.")
                curated.description to curated.instructions
            }
        }

        val installed = if (scope == "global") {
            mgr.saveGlobalSkill(slug, finalDesc, finalBody)
        } else {
            val relPath = ".kutu/skills/$slug/SKILL.md"
            val cp = checkpoints?.capture(chatId, AgentTools.INSTALL_SKILL, "Skill eklendi: $relPath", listOf(relPath), backend)
            val entry = mgr.installToWorkspace(backend, slug, finalDesc, finalBody)
            val msg = "Skill projeye eklendi: ${entry.path}\nAd: ${entry.name}\nAçıklama: ${entry.description}"
            return ToolExecutionResult(true, msg, msg, checkpointId = cp?.id.orEmpty())
        }
        val msg = "Global skill kaydedildi: ${installed.name}\nAçıklama: ${installed.description}"
        return ToolExecutionResult(true, msg, msg)
    }

    private suspend fun execVerifyProject(args: JsonObject): ToolExecutionResult {
        val customCmd = args.str("command").trim()
        val spec = ProjectVerifier.detect(backend, customCommand = customCmd.ifBlank { customVerifyCommand }, projectRules = projectRules)
            ?: return ToolExecutionResult(false, "Hata: Doğrulama komutu algılanamadı.", "Doğrulama komutu algılanamadı.")
        val res = ProjectVerifier.run(
            backend = backend,
            spec = spec,
            termux = termuxBridge,
            termuxEnabled = termuxEnabled,
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            termuxRunner = { c, t -> runTermuxInProject(c, "", t) },
        )
        if (res.skippedReason.isNotBlank()) {
            return ToolExecutionResult(false, "Doğrulama atlandı: ${res.skippedReason}", res.skippedReason)
        }
        val header = if (res.passed) "✓ Doğrulama başarılı (`${res.command}`)" else "✗ Doğrulama başarısız (`${res.command}`, çıkış=${res.exitCode})"
        val full = "$header\n\n${res.output}".take(MAX_TOOL_MODEL_CHARS)
        return ToolExecutionResult(ok = res.passed, modelOutput = full, displayOutput = full.take(4000))
    }

    private suspend fun execRunSubagent(args: JsonObject): ToolExecutionResult {
        val runner = subagentRunner ?: return ToolExecutionResult(false, "Hata: Alt ajan desteklenmiyor.", "Alt ajan yok.")
        val role = args.str("role").lowercase().ifBlank { "research" }
        val task = args.str("task").trim()
        val useBg = args.bool("use_background_model", false)
        val report = runner(role, task, useBg)
        val trimmed = report.trim().ifBlank { "(Alt ajan boş rapor döndü)" }
        return ToolExecutionResult(true, trimmed.take(MAX_TOOL_MODEL_CHARS), trimmed.take(4000))
    }

    private suspend fun execMcpTool(tool: McpRemoteTool, args: JsonObject): ToolExecutionResult {
        val client = mcpClient ?: return ToolExecutionResult(false, "Hata: MCP istemcisi yok.", "MCP istemcisi yok.")
        val result = client.callTool(tool, args)
        val ok = !result.startsWith("MCP Hata")
        return ToolExecutionResult(ok = ok, modelOutput = result.take(MAX_TOOL_MODEL_CHARS), displayOutput = result.take(4000))
    }

    private suspend fun execAdbStatus(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        val serial = args.str("serial").trim()
        val conn = bridge.ensureConnected(termuxUrl, termuxToken, adbTarget, preferredSerial = serial)
        val out = buildString {
            append(conn.message).append('\n')
            if (conn.devices.isNotEmpty()) {
                append("\nBağlı cihazlar:\n")
                conn.devices.forEach { d ->
                    append("- ${d.serial} [${d.state}]")
                    if (d.model.isNotBlank()) append(" (${d.model})")
                    if (d.serial == conn.activeSerial) append(" ← etkin")
                    if (bridge.isLocalTarget(d.serial)) append(" · bu telefon")
                    append('\n')
                }
                if (conn.devices.count { it.isReady } > 1) {
                    append("\nBirden fazla cihaz bağlı: belirli bir cihazda çalışmak için ADB araçlarına `serial` parametresini ver.\n")
                }
            }
            if (conn.discoveredEndpoints.isNotEmpty()) {
                append("\nmDNS ile bulunan cihazlar: ")
                append(conn.discoveredEndpoints.joinToString { (if (it.isLocal) "bu telefon " else "") + it.hostPort })
                append('\n')
            }
        }.trim()
        return ToolExecutionResult(ok = conn.ok, modelOutput = out, displayOutput = out)
    }

    private suspend fun execAndroidRun(args: JsonObject): ToolExecutionResult {
        val adb = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil.", "ADB etkin değil.")
        val termux = termuxBridge ?: return ToolExecutionResult(false, "Termux köprüsü etkin değil.", "Termux etkin değil.")
        val report = StringBuilder()
        // 1) Derle
        if (!args.bool("skip_build", false)) {
            val cmd = args.str("build_command").ifBlank {
                if (backend.fileInfo("gradlew") != null) "chmod +x gradlew 2>/dev/null; ./gradlew assembleDebug" else "gradle assembleDebug"
            }
            val (res, note) = runTermuxInProject(cmd, "", args.int("timeout_sec", 600).coerceIn(30, 600))
            if (res.exitCode != 0 || res.timedOut) {
                val digest = AndroidRunSupport.buildFailureDigest(res.stdout + "\n" + res.stderr)
                val out = "✗ Derleme başarısız (çıkış ${res.exitCode}${if (res.timedOut) ", zaman aşımı" else ""}, ${res.durationMs / 1000} sn)\n$digest" +
                    "\n\nHataları düzeltip `android_run`'ı tekrar çağır."
                return ToolExecutionResult(false, out, out.take(5000))
            }
            report.append("✓ Derlendi (${res.durationMs / 1000} sn)")
            if (note.isNotBlank() && "↓0]" !in note) report.append(" ").append(note.lineSequence().first())
            report.append('\n')
        }
        // 2) APK
        val root = termuxMirrorRoot.ifBlank { backend.nativeDir?.absolutePath.orEmpty() }
        val apk = args.str("apk_path").trim().let { p ->
            when {
                p.isBlank() -> {
                    val find = "find ${AdbBridge.shellQuote(root.ifBlank { "." })} -path '*/build/outputs/apk/*' -name '*.apk' -printf '%T@ %p\\n' 2>/dev/null | sort -nr | head -1 | cut -d' ' -f2-"
                    runCatching { termux.exec(termuxUrl, termuxToken, find, "", 30).stdout.trim() }.getOrDefault("")
                }
                p.startsWith("/") || p.startsWith("~") -> p
                root.isNotBlank() -> "$root/${p.removePrefix("./")}"
                else -> p
            }
        }
        if (apk.isBlank()) {
            val out = report.toString() + "✗ APK bulunamadı (build/outputs/apk altında). `apk_path` verin ya da derleme görevini kontrol edin."
            return ToolExecutionResult(false, out, out)
        }
        // 3) Paket adı
        var pkg = args.str("package").trim().ifBlank { AndroidRunSupport.detectPackage { path: String -> if (backend.fileInfo(path) == null) null else runCatching { backend.readFile(path, 200_000) }.getOrNull() } }
        if (pkg.isBlank()) {
            pkg = runCatching {
                termux.exec(termuxUrl, termuxToken, "aapt2 dump packagename ${AdbBridge.shellPathExpr(apk)} 2>/dev/null || aapt dump badging ${AdbBridge.shellPathExpr(apk)} 2>/dev/null | sed -n \"s/.*package: name='\\([^']*\\)'.*/\\1/p\"", "", 30).stdout.trim().lineSequence().firstOrNull().orEmpty()
            }.getOrDefault("")
        }
        // 4) Kur ve aç (logcat önce temizlenir: yalnızca bu çalıştırmanın çökmesi görünsün)
        runCatching { adb.logcat(termuxUrl, termuxToken, adbTarget, clearFirst = true) }
        val install = adb.installApk(termuxUrl, termuxToken, adbTarget, apk, launchPackage = pkg)
        if (!install.ok) {
            val out = report.toString() + "✗ Kurulum başarısız:\n" + install.modelOutput.take(3000)
            return ToolExecutionResult(false, out, out.take(5000))
        }
        report.append("✓ Kuruldu: ").append(apk.substringAfterLast('/')).append('\n')
        if (pkg.isBlank()) {
            report.append("! Paket adı bulunamadı; uygulama açılmadı. `package` parametresiyle tekrar deneyin.")
            return ToolExecutionResult(true, report.toString(), report.toString())
        }
        report.append("✓ Açıldı: ").append(pkg).append('\n')
        // 5) Bekle ve denetle
        kotlinx.coroutines.delay(args.int("wait_sec", 6).coerceIn(2, 30) * 1000L)
        val crash = runCatching { adb.logcat(termuxUrl, termuxToken, adbTarget, packageName = pkg, crashOnly = true, lines = 120).modelOutput }.getOrDefault("")
        val alive = runCatching { adb.shell(termuxUrl, termuxToken, adbTarget, "pidof $pkg", timeoutSec = 15) }.getOrNull()
        val running = alive != null && alive.ok && Regex("\\b\\d{2,}\\b").containsMatchIn(alive.modelOutput.substringAfter('\n', ""))
        val trace = AndroidRunSupport.crashTrace(crash, pkg)
        return if (trace.isNotBlank() || !running) {
            val out = report.toString() + "✗ Uygulama " + (if (trace.isNotBlank()) "çöktü" else "çalışmıyor (süreç bulunamadı)") + ".\n" +
                trace.ifBlank { "Çökme kaydı yok; uygulama hemen kapanmış olabilir. `adb_logcat` ile ayrıntıya bakın." } +
                "\n\nHatanın nedenini bulup düzelt, sonra `android_run`'ı tekrar çağır."
            ToolExecutionResult(false, out, out.take(5000))
        } else {
            report.append("✓ ${args.int("wait_sec", 6).coerceIn(2, 30)} sn sonra uygulama çalışıyor, çökme yok.")
            report.append("\nİpucu: ekranı görmek için `adb_screenshot`.")
            ToolExecutionResult(true, report.toString(), report.toString())
        }
    }

    private suspend fun execAdbInstall(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        val rawPath = args.str("apk_path").trim()
        val mirrorRoot = termuxMirrorRoot
        val resolvedPath = if (!rawPath.startsWith("/") && !rawPath.startsWith("~/") && !rawPath.startsWith("\$")) {
            val base = backend.nativeDir
            when {
                // Derleme çıktıları (build/…) yalnızca Termux aynasında bulunur.
                mirrorRoot.isNotBlank() && !com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(adbTarget) -> "$mirrorRoot/${rawPath.removePrefix("./")}"
                base != null -> java.io.File(base, rawPath).absolutePath
                else -> rawPath
            }
        } else rawPath
        return bridge.installApk(
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            savedTarget = adbTarget,
            apkPath = resolvedPath,
            launchPackage = args.str("launch_package").trim(),
            launchActivity = args.str("launch_activity").trim(),
            grantPermissions = args.bool("grant_permissions", true),
            allowDowngrade = args.bool("allow_downgrade", false),
            serial = args.str("serial").trim(),
        )
    }

    private suspend fun execAdbLogcat(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        return bridge.logcat(
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            savedTarget = adbTarget,
            packageName = args.str("package_name").trim(),
            crashOnly = args.bool("crash_only", false),
            filter = args.str("filter").trim(),
            lines = args.int("lines", 120),
            clearFirst = args.bool("clear_first", false),
            serial = args.str("serial").trim(),
        )
    }

    private suspend fun execAdbScreenshot(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        return bridge.screenshot(
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            savedTarget = adbTarget,
            serial = args.str("serial").trim(),
        ).first
    }

    private suspend fun execAdbUiTree(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        return bridge.uiTree(
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            savedTarget = adbTarget,
            includeAll = args.bool("include_all", false),
            serial = args.str("serial").trim(),
        )
    }

    private suspend fun execAdbShell(args: JsonObject): ToolExecutionResult {
        val bridge = adbBridge ?: return ToolExecutionResult(false, "ADB etkin değil (Termux köprüsü ya da USB cihazı gerekli).", "ADB etkin değil.")
        return bridge.shell(
            termuxUrl = termuxUrl,
            termuxToken = termuxToken,
            savedTarget = adbTarget,
            command = args.str("command").trim(),
            timeoutSec = args.int("timeout_sec", 45),
            serial = args.str("serial").trim(),
        )
    }

    companion object {
        private const val MAX_TOOL_MODEL_CHARS = 16_000

        private fun countOccurrences(haystack: String, needle: String): Int {
            var count = 0
            var idx = 0
            while (true) {
                idx = haystack.indexOf(needle, idx)
                if (idx < 0) break
                count++
                idx += needle.length
            }
            return count
        }

        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder("^")
            for (ch in glob) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append('.')
                    '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' -> sb.append('\\').append(ch)
                    else -> sb.append(ch)
                }
            }
            sb.append('$')
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }

        fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
            else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        }
    }
}

object AgentSystemPrompt {
    fun build(
        workspaceName: String,
        rootPath: String,
        topEntries: List<String>,
        hasShell: Boolean,
        promptFallbackMode: Boolean = false,
        githubRepo: String = "",
        githubBranch: String = "",
        hasGitHubToken: Boolean = false,
        hasTermux: Boolean = false,
        hasAdb: Boolean = false,
        projectRules: String = "",
        repoMap: String = "",
        skillsIndex: String = "",
        planMode: Boolean = false,
        mcpServerNames: List<String> = emptyList(),
        /** `load_tools` ile sonradan yüklenecek gruplar; boşsa tüm araçlar baştan gönderilir. */
        deferredGroups: Collection<String> = emptyList(),
        /** Termux komutlarının çalıştığı proje aynası (boş = ayna kapalı). */
        termuxMirrorRoot: String = "",
    ): String = buildString {
        fun loadHint(group: String) = if (group in deferredGroups) " — first call `load_tools([\"$group\"])`" else ""
        append("\n\n## Coding Agent Environment (Android)\n")
        append("You are an autonomous coding agent directly connected to the user's **$workspaceName** project.\n")
        append("ALWAYS reply to the user in their language (Turkish by default), while calling tools with exact valid JSON arguments.\n")
        append("- Workspace root: `$rootPath`\n")
        append("- Shell (`run_shell`): ").append(if (hasShell) "Enabled (/system/bin/sh in project root)" else "Disabled (SAF folder — file tools only)").append('\n')
        if (hasTermux) {
            append("- Local Termux Linux (`termux_run`, `verify_project`): Enabled (auto-wakes). Compile/test (`gradle`, `java`, `python`, `node`, `npm`), install packages (`pkg install -y`, `pip`, `npm`). Long-running servers: `termux_bg_*`${loadHint("background")}.\n")
            if (termuxMirrorRoot.isNotBlank()) {
                append("  - Termux commands run in a synced copy of the project at `$termuxMirrorRoot` (default cwd). Project files are synced in before each command and changed sources are synced back after, automatically. Build outputs (`build/`, `node_modules/`…) stay only in that copy, e.g. `$termuxMirrorRoot/app/build/outputs/apk/debug/app-debug.apk`; `adb_install` resolves relative APK paths there.\n")
            }
        }
        if (hasAdb && hasTermux) {
            append("- Android dev loop: after changing an Android app, call `android_run` (build → install → launch → crash check in one step). On a build error or crash it returns the errors/stack trace: fix and call it again until it reports the app running.\n")
        }
        if (hasAdb) {
            append("- ADB to an Android device (`adb_status`, `adb_install`, `adb_logcat`, `adb_screenshot`, `adb_ui_tree`, `adb_shell`)${loadHint("adb")}: install APKs, read crash logs, screenshots, UI coordinates, taps/inputs.\n")
        }
        if (githubRepo.isNotBlank()) {
            append("- Linked GitHub repo: `$githubRepo` (branch: `$githubBranch`)${loadHint("github")}.\n")
            append("  - **IMPORTANT (No local `.git` folder)**: This workspace syncs with GitHub via Kutu's built-in REST API tools — NEVER run `git` in shell/Termux for this workspace. ALWAYS use the `github_*` tools.\n")
            if (hasGitHubToken) {
                append("  - **GitHub write access: ENABLED (authenticated token is configured)** — commit & push with `github_push(commit_message=...)` (auto-pulls first); history via `github_commits`/`github_commit_diff`; also branches, PRs, comments, workflows.\n")
            } else {
                append("  - **GitHub write access: READ-ONLY (no token configured)** — you can inspect commits (`github_commits`), diffs, branches, issues, PRs and CI; tell the user to add a GitHub token in Settings → GitHub to push (`github_push`).\n")
            }
            if ("github" !in deferredGroups) {
                append("  - GitHub tools: `github_status`, `github_commits`, `github_commit_diff`, `github_branches`, `github_compare`, `github_pull`, `github_push`, `github_create_branch`, `github_ci_status`, `github_ci_logs`, `github_run_workflow`, `github_issues`, `github_create_pr`, `github_pr_diff`, `github_comment`, `github_download_release`.\n")
            }
        }
        if (mcpServerNames.isNotEmpty()) {
            append("- Connected external MCP servers (`mcp__*` tools): ${mcpServerNames.joinToString(", ")}${loadHint("mcp")}.\n")
        }
        if (planMode) {
            append("\n### PLAN MODE ACTIVE (Read-Only Until Approved)\n")
            append("- Explore using ONLY read-only tools (`read_file`, `code_outline`, `search_files`, `find_files`, `load_skill`, `run_subagent`).\n")
            append("- Do NOT edit, write, delete files, or run mutating commands yet.\n")
            append("- When ready, call `submit_plan(title, summary, steps, files)` for user approval; after approval implement it.\n")
        }
        if (repoMap.isNotBlank()) {
            append("\n### Repository Map (Auto-Indexed Files & Key Symbols)\n")
            append(repoMap.trim()).append('\n')
        } else if (topEntries.isNotEmpty()) {
            append("- Project root overview:\n")
            topEntries.take(30).forEach { append("  - ").append(it).append('\n') }
        }
        if (skillsIndex.isNotBlank()) {
            append("\n### Agent Skills (SKILL.md)\n")
            append(skillsIndex.trim()).append('\n')
            append("If a task matches a skill, call `load_skill(name)` first.\n")
        }
        if (projectRules.isNotBlank()) {
            append("\n### Persistent Project Rules (KUTU.md)\n")
            append(projectRules.trim().take(5000)).append('\n')
        }
        append("\n### How to work (every step re-sends the whole conversation: fewer, smaller steps = faster & cheaper)\n")
        append("1. **Batch**: put ALL independent tool calls in the SAME step (parallel calls). Read several files at once with `read_file(paths=[...])`.\n")
        append("2. **Locate before reading**: use the Repository Map, `search_files`, `find_files`, `code_outline`; then read only the needed line ranges. Don't re-read files you just wrote or already have.\n")
        append("3. **Edit surgically**: `edit_file` / `multi_edit`; `write_file` only for new or small files.\n")
        append("4. **Delegate** broad exploration, log analysis or code review to `run_subagent(role, task)`: it uses its own context and returns a short summary.\n")
        append("5. **Plan**: `todo_write` for multi-step work; in Plan Mode call `submit_plan` before writing code.\n")
        append("6. **Verify once** when the change is complete (`verify_project` / `termux_run`), not after every edit.\n")
        if (deferredGroups.isNotEmpty()) {
            append("7. **Extra tools** are not loaded yet: call `load_tools` with the group(s) you need (${deferredGroups.joinToString()}). Don't load groups you won't use.\n")
        } else {
            append("7. **Web & MCP**: `web_search` + `web_fetch` (or `mcp__*`) for up-to-date docs; `preview_web` for HTML or `http://127.0.0.1:<port>`.\n")
        }
        append("8. `ask_user` for ambiguous choices; if the user rejects an action, accept it and propose an alternative. Save durable conventions with `project_memory` (KUTU.md)${loadHint("memory")}.\n")
        append("9. **Real tool calls only**: NEVER write simulated tool logs (such as `[Araç işlemleri: ...]` or `termux_run(...)=completed;`) as plain text.\n")
        append("10. When finished, reply briefly: what changed and how to verify. No long recap of every step.\n")
        if (promptFallbackMode) {
            append("\n### Fallback Tool Call Syntax\n")
            append("Emit tool calls using:\n")
            append("<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"src/Main.kt\"}}</tool_call>\n")
            append("Wait for the `<tool_result>` before continuing.\n")
        }
    }
}
