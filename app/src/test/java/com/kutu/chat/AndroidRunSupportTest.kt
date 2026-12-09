package com.kutu.chat

import com.kutu.chat.domain.agent.AndroidRunSupport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidRunSupportTest {
    @Test fun detectsApplicationIdFromKtsGroovyAndManifest() = runBlocking {
        val kts = mapOf("app/build.gradle.kts" to "android {\n  namespace = \"com.ornek.ns\"\n  defaultConfig {\n    applicationId = \"com.ornek.uygulama\"\n  }\n}")
        assertEquals("com.ornek.uygulama", AndroidRunSupport.detectPackage { kts[it] })
        val groovy = mapOf("app/build.gradle" to "defaultConfig {\n applicationId 'com.eski.app'\n}")
        assertEquals("com.eski.app", AndroidRunSupport.detectPackage { groovy[it] })
        val nsOnly = mapOf("app/build.gradle.kts" to "android { namespace = \"com.sadece.ns\" }")
        assertEquals("com.sadece.ns", AndroidRunSupport.detectPackage { nsOnly[it] })
        val manifest = mapOf("app/src/main/AndroidManifest.xml" to "<manifest xmlns:android=\"x\" package=\"com.manifest.pkg\">")
        assertEquals("com.manifest.pkg", AndroidRunSupport.detectPackage { manifest[it] })
        assertEquals("", AndroidRunSupport.detectPackage { null })
    }

    @Test fun buildDigestPutsErrorsFirst() {
        val out = (1..200).joinToString("\n") { "> Task :app:step$it" } +
            "\ne: file:///p/app/src/main/java/Main.kt:12:5 Unresolved reference 'foo'.\n> Task :app:compileDebugKotlin FAILED\n\nFAILURE: Build failed with an exception.\n* What went wrong:\nExecution failed for task ':app:compileDebugKotlin'.\nBUILD FAILED in 40s"
        val d = AndroidRunSupport.buildFailureDigest(out)
        assertTrue(d, d.startsWith("Hatalar:\ne: file:///p/app/src/main/java/Main.kt:12:5 Unresolved reference 'foo'."))
        assertTrue(d.contains("BUILD FAILED in 40s"))
        assertTrue(d.length < 6000)
    }

    @Test fun crashTraceOnlyForThisPackage() {
        val log = """
            12-09 10:00:00.000  1234  1234 E AndroidRuntime: FATAL EXCEPTION: main
            12-09 10:00:00.000  1234  1234 E AndroidRuntime: Process: com.ornek.uygulama, PID: 1234
            12-09 10:00:00.000  1234  1234 E AndroidRuntime: java.lang.NullPointerException
            12-09 10:00:00.000  1234  1234 E AndroidRuntime: 	at com.ornek.uygulama.MainActivity.onCreate(MainActivity.kt:20)
        """.trimIndent()
        val t = AndroidRunSupport.crashTrace(log, "com.ornek.uygulama")
        assertTrue(t.contains("NullPointerException") && t.contains("MainActivity.kt:20"))
        assertEquals("", AndroidRunSupport.crashTrace(log, "com.baska.app"))
        assertEquals("", AndroidRunSupport.crashTrace("ADB Logcat\n(Eşleşen logcat satırı bulunamadı.)", "com.ornek.uygulama"))
    }
}
