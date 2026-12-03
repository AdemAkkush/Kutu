package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
enum class ToolStatus {
    RUNNING,
    AWAITING_APPROVAL,
    AWAITING_ANSWER,
    COMPLETED,
    REJECTED,
    ERROR,
    UNDONE,
}

@Serializable
data class AgentToolRecord(
    val id: String,
    val name: String,
    val summary: String,
    val argumentsJson: String = "{}",
    val status: ToolStatus = ToolStatus.RUNNING,
    val diff: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val output: String = "",
    val checkpointId: String = "",
    val durationMs: Long = 0L,
)

object AgentToolEvents {
    fun encode(list: List<AgentToolRecord>): String =
        if (list.isEmpty()) "" else NvidiaApi.JSON.encodeToString(list)

    fun parse(raw: String): List<AgentToolRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching { NvidiaApi.JSON.decodeFromString<List<AgentToolRecord>>(raw) }.getOrDefault(emptyList())
    }
}

enum class ApprovalDecision {
    APPROVE,
    REJECT,
    APPROVE_AND_AUTO,
}

data class PendingApproval(
    val toolCallId: String,
    val toolName: String,
    val summary: String,
    val detail: String,
    val diff: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
)

/** Modelin `ask_user` aracıyla kullanıcıya sorduğu çoktan seçmeli / anket tarzı soru. */
data class PendingQuestion(
    val toolCallId: String,
    val question: String,
    val options: List<String>,
    val allowMultiple: Boolean = false,
    val allowCustom: Boolean = true,
)

/** Modelin `todo_write` aracıyla yönettiği canlı görev planı maddesi. */
@Serializable
data class TodoItem(
    val id: String = "",
    val content: String,
    /** "pending", "in_progress" veya "completed". */
    val status: String = "pending",
)

/** Modelin `preview_web` aracıyla açtığı canlı HTML / localhost önizleme yükü. */
@Serializable
data class WebPreviewData(
    val title: String = "Önizleme",
    val url: String = "",
    val html: String = "",
)

/** Plan modunda modelin `submit_plan` ile sunduğu yapılandırılmış uygulama planı. */
@Serializable
data class PlanData(
    val title: String = "Uygulama Planı",
    val summary: String = "",
    val steps: List<String> = emptyList(),
    val files: List<String> = emptyList(),
)

data class PendingPlan(
    val toolCallId: String,
    val plan: PlanData,
)

data class PlanDecision(
    val approved: Boolean,
    val feedback: String = "",
)

/**
 * Yerel/eski ya da OpenAI `tools` parametresini desteklemeyen modeller için yedek metin protokolü:
 * Model `<tool_call>{"name":"read_file","arguments":{"path":"Main.kt"}}</tool_call>` blokları üretir.
 */
object PromptToolProtocol {
    private val TAG_REGEX = Regex("""<tool_call>\s*(\{[\s\S]*?\})\s*</tool_call>""", RegexOption.IGNORE_CASE)

    data class Parsed(
        val calls: List<ToolCallDto>,
        val cleanedText: String,
    )

    fun parse(text: String, stepIndex: Int = 0): Parsed {
        val matches = TAG_REGEX.findAll(text).toList()
        if (matches.isEmpty()) return Parsed(emptyList(), text)
        val calls = ArrayList<ToolCallDto>()
        matches.forEachIndexed { idx, m ->
            val rawJson = m.groupValues[1].trim()
            val obj = runCatching { NvidiaApi.JSON.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return@forEachIndexed
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@forEachIndexed
            val argsEl = obj["arguments"] ?: JsonObject(emptyMap())
            val argsStr = if (argsEl is JsonPrimitive && argsEl.isString) argsEl.content else argsEl.toString()
            calls.add(ToolCallDto(id = "ptc_${stepIndex}_$idx", function = ToolCallFunctionDto(name, argsStr)))
        }
        val cleaned = TAG_REGEX.replace(text, "").trim()
        return Parsed(calls, cleaned)
    }

    fun formatToolResult(call: ToolCallDto, result: String): String =
        "<tool_result name=\"${call.function.name}\" id=\"${call.id}\">\n$result\n</tool_result>"
}
