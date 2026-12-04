package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Farklı sağlayıcıların/modellerin araç çağrısı tuhaflıklarını tek yerde onarır:
 *
 * - Akışta araç adını her parçada **tam olarak** tekrar gönderen sağlayıcılar (`read_fileread_file` birleşmesi).
 * - Argümanları önce parça parça, sonra son parçada **tamamını** yeniden gönderenler (`{..}{..}`).
 * - `index` alanı göndermeyen ve paralel çağrıları farklı `id` ile ayıran sağlayıcılar.
 * - ```json çitleri, çift kodlanmış JSON dizesi, sondaki virgüller, eksik kapanış parantezleri.
 * - `functions.read_file`, `Read-File`, `readFile` gibi araç adı varyasyonları.
 */
object ToolCallRepair {

    /** Akışta gelen ad parçasını birikmiş ada ekler; aynı ad tekrar gelirse çoğaltmaz. */
    fun mergeNameDelta(current: String, delta: String): String {
        if (delta.isEmpty()) return current
        if (current.isEmpty()) return delta
        // Tam ad yeniden gönderildi (ör. her parçada "read_file").
        if (delta == current) return current
        // Sağlayıcı birikmiş adın tamamını + devamını gönderdi.
        if (delta.length > current.length && delta.startsWith(current)) return delta
        return current + delta
    }

    /**
     * Akışta gelen argüman parçasını birleştirir. Birikmiş metin zaten geçerli bir JSON nesnesiyse ve
     * yeni parça yeni bir nesne başlatıyorsa (sağlayıcı tamamını tekrar gönderiyor) tekrarı yok sayar.
     */
    fun mergeArgsDelta(current: String, delta: String): String {
        if (delta.isEmpty()) return current
        if (current.isEmpty()) return delta
        val cur = current.trim()
        val d = delta.trim()
        if (d.startsWith("{") && cur.startsWith("{") && isCompleteJsonObject(cur)) {
            // Aynı içerik ya da daha kapsamlı tam nesne geldiyse onu tercih et.
            return if (isCompleteJsonObject(d) && d.length >= cur.length) d else current
        }
        if (d.startsWith(cur) && cur.length >= 2) return delta
        return current + delta
    }

    fun isCompleteJsonObject(text: String): Boolean = runCatching {
        NvidiaApi.JSON.parseToJsonElement(text) is JsonObject
    }.getOrDefault(false)

    /**
     * Model argüman metnini geçerli bir JSON nesnesine dönüştürmeye çalışır.
     * Onarılamazsa `null` döner (çağıran, modele açıklayıcı bir hata iletir).
     */
    fun repairArguments(raw: String): JsonObject? {
        var s = raw.trim()
        if (s.isEmpty() || s == "null") return JsonObject(emptyMap())
        parseObject(s)?.let { return it }

        // ```json ... ``` çitlerini kaldır.
        s = stripFences(s)
        parseObject(s)?.let { return it }

        // Çift kodlanmış: "{\"path\": \"a\"}"
        if (s.startsWith("\"") && s.endsWith("\"")) {
            val inner = runCatching { (NvidiaApi.JSON.parseToJsonElement(s) as? JsonPrimitive)?.content }.getOrNull()
            if (inner != null) parseObject(inner.trim())?.let { return it }
        }

        // Metin içine gömülü ilk dengeli nesneyi al ({..}{..} tekrarı ya da baştaki/sondaki açıklama).
        firstBalancedObject(s)?.let { obj -> parseObject(obj)?.let { return it } }

        // Sondaki virgülleri temizle.
        val noTrailing = s.replace(Regex(",\\s*([}\\]])"), "$1")
        parseObject(noTrailing)?.let { return it }

        // Kesilmiş JSON: açık dize/parantezleri kapat.
        closeTruncated(noTrailing)?.let { fixed -> parseObject(fixed)?.let { return it } }
        return null
    }

    private fun parseObject(s: String): JsonObject? = runCatching {
        when (val el: JsonElement = NvidiaApi.JSON.parseToJsonElement(s)) {
            is JsonObject -> {
                // Bazı modeller {"name": "...", "arguments": {...}} sarmalayıcısını argüman olarak gönderir.
                val inner = el["arguments"] ?: el["parameters"]
                if (el.size <= 2 && el.containsKey("name") && inner is JsonObject) inner else el
            }
            else -> null
        }
    }.getOrNull()

    fun stripFences(text: String): String {
        val t = text.trim()
        val m = Regex("^```[a-zA-Z0-9_-]*\\s*([\\s\\S]*?)\\s*```$").find(t) ?: return t
        return m.groupValues[1].trim()
    }

    /** Metindeki ilk dengeli `{...}` bloğunu (dize içindeki parantezleri sayamadan) döndürür. */
    fun firstBalancedObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun closeTruncated(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        val stack = ArrayDeque<Char>()
        var inString = false
        var escape = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> stack.addLast('}')
                '[' -> stack.addLast(']')
                '}', ']' -> if (stack.isNotEmpty()) stack.removeLast()
            }
        }
        if (stack.isEmpty() && !inString) return null
        val sb = StringBuilder(text.substring(start).trimEnd())
        if (escape) sb.setLength(sb.length - 1)
        if (inString) sb.append('"')
        // Sonda kalan "anahtar": ya da virgül varsa temizle.
        var tail = sb.toString().trimEnd()
        tail = tail.replace(Regex(",\\s*$"), "").replace(Regex(",\\s*\"[^\"]*\"\\s*:?\\s*$"), "")
        val out = StringBuilder(tail)
        while (stack.isNotEmpty()) out.append(stack.removeLast())
        return out.toString()
    }

    /**
     * Model tarafından üretilen araç adını bilinen adlara eşler.
     * `functions.read_file`, `Read-File`, `readFile`, `default_api:read_file` → `read_file`.
     */
    fun normalizeToolName(raw: String, known: Collection<String>): String {
        val trimmed = raw.trim().trim('"', '\'', '`')
        if (trimmed in known) return trimmed
        val stripped = trimmed
            .substringAfterLast("functions.")
            .substringAfterLast("default_api:")
            .substringAfterLast("default_api.")
            .substringAfterLast("tools.")
            .trim()
        if (stripped in known) return stripped
        val key = canonical(stripped)
        known.firstOrNull { canonical(it) == key }?.let { return it }
        return stripped
    }

    /** Bilinmeyen ada en yakın bilinen araç adlarını önerir (hata mesajı için). */
    fun suggest(raw: String, known: Collection<String>, limit: Int = 3): List<String> {
        val key = canonical(raw)
        if (key.isEmpty()) return emptyList()
        return known
            .map { it to levenshtein(key, canonical(it)) }
            .filter { (name, d) -> d <= maxOf(2, key.length / 3) || canonical(name).contains(key) || key.contains(canonical(name)) }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun canonical(name: String): String {
        // camelCase → snake, tire/boşluk/nokta → alt çizgi, küçük harf.
        val snake = name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
        return snake.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /**
     * Ardışık adımlarda aynı aracı aynı argümanlarla tekrar tekrar çağırıp aynı hatayı alan
     * döngüleri tespit eder. Anahtar: ad + normalleştirilmiş argümanlar.
     */
    class LoopDetector(private val threshold: Int = 3) {
        private val counts = HashMap<String, Int>()

        /** Bu çağrının kaçıncı tekrar olduğunu döndürür (ilk çağrı = 1). */
        fun record(name: String, args: String, failed: Boolean): Int {
            val key = name + "|" + (repairArguments(args)?.toString() ?: args.trim())
            if (!failed) {
                counts.remove(key)
                return 1
            }
            val n = (counts[key] ?: 0) + 1
            counts[key] = n
            return n
        }

        fun isLooping(count: Int): Boolean = count >= threshold
    }
}
