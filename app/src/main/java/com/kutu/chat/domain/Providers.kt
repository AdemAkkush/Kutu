package com.kutu.chat.domain

/** Sohbet tamamlama (chat/completions) uç noktası OpenAI biçimiyle uyumlu bir model sağlayıcısı. */
data class ProviderDef(
    val id: String,
    val name: String,
    val baseUrl: String,
    /** API anahtarının alındığı sayfa. */
    val keyUrl: String,
    val keyHint: String,
    /** Arayüzde sağlayıcıyı ayırt eden renk (ARGB). */
    val color: Long,
    val note: String = "",
    /** Yanıt uzunluğu sınırı `max_completion_tokens` ile mi gönderilir? (Bazı sağlayıcılar `max_tokens`'ı reddeder.) */
    val completionTokensParam: Boolean = false,
    /** Kart gerektirmeyen kalıcı ücretsiz katmanı var (Aralık 2026 itibarıyla). */
    val free: Boolean = false,
    /** `/models` desteklemeyen ya da listesi eksik sağlayıcılar için önerilen modeller. */
    val fallbackModels: List<String> = emptyList(),
    /** Adres hesap kimliği içerir (Cloudflare): `{account}` yer tutucusu ayarlardaki kimlikle doldurulur. */
    val needsAccountId: Boolean = false,
)

/** Bir sağlayıcıdaki bir model. NVIDIA için [key] yalın model kimliğidir (eski kayıtlarla uyum). */
data class ModelRef(val provider: String, val model: String) {
    val key: String get() = if (provider == Providers.NVIDIA) model else "$provider:$model"
    /** Kısa görünen ad: "google/gemma-4-31b-it" → "gemma-4-31b-it". */
    val display: String get() = model.substringAfterLast('/').removePrefix("models/")

    companion object {
        fun parse(key: String): ModelRef {
            val prefix = key.substringBefore(':', "")
            return if (prefix.isNotEmpty() && Providers.byId(prefix) != null && prefix != Providers.NVIDIA) {
                ModelRef(prefix, key.substringAfter(':'))
            } else ModelRef(Providers.NVIDIA, key)
        }
    }
}

object Providers {
    const val NVIDIA = "nvidia"
    const val CUSTOM = "custom"
    /** Ev bilgisayarındaki Qwen4 (`qwen4 ag` aracısı): uygulamadan başlatılıp durdurulabilir. */
    const val QWEN4 = "qwen4"
    const val CLOUDFLARE = "cloudflare"

    val presets: List<ProviderDef> = listOf(
        ProviderDef(NVIDIA, "NVIDIA Build", "https://integrate.api.nvidia.com/v1", "https://build.nvidia.com/settings/api-keys", "nvapi-…", 0xFF76B900,
            "Ücretsiz (geliştirme/deneme amaçlı), çok sayıda açık model. Yapay zekâ seslendirmesi de bu anahtarı kullanır.", free = true),
        ProviderDef("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/keys", "sk-or-…", 0xFF6467F2,
            "Tek anahtarla yüzlerce model. Adı ':free' ile biten modeller ücretsiz: dakikada 20, günde 50 istek (10 $ kredi yüklenince günde 1000).", free = true),
        ProviderDef("groq", "Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys", "gsk_…", 0xFFF55036,
            "Çok hızlı; ücretsiz: dakikada 30, günde ~1000 istek (gpt-oss-120b, Qwen…).", free = true),
        ProviderDef("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey", "AIza…", 0xFF4285F4,
            "Google AI Studio anahtarı; Gemini Flash modelleri ücretsiz (sınırlar AI Studio'da görünür; istemler Google tarafından kullanılabilir).", free = true),
        ProviderDef("zai", "Z.AI (GLM)", "https://api.z.ai/api/paas/v4", "https://z.ai/manage-apikey/apikey-list", "…", 0xFF2D5BFF,
            "GLM Flash modelleri ücretsiz (glm-4.7-flash, görsel için glm-4.6v-flash); araç çağırmayı destekler.", free = true,
            fallbackModels = listOf("glm-4.7-flash", "glm-4.5-flash", "glm-4.6v-flash")),
        ProviderDef("sambanova", "SambaNova", "https://api.sambanova.ai/v1", "https://cloud.sambanova.ai/apis", "…", 0xFFEE7624,
            "Hızlı çıkarım; ücretsiz kota küçük (model başına günde ~20 istek). Yeni hesaplarda ödeme yöntemi istenebilir.", free = true),
        ProviderDef(CLOUDFLARE, "Cloudflare Workers AI", "https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1", "https://dash.cloudflare.com/profile/api-tokens", "API token", 0xFFF38020,
            "Günde 10.000 'neuron' ücretsiz. Hesap kimliği (Account ID) ve 'Workers AI' izinli bir API token gerekir.", free = true, needsAccountId = true,
            fallbackModels = listOf("@cf/openai/gpt-oss-120b", "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/meta/llama-3.1-8b-instruct-fast")),
        ProviderDef("cohere", "Cohere", "https://api.cohere.ai/compatibility/v1", "https://dashboard.cohere.com/api-keys", "…", 0xFF39594D,
            "Deneme anahtarı ücretsiz: ayda 1000 istek, dakikada 20 (ticari kullanım için değil).", free = true,
            fallbackModels = listOf("command-a-plus-05-2026", "command-a-03-2025", "command-r-plus-08-2024")),
        ProviderDef("llm7", "LLM7", "https://api.llm7.io/v1", "https://token.llm7.io", "…", 0xFF7C3AED,
            "Ücretsiz, kayıt gerektirmeyen ağ geçidi (anahtar sınırları artırır); sınırlar değişebilir.", free = true,
            fallbackModels = listOf("default")),
        ProviderDef("openai", "OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys", "sk-…", 0xFF10A37F,
            "GPT modelleri.", completionTokensParam = true),
        ProviderDef("mistral", "Mistral", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys", "…", 0xFFFA520F, "Mistral ve Codestral modelleri (ücretli; ücretsiz API kullanımı Aralık 2026'da kaldırıldı)."),
        ProviderDef("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys", "sk-…", 0xFF4D6BFE, "DeepSeek sohbet ve düşünen modelleri."),
        ProviderDef("xai", "xAI", "https://api.x.ai/v1", "https://console.x.ai", "xai-…", 0xFF9AA0A6, "Grok modelleri."),
        ProviderDef("together", "Together AI", "https://api.together.xyz/v1", "https://api.together.ai/settings/api-keys", "…", 0xFF0F6FFF, "Açık kaynak modeller."),
        ProviderDef("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "https://cloud.cerebras.ai", "csk-…", 0xFFF15A29, "Çok hızlı çıkarım; artık yalnızca deneme kredisi (ödeme yöntemi ister)."),
        ProviderDef(QWEN4, "Qwen4 (ev bilgisayarı)", "", "", "q4-…", 0xFFC678DD,
            "Evdeki bilgisayarınızda çalışan Qwen4. Uygulamadan başlatıp durdurabilirsiniz; dışarıdan Tailscale ile bağlanılır."),
        ProviderDef(CUSTOM, "Özel / yerel sunucu", "", "", "isteğe bağlı", 0xFF8E8E93,
            "OpenAI uyumlu herhangi bir sunucu: Ollama, LM Studio, vLLM, kendi ağ geçidiniz…"),
    )

    private val byId = presets.associateBy { it.id }
    fun byId(id: String): ProviderDef? = byId[id]
    fun name(id: String): String = byId[id]?.name ?: id
}
