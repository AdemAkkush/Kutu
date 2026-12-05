package com.kutu.chat

import com.kutu.chat.data.workspace.FileWorkspaceBackend
import com.kutu.chat.domain.agent.TermuxBridge
import com.kutu.chat.domain.agent.TermuxMirror
import java.io.File
import java.net.ServerSocket
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Gerçek köprü betiğini (python3) yerelde çalıştırıp proje aynasını uçtan uca sınar; python3 yoksa atlanır. */
class TermuxMirrorTest {
    @get:Rule val temp = TemporaryFolder()
    private var proc: Process? = null
    private lateinit var url: String
    private lateinit var home: File

    @Before fun startBridge() {
        assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        home = temp.newFolder("home")
        val port = ServerSocket(0).use { it.localPort }
        val script = TermuxBridge.bridgeSetupCommand("tok", port)
            .substringAfter("cat <<'PYEOF' > ~/kutu-bridge.py\n").substringBefore("\nPYEOF")
        val py = File(temp.root, "bridge.py").apply { writeText(script) }
        proc = ProcessBuilder("python3", py.absolutePath).apply {
            environment()["HOME"] = home.absolutePath
            redirectErrorStream(true)
        }.start()
        url = "http://127.0.0.1:$port"
        val bridge = TermuxBridge()
        repeat(50) {
            if (runCatching { runBlocking { bridge.health(url, "tok") } }.isSuccess) return
            Thread.sleep(100)
        }
        throw AssertionError("köprü başlamadı")
    }

    @After fun stop() { proc?.destroy() }

    @Test fun syncsProjectIntoMirrorRunsThereAndWritesChangesBack() = runBlocking {
        val project = temp.newFolder("İbni sina")
        File(project, "a.txt").writeText("aaa")
        File(project, "del.txt").writeText("silinecek")
        File(project, "gradlew").writeText("#!/bin/sh\necho gradle-ok\n")
        File(project, "src").mkdirs(); File(project, "src/Main.kt").writeText("fun main() {}")
        File(project, "build").mkdirs(); File(project, "build/eski.txt").writeText("yerel çıktı, gönderilmemeli")
        val backend = FileWorkspaceBackend(project)
        val bridge = TermuxBridge()
        val mirror = TermuxMirror(bridge, temp.newFolder("state"), termuxHome = home.absolutePath)

        val (res, report) = mirror.runSynced(backend, "content://ws/1", "İbni sina", url, "tok") { root ->
            bridge.exec(url, "tok", "./gradlew && sed -i s/aaa/bbb/ a.txt && echo yeni > new.txt && rm del.txt && mkdir -p build && echo apk > build/app.apk", root, 30)
        }
        assertEquals(res.stderr, 0, res.exitCode)
        assertTrue("çalıştırılabilir gradlew: ${res.stdout}", res.stdout.contains("gradle-ok"))
        assertEquals(4, report.pushed)
        assertEquals("bbb", File(project, "a.txt").readText().trim())
        assertEquals("yeni", File(project, "new.txt").readText().trim())
        assertFalse(File(project, "del.txt").exists())
        assertEquals("build çıktısı projeye yazılmamalı", listOf("eski.txt"), File(project, "build").list()!!.toList())
        val root = File(mirror.rootFor("content://ws/1", "İbni sina"))
        assertTrue(File(root, "build/app.apk").exists())
        assertFalse("yerel build klasörü aynaya gönderilmemeli", File(root, "build/eski.txt").exists())

        // İkinci çalıştırma: yalnızca değişen dosya gönderilir; projede silinen dosya aynadan da silinir.
        File(project, "src/Main.kt").writeText("fun main() { println(1) }")
        File(project, "new.txt").delete()
        val (_, report2) = mirror.runSynced(backend, "content://ws/1", "İbni sina", url, "tok") { r ->
            bridge.exec(url, "tok", "cat src/Main.kt", r, 30)
        }
        assertEquals(1, report2.pushed)
        assertEquals(1, report2.deletedInMirror)
        assertFalse(File(root, "new.txt").exists())
        assertTrue(report2.pulled.isEmpty())

        // Termux tarafı silinmişse (ör. Termux sıfırlandı) her şey yeniden gönderilir, projeden hiçbir şey silinmez.
        root.deleteRecursively()
        val (_, report3) = mirror.runSynced(backend, "content://ws/1", "İbni sina", url, "tok") { r ->
            bridge.exec(url, "tok", "ls", r, 30)
        }
        assertTrue(report3.pushed >= 3)
        assertTrue(report3.deletedInProject.isEmpty())
        assertTrue(File(project, "a.txt").exists())
    }

    @Test fun mirrorRefusesPathsOutsideItsRoot() = runBlocking {
        val bridge = TermuxBridge()
        val e = runCatching {
            bridge.mirrorPush(url, "tok", com.kutu.chat.domain.agent.MirrorPushRequest(
                "${home.absolutePath}/kutu-projects/x",
                listOf(com.kutu.chat.domain.agent.MirrorFile("../../kacak.txt", "eA==")),
            ))
        }
        assertFalse(File(home, "kacak.txt").exists())
        assertTrue(e.isFailure || !File(home, "kacak.txt").exists())
    }

    @Test fun streamsOutputLiveAndCanBeStopped() = runBlocking {
        val bridge = TermuxBridge()
        val chunks = java.util.Collections.synchronizedList(ArrayList<String>())
        val res = bridge.exec(url, "tok", "echo bir; sleep 0.4; echo iki >&2; sleep 0.4; echo üç; exit 3", "", 30, onOutput = { chunks += it })
        assertEquals(3, res.exitCode)
        assertEquals("bir\nüç\n", res.stdout)
        assertEquals("iki\n", res.stderr)
        assertTrue("parça parça gelmeli: $chunks", chunks.size >= 3)

        // Durdur: komut sonsuz döngüde; durdurulunca hızlıca sonuç döner ve süreç öldürülür.
        val live = com.kutu.chat.domain.agent.TermuxLiveCommand()
        val marker = File(home, "alive.txt")
        val t0 = System.currentTimeMillis()
        val job = kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(1200); live.stop() }
        val stopped = bridge.exec(url, "tok", "while true; do date +%s%N > ${marker.absolutePath}; echo tik; sleep 0.2; done", "", 60, onOutput = {}, live = live)
        job.join()
        assertTrue("çabuk dönmeli", System.currentTimeMillis() - t0 < 5000)
        assertEquals(-1, stopped.exitCode)
        assertTrue(stopped.stderr, stopped.stderr.contains("durduruldu"))
        assertTrue(stopped.stdout.contains("tik"))
        Thread.sleep(800)
        val before = marker.readText()
        Thread.sleep(800)
        assertEquals("süreç durdurulduktan sonra çalışmamalı", before, marker.readText())
    }
}
