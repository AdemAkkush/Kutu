package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.ChatMessageDto

/**
 * Model örnekleme çökmesi (sampling collapse / çok dilli anlamsız metin üretimi) tespiti ve
 * uzun ajan döngülerinde eski araç çıktılarının akıllı sıkıştırılması.
 */
object OutputGuard {
    private const val WINDOW_CHARS = 280
    private const val MIN_CHECK_CHARS = 140
    private const val COMPACT_THRESHOLD_CHARS = 1_800

    /**
     * Akış sırasında modelin örnekleme çökmesine (anlamsız çok dilli token salatası,
     * bozuk UTF-8 `` seli veya takılı tekrar döngüsü) girip girmediğini tespit eder.
     * Sorun yoksa `null`, bozulma varsa kullanıcıya gösterilecek kısa açıklama döner.
     */
    fun detectDegeneration(text: String): String? {
        if (text.length < MIN_CHECK_CHARS) return null
        val tail = text.takeLast(WINDOW_CHARS)

        // 1) Bozuk Unicode replacement karakteri () seli
        val replacementCount = tail.count { it == '\uFFFD' }
        if (replacementCount >= 3) {
            return "Model bozuk karakter () üretmeye başladı; örnekleme çökmesi algılandığı için akış durduruldu."
        }

        // 2) Kısa bir pencerede 4+ alakasız yazı sisteminin (CJK + Arapça + Kiril + Hintçe + Korece vb.) karışması
        val scripts = HashSet<String>()
        for (ch in tail) {
            val block = Character.UnicodeBlock.of(ch) ?: continue
            val family = when (block) {
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
                Character.UnicodeBlock.HIRAGANA,
                Character.UnicodeBlock.KATAKANA,
                -> "cjk"
                Character.UnicodeBlock.ARABIC,
                Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
                Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B,
                -> "arabic"
                Character.UnicodeBlock.CYRILLIC -> "cyrillic"
                Character.UnicodeBlock.DEVANAGARI -> "devanagari"
                Character.UnicodeBlock.HANGUL_SYLLABLES,
                Character.UnicodeBlock.HANGUL_JAMO,
                -> "hangul"
                Character.UnicodeBlock.HEBREW -> "hebrew"
                Character.UnicodeBlock.THAI -> "thai"
                Character.UnicodeBlock.BENGALI -> "bengali"
                Character.UnicodeBlock.TAMIL -> "tamil"
                Character.UnicodeBlock.ARMENIAN -> "armenian"
                Character.UnicodeBlock.GEORGIAN -> "georgian"
                else -> null
            }
            if (family != null) scripts.add(family)
        }
        if (scripts.size >= 4) {
            return "Model çok dilli anlamsız metin üretmeye (örnekleme çökmesi) başladı; akış otomatik durduruldu. " +
                "Bu durum model sunucusu kaynaklıdır — sıcaklığı (temperature) düşürebilir veya başka bir model seçebilirsiniz."
        }

        // 3) Aynı 24+ karakterlik parçanın peş peşe 6+ kez takılıp tekrar etmesi
        if (text.length >= 240) {
            val sample = text.takeLast(240)
            for (len in listOf(24, 32, 40)) {
                val unit = sample.takeLast(len)
                if (unit.trim().length >= 12) {
                    var count = 0
                    var idx = 0
                    while (true) {
                        val found = sample.indexOf(unit, idx)
                        if (found < 0) break
                        count++
                        idx = found + len
                    }
                    if (count >= 6) {
                        return "Model aynı metni tekrar döngüsüne soktu; akış otomatik durduruldu."
                    }
                }
            }
        }
        return null
    }

    /**
     * Uzun ajan döngülerinde eski (son [keepRecent] araç mesajından önceki) devasa araç çıktılarını
     * baş + son özetine indirgeyerek bağlam taşmasını ve model dikkat dağınıklığını önler.
     */
    fun compactConversationToolResults(
        conversation: MutableList<ChatMessageDto>,
        keepRecent: Int = 8,
    ) {
        val toolIndices = conversation.indices.filter { idx ->
            val m = conversation[idx]
            m.role == "tool" || (m.role == "user" && m.content.startsWith("<tool_result"))
        }
        if (toolIndices.size <= keepRecent) return
        val toCompact = toolIndices.dropLast(keepRecent)
        for (idx in toCompact) {
            val msg = conversation[idx]
            if (msg.content.length <= COMPACT_THRESHOLD_CHARS) continue
            val head = msg.content.take(700).trimEnd()
            val tail = msg.content.takeLast(450).trimStart()
            val omitted = msg.content.length - head.length - tail.length
            val compacted = "$head\n\n... [$omitted chars of earlier tool output compacted; re-read if needed] ...\n\n$tail"
            conversation[idx] = msg.copy(content = compacted)
        }
    }

    private val SIMULATED_HEADER_REGEX = Regex("""\[\s*Araç\s+işlemleri\s*:""", RegexOption.IGNORE_CASE)
    private val SIMULATED_BLOCK_REGEX = Regex(
        """\[\s*Araç\s+işlemleri\s*:[\s\S]*?(?:\](?=\s*(?:\n|$))|\z)""",
        RegexOption.IGNORE_CASE,
    )
    private val SIMULATED_CALL_REGEX = Regex(
        """\b(?:run_shell|termux_run|termux_bg_\w+|read_file|write_file|edit_file|multi_edit|search_files|find_files|list_dir|code_outline|workspace_diff|verify_project|github_\w+)\([^)\n]{2,140}\)\s*=\s*(?:completed|error|rejected|running)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Modelin gerçek araç çağrısı (function calling) yapmak yerine düz metin olarak
     * `[Araç işlemleri: termux_run(...)=completed; ...]` gibi sahte araç günlüğü
     * taklit edip etmediğini tespit eder.
     */
    fun detectSimulatedToolLog(text: String): Boolean {
        if (text.isBlank()) return false
        if (SIMULATED_HEADER_REGEX.containsMatchIn(text)) return true
        val matches = SIMULATED_CALL_REGEX.findAll(text).take(2).count()
        return matches >= 2
    }

    /**
     * Geçmiş mesajlardan veya akış çıktısından taklit edilmiş `[Araç işlemleri: ...]` bloklarını
     * ve sahte `tool(...)=completed;` satırlarını temizler.
     */
    fun stripSimulatedToolLogs(text: String): String {
        if (text.isBlank()) return text
        var cleaned = SIMULATED_BLOCK_REGEX.replace(text, "")
        if (SIMULATED_CALL_REGEX.containsMatchIn(cleaned)) {
            cleaned = cleaned.lineSequence()
                .filterNot { line -> SIMULATED_CALL_REGEX.findAll(line).take(2).count() >= 2 }
                .joinToString("\n")
        }
        return cleaned.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /**
     * Canlı akış sırasında `[Araç işlemleri:` başlığı belirirse kullanıcı ekranında ham günlük
     * görünmesini anında gizler.
     */
    fun hideSimulatedLogTail(text: String): String {
        val m = SIMULATED_HEADER_REGEX.find(text) ?: return text
        return text.substring(0, m.range.first).trimEnd()
    }
}
