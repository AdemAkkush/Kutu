package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val apiKey: String = "",
    val enabled: Boolean = true,
)

data class McpRemoteTool(
    val serverId: String,
    val serverName: String,
    val serverUrl: String,
    val serverApiKey: String,
    val toolName: String,
    val qualifiedName: String,
    val description: String,
    val inputSchema: JsonObject,
)

/**
 * Standart Model Context Protocol (MCP) Streamable HTTP / JSON-RPC 2.0 istemcisi.
 * Ayarlar'dan eklenen harici MCP sunucularının (örn. Context7 doküman sunucusu, veritabanı,
 * Figma, Sentry veya özel kurumsal araçlar) araçlarını keşfeder ve kodlama ajanına bağlar.
 */
class McpClient(
    private val http: OkHttpClient = defaultClient(),
) {
    private val reqId = AtomicInteger(1)

    /** Sunucuda `initialize` + `tools/list` çağırarak kullanılabilir araçları keşfeder. */
    suspend fun listTools(server: McpServerConfig): List<McpRemoteTool> = withContext(Dispatchers.IO) {
        val url = server.url.trim()
        require(url.startsWith("http://") || url.startsWith("https://")) {
            "Geçerli bir HTTP/HTTPS MCP adresi girin."
        }

        // 1. MCP initialize (oturum kimliği dönerse sakla)
        val initParams = buildJsonObject {
            put("protocolVersion", "2024-11-05")
            put("capabilities", buildJsonObject {})
            put(
                "clientInfo",
                buildJsonObject {
                    put("name", "Kutu-Android-Agent")
                    put("version", "1.0.0")
                },
            )
        }
        val (_, sessionId) = runCatching {
            rpc(url, server.apiKey, sessionId = null, method = "initialize", params = initParams)
        }.getOrDefault(Pair(JsonObject(emptyMap()), null))

        // 2. tools/list
        val (result, _) = rpc(url, server.apiKey, sessionId = sessionId, method = "tools/list", params = buildJsonObject {})
        val arr = result["tools"]?.jsonArray ?: JsonArray(emptyList())
        val serverSlug = slug(server.name.ifBlank { server.id })
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val toolName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (toolName.isBlank()) return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = (obj["inputSchema"] as? JsonObject)
                ?: (obj["input_schema"] as? JsonObject)
                ?: buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                }
            McpRemoteTool(
                serverId = server.id,
                serverName = server.name.ifBlank { server.id },
                serverUrl = url,
                serverApiKey = server.apiKey,
                toolName = toolName,
                qualifiedName = "mcp__${serverSlug}__${slug(toolName)}",
                description = "[MCP: ${server.name}] ${desc.ifBlank { toolName }}",
                inputSchema = ensureObjectSchema(schema),
            )
        }
    }

    /** Harici MCP sunucusundaki bir aracı JSON-RPC `tools/call` ile çalıştırır. */
    suspend fun callTool(
        tool: McpRemoteTool,
        arguments: JsonObject,
    ): String = withContext(Dispatchers.IO) {
        val initParams = buildJsonObject {
            put("protocolVersion", "2024-11-05")
            put("capabilities", buildJsonObject {})
            put("clientInfo", buildJsonObject { put("name", "Kutu-Android-Agent"); put("version", "1.0.0") })
        }
        val (_, sessionId) = runCatching {
            rpc(tool.serverUrl, tool.serverApiKey, null, "initialize", initParams)
        }.getOrDefault(Pair(JsonObject(emptyMap()), null))

        val params = buildJsonObject {
            put("name", tool.toolName)
            put("arguments", arguments)
        }
        val (result, _) = rpc(tool.serverUrl, tool.serverApiKey, sessionId, "tools/call", params)
        val isError = result["isError"]?.jsonPrimitive?.contentOrNull == "true"
        val contentArr = result["content"] as? JsonArray
        val formatted = if (contentArr != null) {
            contentArr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull item.toString()
                obj["text"]?.jsonPrimitive?.contentOrNull
                    ?: obj["data"]?.jsonPrimitive?.contentOrNull
                    ?: obj.toString()
            }.joinToString("\n")
        } else {
            result.toString()
        }
        if (isError) "MCP Hata (${tool.serverName}/${tool.toolName}): $formatted"
        else formatted.ifBlank { "OK" }
    }

    private fun rpc(
        url: String,
        apiKey: String,
        sessionId: String?,
        method: String,
        params: JsonObject,
    ): Pair<JsonObject, String?> {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", reqId.getAndIncrement())
            put("method", method)
            put("params", params)
        }
        val body = NvidiaApi.JSON.encodeToString(JsonObject.serializer(), payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .header("User-Agent", "Kutu-Android-Agent")
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", if (apiKey.startsWith("Bearer ", ignoreCase = true)) apiKey else "Bearer $apiKey")
        }
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.header("Mcp-Session-Id", sessionId)
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val newSession = resp.header("Mcp-Session-Id") ?: sessionId
            if (!resp.isSuccessful) {
                error("MCP HTTP ${resp.code}: ${raw.take(240)}")
            }
            val parsed = parseRpcResponse(raw)
            parsed["error"]?.let { err ->
                val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: err.toString()
                error("MCP RPC hatası ($method): $msg")
            }
            val result = parsed["result"] as? JsonObject ?: JsonObject(emptyMap())
            return Pair(result, newSession)
        }
    }

    companion object {
        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()

        fun slug(s: String): String = s.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .ifBlank { "srv" }

        /** Düz JSON veya SSE (`data: {...}`) formatındaki MCP yanıtını ayrıştırır. */
        fun parseRpcResponse(raw: String): JsonObject {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) {
                return runCatching { NvidiaApi.JSON.parseToJsonElement(trimmed).jsonObject }
                    .getOrElse { JsonObject(emptyMap()) }
            }
            // SSE akışından son JSON-RPC payload'ını çıkar
            var lastObj: JsonObject? = null
            for (line in trimmed.lines()) {
                if (line.startsWith("data:")) {
                    val data = line.removePrefix("data:").trim()
                    if (data.startsWith("{")) {
                        runCatching { NvidiaApi.JSON.parseToJsonElement(data).jsonObject }.getOrNull()?.let { obj ->
                            if ("result" in obj || "error" in obj) lastObj = obj
                        }
                    }
                }
            }
            return lastObj ?: JsonObject(emptyMap())
        }

        private fun ensureObjectSchema(schema: JsonObject): JsonObject {
            if (schema["type"]?.jsonPrimitive?.contentOrNull == "object") return schema
            return buildJsonObject {
                put("type", "object")
                for ((k, v) in schema) {
                    if (k != "type") put(k, v)
                }
                if ("properties" !in schema) put("properties", buildJsonObject {})
            }
        }

        fun parseConfigs(json: String): List<McpServerConfig> {
            if (json.isBlank()) return emptyList()
            return runCatching { NvidiaApi.JSON.decodeFromString<List<McpServerConfig>>(json) }.getOrDefault(emptyList())
        }

        fun encodeConfigs(list: List<McpServerConfig>): String =
            if (list.isEmpty()) "" else NvidiaApi.JSON.encodeToString(list)

        /** Hazır popüler MCP sunucusu şablonları. */
        val PRESETS = listOf(
            McpServerConfig(
                id = "context7",
                name = "Context7 Dokümanlar",
                url = "https://mcp.context7.com/mcp",
                apiKey = "",
                enabled = true,
            ),
        )
    }
}
