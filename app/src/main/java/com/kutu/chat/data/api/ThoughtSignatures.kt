package com.kutu.chat.data.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Gemini 3 "düşünce imzaları": model araç çağırırken bir imza üretir ve aynı turdaki sonraki istekte bu imzanın
 * araç çağrısıyla birlikte geri gönderilmesini ister; yoksa 400 "missing a thought_signature" döner.
 *
 * - Google'ın OpenAI uyumlu ucu imzayı `tool_calls[i].extra_content.google.thought_signature` içinde verir.
 * - OpenRouter aynı bilgiyi mesajın `reasoning_details` dizisinde verir.
 * İkisi de akıştan toplanıp konuşmaya aynen geri yazılır.
 */
object ThoughtSignatures {
    /** Google'ın belgelediği yer tutucu: imzası bilinmeyen (ör. başka modelden gelen, sıkıştırılmış) çağrılar için. */
    const val SKIP_VALIDATOR = "skip_thought_signature_validator"

    fun signatureOf(extra: JsonObject?): String? =
        ((extra?.get("google") as? JsonObject)?.get("thought_signature") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

    private fun withSignature(sig: String) = buildJsonObject { put("google", buildJsonObject { put("thought_signature", sig) }) }

    /**
     * Gemini'ye gönderilmeden önce: araç çağrısı içeren her asistan mesajının ilk çağrısında imza olmasını sağlar.
     * Gerçek imza varsa dokunulmaz; yoksa (model değişimi, bağlam sıkıştırma, eski sürümden kalan konuşma) yer tutucu eklenir.
     */
    fun ensureForGemini(request: ChatRequest): ChatRequest {
        var changed = false
        val msgs = request.messages.map { m ->
            if (m.role != "assistant" || m.toolCalls.isEmpty() || m.toolCalls.any { signatureOf(it.extraContent) != null }) return@map m
            changed = true
            m.copy(toolCalls = m.toolCalls.mapIndexed { i, tc -> if (i == 0) tc.copy(extraContent = withSignature(SKIP_VALIDATOR)) else tc })
        }
        return if (changed) request.copy(messages = msgs) else request
    }

    /**
     * OpenRouter akışındaki `reasoning_details` parçalarını birleştirir: aynı tür ve sıradaki metin/özet parçaları tek
     * blokta toplanır, şifreli bloklar (imzalar) olduğu gibi eklenir.
     */
    fun mergeDetails(into: MutableList<JsonObject>, incoming: JsonArray) {
        for (el in incoming) {
            val obj = el as? JsonObject ?: continue
            val type = (obj["type"] as? JsonPrimitive)?.content
            val field = when (type) { "reasoning.text" -> "text"; "reasoning.summary" -> "summary"; else -> null }
            val last = into.lastOrNull()
            if (field != null && last != null && (last["type"] as? JsonPrimitive)?.content == type && last["index"] == obj["index"]) {
                val merged = ((last[field] as? JsonPrimitive)?.content.orEmpty()) + ((obj[field] as? JsonPrimitive)?.content.orEmpty())
                into[into.lastIndex] = JsonObject(last + obj.filterValues { it !is kotlinx.serialization.json.JsonNull } + (field to JsonPrimitive(merged)))
            } else {
                into += obj
            }
        }
    }

    /** Başka sağlayıcıya geçerken Gemini/OpenRouter'a özgü alanları kaldırır (katı sağlayıcılar bilinmeyen alanı reddeder). */
    fun strip(m: ChatMessageDto): ChatMessageDto =
        if (m.reasoningDetails == null && m.toolCalls.none { it.extraContent != null }) m
        else m.copy(reasoningDetails = null, toolCalls = m.toolCalls.map { it.copy(extraContent = null) })

    fun toArray(list: List<JsonObject>): JsonArray? = if (list.isEmpty()) null else JsonArray(list.map { it as JsonElement })
}
