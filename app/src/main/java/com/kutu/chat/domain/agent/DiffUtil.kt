package com.kutu.chat.domain.agent

data class DiffResult(
    val unified: String,
    val added: Int,
    val removed: Int,
    val truncated: Boolean = false,
)

/**
 * Satır tabanlı birleşik diff (unified diff) üretici.
 * Küçük/orta dosyalarda LCS ile temiz diff üretir; çok büyük dosyalarda bellek koruması için
 * ortak önek/sonek kırpıp kompakt fark gösterir.
 */
object DiffUtil {
    private const val MAX_LCS_LINES = 800
    private const val MAX_OUTPUT_LINES = 180
    private const val CONTEXT = 3

    private enum class Op { SAME, ADD, DEL }
    private data class Edit(val op: Op, val line: String, val oldLine: Int, val newLine: Int)

    fun unified(path: String, oldText: String?, newText: String?): DiffResult {
        if (oldText == newText) return DiffResult("", 0, 0)
        val oldLines = oldText?.split('\n') ?: emptyList()
        val newLines = newText?.split('\n') ?: emptyList()

        if (oldText == null) {
            return formatWholeFile(path, isNew = true, lines = newLines)
        }
        if (newText == null) {
            return formatWholeFile(path, isNew = false, lines = oldLines)
        }

        // Ortak baş ve son satırları kırp (hem hız hem bellek için büyük kazanç).
        var prefix = 0
        val minLen = minOf(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) prefix++
        var suffix = 0
        while (suffix < minLen - prefix && oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]) suffix++

        val midOld = oldLines.subList(prefix, oldLines.size - suffix)
        val midNew = newLines.subList(prefix, newLines.size - suffix)

        val edits = ArrayList<Edit>()
        for (i in 0 until prefix) {
            edits.add(Edit(Op.SAME, oldLines[i], i + 1, i + 1))
        }
        if (midOld.size <= MAX_LCS_LINES && midNew.size <= MAX_LCS_LINES) {
            edits.addAll(lcsEdits(midOld, midNew, prefix + 1, prefix + 1))
        } else {
            midOld.forEachIndexed { idx, s -> edits.add(Edit(Op.DEL, s, prefix + idx + 1, prefix + 1)) }
            midNew.forEachIndexed { idx, s -> edits.add(Edit(Op.ADD, s, prefix + midOld.size, prefix + idx + 1)) }
        }
        for (i in 0 until suffix) {
            val oi = oldLines.size - suffix + i
            val ni = newLines.size - suffix + i
            edits.add(Edit(Op.SAME, oldLines[oi], oi + 1, ni + 1))
        }

        return formatHunks(path, edits)
    }

    private fun formatWholeFile(path: String, isNew: Boolean, lines: List<String>): DiffResult {
        val sb = StringBuilder()
        if (isNew) {
            sb.append("--- /dev/null\n+++ b/").append(path).append('\n')
            sb.append("@@ -0,0 +1,").append(lines.size).append(" @@\n")
        } else {
            sb.append("--- a/").append(path).append("\n+++ /dev/null\n")
            sb.append("@@ -1,").append(lines.size).append(" +0,0 @@\n")
        }
        val sign = if (isNew) '+' else '-'
        val shown = minOf(lines.size, MAX_OUTPUT_LINES)
        for (i in 0 until shown) {
            sb.append(sign).append(lines[i]).append('\n')
        }
        val truncated = lines.size > shown
        if (truncated) sb.append("... (+").append(lines.size - shown).append(" satır daha)\n")
        return DiffResult(
            unified = sb.toString().trimEnd(),
            added = if (isNew) lines.size else 0,
            removed = if (isNew) 0 else lines.size,
            truncated = truncated,
        )
    }

    private fun lcsEdits(a: List<String>, b: List<String>, oldStart: Int, newStart: Int): List<Edit> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = ArrayList<Edit>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> {
                    out.add(Edit(Op.SAME, a[i], oldStart + i, newStart + j))
                    i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    out.add(Edit(Op.DEL, a[i], oldStart + i, newStart + j))
                    i++
                }
                else -> {
                    out.add(Edit(Op.ADD, b[j], oldStart + i, newStart + j))
                    j++
                }
            }
        }
        while (i < n) { out.add(Edit(Op.DEL, a[i], oldStart + i, newStart + j)); i++ }
        while (j < m) { out.add(Edit(Op.ADD, b[j], oldStart + i, newStart + j)); j++ }
        return out
    }

    private fun formatHunks(path: String, edits: List<Edit>): DiffResult {
        val added = edits.count { it.op == Op.ADD }
        val removed = edits.count { it.op == Op.DEL }
        if (added == 0 && removed == 0) return DiffResult("", 0, 0)

        // Değişen indekslerin etrafında CONTEXT satırıyla birleşik bloklar oluştur.
        val changedIndices = edits.indices.filter { edits[it].op != Op.SAME }
        val ranges = ArrayList<IntRange>()
        for (idx in changedIndices) {
            val lo = (idx - CONTEXT).coerceAtLeast(0)
            val hi = (idx + CONTEXT).coerceAtMost(edits.lastIndex)
            if (ranges.isNotEmpty() && lo <= ranges.last().last + 1) {
                val prev = ranges.removeAt(ranges.lastIndex)
                ranges.add(prev.first..hi)
            } else {
                ranges.add(lo..hi)
            }
        }

        val sb = StringBuilder()
        sb.append("--- a/").append(path).append("\n+++ b/").append(path).append('\n')
        var emitted = 0
        var truncated = false
        for (range in ranges) {
            val slice = edits.subList(range.first, range.last + 1)
            val oldCount = slice.count { it.op != Op.ADD }
            val newCount = slice.count { it.op != Op.DEL }
            val oldStart = slice.firstOrNull { it.op != Op.ADD }?.oldLine ?: 0
            val newStart = slice.firstOrNull { it.op != Op.DEL }?.newLine ?: 0
            sb.append("@@ -").append(oldStart).append(',').append(oldCount)
                .append(" +").append(newStart).append(',').append(newCount).append(" @@\n")
            for (e in slice) {
                if (emitted >= MAX_OUTPUT_LINES) {
                    truncated = true
                    break
                }
                val prefix = when (e.op) {
                    Op.SAME -> ' '
                    Op.ADD -> '+'
                    Op.DEL -> '-'
                }
                sb.append(prefix).append(e.line).append('\n')
                emitted++
            }
            if (truncated) break
        }
        if (truncated) sb.append("... (diff kısaltıldı: +").append(added).append(" -").append(removed).append(")\n")
        return DiffResult(sb.toString().trimEnd(), added, removed, truncated)
    }
}
