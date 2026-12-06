package com.kutu.chat.data.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ToolDefinition(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: String = "function",
    val function: ToolFunctionDef,
)

@Serializable
data class ToolFunctionDef(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ToolCallDto(
    val id: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: String = "function",
    val function: ToolCallFunctionDto,
    /** Google Gemini (OpenAI uyumlu uç): `{"google":{"thought_signature":"…"}}`; sonraki istekte aynen geri gönderilmeli. */
    @SerialName("extra_content") val extraContent: JsonObject? = null,
)

@Serializable
data class ToolCallFunctionDto(
    val name: String,
    val arguments: String,
)

@Serializable
data class ToolCallDelta(
    val index: Int = 0,
    val id: String? = null,
    val type: String? = null,
    val function: ToolCallFunctionDelta? = null,
    @SerialName("extra_content") val extraContent: JsonObject? = null,
)

@Serializable
data class ToolCallFunctionDelta(
    val name: String? = null,
    @Serializable(with = LenientArgumentsSerializer::class) val arguments: String? = null,
)

/**
 * `arguments` alanı OpenAI'da JSON **dizesi**dir; bazı sağlayıcılar (Ollama, bazı vLLM/NIM sürümleri)
 * doğrudan JSON nesnesi gönderir. Her iki biçimi de dizeye çevirir; aksi halde tüm akış parçası
 * çözümlenemeyip araç çağrısı sessizce kaybolurdu.
 */
object LenientArgumentsSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        kotlinx.serialization.descriptors.PrimitiveSerialDescriptor("LenientArguments", kotlinx.serialization.descriptors.PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String? {
        val input = decoder as? kotlinx.serialization.json.JsonDecoder ?: return decoder.decodeString()
        return when (val el = input.decodeJsonElement()) {
            is kotlinx.serialization.json.JsonNull -> null
            is kotlinx.serialization.json.JsonPrimitive -> el.content
            else -> el.toString()
        }
    }

    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeString("") else encoder.encodeString(value)
    }
}

/**
 * [images] doluysa OpenAI uyumlu çok kipli biçimde gönderilir:
 * `content: [{type:text,…},{type:image_url,image_url:{url:"data:image/jpeg;base64,…"}}]`.
 * [toolCalls] doluysa asistan araç çağrısı, [toolCallId] doluysa araç sonucu (`role = "tool"`) olarak gönderilir.
 */
@Serializable(with = ChatMessageSerializer::class)
data class ChatMessageDto(
    val role: String,
    val content: String,
    val images: List<String> = emptyList(),
    val toolCalls: List<ToolCallDto> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    /** OpenRouter: modelin akıl yürütme blokları (Gemini düşünce imzası dahil); araç adımında geri gönderilmeli. */
    val reasoningDetails: JsonArray? = null,
)

object ChatMessageSerializer : KSerializer<ChatMessageDto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("com.kutu.chat.ChatMessage")

    override fun serialize(encoder: Encoder, value: ChatMessageDto) {
        val json = encoder as JsonEncoder
        json.encodeJsonElement(
            buildJsonObject {
                put("role", value.role)
                if (value.toolCallId != null) {
                    put("tool_call_id", value.toolCallId)
                    if (!value.name.isNullOrBlank()) put("name", value.name)
                }
                if (value.images.isEmpty()) {
                    if (value.toolCalls.isEmpty() || value.content.isNotEmpty()) {
                        put("content", value.content)
                    } else {
                        put("content", kotlinx.serialization.json.JsonNull)
                    }
                } else {
                    put(
                        "content",
                        buildJsonArray {
                            add(buildJsonObject { put("type", "text"); put("text", value.content) })
                            value.images.forEach { url ->
                                add(
                                    buildJsonObject {
                                        put("type", "image_url")
                                        put("image_url", buildJsonObject { put("url", url) })
                                    },
                                )
                            }
                        },
                    )
                }
                if (value.toolCalls.isNotEmpty()) {
                    put(
                        "tool_calls",
                        buildJsonArray {
                            value.toolCalls.forEach { tc ->
                                add(
                                    buildJsonObject {
                                        put("id", tc.id)
                                        put("type", tc.type)
                                        tc.extraContent?.let { put("extra_content", it) }
                                        put(
                                            "function",
                                            buildJsonObject {
                                                put("name", tc.function.name)
                                                put("arguments", tc.function.arguments)
                                            },
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                value.reasoningDetails?.takeIf { it.isNotEmpty() }?.let { put("reasoning_details", it) }
            },
        )
    }

    override fun deserialize(decoder: Decoder): ChatMessageDto {
        val obj = (decoder as JsonDecoder).decodeJsonElement().jsonObject
        val role = obj["role"]?.jsonPrimitive?.content.orEmpty()
        val content = when (val c = obj["content"]) {
            is JsonArray -> c.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("\n")
            is JsonPrimitive -> if (c.isString) c.content else ""
            else -> ""
        }
        val toolCallId = (obj["tool_call_id"] as? JsonPrimitive)?.content
        val name = (obj["name"] as? JsonPrimitive)?.content
        return ChatMessageDto(role, content, toolCallId = toolCallId, name = name)
    }
}

@Serializable
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessageDto>,
    val stream: Boolean,
    val temperature: Float? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    /** Bazı sağlayıcılar (OpenAI'nin yeni modelleri) `max_tokens` yerine bunu ister. */
    @SerialName("max_completion_tokens") val maxCompletionTokens: Int? = null,
    val tools: List<ToolDefinition>? = null,
    @SerialName("tool_choice") val toolChoice: String? = null,
    /** Akışın son parçasında token kullanımını iste (OpenAI uyumlu; desteklemeyen sağlayıcıda kapatılır). */
    @SerialName("stream_options") val streamOptions: StreamOptions? = null,
)

@Serializable
data class StreamOptions(@SerialName("include_usage") val includeUsage: Boolean = true)

@Serializable
data class StreamChunk(val choices: List<StreamChoice> = emptyList(), val usage: Usage? = null)

/** OpenAI uyumlu sağlayıcıların (genelde son parçada) bildirdiği token kullanımı. */
@Serializable
data class Usage(
    @SerialName("prompt_tokens") val promptTokens: Long = 0,
    @SerialName("completion_tokens") val completionTokens: Long = 0,
    /** OpenAI/OpenRouter: önbellekten okunan giriş tokenı. */
    @SerialName("prompt_tokens_details") val promptDetails: PromptTokensDetails? = null,
    /** DeepSeek doğrudan API: önbellek isabeti. */
    @SerialName("prompt_cache_hit_tokens") val cacheHitTokens: Long = 0,
    /** OpenRouter: isteğin kredi (USD) maliyeti. */
    val cost: Double = 0.0,
) {
    val cachedTokens: Long get() = maxOf(promptDetails?.cachedTokens ?: 0, cacheHitTokens)
}

@Serializable
data class PromptTokensDetails(@SerialName("cached_tokens") val cachedTokens: Long = 0)

@Serializable
data class StreamChoice(
    val delta: Delta? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
data class Delta(
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    val reasoning: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCallDelta>? = null,
    @SerialName("reasoning_details") val reasoningDetails: JsonArray? = null,
)

@Serializable
data class CompletionResponse(val choices: List<CompletionChoice> = emptyList())

@Serializable
data class CompletionChoice(val message: CompletionMessage? = null)

@Serializable
data class CompletionMessage(val content: String? = null)

@Serializable
data class ModelsResponse(val data: List<ModelInfo> = emptyList())

@Serializable
data class ModelInfo(val id: String)

sealed interface StreamEvent {
    /** [finish]: sunucu bu parçada yanıtın bittiğini bildirdi (finish_reason). */
    data class Chunk(
        val content: String,
        val reasoning: String,
        val finish: Boolean = false,
        val toolCallDeltas: List<ToolCallDelta> = emptyList(),
        val finishReason: String? = null,
        /** Sağlayıcı token kullanımını bildirdiyse (genelde son parça) dolu; aksi halde null. */
        val usage: Usage? = null,
        val reasoningDetails: JsonArray? = null,
    ) : StreamEvent
    data object Done : StreamEvent
}

/**
 * [retriable]: geçici bir ağ/sunucu sorunu (bağlantı koptu, 502/503/504). Aynı istek yeniden denenebilir.
 * API'nin açık reddi (401, 404, 400…) ya da zaman aşımı yeniden denenmez.
 */
class ApiException(message: String, val code: Int = 0, val retriable: Boolean = false) : Exception(message)
