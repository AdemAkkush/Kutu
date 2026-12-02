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
}
