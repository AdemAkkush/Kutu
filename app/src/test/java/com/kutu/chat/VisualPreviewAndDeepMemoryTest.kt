package com.kutu.chat

import com.kutu.chat.data.AppSettings
import com.kutu.chat.data.MemoryCategory
import com.kutu.chat.data.MemoryMeta
import com.kutu.chat.data.MemoryMetaStore
import com.kutu.chat.data.db.ChatEntity
import com.kutu.chat.data.db.MemoryEntity
import com.kutu.chat.data.db.MessageEntity
import com.kutu.chat.data.db.ROLE_USER
import com.kutu.chat.domain.ContextBuilder
import com.kutu.chat.domain.MemoryLogic
import com.kutu.chat.ui.components.MdBlock
import com.kutu.chat.ui.components.PreviewBackdrop
import com.kutu.chat.ui.components.VisualKind
import com.kutu.chat.ui.components.VisualPreviewEngine
import com.kutu.chat.ui.components.parseMarkdown
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualPreviewAndDeepMemoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun visualPreviewDetectsHtmlSvgAndAndroidXmlTypes() {
        assertEquals(VisualKind.HTML, VisualPreviewEngine.detectVisualKind("html", "<div class='card'>Merhaba</div>"))
        assertEquals(VisualKind.SVG, VisualPreviewEngine.detectVisualKind("svg", "<svg viewBox='0 0 24 24'><circle cx='12' cy='12' r='8'/></svg>"))
        assertEquals(
            VisualKind.ANDROID_VECTOR,
            VisualPreviewEngine.detectVisualKind(
                "xml",
                """<vector xmlns:android="http://schemas.android.com/apk/res/android" android:viewportWidth="24" android:viewportHeight="24"><path android:fillColor="#FFFFFF" android:pathData="M0,0L24,24"/></vector>""",
            ),
        )
        assertEquals(
            VisualKind.ANDROID_SHAPE,
            VisualPreviewEngine.detectVisualKind(
                "xml",
                """<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle"><solid android:color="#111318"/><corners android:radius="16dp"/></shape>""",
            ),
        )
        assertEquals(
            VisualKind.ANDROID_LAYOUT,
            VisualPreviewEngine.detectVisualKind(
                "xml",
                """<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"><TextView android:text="CodeMate"/><Button android:text="Başla"/></LinearLayout>""",
            ),
        )
        assertNull(VisualPreviewEngine.detectVisualKind("kotlin", "fun main() = println(\"hi\")"))
    }

    @Test fun androidVectorXmlWithAaptGradientConvertsToCrispSvg() {
        val vectorXml = """
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                xmlns:aapt="http://schemas.android.com/aapt"
                android:width="108dp" android:height="108dp"
                android:viewportWidth="108" android:viewportHeight="108">
                <path android:pathData="M54,42L62,54L54,66L46,54Z">
                    <aapt:attr name="android:fillColor">
                        <gradient android:type="linear" android:startX="46" android:startY="42" android:endX="62" android:endY="66">
                            <item android:offset="0.0" android:color="#FFFFFFFF"/>
                            <item android:offset="1.0" android:color="#8094A3B8"/>
                        </gradient>
                    </aapt:attr>
                </path>
            </vector>
        """.trimIndent()
        val svg = VisualPreviewEngine.androidVectorXmlToSvg(vectorXml)
        assertNotNull(svg)
        assertTrue(svg!!.contains("viewBox=\"0 0 108.0 108.0\""))
        assertTrue(svg.contains("<linearGradient"))
        assertTrue(svg.contains("url(#g_1)"))
        assertTrue(svg.contains("rgba(148,163,184,0.502)"))

        val spec = VisualPreviewEngine.buildPreview("xml", vectorXml, PreviewBackdrop.CHECKER, darkTheme = true)
        assertNotNull(spec)
        assertEquals(VisualKind.ANDROID_VECTOR, spec!!.kind)
        assertTrue(spec.html.contains("<svg"))
    }

    @Test fun androidShapeAndLayoutXmlBuildHtmlPreviews() {
        val shapeXml = """
            <shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
                <gradient android:startColor="#FF22252C" android:endColor="#FF07080A" android:angle="45"/>
                <corners android:radius="20dp"/>
                <stroke android:width="2dp" android:color="#FFFFFFFF"/>
            </shape>
        """.trimIndent()
        val shapeHtml = VisualPreviewEngine.androidShapeXmlToHtml(shapeXml, PreviewBackdrop.DARK)
        assertNotNull(shapeHtml)
        assertTrue(shapeHtml!!.contains("linear-gradient"))
        assertTrue(shapeHtml.contains("border-radius:20px"))

        val layoutXml = """
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:text="Hoş geldiniz"/>
                <EditText android:hint="E-posta"/>
                <Button android:text="Giriş yap"/>
            </LinearLayout>
        """.trimIndent()
        val layoutHtml = VisualPreviewEngine.androidLayoutXmlToHtml(layoutXml, darkTheme = true)
        assertNotNull(layoutHtml)
        assertTrue(layoutHtml!!.contains("Hoş geldiniz"))
        assertTrue(layoutHtml.contains("Giriş yap"))
    }

    @Test fun markdownParserRecognizesStandaloneImages() {
        val blocks = parseMarkdown("Örnek tasarım:\n\n![CodeMate İkonu](assets/icon.png)\n\nDevamı.")
        assertEquals(3, blocks.size)
        val img = blocks[1] as MdBlock.Image
        assertEquals("CodeMate İkonu", img.alt)
        assertEquals("assets/icon.png", img.url)
    }

    @Test fun memoryMetaStorePersistsReloadsRecordsHitsAndPrunesOrphans() {
        val file = File(temp.newFolder("mem_meta"), "memory_meta.json")
        val store = MemoryMetaStore(file)
        store.put(
            10L,
            MemoryMeta(
                category = MemoryCategory.DECISION.id,
                importance = 5,
                pinned = true,
                scope = MemoryMetaStore.projectScope("CodeMate"),
                tags = listOf("Android", "UI", "android"),
                origin = "agent",
            ),
        )
        store.put(20L, MemoryMeta(category = MemoryCategory.PROFILE.id, importance = 3))
        store.recordHits(listOf(10L), now = 123456L)

        // Diskten yeni örnek ile tekrar yükle
        val reloaded = MemoryMetaStore(file)
        val m10 = reloaded.get(10L)
        assertNotNull(m10)
        assertEquals(MemoryCategory.DECISION, m10!!.categoryEnum)
        assertEquals(5, m10.clampedImportance)
        assertTrue(m10.pinned)
        assertEquals("CodeMate", m10.projectName)
        assertEquals(listOf("android", "ui"), m10.tags)
        assertEquals(1, m10.hitCount)
        assertEquals(123456L, m10.lastUsedAt)

        reloaded.pruneOrphans(setOf(10L))
        assertNull(reloaded.get(20L))
        assertNotNull(reloaded.get(10L))
    }

    @Test fun memoryLogicParsesStructuredDraftsAndRanksByPinScopeAndQuery() {
        val existing = listOf(MemoryEntity(id = 1, content = "Eski not", createdAt = 1, updatedAt = 1))
        val raw = """
            {
              "add": [
                {"text": "Room DB v4 şeması korunmalı.", "category": "decision", "importance": 5, "scope": "project", "tags": ["room", "db"]},
                {"text": "Kullanıcı monokrom sade tasarım sever.", "category": "preference", "importance": 4, "scope": "global", "tags": ["ui"]}
              ],
              "remove": [1]
            }
        """.trimIndent()
        val ops = MemoryLogic.parseOps(raw, existing, activeWorkspaceName = "CodeMate")
        assertEquals(2, ops.drafts.size)
        assertEquals(listOf(1L), ops.remove)
        assertEquals("project:CodeMate", ops.drafts[0].scope)
        assertEquals("decision", ops.drafts[0].category)
        assertEquals(5, ops.drafts[0].importance)
        assertEquals("", ops.drafts[1].scope)

        // Bağlam sıralama ve proje kapsamı yalıtımı testi
        val mPin = MemoryEntity(id = 10, content = "Cevapları kısa Türkçe ver.", createdAt = 1, updatedAt = 1)
        val mThisProj = MemoryEntity(id = 11, content = "CodeMate monokrom gümüş ikon kullanır.", createdAt = 2, updatedAt = 2)
        val mOtherProj = MemoryEntity(id = 12, content = "DiğerProje Python Django kullanır.", createdAt = 3, updatedAt = 3)
        val metaMap = mapOf(
            10L to MemoryMeta(category = "preference", importance = 4, pinned = true),
            11L to MemoryMeta(category = "project", importance = 4, scope = "project:CodeMate"),
            12L to MemoryMeta(category = "project", importance = 4, scope = "project:DiğerProje"),
        )

        val selectedIds = mutableListOf<Long>()
        val chat = ChatEntity(id = 1, model = "m", workspaceName = "CodeMate", createdAt = 0, updatedAt = 0)
        val history = listOf(MessageEntity(id = 1, chatId = 1, role = ROLE_USER, content = "İkonu güncelle", createdAt = 1))
        val now = ZonedDateTime.of(2026, 12, 4, 12, 0, 0, 0, ZoneId.of("Europe/Istanbul"))
        val built = ContextBuilder.build(
            settings = AppSettings(systemPrompt = "SİSTEM"),
            chat = chat,
            memories = listOf(mPin, mThisProj, mOtherProj),
            history = history,
            now = now,
            memoryMeta = metaMap,
            onMemoriesSelected = { selectedIds.addAll(it) },
        )
        val sys = built.first().content
        assertTrue(sys.contains("Cevapları kısa Türkçe ver."))
        assertTrue(sys.contains("CodeMate monokrom gümüş ikon kullanır."))
        assertFalse(sys.contains("DiğerProje Python Django kullanır."))
        assertEquals(listOf(10L, 11L), selectedIds)
    }
}
