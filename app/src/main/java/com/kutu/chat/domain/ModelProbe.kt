package com.kutu.chat.domain

import com.kutu.chat.data.AppSettings
import com.kutu.chat.data.api.ApiException
import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.ChatRequest
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.StreamEvent
import com.kutu.chat.data.api.ThoughtSignatures
import com.kutu.chat.data.api.ToolCallDelta
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import com.kutu.chat.data.api.ToolDefinition
import com.kutu.chat.data.api.ToolFunctionDef
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Bir modelin Kutu'da işe yarayıp yaramadığını gerçek isteklerle sınar:
 * akışlı yanıt, iki adımlı araç çağrısı (çağrı + sonucun geri gönderilmesi; Gemini imza hatası gibi sorunları yakalar)
 * ve görsel girdi.
 */
class ModelProbe(private val api: NvidiaApi) {
    enum class Status { OK, FAIL, UNSUPPORTED }
    data class Check(val name: String, val status: Status, val detail: String, val ms: Long = 0)

    suspend fun run(settings: AppSettings, model: String, includeVision: Boolean = true): List<Check> {
        val out = ArrayList<Check>()
        out += timed("Akışlı yanıt") { stream(settings, model) }
        out += timed("Araç çağırma (2 adım)") { tools(settings, model) }
        if (includeVision) out += timed("Görsel girdi") { vision(settings, model) }
        return out
    }

    private suspend fun timed(name: String, block: suspend () -> Pair<Status, String>): Check {
        val t0 = System.currentTimeMillis()
        val (st, detail) = try {
            withTimeout(60_000) { block() }
        } catch (e: ApiException) {
            Status.FAIL to (e.message ?: "Hata ${e.code}").lineSequence().take(3).joinToString(" ")
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            Status.FAIL to "60 sn içinde yanıt gelmedi"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Status.FAIL to (e.message ?: e.javaClass.simpleName)
        }
        return Check(name, st, detail.take(300), System.currentTimeMillis() - t0)
    }

    private class Collected(val text: String, val calls: List<ToolCallDto>, val details: JsonArray?)

    private suspend fun collect(settings: AppSettings, request: ChatRequest): Collected {
        val text = StringBuilder()
        val ids = HashMap<Int, String>(); val names = HashMap<Int, StringBuilder>(); val args = HashMap<Int, StringBuilder>()
        val extras = HashMap<Int, JsonObject>()
        val details = ArrayList<JsonObject>()
        api.streamChat(settings, request).collect { ev ->
            if (ev !is StreamEvent.Chunk) return@collect
            text.append(ev.content)
            ev.reasoningDetails?.let { ThoughtSignatures.mergeDetails(details, it) }
            ev.toolCallDeltas.forEach { d: ToolCallDelta ->
                d.id?.takeIf { it.isNotBlank() }?.let { ids[d.index] = it }
                d.function?.name?.let { names.getOrPut(d.index) { StringBuilder() }.let { sb -> if (!sb.endsWith(it)) sb.append(it) } }
                d.function?.arguments?.let { args.getOrPut(d.index) { StringBuilder() }.append(it) }
                d.extraContent?.let { extras[d.index] = it }
            }
        }
        val calls = names.keys.sorted().map { i ->
            ToolCallDto(ids[i] ?: "probe_$i", function = ToolCallFunctionDto(names[i].toString(), args[i]?.toString().orEmpty().ifBlank { "{}" }), extraContent = extras[i])
        }
        return Collected(text.toString(), calls, ThoughtSignatures.toArray(details))
    }

    private suspend fun stream(settings: AppSettings, model: String): Pair<Status, String> {
        val r = collect(settings, ChatRequest(model, listOf(ChatMessageDto("user", "Yalnızca 'tamam' yaz.")), stream = true, maxTokens = 400))
        return if (r.text.isNotBlank()) Status.OK to "\"${r.text.trim().take(40)}\"" else Status.FAIL to "Boş yanıt"
    }

    private val timeTool = ToolDefinition(function = ToolFunctionDef(
        name = "get_city_time",
        description = "Returns the current local time in the given city.",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("city", buildJsonObject { put("type", "string") }) })
            put("required", JsonArray(listOf(JsonPrimitive("city"))))
        },
    ))

    private suspend fun tools(settings: AppSettings, model: String): Pair<Status, String> {
        val user = ChatMessageDto("user", "İstanbul'da saat kaç? get_city_time aracını kullan.")
        val first = try {
            collect(settings, ChatRequest(model, listOf(user), stream = true, maxTokens = 600, tools = listOf(timeTool), toolChoice = "auto"))
        } catch (e: ApiException) {
            if (e.code in setOf(400, 422) && ("tool" in e.message.orEmpty().lowercase() || "function" in e.message.orEmpty().lowercase())) {
                return Status.UNSUPPORTED to "Yerel araç çağırma yok; ajan uyumlu (metin) kipte çalışır"
            }
            throw e
        }
        val call = first.calls.firstOrNull { it.function.name.contains("get_city_time") }
            ?: return Status.UNSUPPORTED to "Model aracı çağırmadı (ajan uyumlu kipte çalışabilir)"
        // İkinci adım: sonucu geri gönder. Düşünce imzası gibi sağlayıcı ayrıntıları burada sınanır.
        val conv = listOf(
            user,
            ChatMessageDto("assistant", first.text, toolCalls = listOf(call.copy(function = call.function.copy(name = "get_city_time"))), reasoningDetails = first.details),
            ChatMessageDto("tool", "{\"city\":\"Istanbul\",\"time\":\"14:05\"}", toolCallId = call.id, name = "get_city_time"),
        )
        val second = collect(settings, ChatRequest(model, conv, stream = true, maxTokens = 600, tools = listOf(timeTool), toolChoice = "auto"))
        return if (second.text.isNotBlank() || second.calls.isNotEmpty()) Status.OK to "Araç sonucu işlendi: \"${second.text.trim().take(50)}\""
        else Status.FAIL to "Araç sonucundan sonra boş yanıt"
    }

    private suspend fun vision(settings: AppSettings, model: String): Pair<Status, String> {
        // 16x16 düz kırmızı PNG
        val red = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAAAFklEQVR42mP4z8BAEmIY1TCqYfhqAACQ+f8B8u7oVwAAAABJRU5ErkJggg=="
        val msg = ChatMessageDto("user", "Bu görselin rengi ne? Tek kelimeyle yanıtla.", images = listOf(red))
        val r = try {
            collect(settings, ChatRequest(model, listOf(msg), stream = true, maxTokens = 400))
        } catch (e: ApiException) {
            if (e.code in setOf(400, 404, 415, 422)) return Status.UNSUPPORTED to "Görsel girdi desteklenmiyor"
            throw e
        }
        val t = r.text.lowercase()
        return when {
            "kırmızı" in t || "kirmizi" in t || "red" in t -> Status.OK to "Görseli gördü (\"${r.text.trim().take(30)}\")"
            t.isBlank() -> Status.FAIL to "Boş yanıt"
            else -> Status.UNSUPPORTED to "Görseli tanımadı: \"${r.text.trim().take(40)}\""
        }
    }
}
