package com.kutu.chat

import com.kutu.chat.data.api.ChatMessageDto
import com.kutu.chat.data.api.NvidiaApi
import com.kutu.chat.data.api.ToolCallDto
import com.kutu.chat.data.api.ToolCallFunctionDto
import com.kutu.chat.domain.agent.AgentContextManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentContextManagerTest {

    private fun call(id: String, name: String, args: String) =
        ToolCallDto(id = id, function = ToolCallFunctionDto(name = name, arguments = args))

    /** sistem + kullanıcı isteği, ardından [steps] adet (asistan araç çağrısı + büyük araç yanıtı). */
    private fun conversation(steps: Int, outputChars: Int = 20_000, fileChars: Int = 8_000): MutableList<ChatMessageDto> {
        val c = mutableListOf(
            ChatMessageDto("system", "sistem talimatı ".repeat(200)),
            ChatMessageDto("user", "Projeye karanlık mod ekle"),
        )
        repeat(steps) { i ->
            val content = "x".repeat(fileChars)
            c += ChatMessageDto("assistant", "", toolCalls = listOf(call("c$i", "write_file", """{"path":"f$i.kt","content":"$content"}""")))
            c += ChatMessageDto("tool", "çıktı $i " + "y".repeat(outputChars), toolCallId = "c$i")
        }
        return c
    }

    @Test fun keepsRequestWithinBudgetAndProtectsPrefix() {
        val c = conversation(30)
        val r = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 32_000, toolDefsChars = 24_000)
        assertTrue("önce bütçe aşılmış olmalı: ${r.tokensBefore}", r.tokensBefore > 200_000)
        assertTrue("bütçe aşıldı: ${r.tokensAfter}", r.tokensAfter <= 32_000 + 8_000)
        assertEquals("system", c[0].role)
        assertEquals("Projeye karanlık mod ekle", c[1].content)
    }

    @Test fun recentStepsStayIntactAndOldOutputsShrink() {
        val c = conversation(10, outputChars = 6_000, fileChars = 2_000)
        AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 1_000_000)
        val tools = c.filter { it.role == "tool" }
        assertTrue(tools.takeLast(4).all { it.content.length > 6_000 })
        assertTrue(tools.first().content.length < 2_000)
        // Eski write_file argümanları kısaltılır ama geçerli JSON kalır.
        val oldArgs = c.first { it.role == "assistant" }.toolCalls.single().function.arguments
        assertTrue(oldArgs.length < 1_000)
        val obj = NvidiaApi.JSON.parseToJsonElement(oldArgs)
        assertTrue(obj.toString().contains("f0.kt"))
    }

    @Test fun droppedStepsRemoveCallsTogetherWithTheirResults() {
        val c = conversation(40)
        val r = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 8_000)
        assertTrue(r.droppedSteps > 0)
        val callIds = c.flatMap { m -> m.toolCalls.map { it.id } }.toSet()
        val resultIds = c.filter { it.role == "tool" }.map { it.toolCallId }.toSet()
        assertEquals("her araç yanıtının çağrısı konuşmada olmalı", callIds, resultIds)
        // Düşürülen adımlar tek bir notta birleşir.
        val notes = c.filter { it.role == "user" && it.content.startsWith("[Bağlam bütçesi") }
        assertEquals(1, notes.size)
        assertTrue(notes.single().content.contains("${r.droppedSteps} adım"))
        // Son 2 adım asla düşürülmez.
        assertTrue(c.count { it.role == "assistant" } >= 2)
    }

    @Test fun smallConversationIsUntouched() {
        val c = conversation(2, outputChars = 100, fileChars = 100)
        val copy = c.toList()
        val r = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 32_000)
        assertEquals(copy, c)
        assertEquals(0, r.droppedSteps)
    }

    @Test fun usageOnlyStreamChunkIsParsed() {
        val ev = NvidiaApi.parseSseLine("""data: {"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":34}}""")
        val chunk = ev as com.kutu.chat.data.api.StreamEvent.Chunk
        assertEquals(1200L, chunk.usage!!.promptTokens)
        assertEquals(34L, chunk.usage!!.completionTokens)
    }
}
