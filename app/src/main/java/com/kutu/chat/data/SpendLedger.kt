package com.kutu.chat.data

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate
import java.time.ZoneId

/** Bir gün ya da sohbet için harcanan token ve (sağlayıcı bildirdiyse) USD. */
data class Spend(val tokens: Long = 0, val cost: Double = 0.0) {
    operator fun plus(o: Spend) = Spend(tokens + o.tokens, cost + o.cost)
}

/**
 * Ajan harcamasının kalıcı defteri: güne ve sohbete göre toplam token ve maliyet.
 * Sohbet silinse de günlük toplamlar korunur, böylece günlük sınır atlatılamaz.
 */
class SpendLedger(
    private val prefs: SharedPreferences,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.systemDefault()) },
) {
    constructor(context: Context) : this(context.getSharedPreferences("spend_ledger", Context.MODE_PRIVATE))

    @Synchronized
    fun record(chatId: Long, delta: Spend) {
        if (delta.tokens <= 0 && delta.cost <= 0.0) return
        val day = today()
        val dayKey = DAY + day
        val chatKey = CHAT + chatId
        prefs.edit()
            .putString(dayKey, encode(decode(prefs.getString(dayKey, null)) + delta))
            .putString(chatKey, encode(decode(prefs.getString(chatKey, null)) + delta))
            .apply()
        prune(day)
    }

    fun day(date: LocalDate = today()): Spend = decode(prefs.getString(DAY + date, null))

    fun chat(chatId: Long): Spend = decode(prefs.getString(CHAT + chatId, null))

    /** Son [n] gün, bugünden geriye doğru. */
    fun lastDays(n: Int): List<Pair<LocalDate, Spend>> {
        val t = today()
        return (0 until n).map { t.minusDays(it.toLong()) }.map { it to day(it) }
    }

    fun range(days: Int): Spend = lastDays(days).fold(Spend()) { acc, p -> acc + p.second }

    /** En çok harcayan sohbetler (kimlik → harcama). */
    fun topChats(limit: Int): List<Pair<Long, Spend>> = prefs.all.entries
        .filter { it.key.startsWith(CHAT) }
        .mapNotNull { e -> e.key.removePrefix(CHAT).toLongOrNull()?.let { it to decode(e.value as? String) } }
        .sortedByDescending { it.second.tokens }
        .take(limit)

    fun forgetChat(chatId: Long) {
        prefs.edit().remove(CHAT + chatId).apply()
    }

    private fun prune(today: LocalDate) {
        val oldest = today.minusDays(KEEP_DAYS)
        val stale = prefs.all.keys.filter { k ->
            k.startsWith(DAY) && runCatching { LocalDate.parse(k.removePrefix(DAY)) }.getOrNull()?.isBefore(oldest) == true
        }
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    private fun encode(s: Spend) = "${s.tokens}|${s.cost}"
    private fun decode(raw: String?): Spend {
        if (raw.isNullOrBlank()) return Spend()
        val parts = raw.split('|')
        return Spend(parts.getOrNull(0)?.toLongOrNull() ?: 0, parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0)
    }

    private companion object {
        const val DAY = "d_"
        const val CHAT = "c_"
        const val KEEP_DAYS = 90L
    }
}

/** Harcama sınırları; 0 = kapalı. */
data class SpendLimits(
    val dailyTokens: Long = 0,
    val chatTokens: Long = 0,
    val dailyUsd: Double = 0.0,
) {
    val any: Boolean get() = dailyTokens > 0 || chatTokens > 0 || dailyUsd > 0.0
}

/** Sınırların ne kadarının kullanıldığına göre karar verir. */
object SpendGuard {
    const val WARN_RATIO = 0.8

    enum class Level { OK, WARN, STOP }

    data class Verdict(val level: Level, val message: String = "")

    fun evaluate(limits: SpendLimits, day: Spend, chat: Spend): Verdict {
        if (!limits.any) return Verdict(Level.OK)
        val checks = buildList {
            if (limits.dailyTokens > 0) add(Triple("günlük token", day.tokens.toDouble() / limits.dailyTokens, "${fmt(day.tokens)} / ${fmt(limits.dailyTokens)} token"))
            if (limits.chatTokens > 0) add(Triple("bu sohbetin token", chat.tokens.toDouble() / limits.chatTokens, "${fmt(chat.tokens)} / ${fmt(limits.chatTokens)} token"))
            if (limits.dailyUsd > 0.0) add(Triple("günlük harcama", day.cost / limits.dailyUsd, "$" + usd(day.cost) + " / $" + usd(limits.dailyUsd)))
        }
        val worst = checks.maxByOrNull { it.second } ?: return Verdict(Level.OK)
        return when {
            worst.second >= 1.0 -> Verdict(Level.STOP, "${worst.first.replaceFirstChar { it.uppercase() }} sınırına ulaşıldı (${worst.third}).")
            worst.second >= WARN_RATIO -> Verdict(Level.WARN, "${worst.first.replaceFirstChar { it.uppercase() }} sınırının %${(worst.second * 100).toInt()}'i kullanıldı (${worst.third}).")
            else -> Verdict(Level.OK)
        }
    }

    fun fmt(tokens: Long): String = when {
        tokens >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", tokens / 1_000_000.0).replace(".0M", "M")
        tokens >= 1_000 -> "${tokens / 1_000}K"
        else -> tokens.toString()
    }

    fun usd(v: Double): String = String.format(java.util.Locale.US, if (v < 0.01 && v > 0) "%.4f" else "%.2f", v)
}
