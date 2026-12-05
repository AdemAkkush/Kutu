package com.kutu.chat

import com.kutu.chat.domain.agent.ShellRunner
import com.kutu.chat.domain.agent.TermuxPresets
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxPresetsTest {
    @Test fun scriptsAreValidShellAndPassSafetyFilter() {
        val sh = File("/bin/sh").takeIf { it.exists() }
        for (p in TermuxPresets.ALL) {
            assertNull("${p.id} güvenlik filtresine takılmamalı", ShellRunner.checkDangerous(p.script))
            assertTrue("${p.id} tamam işareti", p.script.trimEnd().endsWith("echo \"${TermuxPresets.DONE_MARK}\""))
            assertFalse("${p.id} Kotlin şablon artığı içermemeli", p.script.contains("\${"))
            if (sh != null) {
                val f = File.createTempFile("preset", ".sh").apply { writeText(p.script); deleteOnExit() }
                val proc = ProcessBuilder(sh.path, "-n", f.path).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("${p.id} sözdizimi: $out", 0, proc.waitFor())
            }
        }
    }

    @Test fun progressIsParsedFromLogs() {
        assertNull(TermuxPresets.progress("Reading package lists..."))
        val p = TermuxPresets.progress("x\n##KUTU 1/5 Paketler\nGet:1 ...\n##KUTU 3/5 Android araçları indiriliyor\n%50")!!
        assertEquals(3, p.step); assertEquals(5, p.total); assertEquals("Android araçları indiriliyor", p.label); assertFalse(p.done)
        val d = TermuxPresets.progress("##KUTU 2/2 Node\nv20\n${TermuxPresets.DONE_MARK}\n")!!
        assertTrue(d.done)
    }

    @Test fun installedDetectionUsesHealthTools() {
        val a = TermuxPresets.ANDROID
        assertFalse(a.isInstalled(setOf("java", "gradle")))
        assertEquals(listOf("aapt2", "sdkmanager"), a.missing(setOf("java", "gradle")))
        assertTrue(TermuxPresets.NODE.isInstalled(setOf("node", "npm", "git", "python")))
    }
}
