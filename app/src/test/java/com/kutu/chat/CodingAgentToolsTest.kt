package com.kutu.chat

import com.kutu.chat.data.workspace.CheckpointStore
import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceBackend
import com.kutu.chat.data.workspace.WorkspaceSecurityException
import com.kutu.chat.domain.agent.AgentToolExecutor
import com.kutu.chat.domain.agent.AgentTools
import com.kutu.chat.domain.agent.DiffUtil
import com.kutu.chat.domain.agent.PromptToolProtocol
import com.kutu.chat.domain.agent.ShellRunner
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodingAgentToolsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun diffUtilHandlesCreateEditDeleteAndIdentical() {
        val create = DiffUtil.unified("hello.kt", null, "fun main() {\n    println(\"hi\")\n}")
        assertEquals(3, create.added)
        assertEquals(0, create.removed)
        assertTrue(create.unified.contains("+fun main() {"))

        val edit = DiffUtil.unified("hello.kt", "a\nb\nc\nd", "a\nB\nc\nd\ne")
        assertEquals(2, edit.added)
        assertEquals(1, edit.removed)
        assertTrue(edit.unified.contains("-b"))
        assertTrue(edit.unified.contains("+B"))
        assertTrue(edit.unified.contains("+e"))

        val del = DiffUtil.unified("hello.kt", "line1\nline2", null)
        assertEquals(0, del.added)
        assertEquals(2, del.removed)
        assertTrue(del.unified.contains("-line1"))

        val same = DiffUtil.unified("hello.kt", "same", "same")
        assertEquals("", same.unified)
        assertEquals(0, same.added)
    }

    @Test fun pathNormalizationBlocksTraversalAndAbsolutePaths() {
        assertEquals("src/Main.kt", WorkspaceBackend.normalizeRelative("./src/Main.kt"))
        assertEquals("src/Main.kt", WorkspaceBackend.normalizeRelative("src/sub/../Main.kt"))
        assertEquals("", WorkspaceBackend.normalizeRelative("."))

        for (bad in listOf("../secret.txt", "a/../../secret.txt", "/etc/passwd", "foo\u0000bar")) {
            try {
                WorkspaceBackend.normalizeRelative(bad)
                fail("Should have rejected: $bad")
            } catch (_: WorkspaceSecurityException) {
                // expected
            }
        }
    }

    @Test fun fileWorkspaceBackendGuardsSymlinksAndBinaryFiles() = runTest {
        val root = temp.newFolder("proj")
        val outside = temp.newFile("outside.txt").apply { writeText("secret") }
        val link = File(root, "escape.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        val backend = FileWorkspaceBackend(root)
        try {
            backend.readFile("escape.txt")
            fail("Symlink escape should be blocked")
        } catch (_: WorkspaceSecurityException) {
            // expected
        }

        // Binary file rejection
        backend.writeBytes("img.bin", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01))
        try {
            backend.readFile("img.bin")
            fail("Binary file should be rejected")
        } catch (e: Exception) {
            assertTrue(e.message.orEmpty().contains("binary", ignoreCase = true))
        }
    }

    @Test fun executorReadEditSearchFindAndUndoCheckpoints() = runTest {
        val root = temp.newFolder("workspace")
        val cpDir = temp.newFolder("checkpoints")
        val backend = FileWorkspaceBackend(root)
        val checkpoints = CheckpointStore(cpDir)
        val exec = AgentToolExecutor(backend, checkpoints, chatId = 42L)

        // Write file
        val wPrep = exec.prepare("c1", AgentTools.WRITE_FILE, """{"path":"src/App.kt","content":"fun greet() = \"old\"\nfun bye() = \"bye\"\n"}""")
        assertTrue(wPrep.mutating)
        assertEquals(3, wPrep.addedLines)
        val wRes = exec.execute(wPrep)
        assertTrue(wRes.ok)
        assertTrue(wRes.checkpointId.isNotBlank())
        assertTrue(backend.exists("src/App.kt"))

        // Read file with line numbers
        val rPrep = exec.prepare("c2", AgentTools.READ_FILE, """{"path":"src/App.kt","start_line":1,"end_line":1}""")
        assertFalse(rPrep.mutating)
        val rRes = exec.execute(rPrep)
        assertTrue(rRes.ok)
        assertTrue(rRes.modelOutput.contains("1 | fun greet()"))

        // Tek çağrıda birden çok dosya (ve satır aralığı) okuma
        backend.writeFile("src/B.kt", "val b = 1\nval c = 2\n")
        val mPrep = exec.prepare("c2b", AgentTools.READ_FILE, """{"paths":["src/App.kt","src/B.kt:2-2","yok.kt"]}""")
        assertFalse(mPrep.mutating)
        val mRes = exec.execute(mPrep)
        assertTrue(mRes.ok)
        assertTrue(mRes.modelOutput.contains("# src/App.kt"))
        assertTrue(mRes.modelOutput.contains("2 | val c = 2"))
        assertFalse(mRes.modelOutput.contains("val b = 1"))
        assertTrue(mRes.modelOutput.contains("yok.kt"))

        // Edit file
        val ePrep = exec.prepare("c3", AgentTools.EDIT_FILE, """{"path":"src/App.kt","old_text":"\"old\"","new_text":"\"new\""}""")
        assertEquals(1, ePrep.addedLines)
        assertEquals(1, ePrep.removedLines)
        assertTrue(ePrep.diff.contains("-\"old\"") || ePrep.diff.contains("\"old\""))
        val eRes = exec.execute(ePrep)
        assertTrue(eRes.ok)
        assertTrue(backend.readFile("src/App.kt").contains("\"new\""))

        // Search files
        val sPrep = exec.prepare("c4", AgentTools.SEARCH_FILES, """{"query":"greet","glob":"*.kt"}""")
        val sRes = exec.execute(sPrep)
        assertTrue(sRes.ok)
        assertTrue(sRes.modelOutput.contains("src/App.kt:1:"))

        // Find files
        val fPrep = exec.prepare("c5", AgentTools.FIND_FILES, """{"pattern":"*.kt"}""")
        val fRes = exec.execute(fPrep)
        assertTrue(fRes.ok)
        assertTrue(fRes.modelOutput.contains("src/App.kt"))

        // Undo edit -> restores "old"
        checkpoints.undo(42L, eRes.checkpointId, backend)
        assertTrue(backend.readFile("src/App.kt").contains("\"old\""))

        // Undo initial write -> deletes file
        checkpoints.undo(42L, wRes.checkpointId, backend)
        assertFalse(backend.exists("src/App.kt"))
    }

    @Test fun shellRunnerExecutesInWorkingDirAndBlocksDangerousCommands() = runTest {
        val dir = temp.newFolder("shell_proj")
        File(dir, "sample.txt").writeText("merhaba kutu\n")

        val ok = ShellRunner.run("cat sample.txt", dir)
        assertEquals(0, ok.exitCode)
        assertEquals("merhaba kutu", ok.output)

        val blocked = ShellRunner.run("rm -rf /", dir)
        assertEquals(-1, blocked.exitCode)
        assertNotNull(ShellRunner.checkDangerous("rm -rf /"))
    }

    @Test fun promptToolProtocolParsesTagsAndCleansVisibleText() {
        val raw = """
            Önce dosyayı okuyayım.
            <tool_call>{"name":"read_file","arguments":{"path":"src/Main.kt","start_line":1}}</tool_call>
        """.trimIndent()
        val parsed = PromptToolProtocol.parse(raw, stepIndex = 1)
        assertEquals(1, parsed.calls.size)
        assertEquals("read_file", parsed.calls[0].function.name)
        assertTrue(parsed.calls[0].function.arguments.contains("src/Main.kt"))
        assertEquals("Önce dosyayı okuyayım.", parsed.cleanedText)
    }

    @Test fun serializedToolDefinitionsAlwaysIncludeTypeFunction() {
        val defs = AgentTools.definitions(includeShell = true, includeGitHub = true)
        val req = com.kutu.chat.data.api.ChatRequest(
            model = "nvidia/nemotron-3.5-super-vl-120b-a12b",
            messages = listOf(com.kutu.chat.data.api.ChatMessageDto("user", "test")),
            stream = true,
            tools = defs,
            toolChoice = "auto",
        )
        val encoded = kotlinx.serialization.json.Json.encodeToString(
            com.kutu.chat.data.api.ChatRequest.serializer(),
            req,
        )
        val json = com.kutu.chat.data.api.NvidiaApi.JSON.encodeToString(
            com.kutu.chat.data.api.ChatRequest.serializer(),
            req,
        )
        for (raw in listOf(encoded, json)) {
            val root = com.kutu.chat.data.api.NvidiaApi.JSON.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
            val tools = root["tools"] as kotlinx.serialization.json.JsonArray
            assertEquals(defs.size, tools.size)
            tools.forEach { el ->
                val obj = el as kotlinx.serialization.json.JsonObject
                assertEquals(
                    "\"function\"",
                    obj["type"]?.toString(),
                )
            }
        }
    }
}
