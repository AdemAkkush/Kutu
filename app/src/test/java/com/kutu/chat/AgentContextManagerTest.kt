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

    @Test fun underBudgetConversationIsNeverMutatedSoProviderCacheHits() {
        val c = conversation(10, outputChars = 6_000, fileChars = 2_000)
        val copy = c.toList()
        val r = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 1_000_000)
        assertEquals(copy, c)
        assertEquals(false, r.compacted)
    }

    @Test fun overBudgetCompactsOnceToHalfThenStaysStable() {
        val c = conversation(12, outputChars = 6_000, fileChars = 2_000)
        val r = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 16_000)
        assertTrue(r.compacted)
        assertTrue("hedef ~%50: ${r.tokensAfter}", r.tokensAfter <= 8_000)
        // Son adımın çıktısı tam kalır, eskiler kısalır.
        val tools = c.filter { it.role == "tool" }
        assertTrue(tools.last().content.length > 6_000)
        assertTrue(tools.first().content.length < 2_000)
        // Eski write_file argümanları kısaltılır ama geçerli JSON kalır.
        c.filter { it.role == "assistant" }.dropLast(3).forEach { m ->
            val args = m.toolCalls.single().function.arguments
            assertTrue(args.length < 1_000)
            NvidiaApi.JSON.parseToJsonElement(args)
        }
        // Sonraki adımlarda bütçe aşılmadıkça önek aynı kalır (önbellek isabeti).
        val snapshot = c.toList()
        c += ChatMessageDto("assistant", "", toolCalls = listOf(call("n1", "read_file", """{"path":"a.kt"}""")))
        c += ChatMessageDto("tool", "kısa", toolCallId = "n1")
        val r2 = AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 16_000)
        assertEquals(false, r2.compacted)
        assertEquals(snapshot, c.take(snapshot.size))
    }

    @Test fun oldScreenshotsAreRemovedOnCompaction() {
        val c = conversation(6, outputChars = 8_000, fileChars = 100)
        c.add(4, ChatMessageDto("user", "eski ekran", images = listOf("data:image/png;base64,AAAA")))
        c += ChatMessageDto("user", "yeni ekran", images = listOf("data:image/png;base64,BBBB"))
        AgentContextManager.fit(c, protectedPrefix = 2, budgetTokens = 6_000)
        assertEquals(1, c.count { it.images.isNotEmpty() })
        assertEquals("yeni ekran", c.last { it.images.isNotEmpty() }.content)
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

    @Test fun usageWithCacheAndCostIsParsed() {
        val ev = NvidiaApi.parseSseLine(
            """data: {"choices":[],"usage":{"prompt_tokens":10000,"completion_tokens":50,"prompt_tokens_details":{"cached_tokens":8000},"cost":0.0012}}""",
        ) as com.kutu.chat.data.api.StreamEvent.Chunk
        assertEquals(8000L, ev.usage!!.cachedTokens)
        assertEquals(0.0012, ev.usage!!.cost, 1e-9)
        val ds = NvidiaApi.parseSseLine(
            """data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":900,"completion_tokens":5,"prompt_cache_hit_tokens":640}}""",
        ) as com.kutu.chat.data.api.StreamEvent.Chunk
        assertEquals(640L, ds.usage!!.cachedTokens)
        val meter = com.kutu.chat.domain.agent.TokenMeter()
        meter.add(ev.usage, 1, 1)
        meter.add(null, 300, 20)
        assertEquals(10_300L, meter.prompt)
        assertEquals(8_000L, meter.cached)
    }

    @Test fun lazyToolGroupsKeepCoreSmall() {
        val all = com.kutu.chat.domain.agent.AgentTools.definitions(includeShell = true, includeGitHub = true, includeTermux = true, includeAdb = true)
        val core = all.filter { com.kutu.chat.domain.agent.AgentTools.groupOf(it.function.name) == null }
        val names = core.map { it.function.name }
        assertTrue(names.containsAll(listOf("read_file", "edit_file", "write_file", "search_files", "termux_run", "run_subagent")))
        assertTrue(names.none { it.startsWith("github_") || it.startsWith("adb_") })
        fun chars(d: List<com.kutu.chat.data.api.ToolDefinition>) = NvidiaApi.JSON.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(com.kutu.chat.data.api.ToolDefinition.serializer()), d,
        ).length
        val groups = all.mapNotNull { com.kutu.chat.domain.agent.AgentTools.groupOf(it.function.name) }.distinct()
        val lazy = chars(core + com.kutu.chat.domain.agent.AgentTools.loadToolsDefinition(groups))
        assertTrue("temel set tümünün yarısından küçük olmalı: $lazy / ${chars(all)}", lazy * 2 < chars(all))
    }

    @Test fun usageOnlyStreamChunkIsParsed() {
        val ev = NvidiaApi.parseSseLine("""data: {"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":34}}""")
        val chunk = ev as com.kutu.chat.data.api.StreamEvent.Chunk
        assertEquals(1200L, chunk.usage!!.promptTokens)
        assertEquals(34L, chunk.usage!!.completionTokens)
    }
}
