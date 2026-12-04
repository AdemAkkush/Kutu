package com.kutu.chat.domain

import com.kutu.chat.data.MemoryCategory
import com.kutu.chat.data.MemoryMeta
import com.kutu.chat.data.MemoryMetaStore
import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.db.MemoryEntity
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_ASSISTANT
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Otomatik çıkarılan yapılandırılmış hafıza taslağı. */
data class MemoryDraft(
    val content: String,
    val category: String = MemoryCategory.GENERAL.id,
    val importance: Int = 3,
    val scope: String = "",
    val tags: List<String> = emptyList(),
)

/** Hafıza çıkarımı sonucunda uygulanacak değişiklikler. */
data class MemoryOps(
    val add: List<String>,
    val remove: List<Long>,
    val drafts: List<MemoryDraft> = add.map { MemoryDraft(it, category = MemoryCategory.infer(it).id) },
) {
    val isEmpty get() = add.isEmpty() && remove.isEmpty()
}

/** Bağlama seçilen ve sıralanan hafıza sonucu. */
data class RankedMemoryBlock(
    val selectedIds: List<Long>,
    val formattedPromptSection: String,
    val usedChars: Int,
)

object MemoryLogic {
    const val MAX_FACT_LENGTH = 300
    const val DEFAULT_MEMORY_CHAR_BUDGET = 6000

    fun extractionMessages(
        existing: List<MemoryEntity>,
        userText: String,
        assistantText: String,
        workspaceName: String = "",
        existingMeta: Map<Long, MemoryMeta> = emptyMap(),
    ): List<ChatMessageDto> {
        val wsHint = if (workspaceName.isNotBlank()) {
            "Active workspace/project: \"$workspaceName\". Use scope=\"project\" for facts specific to this project/repo, or scope=\"global\" for general user facts."
        } else {
            "No project workspace is active; use scope=\"global\"."
        }
        val system = """
You maintain the structured long-term memory of an AI coding & chat assistant about its user and projects.

Decide whether the USER's latest message reveals durable information worth remembering across future conversations (identity/profile, coding/UI preferences, project architecture/conventions, workflow habits, explicit decisions/constraints), or explicitly asks you to remember or forget something.
$wsHint
Do NOT store: temporary tasks, one-off questions, general world knowledge, the assistant's own guesses, or secrets (passwords, API keys, tokens, payment/health details). Do not duplicate what is already stored.
Write each memory as ONE concise self-contained sentence in the user's language (e.g. "Kullanıcının adı Adem." or "Bu projede Room DB v4 şeması bozulmamalı.").
Assign:
- category: one of "profile", "preference", "project", "workflow", "decision", "general"
- importance: integer 1..5 (5 = critical constraint/rule, 3 = normal fact, 1 = minor detail)
- scope: "global" or "project"
- tags: up to 3 short lowercase keywords

If an existing memory is outdated or contradicted, include its id in "remove" and add the updated memory in "add". If the user asks to forget something, put matching ids in "remove".

Reply with ONLY a JSON object, no prose:
{"add": [{"text": "...", "category": "preference", "importance": 4, "scope": "global", "tags": ["ui"]}], "remove": [1, 2]}
Use empty arrays when nothing should change.
        """.trimIndent()
        val memoryList = if (existing.isEmpty()) "(none)" else existing.joinToString("\n") { m ->
            val meta = existingMeta[m.id]
            val badge = if (meta != null) " [${meta.category}${if (meta.isProjectScoped) "/${meta.projectName}" else ""}]" else ""
            "${m.id}$badge: ${m.content}"
        }
        val user = buildString {
            append("Existing memories (id: text):\n").append(memoryList)
            append("\n\nLatest exchange:\nUser: ").append(userText.take(3000))
            append("\nAssistant: ").append(assistantText.take(1500))
        }
        return listOf(ChatMessageDto("system", system), ChatMessageDto("user", user))
    }

    /**
     * Modelin çıktısından ilk JSON nesnesini ayıklar.
     * Hem yeni yapılandırılmış nesne dizisini (`[{"text":"...","category":...}]`)
     * hem de eski düz string dizisini (`["..."]`) destekler. Bozuk çıktıda boş işlem döner.
     */
    fun parseOps(
        raw: String,
        existing: List<MemoryEntity>,
        activeWorkspaceName: String = "",
    ): MemoryOps {
        val text = stripThinking(raw)
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return MemoryOps(emptyList(), emptyList(), emptyList())
        val obj = runCatching { NvidiaApi.JSON.parseToJsonElement(text.substring(start, end + 1)) }
            .getOrNull() as? JsonObject ?: return MemoryOps(emptyList(), emptyList(), emptyList())

        val known = existing.map { normalize(it.content) }.toMutableSet()
        val drafts = ArrayList<MemoryDraft>()
        val rawAdd = obj["add"] as? JsonArray
        if (rawAdd != null) {
            for (el in rawAdd) {
                if (drafts.size >= 5) break
                when (el) {
                    is JsonPrimitive -> {
                        if (!el.isString) continue
                        val clean = el.contentOrNull?.trim().orEmpty().take(MAX_FACT_LENGTH)
                        if (clean.length >= 4 && known.add(normalize(clean))) {
                            drafts.add(
                                MemoryDraft(
                                    content = clean,
                                    category = MemoryCategory.infer(clean).id,
                                    importance = 3,
                                    scope = "",
                                ),
                            )
                        }
                    }
                    is JsonObject -> {
                        val clean = ((el["text"] ?: el["content"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            .take(MAX_FACT_LENGTH)
                        if (clean.length < 4 || !known.add(normalize(clean))) continue
                        val catRaw = (el["category"] as? JsonPrimitive)?.contentOrNull
                        val cat = if (!catRaw.isNullOrBlank()) MemoryCategory.fromId(catRaw).id else MemoryCategory.infer(clean).id
                        val imp = ((el["importance"] as? JsonPrimitive)?.intOrNull ?: 3).coerceIn(1, 5)
                        val scopeRaw = (el["scope"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        val scope = when {
                            scopeRaw.equals("project", ignoreCase = true) && activeWorkspaceName.isNotBlank() ->
                                MemoryMetaStore.projectScope(activeWorkspaceName)
                            scopeRaw.startsWith("project:", ignoreCase = true) ->
                                MemoryMetaStore.normalizeScope(scopeRaw)
                            else -> ""
                        }
                        val tags = (el["tags"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                            .take(4)
                        drafts.add(MemoryDraft(clean, cat, imp, scope, tags))
                    }
                    else -> Unit
                }
            }
        }
        val existingIds = existing.map { it.id }.toSet()
        val remove = (obj["remove"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.longOrNull }
            .filter { it in existingIds }
            .distinct()
        return MemoryOps(drafts.map { it.content }, remove, drafts)
    }

    /**
     * Etkin hafıza kayıtlarını öncelik (sabitleme, önem, aktif proje uyumu, sorgu alakası ve güncellik)
     * skoruna göre seçip kategorize edilmiş temiz bir sistem istemi bloğu üretir.
     */
    fun selectForContext(
        memories: List<MemoryEntity>,
        metaMap: Map<Long, MemoryMeta> = emptyMap(),
        activeWorkspaceName: String = "",
        query: String = "",
        maxChars: Int = DEFAULT_MEMORY_CHAR_BUDGET,
    ): RankedMemoryBlock {
        val enabled = memories.filter { it.enabled && it.content.isNotBlank() }
        if (enabled.isEmpty()) return RankedMemoryBlock(emptyList(), "", 0)

        val queryTokens = tokenize(query)
        val activeProject = activeWorkspaceName.trim()

        data class Scored(val entity: MemoryEntity, val meta: MemoryMeta, val score: Int, val scopeMatch: Boolean)

        val candidates = enabled.mapNotNull { m ->
            val meta = metaMap[m.id] ?: MemoryMeta(category = MemoryCategory.infer(m.content).id)
            val isSameProject = meta.isProjectScoped && activeProject.isNotBlank() &&
                meta.projectName.equals(activeProject, ignoreCase = true)
            val isOtherProject = meta.isProjectScoped && !isSameProject

            val memTokens = tokenize(m.content + " " + meta.tags.joinToString(" ") + " " + meta.projectName)
            val overlap = if (queryTokens.isEmpty()) 0 else queryTokens.count { it in memTokens }

            // Başka bir projeye ait kayıt, sabitlenmemiş ve sorguyla eşleşmiyorsa bağlamı kirletmesin.
            if (isOtherProject && !meta.pinned && overlap == 0) return@mapNotNull null

            var score = meta.clampedImportance * 20
            if (meta.pinned) score += 1000
            if (isSameProject) score += 55
            score += overlap * 18
            if (meta.hitCount > 0) score += (meta.hitCount.coerceAtMost(10))
            Scored(m, meta, score, isSameProject)
        }.sortedWith(
            compareByDescending<Scored> { it.score }
                .thenByDescending { it.entity.updatedAt },
        )

        if (candidates.isEmpty()) return RankedMemoryBlock(emptyList(), "", 0)

        val picked = ArrayList<Scored>()
        var used = 0
        for (c in candidates) {
            val lineLen = c.entity.content.trim().length + 24
            if (used + lineLen > maxChars && picked.isNotEmpty()) break
            picked.add(c)
            used += lineLen
        }

        // Kategorilere göre düzenli çıktı (Sabitlenenler ve aktif proje üstte)
        val formatted = buildString {
            append("## Kullanıcı ve proje hafızası (uzun süreli)\n")
            val pinned = picked.filter { it.meta.pinned }
            val projectItems = picked.filter { !it.meta.pinned && it.scopeMatch }
            val others = picked.filter { !it.meta.pinned && !it.scopeMatch }

            if (pinned.isNotEmpty()) {
                append("### Sabit kurallar & öncelikler\n")
                pinned.forEach { append("- ${it.entity.content.trim()}\n") }
            }
            if (projectItems.isNotEmpty()) {
                append("### Aktif proje ($activeProject)\n")
                projectItems.forEach { append("- ${it.entity.content.trim()}\n") }
            }
            if (others.isNotEmpty()) {
                val grouped = others.groupBy { it.meta.categoryEnum }
                if (grouped.size == 1 && pinned.isEmpty() && projectItems.isEmpty()) {
                    others.forEach { append("- ${it.entity.content.trim()}\n") }
                } else {
                    grouped.forEach { (cat, items) ->
                        append("### ${cat.label}\n")
                        items.forEach { append("- ${it.entity.content.trim()}\n") }
                    }
                }
            }
            append("Bu bilgileri yalnızca ilgili olduklarında ve doğal biçimde kullan. ")
            append("Kullanıcı sormadıkça \"hafızamda var\" diye belirtme.")
        }

        return RankedMemoryBlock(
            selectedIds = picked.map { it.entity.id },
            formattedPromptSection = formatted,
            usedChars = formatted.length,
        )
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }
            .toSet()

    fun normalize(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    fun summaryMessages(
        previousSummary: String,
        toFold: List<MessageEntity>,
    ): List<ChatMessageDto> {
        val system = """
You compress chat history. Write a faithful summary of the conversation so far so that it can continue later without the original messages.
Keep: the user's goals, key facts and decisions, preferences, names, code identifiers and snippets that matter, open questions, and the current state of any task.
Drop: greetings and filler. Write in the language of the conversation, as concise bullet points, at most about 350 words. Output only the summary.
        """.trimIndent()
        val user = buildString {
            if (previousSummary.isNotBlank()) append("Previous summary:\n").append(previousSummary.trim()).append("\n\n")
            append("New messages to fold into the summary:\n")
            toFold.forEach { m ->
                val who = if (m.role == ROLE_ASSISTANT) "Assistant" else "User"
                val body = if (m.role == ROLE_ASSISTANT) stripThinking(m.content) else m.content
                val files = Attachments.parse(m.attachments)
                append(who).append(": ").append(body.take(4000))
                if (files.isNotEmpty()) append(" [Ekler: ").append(files.joinToString { it.name }).append("]")
                append("\n\n")
            }
        }
        return listOf(ChatMessageDto("system", system), ChatMessageDto("user", user))
    }

    fun titleMessages(userText: String, assistantText: String): List<ChatMessageDto> = listOf(
        ChatMessageDto(
            "system",
            "Write a very short title (2 to 5 words) for this conversation, in the same language the user writes in. " +
                "No quotes, no trailing punctuation, no emoji. Output only the title.",
        ),
        ChatMessageDto("user", "User: ${userText.take(500)}\nAssistant: ${assistantText.take(500)}"),
    )

    fun cleanTitle(raw: String): String =
        stripThinking(raw).lines().firstOrNull { it.isNotBlank() }.orEmpty()
            .trim().trim('"', '\'', '“', '”', '*', '#').trim().trimEnd('.', '!', ':').take(60)
}
