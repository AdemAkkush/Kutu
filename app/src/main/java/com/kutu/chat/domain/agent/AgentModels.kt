package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
    private val TAG_REGEX = Regex("""<tool_call>\s*([\s\S]*?)\s*(?:</tool_call>|$)""", RegexOption.IGNORE_CASE)
    private val FUNCTION_TAG_REGEX = Regex("""<function=([a-zA-Z0-9_.:-]+)>\s*([\s\S]*?)\s*(?:</function>|$)""")
    private val FENCE_REGEX = Regex("""```(?:json|tool_call|tool)?\s*(\{[\s\S]*?\})\s*```""", RegexOption.IGNORE_CASE)
    private val MISTRAL_REGEX = Regex("""\[TOOL_CALLS]\s*(\[[\s\S]*])""")

    data class Parsed(
        val calls: List<ToolCallDto>,
        val cleanedText: String,
    )

    /**
     * Yerel araç çağrısını desteklemeyen modellerin metin içine yazdığı çağrıları ayrıştırır. Desteklenen biçimler:
     * `<tool_call>{"name":..,"arguments":..}</tool_call>` (kapanış etiketi eksik olsa da),
     * `<function=ad>{..}</function>` (Llama), `[TOOL_CALLS][..]` (Mistral) ve
     * içinde `name` + `arguments` olan ```json kod bloğu.
     */
    fun parse(text: String, stepIndex: Int = 0): Parsed {
        val calls = ArrayList<ToolCallDto>()
        var cleaned = text

        fun add(name: String, argsEl: JsonElement?) {
            val n = name.trim()
            if (n.isEmpty()) return
            val argsStr = when {
                argsEl == null -> "{}"
                argsEl is JsonPrimitive && argsEl.isString -> argsEl.content
                else -> argsEl.toString()
            }
            calls.add(ToolCallDto(id = "ptc_${stepIndex}_${calls.size}", function = ToolCallFunctionDto(n, argsStr)))
        }

        fun addFromObject(obj: JsonObject): Boolean {
            val fn = obj["function"] as? JsonObject
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull
                ?: (fn?.get("name") as? JsonPrimitive)?.contentOrNull
                ?: (obj["tool"] as? JsonPrimitive)?.contentOrNull
                ?: return false
            add(name, obj["arguments"] ?: obj["parameters"] ?: obj["args"] ?: fn?.get("arguments"))
            return true
        }

        fun parseObj(raw: String): JsonObject? {
            val candidate = ToolCallRepair.firstBalancedObject(ToolCallRepair.stripFences(raw)) ?: return null
            return runCatching { NvidiaApi.JSON.parseToJsonElement(candidate) as? JsonObject }.getOrNull()
        }

        TAG_REGEX.findAll(text).toList().let { ms ->
            if (ms.isNotEmpty()) {
                ms.forEach { m -> parseObj(m.groupValues[1])?.let { addFromObject(it) } }
                cleaned = TAG_REGEX.replace(cleaned, "")
            }
        }
        if (calls.isEmpty()) {
            FUNCTION_TAG_REGEX.findAll(text).toList().let { ms ->
                if (ms.isNotEmpty()) {
                    ms.forEach { m ->
                        val args = ToolCallRepair.repairArguments(m.groupValues[2]) ?: JsonObject(emptyMap())
                        add(m.groupValues[1], args)
                    }
                    cleaned = FUNCTION_TAG_REGEX.replace(cleaned, "")
                }
            }
        }
        if (calls.isEmpty()) {
            MISTRAL_REGEX.find(text)?.let { m ->
                val arr = runCatching { NvidiaApi.JSON.parseToJsonElement(m.groupValues[1]) as? JsonArray }.getOrNull()
                arr?.forEach { el -> (el as? JsonObject)?.let { addFromObject(it) } }
                if (calls.isNotEmpty()) cleaned = cleaned.replace(m.value, "")
            }
        }
        if (calls.isEmpty()) {
            FENCE_REGEX.findAll(text).toList().forEach { m ->
                val obj = parseObj(m.groupValues[1]) ?: return@forEach
                val hasName = obj["name"] is JsonPrimitive || obj["function"] is JsonObject
                val hasArgs = obj.containsKey("arguments") || obj.containsKey("parameters") || obj["function"] is JsonObject
                if (hasName && hasArgs && addFromObject(obj)) cleaned = cleaned.replace(m.value, "")
            }
        }
        return Parsed(calls, if (calls.isEmpty()) text else cleaned.trim())
    }

    fun formatToolResult(call: ToolCallDto, result: String): String =
        "<tool_result name=\"${call.function.name}\" id=\"${call.id}\">\n$result\n</tool_result>"
}

/** Bir asistan turunda değişen tek dosya (tur öncesi → şimdi). */
data class TurnFileChange(
    val path: String,
    val kind: Kind,
    val diff: String,
    val added: Int,
    val removed: Int,
) {
    enum class Kind { ADDED, MODIFIED, DELETED }
}

/** Tur inceleme ekranının verisi. */
data class TurnReview(
    val files: List<TurnFileChange>,
    val undoableSteps: Int,
    val canPush: Boolean,
)
