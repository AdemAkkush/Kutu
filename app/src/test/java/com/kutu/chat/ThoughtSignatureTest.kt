package com.kutu.chat

import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.ChatRequest
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.StreamEvent
import com.kutu.chat.data.api.ThoughtSignatures
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ThoughtSignatureTest {
    @Test fun geminiSignatureIsReadFromStreamAndSentBack() {
        // Google'ın OpenAI uyumlu ucundan gelen gerçek biçim
        val line = """data: {"choices":[{"delta":{"role":"assistant","tool_calls":[{"extra_content":{"google":{"thought_signature":"SIG123"}},"function":{"arguments":"{\"pattern\":\"*.kt\"}","name":"find_files"},"id":"call_1","type":"function","index":0}]},"index":0}]}"""
        val ev = NvidiaApi.parseSseLine(line) as StreamEvent.Chunk
        val delta = ev.toolCallDeltas.single()
        assertEquals("SIG123", ThoughtSignatures.signatureOf(delta.extraContent))

        val msg = ChatMessageDto("assistant", "", toolCalls = listOf(ToolCallDto("call_1", function = ToolCallFunctionDto("find_files", "{}"), extraContent = delta.extraContent)))
        val body = NvidiaApi.JSON.encodeToString(ChatRequest.serializer(), ChatRequest("gemini-3-pro", listOf(msg), stream = true))
        val sent = NvidiaApi.JSON.parseToJsonElement(body).jsonObject["messages"]!!.jsonArray[0].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("SIG123", sent["extra_content"]!!.jsonObject["google"]!!.jsonObject["thought_signature"]!!.jsonPrimitive.content)
    }

    @Test fun missingSignatureGetsPlaceholderOnlyOnFirstCall() {
        val calls = listOf(
            ToolCallDto("a", function = ToolCallFunctionDto("read_file", "{}")),
            ToolCallDto("b", function = ToolCallFunctionDto("read_file", "{}")),
        )
        val req = ChatRequest("gemini-3-pro", listOf(ChatMessageDto("user", "x"), ChatMessageDto("assistant", "", toolCalls = calls)), stream = true)
        val fixed = ThoughtSignatures.ensureForGemini(req).messages[1].toolCalls
        assertEquals(ThoughtSignatures.SKIP_VALIDATOR, ThoughtSignatures.signatureOf(fixed[0].extraContent))
        assertNull(fixed[1].extraContent)
        // Gerçek imza varsa dokunulmaz.
        val real = ThoughtSignatures.ensureForGemini(req.copy(messages = listOf(ChatMessageDto("assistant", "", toolCalls = listOf(calls[0].copy(extraContent = fixed[0].extraContent!!))))))
        assertEquals(ThoughtSignatures.SKIP_VALIDATOR, ThoughtSignatures.signatureOf(real.messages[0].toolCalls[0].extraContent))
        // Araç çağrısı yoksa istek aynen kalır.
        val plain = ChatRequest("m", listOf(ChatMessageDto("user", "x")), stream = true)
        assertEquals(plain, ThoughtSignatures.ensureForGemini(plain))
    }

    @Test fun openRouterReasoningDetailsAreMergedAndSentBack() {
        val l1 = """data: {"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.text","text":"Dosya","index":0,"format":"google-gemini-v1"}]}}]}"""
        val l2 = """data: {"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.text","text":"ları arıyorum","index":0}]}}]}"""
        val l3 = """data: {"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.encrypted","data":"ENC","id":"tool_x","index":0,"format":"google-gemini-v1"}],"tool_calls":[{"index":0,"id":"tool_x","type":"function","function":{"name":"find_files","arguments":"{}"}}]}}]}"""
        val acc = ArrayList<JsonObject>()
        for (l in listOf(l1, l2, l3)) {
            val ev = NvidiaApi.parseSseLine(l) as StreamEvent.Chunk
            ThoughtSignatures.mergeDetails(acc, ev.reasoningDetails!!)
        }
        assertEquals(2, acc.size)
        assertEquals("Dosyaları arıyorum", acc[0]["text"]!!.jsonPrimitive.content)
        assertEquals("google-gemini-v1", acc[0]["format"]!!.jsonPrimitive.content)
        assertEquals("ENC", acc[1]["data"]!!.jsonPrimitive.content)

        val msg = ChatMessageDto("assistant", "", toolCalls = listOf(ToolCallDto("tool_x", function = ToolCallFunctionDto("find_files", "{}"))), reasoningDetails = ThoughtSignatures.toArray(acc))
        val body = NvidiaApi.JSON.parseToJsonElement(NvidiaApi.JSON.encodeToString(ChatRequest.serializer(), ChatRequest("google/gemini-3-pro", listOf(msg), stream = true)))
        val details = body.jsonObject["messages"]!!.jsonArray[0].jsonObject["reasoning_details"] as JsonArray
        assertEquals(2, details.size)
        // Düz mesajlarda alan hiç yazılmaz.
        val plain = NvidiaApi.JSON.parseToJsonElement(NvidiaApi.JSON.encodeToString(ChatRequest.serializer(), ChatRequest("m", listOf(ChatMessageDto("user", "x")), stream = true)))
        assertNull(plain.jsonObject["messages"]!!.jsonArray[0].jsonObject["reasoning_details"])
        assertNotNull(details[1].jsonObject["data"])
    }
}

class ProvidersFreeTierTest {
    @Test fun cloudflareUrlUsesAccountIdAndNeedsIt() {
        val s = com.kutu.chat.data.AppSettings(providerKeys = mapOf("cloudflare" to "tok"))
        org.junit.Assert.assertFalse("cloudflare" in s.configuredProviders)
        val withId = s.copy(cloudflareAccountId = "abc123")
        org.junit.Assert.assertTrue("cloudflare" in withId.configuredProviders)
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc123/ai/v1", withId.forProvider("cloudflare").baseUrl)
    }

    @Test fun newProvidersParseAsModelRefs() {
        val r = com.kutu.chat.domain.ModelRef.parse("cloudflare:@cf/openai/gpt-oss-120b")
        assertEquals("cloudflare", r.provider); assertEquals("@cf/openai/gpt-oss-120b", r.model)
        assertEquals("zai", com.kutu.chat.domain.ModelRef.parse("zai:glm-4.7-flash").provider)
        org.junit.Assert.assertTrue(com.kutu.chat.domain.Providers.presets.filter { it.free }.size >= 9)
    }
}
