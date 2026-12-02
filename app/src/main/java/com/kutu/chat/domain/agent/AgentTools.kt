package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolDefinition
import com.kutu.chat.data.api.ToolFunctionDef
import com.kutu.chat.data.github.GitHubSyncManager
import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceSecurityException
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
    /** edit_file / write_file için önizlemede hesaplanan hedef içerik. */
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
 * Kodlama ajanının telefondaki dosya, shell ve GitHub araçları:
 * - Okuma/arama (otomatik): `list_dir`, `read_file`, `search_files`, `find_files`, `github_status`
 * - Etkileşimli soru: `ask_user`
 * - Değişiklik/komut (onaylı veya otonom): `write_file`, `edit_file`, `delete_file`, `move_file`, `run_shell`, `github_pull`, `github_push`
 */
object AgentTools {
    const val LIST_DIR = "list_dir"
    const val READ_FILE = "read_file"
    const val SEARCH_FILES = "search_files"
    const val FIND_FILES = "find_files"
    const val CODE_OUTLINE = "code_outline"
    const val WEB_FETCH = "web_fetch"
    const val ASK_USER = "ask_user"
    const val WRITE_FILE = "write_file"
    const val EDIT_FILE = "edit_file"
    const val DELETE_FILE = "delete_file"
    const val MOVE_FILE = "move_file"
    const val RUN_SHELL = "run_shell"
    const val TERMUX_RUN = "termux_run"
    const val GITHUB_STATUS = "github_status"
    const val GITHUB_PULL = "github_pull"
    const val GITHUB_PUSH = "github_push"
    const val GITHUB_CI_STATUS = "github_ci_status"
    const val GITHUB_CI_LOGS = "github_ci_logs"
    const val GITHUB_RUN_WORKFLOW = "github_run_workflow"
    const val GITHUB_ISSUES = "github_issues"
    const val GITHUB_CREATE_PR = "github_create_pr"

    val MUTATING_TOOLS = setOf(
        WRITE_FILE, EDIT_FILE, DELETE_FILE, MOVE_FILE, RUN_SHELL, TERMUX_RUN,
        GITHUB_PULL, GITHUB_PUSH, GITHUB_RUN_WORKFLOW, GITHUB_CREATE_PR,
    )

    fun isMutating(name: String): Boolean = name in MUTATING_TOOLS

    fun displayTitle(name: String): String = when (name) {
        LIST_DIR -> "Klasörü listele"
        READ_FILE -> "Dosya oku"
        SEARCH_FILES -> "Dosyalarda ara"
        FIND_FILES -> "Dosya bul"
        CODE_OUTLINE -> "Kod haritası"
        WEB_FETCH -> "Web dokümanı oku"
        ASK_USER -> "Kullanıcıya sor"
        WRITE_FILE -> "Dosya yaz"
        EDIT_FILE -> "Dosya düzenle"
        DELETE_FILE -> "Dosya sil"
        MOVE_FILE -> "Dosya taşı"
        RUN_SHELL -> "Komut çalıştır"
        TERMUX_RUN -> "Termux komutu"
        GITHUB_STATUS -> "GitHub durumu"
        GITHUB_PULL -> "GitHub'dan çek (Pull)"
        GITHUB_PUSH -> "GitHub'a gönder (Push)"
        GITHUB_CI_STATUS -> "GitHub Actions CI durumu"
        GITHUB_CI_LOGS -> "GitHub Actions hata günlüğü"
        GITHUB_RUN_WORKFLOW -> "GitHub Actions derleme başlat"
        GITHUB_ISSUES -> "GitHub Issue listesi"
        GITHUB_CREATE_PR -> "Pull Request oluştur"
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
    ): List<ToolDefinition> = buildList {
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = LIST_DIR,
                    description = "Proje içindeki bir klasörün dosya ve alt klasörlerini listeler.",
                    parameters = schema(
                        required = emptyList(),
                        props = mapOf(
                            "path" to prop("string", "Göreli klasör yolu (varsayılan: '.' proje kökü)."),
                            "depth" to prop("integer", "Listeleme derinliği (1-4, varsayılan: 2)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = READ_FILE,
                    description = "Bir metin/kod dosyasını satır numaralarıyla okur. Büyük dosyalarda start_line ve end_line kullanın.",
                    parameters = schema(
                        required = listOf("path"),
                        props = mapOf(
                            "path" to prop("string", "Proje içindeki göreli dosya yolu."),
                            "start_line" to prop("integer", "Başlangıç satırı (1 tabanlı, varsayılan: 1)."),
                            "end_line" to prop("integer", "Bitiş satırı (dahil, varsayılan: 250)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = SEARCH_FILES,
                    description = "Projedeki dosyalarda metin veya regex arar (grep benzeri).",
                    parameters = schema(
                        required = listOf("query"),
                        props = mapOf(
                            "query" to prop("string", "Aranacak metin veya düzenli ifade."),
                            "path" to prop("string", "Aramayı sınırlamak için göreli alt klasör (isteğe bağlı)."),
                            "is_regex" to prop("boolean", "true ise query regex olarak işlenir (varsayılan: false)."),
                            "glob" to prop("string", "Dosya adı filtresi, örn. '*.kt' veya '*.py' (isteğe bağlı)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = FIND_FILES,
                    description = "Dosya adına göre glob deseniyle dosya arar (örn. '*.kt', '*Test*').",
                    parameters = schema(
                        required = listOf("pattern"),
                        props = mapOf(
                            "pattern" to prop("string", "Glob deseni (örn. '*.kt', 'README*', '*ViewModel*')."),
                            "path" to prop("string", "Arama başlangıç klasörü (varsayılan: '.')."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = WRITE_FILE,
                    description = "Yeni dosya oluşturur veya mevcut dosyanın tamamını yazar (gerekli üst klasörleri otomatik açar).",
                    parameters = schema(
                        required = listOf("path", "content"),
                        props = mapOf(
                            "path" to prop("string", "Göreli dosya yolu."),
                            "content" to prop("string", "Dosyaya yazılacak tam UTF-8 metin içeriği."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = EDIT_FILE,
                    description = "Mevcut bir dosyada hedefli arama-değiştirme yapar. Küçük/orta değişikliklerde write_file yerine bunu tercih edin.",
                    parameters = schema(
                        required = listOf("path", "old_text", "new_text"),
                        props = mapOf(
                            "path" to prop("string", "Düzenlenecek göreli dosya yolu."),
                            "old_text" to prop("string", "Dosyada birebir eşleşmesi gereken eski metin bloğu."),
                            "new_text" to prop("string", "Yerine yazılacak yeni metin bloğu."),
                            "replace_all" to prop("boolean", "true ise tüm eşleşmeleri değiştirir; false ise tek benzersiz eşleşme bekler (varsayılan: false)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = DELETE_FILE,
                    description = "Proje içindeki bir dosyayı veya alt klasörü siler.",
                    parameters = schema(
                        required = listOf("path"),
                        props = mapOf(
                            "path" to prop("string", "Silinecek göreli yol."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = MOVE_FILE,
                    description = "Bir dosyayı yeniden adlandırır veya başka bir klasöre taşır.",
                    parameters = schema(
                        required = listOf("from_path", "to_path"),
                        props = mapOf(
                            "from_path" to prop("string", "Mevcut göreli yol."),
                            "to_path" to prop("string", "Yeni göreli yol."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = CODE_OUTLINE,
                    description = "Bir dosya veya klasördeki sınıf, arayüz ve fonksiyon imzalarını satır numaralarıyla çıkarır (Kotlin, Java, Dart, Python, JS/TS, Go, Rust).",
                    parameters = schema(
                        required = emptyList(),
                        props = mapOf(
                            "path" to prop("string", "Dosya veya alt klasör göreli yolu (varsayılan: '.' proje kökü)."),
                            "max_files" to prop("integer", "Klasör taranırken en fazla kaç dosya incelensin (varsayılan: 30)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = WEB_FETCH,
                    description = "İnternetten dokümantasyon, API sayfası veya raw metin dosyası okur (yalnızca herkese açık http/https adresleri).",
                    parameters = schema(
                        required = listOf("url"),
                        props = mapOf(
                            "url" to prop("string", "Okunacak https:// URL adresi."),
                            "max_chars" to prop("integer", "En fazla karakter sayısı (varsayılan: 12000)."),
                        ),
                    ),
                ),
            ),
        )
        add(
            ToolDefinition(
                function = ToolFunctionDef(
                    name = ASK_USER,
                    description = "Kullanıcıya çoktan seçmeli (anket tarzı) veya serbest yanıtlı bir soru sorar ve seçimini bekler. Belirsiz gereksinimleri, tasarım tercihlerini veya sonraki adımı netleştirmek için kullanın.",
                    parameters = schema(
                        required = listOf("question", "options"),
                        props = mapOf(
                            "question" to prop("string", "Kullanıcıya sorulacak net ve kısa soru."),
                            "options" to arrayProp("string", "2 ile 6 arasında kısa seçenek listesi."),
                            "allow_multiple" to prop("boolean", "true ise kullanıcı birden fazla seçenek işaretleyebilir (varsayılan: false)."),
                            "allow_custom" to prop("boolean", "true ise kullanıcı seçenekler dışında kendi yanıtını da yazabilir (varsayılan: true)."),
                        ),
                    ),
                ),
            ),
        )
        if (includeShell) {
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = RUN_SHELL,
                        description = "Android cihazda proje kök dizininde /system/bin/sh komutu çalıştırır (ls, grep, sed, diff, sh vb.).",
                        parameters = schema(
                            required = listOf("command"),
                            props = mapOf(
                                "command" to prop("string", "Çalıştırılacak kabuk komutu."),
                                "timeout_sec" to prop("integer", "Zaman aşımı saniyesi (1-60, varsayılan: 20)."),
                            ),
                        ),
                    ),
                ),
            )
        }
        if (includeTermux) {
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = TERMUX_RUN,
                        description = "Telefondaki Termux yerel Linux ortamında derleme/test/paket kurulumu komutu çalıştırır (java, gradle, python, pip, node, npm, git, pkg install -y, sdkmanager, aapt2 vb.). Köprü kapalıysa Kutu otomatik uyandırır.",
                        parameters = schema(
                            required = listOf("command"),
                            props = mapOf(
                                "command" to prop("string", "Termux içinde çalıştırılacak kabuk komutu (örn. './gradlew test', 'pkg install -y nodejs', 'pip install pytest', 'npm test')."),
                                "cwd" to prop("string", "İsteğe bağlı çalışma dizini (boş bırakılırsa proje yolu veya Termux ev dizini kullanılır)."),
                                "timeout_sec" to prop("integer", "Zaman aşımı saniyesi (5-600, varsayılan: 180; paket kurulumu/derleme için 300-600 verilebilir)."),
                            ),
                        ),
                    ),
                ),
            )
        }
        if (includeGitHub) {
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_STATUS,
                        description = "Bağlı GitHub deposundaki yerel eklenen, değiştirilen ve silinen dosyaları listeler.",
                        parameters = schema(required = emptyList(), props = emptyMap()),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_PULL,
                        description = "Bağlı GitHub deposunun aktif dalındaki son güncellemeleri telefona çeker.",
                        parameters = schema(
                            required = emptyList(),
                            props = mapOf(
                                "force" to prop("boolean", "true ise yerel çakışmaların üzerine yazar (varsayılan: false)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_PUSH,
                        description = "Yerel değişiklikleri tek bir commit olarak bağlı GitHub dalına gönderir (push).",
                        parameters = schema(
                            required = listOf("commit_message"),
                            props = mapOf(
                                "commit_message" to prop("string", "Commit mesajı (kısa ve açıklayıcı)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_CI_STATUS,
                        description = "GitHub Actions derleme ve test (CI) koşularının durumunu, işlerini ve başarısız adımlarını listeler.",
                        parameters = schema(
                            required = emptyList(),
                            props = mapOf(
                                "branch" to prop("string", "Dal adı (boşsa aktif dal)."),
                                "limit" to prop("integer", "Kaç son koşu listelensin (1-10, varsayılan: 5)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_CI_LOGS,
                        description = "Başarısız (veya belirtilen) bir GitHub Actions işinin derleme/test hata günlüğünü indirip okur.",
                        parameters = schema(
                            required = emptyList(),
                            props = mapOf(
                                "run_id" to prop("integer", "Koşu kimliği (boş bırakılırsa en son başarısız/güncel koşu seçilir)."),
                                "job_id" to prop("integer", "İş kimliği (boş bırakılırsa başarısız iş otomatik seçilir)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_RUN_WORKFLOW,
                        description = "GitHub Actions iş akışını (derleme/test/APK) aktif dal üzerinde manuel tetikler.",
                        parameters = schema(
                            required = listOf("workflow"),
                            props = mapOf(
                                "workflow" to prop("string", "İş akışı dosya adı (örn. 'build-apk.yml') veya sayısal kimliği; 'list' yazılırsa mevcut iş akışlarını listeler."),
                                "branch" to prop("string", "Dal adı (boşsa aktif dal)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_ISSUES,
                        description = "Bağlı GitHub deposundaki açık veya kapalı Issue kayıtlarını listeler.",
                        parameters = schema(
                            required = emptyList(),
                            props = mapOf(
                                "state" to prop("string", "open, closed veya all (varsayılan: open)."),
                            ),
                        ),
                    ),
                ),
            )
            add(
                ToolDefinition(
                    function = ToolFunctionDef(
                        name = GITHUB_CREATE_PR,
                        description = "Aktif daldan hedef dala yeni bir GitHub Pull Request oluşturur.",
                        parameters = schema(
                            required = listOf("title", "base"),
                            props = mapOf(
                                "title" to prop("string", "Pull Request başlığı."),
                                "body" to prop("string", "Değişiklik açıklaması (Markdown)."),
                                "base" to prop("string", "Hedef dal (örn. 'main' veya 'master')."),
                                "head" to prop("string", "Kaynak dal (boşsa aktif dal)."),
                            ),
                        ),
                    ),
                ),
            )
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
) {
    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.int(key: String, default: Int): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: default
    private fun JsonObject.bool(key: String, default: Boolean): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

    /** Argümanları doğrular ve kullanıcı onayı öncesinde diff/komut önizlemesini hazırlar. */
    suspend fun prepare(toolCallId: String, name: String, rawArgs: String): PreparedToolCall {
        val args = runCatching {
            val el = NvidiaApi.JSON.parseToJsonElement(rawArgs.ifBlank { "{}" })
            el as? JsonObject ?: JsonObject(emptyMap())
        }.getOrElse {
            return PreparedToolCall(
                toolCallId = toolCallId, name = name, args = JsonObject(emptyMap()), rawArgs = rawArgs,
                summary = name, detail = rawArgs, mutating = AgentTools.isMutating(name),
                preError = "Geçersiz JSON argümanları: ${it.message}",
            )
        }

        return try {
            when (name) {
                AgentTools.LIST_DIR -> {
                    val p = args.str("path").ifBlank { "." }
                    PreparedToolCall(toolCallId, name, args, rawArgs, p, "Klasör: $p", mutating = false)
                }
                AgentTools.READ_FILE -> {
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
                else -> PreparedToolCall(
                    toolCallId, name, args, rawArgs, name, name, mutating = false,
                    preError = "Bilinmeyen araç: $name",
                )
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
                AgentTools.WRITE_FILE -> execWriteFile(p)
                AgentTools.EDIT_FILE -> execEditFile(p)
                AgentTools.DELETE_FILE -> execDeleteFile(p)
                AgentTools.MOVE_FILE -> execMoveFile(p)
                AgentTools.RUN_SHELL -> execRunShell(p.args)
                AgentTools.TERMUX_RUN -> execTermuxRun(p.args)
                AgentTools.GITHUB_STATUS -> execGitHubStatus()
                AgentTools.GITHUB_PULL -> execGitHubPull(p.args)
                AgentTools.GITHUB_PUSH -> execGitHubPush(p.args)
                AgentTools.GITHUB_CI_STATUS -> execGitHubCiStatus(p.args)
                AgentTools.GITHUB_CI_LOGS -> execGitHubCiLogs(p.args)
                AgentTools.GITHUB_RUN_WORKFLOW -> execGitHubRunWorkflow(p.args)
                AgentTools.GITHUB_ISSUES -> execGitHubIssues(p.args)
                AgentTools.GITHUB_CREATE_PR -> execGitHubCreatePr(p.args)
                else -> ToolExecutionResult(false, "Bilinmeyen araç: ${p.name}", "Bilinmeyen araç: ${p.name}")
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
        val path = args.str("path")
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
        val out = buildString {
            append("Depo: ${st.link.fullName} · Dal: ${st.link.branch}")
            if (st.link.shortSha.isNotBlank()) append(" @ ${st.link.shortSha}")
            append('\n')
            if (st.isClean) {
                append("Çalışma alanı temiz (yerel değişiklik yok).")
            } else {
                if (st.added.isNotEmpty()) append("Eklenen (${st.added.size}):\n").append(st.added.joinToString("\n") { "  + $it" }).append('\n')
                if (st.modified.isNotEmpty()) append("Değişen (${st.modified.size}):\n").append(st.modified.joinToString("\n") { "  ~ $it" }).append('\n')
                if (st.deleted.isNotEmpty()) append("Silinen (${st.deleted.size}):\n").append(st.deleted.joinToString("\n") { "  - $it" }).append('\n')
            }
        }.trimEnd()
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
        val res = sync.push(workspaceUri, backend, githubToken, msg)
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
        val defaultCwd = backend.nativeDir?.absolutePath?.takeIf { it.startsWith("/storage/") || it.startsWith("/sdcard/") }.orEmpty()
        val cwd = args.str("cwd").trim().ifBlank { defaultCwd }
        val res = bridge.exec(termuxUrl, termuxToken, cmd, cwd, timeout)
        val header = "Termux çıkış kodu: ${res.exitCode} (${res.durationMs} ms)" + if (res.timedOut) " [zaman aşımı]" else ""
        val combined = buildString {
            append(header)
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

    companion object {
        private const val MAX_TOOL_MODEL_CHARS = 24_000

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
        hasTermux: Boolean = false,
    ): String = buildString {
        append("\n\n## Kodlama Ajanı Çalışma Alanı (Android)\n")
        append("Kullanıcının telefonundaki **$workspaceName** projesine doğrudan bağlı bir kodlama ajanısın.\n")
        append("- Kök yol: `$rootPath`\n")
        append("- Kabuk (run_shell): ").append(if (hasShell) "Etkin (/system/bin/sh, çalışma dizini proje kökü)" else "Devre dışı (SAF klasörü — yalnızca dosya araçları etkin)").append('\n')
        if (hasTermux) {
            append("- Yerel Termux Derleme Ortamı (`termux_run`): Etkin! Köprü kapalıysa Kutu onu otomatik uyandırır. Telefonda java, gradle, python, node, npm, git, Android SDK gibi derleme/test komutlarını çalıştırabilir; eksik bir araç/paket varsa `pkg install -y <paket>`, `pip install`, `npm install` veya `sdkmanager` ile kendin kurabilirsin (kurulum/derleme için `timeout_sec: 300`–`600` verebilirsin).\n")
        }
        if (githubRepo.isNotBlank()) {
            append("- Bağlı GitHub deposu: `$githubRepo` (dal: `$githubBranch`). `github_status`, `github_pull`, `github_push`, `github_ci_status`, `github_ci_logs`, `github_run_workflow`, `github_issues` ve `github_create_pr` araçlarını kullanabilirsin.\n")
        }
        append("- Ek araçlar: `code_outline` (hızlı sınıf/fonksiyon haritası), `web_fetch` (dokümantasyon/API okuma) ve `ask_user` (kullanıcıya çoktan seçmeli/anket tarzı soru sorma).\n")
        if (topEntries.isNotEmpty()) {
            append("- Proje özeti:\n")
            topEntries.take(30).forEach { append("  - ").append(it).append('\n') }
        }
        append("\n### Çalışma Kuralları\n")
        append("1. Dosya içeriğini tahmin etme; büyük projelerde önce `code_outline`, `list_dir` veya `search_files` ile hedefi daralt, sonra `read_file` ile oku.\n")
        append("2. Küçük ve orta değişikliklerde tüm dosyayı baştan yazmak yerine `edit_file` aracını kullan.\n")
        append("3. Yeni dosya oluştururken veya küçük bir dosyayı baştan yazarken `write_file` kullan.\n")
        append("4. Kullanıcı bir değişikliği reddederse bunu saygıyla kabul et ve farklı bir yaklaşım öner.\n")
        append("5. Derleme/test hatası düzeltirken `github_ci_logs` veya `termux_run` ile gerçek hata çıktısını okuyup doğrula.\n")
        append("6. Gereksinimler belirsizse veya kullanıcıya seçenek sunmak istiyorsan düz metin yerine `ask_user` aracını kullan.\n")
        if (promptFallbackMode) {
            append("\n### Araç Çağırma Biçimi\n")
            append("Bu model yerel araç çağırma API'sini desteklemediği için araç çağırırken yanıtında aşağıdaki etiketi kullan:\n")
            append("<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"src/Main.kt\"}}</tool_call>\n")
            append("Kullanılabilir araçlar: list_dir(path,depth), read_file(path,start_line,end_line), search_files(query,path,is_regex,glob), find_files(pattern,path), code_outline(path,max_files), web_fetch(url,max_chars), ask_user(question,options,allow_multiple,allow_custom), write_file(path,content), edit_file(path,old_text,new_text,replace_all), delete_file(path), move_file(from_path,to_path)")
            if (hasShell) append(", run_shell(command,timeout_sec)")
            if (hasTermux) append(", termux_run(command,cwd,timeout_sec)")
            if (githubRepo.isNotBlank()) append(", github_status(), github_pull(force), github_push(commit_message), github_ci_status(branch,limit), github_ci_logs(run_id,job_id), github_run_workflow(workflow,branch), github_issues(state), github_create_pr(title,body,base,head)")
            append(".\nBir araç çağırdığında sonucu bekle; sonucu aldıktan sonra devam et.\n")
        }
    }
}
