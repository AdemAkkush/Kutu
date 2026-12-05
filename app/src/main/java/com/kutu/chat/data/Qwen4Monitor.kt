package com.kutu.chat.data

import com.kutu.chat.data.api.Qwen4Control
import com.kutu.chat.data.api.Qwen4Phase
import com.kutu.chat.data.api.Qwen4Status
import com.kutu.chat.domain.Providers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class Qwen4State(
    val phase: Qwen4Phase = Qwen4Phase.UNKNOWN,
    val status: Qwen4Status? = null,
    /** Son kontrol/komut hatası (ulaşılamadı, anahtar yanlış, başlatılamadı…). */
    val error: String? = null,
    /** Bir başlat/durdur komutu gönderiliyor. */
    val sending: Boolean = false,
) {
    val busy: Boolean get() = sending || phase == Qwen4Phase.STARTING || phase == Qwen4Phase.STOPPING
}

/**
 * Ev bilgisayarındaki Qwen4'ün durumunu izler ve başlat/durdur komutlarını gönderir.
 * Yoklama ekran tarafından [poll] ile yapılır: yalnızca ilgili ekran açıkken çalışır, pil harcamaz.
 */
class Qwen4Monitor(private val settings: SettingsStore, private val control: Qwen4Control = Qwen4Control()) {
    private val _state = MutableStateFlow(Qwen4State())
    val state: StateFlow<Qwen4State> = _state.asStateFlow()
    private val lock = Mutex()

    private val url get() = settings.settings.value.qwen4Url
    private val key get() = settings.settings.value.keyFor(Providers.QWEN4)
    val configured: Boolean get() = url.isNotBlank() && key.isNotBlank()

    suspend fun refresh(): Qwen4State {
        if (!configured) return _state.value.also { _state.value = Qwen4State() }
        lock.withLock {
            try {
                val s = control.status(url, key)
                _state.update { it.copy(phase = s.phase, status = s, error = s.hata) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = Qwen4Phase.UNREACHABLE, error = e.message) }
            }
        }
        return _state.value
    }

    /** Ekran açık kaldıkça durumu yoklar (geçişlerde sık, sabitken seyrek). İptal edilince durur. */
    suspend fun poll() {
        while (true) {
            val s = refresh()
            delay(if (s.busy) 2_500 else if (s.phase == Qwen4Phase.ON) 20_000 else 15_000)
        }
    }

    suspend fun start(uncensored: Boolean = false): Boolean = command { control.start(url, key, uncensored) }

    suspend fun stop(): Boolean = command { control.stop(url, key) }

    /** Ayarlardaki "Bağlantıyı sına": adres → ulaşma → anahtar → model → sohbet uç noktası. */
    suspend fun diagnose(): List<com.kutu.chat.data.api.Qwen4DiagStep> = control.diagnose(url, key).also { refresh() }

    suspend fun setIdleMinutes(minutes: Int): Boolean = command { control.setIdleMinutes(url, key, minutes) }

    /** Başlatır (gerekirse) ve model hazır olana kadar bekler. Hazırsa true. */
    suspend fun startAndAwait(uncensored: Boolean = false, timeoutMs: Long = 180_000): Boolean {
        var now = refresh()
        // Kapatılırken başlat komutu reddedilir (409); önce kapanmanın bitmesini bekle.
        var waited = 0
        while (now.phase == Qwen4Phase.STOPPING && waited < 30_000) {
            delay(2_000); waited += 2_000; now = refresh()
        }
        if (now.phase == Qwen4Phase.ON && (now.status?.uncensored ?: false) == uncensored) return true
        if (now.phase != Qwen4Phase.STARTING && !start(uncensored)) return false
        return withTimeoutOrNull(timeoutMs) {
            var ready: Boolean? = null
            while (ready == null) {
                delay(2_000)
                val s = refresh()
                if (s.phase == Qwen4Phase.ON) ready = true
                // Başlatma bitti ama model açılmadı: aracı hatayı bildirir.
                else if (s.phase == Qwen4Phase.OFF && s.status?.hata != null) ready = false
            }
            ready
        } ?: run {
            _state.update { it.copy(error = "Qwen4 ${timeoutMs / 1000} sn içinde hazır olmadı.") }
            false
        }
    }

    private suspend fun command(block: suspend () -> Qwen4Status): Boolean {
        if (!configured) {
            _state.update { it.copy(error = "Qwen4 ayarlanmamış: Ayarlar → API Sağlayıcıları → Qwen4.") }
            return false
        }
        _state.update { it.copy(sending = true, error = null) }
        return try {
            val s = block()
            _state.update { it.copy(phase = s.phase, status = s, sending = false, error = s.hata) }
            true
        } catch (e: CancellationException) {
            _state.update { it.copy(sending = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(sending = false, error = e.message) }
            false
        }
    }
}
