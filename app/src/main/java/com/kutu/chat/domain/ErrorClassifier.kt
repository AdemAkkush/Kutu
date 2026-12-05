package com.kutu.chat.domain

/**
 * Sohbet ekranında gösterilen hata metnini kullanıcıya özel yönlendirme yapılabilecek bir türe ayırır.
 * Her türün kendi simgesi, başlığı, kısa çözüm önerisi ve birincil eylemi vardır; böylece
 * "İşlem tamamlanamadı" yerine "API anahtarı geçersiz → Ayarları aç" gibi net bir yol gösterilir.
 */
enum class ErrorKind {
    INTERRUPTED,
    OFFLINE,
    TIMEOUT,
    AUTH,
    NO_KEY,
    RATE_LIMIT,
    MODEL_UNAVAILABLE,
    CONTEXT_TOO_LONG,
    CONTENT_FILTER,
    EMPTY_RESPONSE,
    SERVER,
    TERMUX,
    ADB,
    TOOL_LOOP,
    QWEN4_OFF,
    UNKNOWN,
}

enum class ErrorAction { CONTINUE, RETRY, RETRY_AFTER_WAIT, PICK_MODEL, OPEN_SETTINGS, COMPACT, START_QWEN4 }

data class ErrorInfo(
    val kind: ErrorKind,
    val title: String,
    val hint: String,
    val primary: ErrorAction,
    val secondary: List<ErrorAction> = emptyList(),
    /** RATE_LIMIT için önerilen bekleme (sn); 0 ise bekleme yok. */
    val waitSeconds: Int = 0,
) {
    /** Uyarı (sarı) mı yoksa hata (kırmızı) tonunda mı gösterilmeli. */
    val isSoft: Boolean
        get() = kind == ErrorKind.INTERRUPTED || kind == ErrorKind.RATE_LIMIT ||
            kind == ErrorKind.OFFLINE || kind == ErrorKind.TIMEOUT
}

object ErrorClassifier {

    fun classify(error: String, hasPartialContent: Boolean = false): ErrorInfo {
        val e = error.lowercase()
        val resume = if (hasPartialContent) ErrorAction.CONTINUE else ErrorAction.RETRY
        fun has(vararg keys: String) = keys.any { it in e }

        return when {
            has("qwen4 kapalı", "model_kapali", "qwen4 başlatılıyor", "qwen4 sunucusuna ulaşılamadı") -> ErrorInfo(
                ErrorKind.QWEN4_OFF, "Qwen4 kapalı",
                "Ev bilgisayarındaki model kapalı (ya da boşta kaldığı için kendiliğinden kapandı). Başlatıp yeniden deneyebilirsiniz.",
                ErrorAction.START_QWEN4, listOf(ErrorAction.PICK_MODEL),
            )
            has("yarıda kesildi", "durduruldu", "akış tamamlanmadan") -> ErrorInfo(
                ErrorKind.INTERRUPTED, "Yanıt yarıda kesildi",
                "Kaldığı yerden sürdürebilir ya da baştan üretebilirsiniz.",
                resume, listOf(ErrorAction.RETRY, ErrorAction.PICK_MODEL),
            )
            has("termux") -> ErrorInfo(
                ErrorKind.TERMUX, "Termux köprüsüne ulaşılamadı",
                "Ayarlar → Termux'tan 'Bağlantıyı sına' ile sorunu adım adım bulun; köprü kapalıysa Termux'u açıp başlatın.",
                ErrorAction.OPEN_SETTINGS, listOf(ErrorAction.RETRY),
            )
            Regex("""\badb\b""").containsMatchIn(e) || has("kablosuz hata ayıklama") -> ErrorInfo(
                ErrorKind.ADB, "ADB bağlantısı yok",
                "Geliştirici Seçenekleri → Kablosuz Hata Ayıklama açık olmalı; ilk kullanımda Ayarlar → ADB'den eşleştirin.",
                ErrorAction.OPEN_SETTINGS, listOf(ErrorAction.RETRY),
            )
            has("api anahtarı girilmemiş", "anahtar eklenmemiş") -> ErrorInfo(
                ErrorKind.NO_KEY, "API anahtarı eksik",
                "Bir sağlayıcı için anahtar ekleyin; NVIDIA Build'in ücretsiz katmanıyla başlayabilirsiniz.",
                ErrorAction.OPEN_SETTINGS,
            )
            has("(401)", "(403)", "yetkilendirme hatası", "invalid api key", "unauthorized") -> ErrorInfo(
                ErrorKind.AUTH, "API anahtarı reddedildi",
                "Anahtar hatalı, süresi dolmuş ya da bu model için yetkisiz olabilir.",
                ErrorAction.OPEN_SETTINGS, listOf(ErrorAction.PICK_MODEL),
            )
            has("(429)", "istek sınırı", "rate limit", "too many requests") -> ErrorInfo(
                ErrorKind.RATE_LIMIT, "İstek sınırına takıldı",
                "Sağlayıcı kısa süreliğine istekleri sınırlıyor. Biraz bekleyin ya da başka bir model deneyin.",
                ErrorAction.RETRY_AFTER_WAIT, listOf(ErrorAction.PICK_MODEL),
                waitSeconds = parseRetryAfter(e) ?: 20,
            )
            has("(404)", "(410)", "model kullanılamıyor", "model artık yok", "not found for account", "does not exist") -> ErrorInfo(
                ErrorKind.MODEL_UNAVAILABLE, "Model kullanılamıyor",
                "Bu model kaldırılmış ya da hesabınıza kapalı. Başka bir model seçin.",
                ErrorAction.PICK_MODEL,
            )
            has("context length", "context_length", "maximum context", "too many tokens", "prompt is too long",
                "input is too long", "bağlam sınır", "(413)", "reduce the length") -> ErrorInfo(
                ErrorKind.CONTEXT_TOO_LONG, "Sohbet modele sığmıyor",
                "Konuşma bu modelin bağlam penceresini aştı. Sohbeti sıkıştırın ya da daha geniş bağlamlı bir model seçin.",
                ErrorAction.COMPACT, listOf(ErrorAction.PICK_MODEL),
            )
            has("content filter", "content_filter", "safety", "içerik filtresi", "flagged") -> ErrorInfo(
                ErrorKind.CONTENT_FILTER, "Sağlayıcı yanıtı engelledi",
                "İstek sağlayıcının içerik politikasına takıldı. İsteği yeniden ifade edin ya da başka bir model deneyin.",
                ErrorAction.PICK_MODEL, listOf(ErrorAction.RETRY),
            )
            has("boş yanıt", "yalnızca düşündü", "empty response") -> ErrorInfo(
                ErrorKind.EMPTY_RESPONSE, "Model cevap üretmedi",
                "Model boş döndü ya da token sınırı düşünmeye harcandı. Yeniden deneyin veya Ayarlar'dan yanıt uzunluğunu artırın.",
                ErrorAction.RETRY, listOf(ErrorAction.PICK_MODEL),
            )
            has("sahte araç günlüğü", "döngü", "anlamsız", "tekrar eden") -> ErrorInfo(
                ErrorKind.TOOL_LOOP, "Model araçları düzgün kullanamadı",
                "Bu model araç çağrılarında kararsız davrandı. Araç kullanımında güçlü bir model seçmeniz önerilir.",
                ErrorAction.PICK_MODEL, listOf(ErrorAction.RETRY),
            )
            has("unable to resolve host", "no address associated", "network is unreachable", "internet", "çevrimdışı",
                "failed to connect", "bağlantı koptu") -> ErrorInfo(
                ErrorKind.OFFLINE, "Bağlantı sorunu",
                "İnternet bağlantınızı kontrol edin; bağlantı gelince kaldığı yerden sürdürebilirsiniz.",
                resume, listOf(ErrorAction.RETRY),
            )
            has("zaman aşımı", "yanıt vermedi", "timeout", "timed out") -> ErrorInfo(
                ErrorKind.TIMEOUT, "Model zamanında yanıt vermedi",
                "Uzun düşünen modeller için Ayarlar → Üretim → Yanıt zaman aşımını artırabilirsiniz.",
                resume, listOf(ErrorAction.OPEN_SETTINGS, ErrorAction.PICK_MODEL),
            )
            Regex("""\((5\d\d)\)""").containsMatchIn(e) || has("sunucu hatası", "internal server", "bad gateway", "overloaded") -> ErrorInfo(
                ErrorKind.SERVER, "Sağlayıcı sunucusunda sorun",
                "Sorun karşı tarafta; birkaç saniye sonra tekrar deneyin ya da başka bir model seçin.",
                ErrorAction.RETRY, listOf(ErrorAction.PICK_MODEL),
            )
            else -> ErrorInfo(
                ErrorKind.UNKNOWN, "İşlem tamamlanamadı",
                "",
                resume, if (hasPartialContent) listOf(ErrorAction.RETRY, ErrorAction.PICK_MODEL) else listOf(ErrorAction.PICK_MODEL),
            )
        }
    }

    /** "retry after 12s", "try again in 30 seconds", "Retry-After: 8" gibi ipuçlarından bekleme süresi. */
    fun parseRetryAfter(text: String): Int? {
        val patterns = listOf(
            Regex("""retry[- ]after[^0-9]{0,6}(\d{1,4})"""),
            Regex("""try again in\s*(\d{1,4}(?:\.\d+)?)\s*s"""),
            Regex("""(\d{1,4})\s*(?:saniye|seconds|sec)\b"""),
        )
        for (p in patterns) {
            val v = p.find(text.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            return v.toInt().coerceIn(1, 300)
        }
        return null
    }
}
