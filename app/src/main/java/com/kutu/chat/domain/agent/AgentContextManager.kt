package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.domain.TokenEstimator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Ajan döngüsünde her adım konuşmanın **tamamını** yeniden gönderir; bu yüzden eski araç çıktıları ve
 * dosya içerikleri (write_file/edit_file argümanları) her adımda tekrar tekrar faturalanır ve toplam token
 * adım sayısının karesiyle büyür. Bu sınıf konuşmayı bir token bütçesinde tutar:
 *
 * 1. Son birkaç adım dışındaki büyük araç çıktılarını baş+son özetine indirir.
 * 2. Eski asistan mesajlarındaki büyük araç argümanlarını (dosya içerikleri) kısaltır; JSON geçerli kalır.
 * 3. Hâlâ bütçe aşılıyorsa en eski ara adımları (asistan çağrısı + araç yanıtları birlikte) tek satırlık nota çevirir.
 *
 * Sistem mesajı, kullanıcının asıl isteği ve son adımlar her zaman korunur.
 */
object AgentContextManager {

    /** Bir isteğin tahmini giriş tokenı (mesajlar + araç çağrısı argümanları + araç tanımları). */
    fun estimateTokens(conversation: List<ChatMessageDto>, toolDefsChars: Int = 0): Int =
        conversation.sumOf { estimate(it) } + toolDefsChars / 3

    fun estimate(m: ChatMessageDto): Int =
        TokenEstimator.estimate(m) + m.toolCalls.sumOf { (it.function.arguments.length + it.function.name.length) / 3 + 8 }

    data class Result(val tokensBefore: Int, val tokensAfter: Int, val droppedSteps: Int)

    /**
     * [protectedPrefix]: baştan dokunulmayacak mesaj sayısı (sistem + temel sohbet geçmişi).
     * [budgetTokens]: araç tanımları hariç hedef bağlam büyüklüğü.
     */
    fun fit(
        conversation: MutableList<ChatMessageDto>,
        protectedPrefix: Int,
        budgetTokens: Int,
        toolDefsChars: Int = 0,
        keepRecentSteps: Int = 4,
    ): Result {
        val before = estimateTokens(conversation, toolDefsChars)
        val budget = budgetTokens + toolDefsChars / 3
        val prefix = protectedPrefix.coerceIn(1, conversation.size)

        // 1-2: Her adımda uygulanan hafif sıkıştırma (son adımlar tam kalır).
        shrinkOld(conversation, prefix, keepRecentSteps, toolLimit = 1_500, argLimit = 400)
        if (estimateTokens(conversation, toolDefsChars) <= budget) {
            return Result(before, estimateTokens(conversation, toolDefsChars), 0)
        }
        // Bütçe aşılıyor: daha sert sıkıştır.
        shrinkOld(conversation, prefix, keepRecent = 2, toolLimit = 500, argLimit = 160)
        var dropped = 0
        // 3: En eski ara adımları birlikte düşür (tool_call ↔ tool yanıtı eşleşmesi bozulmasın).
        while (estimateTokens(conversation, toolDefsChars) > budget) {
            val range = oldestStepRange(conversation, prefix) ?: break
            val removed = conversation.subList(range.first, range.last + 1)
            val names = removed.flatMap { m -> m.toolCalls.map { it.function.name } }
            removed.clear()
            dropped++
            val prevIdx = range.first - 1
            val prev = conversation.getOrNull(prevIdx)
            if (prev != null && prev.role == "user" && prev.content.startsWith(DROP_NOTE_PREFIX)) {
                val count = prev.content.substringAfter(DROP_NOTE_PREFIX).substringBefore(' ').toIntOrNull() ?: 1
                conversation[prevIdx] = prev.copy(content = dropNote(count + 1, names))
            } else {
                conversation.add(range.first, ChatMessageDto(role = "user", content = dropNote(1, names)))
            }
        }
        return Result(before, estimateTokens(conversation, toolDefsChars), dropped)
    }

    private const val DROP_NOTE_PREFIX = "[Bağlam bütçesi: daha önceki "

    private fun dropNote(count: Int, lastNames: List<String>): String =
        "$DROP_NOTE_PREFIX$count adım (son: ${lastNames.joinToString().ifBlank { "yanıt" }}) token tasarrufu için çıkarıldı. " +
            "Yaptığın değişiklikler dosyalarda duruyor; ayrıntı gerekirse dosyaları yeniden oku.]"

    /** Son [keepRecent] araç yanıtı/asistan çağrısı dışındakilerde büyük içerikleri kısaltır. */
    private fun shrinkOld(conversation: MutableList<ChatMessageDto>, prefix: Int, keepRecent: Int, toolLimit: Int, argLimit: Int) {
        val toolIdx = conversation.indices.filter { it >= prefix && isToolResult(conversation[it]) }
        for (i in toolIdx.dropLast(keepRecent)) {
            val m = conversation[i]
            if (m.content.length > toolLimit) conversation[i] = m.copy(content = clip(m.content, toolLimit))
        }
        val callIdx = conversation.indices.filter { it >= prefix && conversation[it].role == "assistant" && conversation[it].toolCalls.isNotEmpty() }
        for (i in callIdx.dropLast(keepRecent)) {
            val m = conversation[i]
            val shrunk = m.toolCalls.map { shrinkCall(it, argLimit) }
            if (shrunk != m.toolCalls) conversation[i] = m.copy(toolCalls = shrunk)
        }
        // Metin protokolündeki (yerel araç çağrısı olmayan) eski asistan mesajları da çağrı JSON'u içerir.
        val textCallIdx = conversation.indices.filter {
            it >= prefix && conversation[it].role == "assistant" && conversation[it].toolCalls.isEmpty() && conversation[it].content.length > argLimit * 4
        }
        for (i in textCallIdx.dropLast(keepRecent)) {
            val m = conversation[i]
            conversation[i] = m.copy(content = clip(m.content, argLimit * 4))
        }
    }

    private fun isToolResult(m: ChatMessageDto) = m.role == "tool" || (m.role == "user" && m.content.startsWith("<tool_result"))

    fun clip(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val head = text.take(limit * 6 / 10).trimEnd()
        val tail = text.takeLast(limit * 3 / 10).trimStart()
        return "$head\n… [${text.length - head.length - tail.length} karakter kısaltıldı; gerekirse yeniden oku] …\n$tail"
    }

    /** Araç çağrısı argümanlarındaki uzun dize değerlerini kısaltır; JSON geçerli kalır. */
    fun shrinkCall(call: ToolCallDto, limit: Int): ToolCallDto {
        val args = call.function.arguments
        if (args.length <= limit) return call
        val parsed = runCatching { NvidiaApi.JSON.parseToJsonElement(args) }.getOrNull() ?: return call.copy(
            function = call.function.copy(arguments = "{}"),
        )
        val shrunk = shrinkElement(parsed, limit).toString()
        return if (shrunk.length < args.length) call.copy(function = call.function.copy(arguments = shrunk)) else call
    }

    private fun shrinkElement(el: JsonElement, limit: Int): JsonElement = when (el) {
        is JsonPrimitive -> if (el.isString && el.content.length > limit) {
            JsonPrimitive(el.content.take(limit / 2) + " …[${el.content.length} karakter, kısaltıldı]")
        } else el
        is JsonObject -> JsonObject(el.mapValues { shrinkElement(it.value, limit) })
        is JsonArray -> JsonArray(el.map { shrinkElement(it, limit) })
    }

    /** Korunan önekten sonraki ilk tam adım: asistan (araç çağrılı) + ardından gelen araç yanıtları. Son 2 adım asla düşürülmez. */
    private fun oldestStepRange(conversation: List<ChatMessageDto>, prefix: Int): IntRange? {
        val starts = conversation.indices.filter { it >= prefix && conversation[it].role == "assistant" }
        if (starts.size <= 2) return null
        val start = starts.first()
        var end = start
        while (end + 1 < conversation.size && isToolResult(conversation[end + 1])) end++
        return start..end
    }
}
