package com.kutu.chat.domain.agent

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable
data class AdbEndpoint(
    val host: String,
    val port: Int,
    val serviceName: String = "",
    /** Uç nokta bu telefonun kendisine mi ait (kendi Wi-Fi IP'si)? */
    val isLocal: Boolean = false,
) {
    val hostPort: String get() = "$host:$port"
}

@Serializable
data class AdbDeviceInfo(
    val serial: String,
    val state: String, // device, offline, unauthorized
    val model: String = "",
    val detail: String = "",
) {
    val isReady: Boolean get() = state == "device"
}

@Serializable
data class AdbConnectionResult(
    val ok: Boolean,
    val adbInstalled: Boolean,
    val activeSerial: String = "",
    val devices: List<AdbDeviceInfo> = emptyList(),
    val discoveredEndpoints: List<AdbEndpoint> = emptyList(),
    val message: String = "",
)

@Serializable
data class AdbScreenshotPayload(
    val filePath: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val sizeKb: Int = 0,
    val serial: String = "",
    val workspacePath: String = "",
)

/**
 * Termux `android-tools` (resmi Google `adb`) + Android `NsdManager` (mDNS) tabanlı
 * Kablosuz Hata Ayıklama (Wireless Debugging) köprüsü.
 *
 * - Android 11+ cihazlarda her açılışta değişen Kablosuz Hata Ayıklama portunu (`_adb-tls-connect._tcp`)
 *   ve eşleştirme portunu (`_adb-tls-pairing._tcp`) otomatik keşfeder.
 * - Termux'ta `adb` eksikse `pkg install -y android-tools` ile otomatik kurabilir.
 * - APK kurma, Logcat/crash okuma, ekran görüntüsü alma, UI hiyerarşisi (`uiautomator`) ve güvenli `adb shell`
 *   işlemlerini tek arayüzde sunar.
 */
class AdbBridge(
    private val termux: TermuxBridge,
    private val context: Context? = null,
    private val cacheDir: File? = context?.cacheDir,
    private val discoverConnectOverride: (suspend () -> List<AdbEndpoint>)? = null,
    private val discoverPairingOverride: (suspend () -> List<AdbEndpoint>)? = null,
    /** OTG kabloyla bağlı cihazlar için uygulama içi ADB istemcisi (Termux gerektirmez). */
    val usb: com.kutu.chat.domain.agent.usb.UsbAdbManager? = null,
) {
    /** Hedef bir USB cihazıysa (ör. "usb:R58N12ABC") USB istemcisine yönlendirilir. */
    private fun usbTarget(savedTarget: String, serial: String): String? {
        val t = serial.trim().ifBlank { savedTarget.trim() }
        return if (usb != null && com.kutu.chat.domain.agent.usb.UsbAdbManager.isUsbTarget(t)) t else null
    }

    private suspend fun <T> withUsb(target: String, block: suspend (com.kutu.chat.domain.agent.usb.UsbAdbDevice, com.kutu.chat.domain.agent.usb.AdbConnection) -> T): Result<T> {
        val mgr = usb ?: return Result.failure(java.io.IOException("USB desteği yok."))
        return try {
            val (dev, conn) = mgr.connection(target)
            Result.success(withContext(Dispatchers.IO) { block(dev, conn) })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Kablo çekildiyse ya da oturum bozulduysa bir sonraki çağrıda yeniden bağlanılsın.
            if (e !is com.kutu.chat.domain.agent.usb.AdbAuthPendingException) mgr.reset()
            Result.failure(e)
        }
    }

    private fun usbFail(e: Throwable): ToolExecutionResult {
        val msg = "USB ADB: ${e.message ?: e.javaClass.simpleName}"
        return ToolExecutionResult(false, msg, msg)
    }

    suspend fun discoverConnectEndpoints(timeoutMs: Long = 2_500L, collectAll: Boolean = false): List<AdbEndpoint> {
        discoverConnectOverride?.let { return it() }
        return discoverMdnsServices(SERVICE_TYPE_CONNECT, timeoutMs, collectAll)
    }

    suspend fun discoverPairingEndpoints(timeoutMs: Long = 2_500L, collectAll: Boolean = true): List<AdbEndpoint> {
        discoverPairingOverride?.let { return it() }
        return discoverMdnsServices(SERVICE_TYPE_PAIRING, timeoutMs, collectAll)
    }

    /**
     * Termux içinde `adb` ikilisinin gerçekten çalışabildiğini doğrular (`adb version`);
     * eksikse veya `libc++` sürüm uyuşmazlığı (`CANNOT LINK EXECUTABLE`) varsa
     * [autoInstall] açıkken `libc++` ve `android-tools` paketlerini otomatik kurar/günceller.
     */
    /**
     * Tüm adb komutları buradan geçer. Termux'un kendi `adb`'si her zaman önce bulunsun diye PATH'in başına
     * Termux bin klasörü eklenir: `~/android-sdk/platform-tools/adb` Google'ın x86 ikilisidir, ARM telefonda
     * çalışmaz ve "Syntax error: \"(\" unexpected" verir. Bu önek eski köprü sürümlerinde de sorunu giderir.
     */
    private suspend fun termuxExec(
        termuxUrl: String,
        termuxToken: String,
        command: String,
        timeoutSec: Int,
        maxStdout: Int = TermuxBridge.DEFAULT_MAX_STDOUT,
    ): TermuxExecResponse = termux.exec(
        termuxUrl,
        termuxToken,
        "export PATH=\"$TERMUX_BIN:\$PATH\"; hash -r 2>/dev/null; $command",
        timeoutSec = timeoutSec,
        maxStdout = maxStdout,
    )

    /** `adb` bir kez doğrulandıktan sonra her araç çağrısında yeniden `adb version` çalıştırılmaz. */
    @Volatile private var adbVerifiedAt = 0L

    suspend fun ensureAdbInstalled(
        termuxUrl: String,
        termuxToken: String,
        autoInstall: Boolean = true,
    ): Pair<Boolean, String> {
        if (System.currentTimeMillis() - adbVerifiedAt < ADB_VERIFY_TTL_MS) return true to "adb hazır"
        val check = termuxExec(termuxUrl, termuxToken, "adb version", timeoutSec = 20)
        if (check.exitCode == 0 && check.stdout.contains("Android Debug Bridge", ignoreCase = true)) {
            adbVerifiedAt = System.currentTimeMillis()
            return true to check.stdout.trim().lines().firstOrNull().orEmpty()
        }
        adbVerifiedAt = 0L
        val checkCombined = listOf(check.stdout, check.stderr).filter { it.isNotBlank() }.joinToString("\n")
        val isLinkerError = checkCombined.contains("CANNOT LINK EXECUTABLE", ignoreCase = true) ||
            checkCombined.contains("cannot locate symbol", ignoreCase = true)
        if (isWrongArchBinary(checkCombined) && !autoInstall) {
            return false to WRONG_ARCH_HINT
        }
        if (!autoInstall) {
            val reason = if (isLinkerError) {
                "Termux'ta `adb` kütüphane sürüm uyuşmazlığı var (libc++ eski). Termux'ta `pkg upgrade -y` çalıştırın."
            } else {
                "Termux'ta `adb` (android-tools) kurulu değil."
            }
            return false to reason
        }

        // 1. Hızlı onarım/kurulum: libc++ ve android-tools paketlerini güncel sürüme al.
        val install = termuxExec(
            termuxUrl,
            termuxToken,
            "DEBIAN_FRONTEND=noninteractive pkg update -y >/dev/null 2>&1; " +
                "DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::=\"--force-confold\" libc++ android-tools && adb version",
            timeoutSec = 180,
        )
        if (install.exitCode == 0 && install.stdout.contains("Android Debug Bridge", ignoreCase = true)) {
            val ver = install.stdout.lineSequence().firstOrNull { it.contains("Android Debug Bridge", ignoreCase = true) }.orEmpty().trim()
            return true to "android-tools hazır: $ver"
        }

        // 2. Hâlâ ortak kütüphane (abseil-cpp, protobuf, openssl vb.) bağlama hatası varsa tam paket yükseltmesi yap.
        val installOut = listOf(install.stdout, install.stderr).filter { it.isNotBlank() }.joinToString("\n")
        if (installOut.contains("CANNOT LINK EXECUTABLE", ignoreCase = true) ||
            installOut.contains("cannot locate symbol", ignoreCase = true)
        ) {
            val upgrade = termuxExec(
                termuxUrl,
                termuxToken,
                "DEBIAN_FRONTEND=noninteractive apt-get upgrade -y -o Dpkg::Options::=\"--force-confold\" && adb version",
                timeoutSec = 300,
            )
            if (upgrade.exitCode == 0 && upgrade.stdout.contains("Android Debug Bridge", ignoreCase = true)) {
                val ver = upgrade.stdout.lineSequence().firstOrNull { it.contains("Android Debug Bridge", ignoreCase = true) }.orEmpty().trim()
                return true to "Termux kütüphaneleri güncellendi, adb hazır: $ver"
            }
            val upErr = listOf(upgrade.stderr, upgrade.stdout).filter { it.isNotBlank() }.joinToString("\n").trim().take(350)
            return false to "Termux kütüphane uyuşmazlığı otomatik giderilemedi. Termux'u açıp `pkg upgrade -y` çalıştırın. ($upErr)"
        }

        val err = (install.stderr.ifBlank { install.stdout }).trim().take(400)
        if (isWrongArchBinary(installOut)) return false to "$WRONG_ARCH_HINT ($err)"
        return false to "Termux'ta android-tools kurulamadı: $err"
    }

    /** Android 11+ Kablosuz Hata Ayıklama eşleştirmesi (`adb pair host:port code`). */
    suspend fun pair(
        termuxUrl: String,
        termuxToken: String,
        hostPort: String,
        pairingCode: String,
    ): Pair<Boolean, String> {
        val target = normalizeHostPort(hostPort)
            ?: return false to "Geçersiz eşleştirme adresi: '$hostPort' (örnek: 127.0.0.1:37421)"
        val code = pairingCode.trim().filter { it.isDigit() }
        if (code.length < 4) return false to "Eşleştirme kodu en az 4-6 haneli sayı olmalıdır."

        val (installed, msg) = ensureAdbInstalled(termuxUrl, termuxToken, autoInstall = true)
        if (!installed) return false to msg

        val cmd = "adb pair ${shellQuote(target)} ${shellQuote(code)}"
        val res = termuxExec(termuxUrl, termuxToken, cmd, timeoutSec = 30)
        val combined = listOf(res.stdout, res.stderr).filter { it.isNotBlank() }.joinToString("\n").trim()
        val ok = res.exitCode == 0 && combined.contains("Successfully paired", ignoreCase = true)
        return if (ok) {
            true to "Eşleştirme başarılı ($target). Şimdi 'Otomatik bul & bağlan' ile ya da cihaz listesinden bağlanabilirsiniz."
        } else {
            val low = combined.lowercase()
            val why = when {
                "wrong password" in low || "protocol fault" in low || "failed to authenticate" in low ->
                    "Kod yanlış ya da süresi dolmuş. Hedef cihazda eşleştirme penceresini yeniden açıp yeni kodu girin."
                "connection refused" in low ->
                    "Eşleştirme portu kapalı. Port her pencere açılışında değişir; hedef cihazda gösterilen IP:port'u yeniden girin ya da 'Tara'ya basın."
                "no route" in low || "timed out" in low || "unreachable" in low ->
                    "Cihaza ulaşılamıyor. İki cihaz aynı Wi-Fi'da olmalı; misafir ağı/AP izolasyonu cihazların birbirini görmesini engeller."
                else -> combined.ifBlank { "çıkış kodu ${res.exitCode}" }.take(300)
            }
            false to "Eşleştirme başarısız ($target): $why"
        }
    }

    /**
     * Belirli `host:port` hedefine bağlanır (`adb connect`). Yalnızca **bu hedef** hazır olursa başarılı sayılır;
     * başka bir cihazın bağlı olması yanlışlıkla "bağlandı" denmesine yol açmaz.
     */
    suspend fun connect(
        termuxUrl: String,
        termuxToken: String,
        hostPort: String,
    ): AdbConnectionResult {
        val target = normalizeHostPort(hostPort)
            ?: return AdbConnectionResult(
                ok = false,
                adbInstalled = true,
                message = "Geçersiz ADB adresi: '$hostPort' (örnek: 192.168.1.42:37115 ya da eski cihazlar için 192.168.1.42)",
            )
        val (installed, msg) = ensureAdbInstalled(termuxUrl, termuxToken, autoInstall = true)
        if (!installed) {
            return AdbConnectionResult(ok = false, adbInstalled = false, message = msg)
        }
        val res = termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(target)}", timeoutSec = 20)
        val devices = listDevices(termuxUrl, termuxToken)
        val entry = devices.firstOrNull { it.serial == target }
        val out = listOf(res.stdout, res.stderr).filter { it.isNotBlank() }.joinToString(" ").trim()
        return if (entry?.isReady == true) {
            AdbConnectionResult(
                ok = true,
                adbInstalled = true,
                activeSerial = entry.serial,
                devices = devices,
                message = "ADB bağlı: ${entry.serial}" + if (entry.model.isNotBlank()) " (${entry.model})" else "",
            )
        } else {
            AdbConnectionResult(
                ok = false,
                adbInstalled = true,
                devices = devices,
                message = "Bağlanılamadı ($target): " + explainConnectFailure(out, entry?.state.orEmpty(), isLocalTarget(target)),
            )
        }
    }

    /**
     * Bağlı ADB cihazını bulur; yoksa kayıtlı adresi ve mDNS (`_adb-tls-connect._tcp`) üzerinden
     * keşfedilen portları deneyerek otomatik bağlanır.
     *
     * Hedef önceliği: [preferredSerial] (ajanın istediği cihaz) → [savedTarget] (Ayarlar'da seçili cihaz) → herhangi biri.
     * Belirli bir cihaz istenmişse ve ona ulaşılamıyorsa sessizce başka bir cihaza geçilmez.
     */
    suspend fun ensureConnected(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String = "",
        preferredSerial: String = "",
        autoInstall: Boolean = true,
    ): AdbConnectionResult {
        usbTarget(savedTarget, preferredSerial)?.let { target ->
            return withUsb(target) { dev, conn ->
                AdbConnectionResult(
                    ok = true,
                    adbInstalled = true,
                    activeSerial = dev.target,
                    devices = listOf(AdbDeviceInfo(dev.target, "device", dev.label.replace(' ', '_'), "usb")),
                    message = "USB ile bağlı: ${dev.label}" + if (conn.deviceBanner.isNotBlank()) " (${conn.deviceBanner.substringBefore(';').take(40)})" else "",
                )
            }.getOrElse { e -> AdbConnectionResult(ok = false, adbInstalled = true, message = "USB ADB: ${e.message}") }
        }
        val (installed, installMsg) = ensureAdbInstalled(termuxUrl, termuxToken, autoInstall = autoInstall)
        if (!installed) {
            return AdbConnectionResult(ok = false, adbInstalled = false, message = installMsg)
        }
        val strict = preferredSerial.isNotBlank()
        val wanted = preferredSerial.trim().ifBlank { savedTarget.trim() }
        val wantedNorm = normalizeHostPort(wanted)

        fun pick(list: List<AdbDeviceInfo>): AdbDeviceInfo? {
            if (wanted.isNotBlank()) {
                list.firstOrNull { it.isReady && (it.serial == wanted || it.serial == wantedNorm) }?.let { return it }
                if (strict) return null
            }
            return list.firstOrNull { it.isReady }
        }

        fun success(dev: AdbDeviceInfo, all: List<AdbDeviceInfo>, prefix: String, discovered: List<AdbEndpoint> = emptyList()) =
            AdbConnectionResult(
                ok = true,
                adbInstalled = true,
                activeSerial = dev.serial,
                devices = all,
                discoveredEndpoints = discovered,
                message = "$prefix: ${dev.serial}" + if (dev.model.isNotBlank()) " (${dev.model})" else "",
            )

        // 1. İstenen cihaz zaten bağlı mı?
        val current = listDevices(termuxUrl, termuxToken)
        val wantedReady = if (wanted.isNotBlank()) current.firstOrNull { it.isReady && (it.serial == wanted || it.serial == wantedNorm) } else null
        if (wantedReady != null) return success(wantedReady, current, "ADB bağlı")

        // Kablosuz Hata Ayıklama portu her açılışta değişir; eski "offline" kayıtlar yeni bağlantıyı
        // karıştırmasın diye önce temizlenir.
        val stale = current.filter { !it.isReady && ':' in it.serial }
        if (stale.isNotEmpty()) {
            val cmd = stale.joinToString("; ") { "adb disconnect ${shellQuote(it.serial)}" }
            runCatching { termuxExec(termuxUrl, termuxToken, "$cmd >/dev/null 2>&1; true", timeoutSec = 10) }
        }

        // 2. İstenen/kayıtlı adres host:port ise doğrudan bağlan.
        var lastConnectOut = ""
        if (wantedNorm != null) {
            val r = termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(wantedNorm)}", timeoutSec = 12)
            lastConnectOut = listOf(r.stdout, r.stderr).joinToString(" ").trim()
            val after = listDevices(termuxUrl, termuxToken)
            after.firstOrNull { it.isReady && it.serial == wantedNorm }?.let { return success(it, after, "ADB bağlandı") }
        }

        // 3. Hedef belirtilmemişse (ya da kayıtlı hedef artık geçersizse) zaten hazır olan bir cihaz yeterli.
        if (!strict) {
            pick(current)?.let { return success(it, current, "ADB bağlı") }
        }

        // 4. mDNS ile Kablosuz Hata Ayıklama portlarını keşfet; her adayı kendi adresiyle dene.
        val discovered = runCatching { discoverConnectEndpoints(3_000L) }.getOrDefault(emptyList())
        val wantedHost = wantedNorm?.substringBeforeLast(':')
        val ordered = discovered.sortedBy { ep ->
            when {
                wantedHost != null && (ep.host == wantedHost || (ep.isLocal && isLocalTarget(wantedNorm))) -> 0
                ep.isLocal -> 1
                else -> 2
            }
        }
        for (ep in ordered) {
            if (strict && wantedHost != null && ep.host != wantedHost && !(ep.isLocal && isLocalTarget(wantedNorm))) continue
            for (cand in connectCandidates(ep)) {
                val r = termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(cand)}", timeoutSec = 8)
                lastConnectOut = listOf(r.stdout, r.stderr).joinToString(" ").trim()
                val after = listDevices(termuxUrl, termuxToken)
                val dev = after.firstOrNull { it.isReady && it.serial == cand }
                    ?: after.firstOrNull { it.isReady && ep.serviceName.isNotBlank() && it.serial.contains(ep.serviceName) }
                if (dev != null) return success(dev, after, "mDNS ile otomatik bağlandı", discovered)
            }
        }

        val finalDevices = listDevices(termuxUrl, termuxToken)
        if (!strict) pick(finalDevices)?.let { return success(it, finalDevices, "ADB bağlı", discovered) }
        val hint = when {
            strict && wanted.isNotBlank() ->
                "İstenen cihaza ($wanted) ulaşılamadı: " + explainConnectFailure(lastConnectOut, finalDevices.firstOrNull { it.serial == wantedNorm }?.state.orEmpty(), isLocalTarget(wantedNorm)) +
                    if (finalDevices.any { it.isReady }) " Bağlı cihazlar: ${finalDevices.filter { it.isReady }.joinToString { it.serial }}" else ""
            discovered.isEmpty() ->
                "Aktif Kablosuz Hata Ayıklama portu bulunamadı. Hedef cihazda Geliştirici Seçenekleri → Kablosuz Hata Ayıklama'yı açın ve iki cihazın aynı Wi-Fi ağında olduğundan emin olun. " +
                    "Eski cihazlar (Android 10 ve altı, TV) mDNS'te görünmez: IP adresini elle girin (port verilmezse 5555)."
            else ->
                "Keşfedilen portlara (${discovered.joinToString { it.hostPort }}) bağlanılamadı: " +
                    explainConnectFailure(lastConnectOut, "", discovered.all { it.isLocal })
        }
        return AdbConnectionResult(
            ok = false,
            adbInstalled = true,
            devices = finalDevices,
            discoveredEndpoints = discovered,
            message = hint,
        )
    }

    /** Bir mDNS uç noktası için denenecek `adb connect` adresleri: bu telefonsa önce 127.0.0.1, değilse kendi IP'si. */
    private fun connectCandidates(ep: AdbEndpoint): List<String> = buildList {
        if (ep.isLocal) add("127.0.0.1:${ep.port}")
        if (ep.host.isNotBlank() && ep.host != "127.0.0.1") add(ep.hostPort)
        // Yerel IP tespiti yanılmış olabilir (IPv6, VPN); bu port yerelde açıksa zaten aynı cihazdır.
        if (!ep.isLocal) add("127.0.0.1:${ep.port}")
    }.distinct()

    /** Hedef adres bu telefonu mu gösteriyor (127.0.0.1 ya da telefonun kendi Wi-Fi IP'si)? */
    fun isLocalTarget(hostPort: String?): Boolean {
        val host = hostPort?.substringBeforeLast(':')?.trim('[', ']') ?: return false
        return host == "127.0.0.1" || host == "localhost" || host in localAddresses()
    }

    private fun localAddresses(): Set<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .toSet()
    }.getOrDefault(emptySet())

    suspend fun listDevices(termuxUrl: String, termuxToken: String): List<AdbDeviceInfo> {
        val res = termuxExec(termuxUrl, termuxToken, "adb devices -l", timeoutSec = 15)
        if (res.exitCode != 0) return emptyList()
        return parseDevicesOutput(res.stdout)
    }

    suspend fun installApk(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String,
        apkPath: String,
        launchPackage: String = "",
        launchActivity: String = "",
        grantPermissions: Boolean = true,
        allowDowngrade: Boolean = false,
        serial: String = "",
    ): ToolExecutionResult {
        usbTarget(savedTarget, serial)?.let { target ->
            return usbInstall(target, termuxUrl, termuxToken, apkPath.trim(), launchPackage, launchActivity, grantPermissions, allowDowngrade)
        }
        val conn = ensureConnected(termuxUrl, termuxToken, savedTarget, preferredSerial = serial)
        if (!conn.ok) return ToolExecutionResult(false, conn.message, conn.message)

        val resolvedPath = apkPath.trim()
        if (resolvedPath.isBlank()) return ToolExecutionResult(false, "apk_path boş olamaz.", "apk_path boş.")

        val flags = buildList {
            add("-r")
            if (allowDowngrade) add("-d")
            if (grantPermissions) add("-g")
        }.joinToString(" ")

        // `~/` desteği için tilda başlangıcını $HOME ile güvenli aç.
        val pathExpr = shellPathExpr(resolvedPath)
        val installCmd = "if [ ! -f $pathExpr ]; then echo 'ERROR: APK dosyası bulunamadı: '$pathExpr; exit 2; fi; " +
            "adb -s ${shellQuote(conn.activeSerial)} install $flags $pathExpr"
        val res = termuxExec(termuxUrl, termuxToken, installCmd, timeoutSec = 180)
        val combined = buildString {
            append("ADB (${conn.activeSerial}) install · çıkış=${res.exitCode} (${res.durationMs} ms)\n")
            if (res.stdout.isNotBlank()) append(res.stdout.trimEnd()).append('\n')
            if (res.stderr.isNotBlank()) append("[stderr]\n").append(res.stderr.trimEnd()).append('\n')
        }.trim()
        val installOk = res.exitCode == 0 && combined.contains("Success", ignoreCase = true)

        if (!installOk) {
            return ToolExecutionResult(false, combined, combined.take(4000))
        }

        val pkg = launchPackage.trim()
        if (pkg.isBlank()) {
            return ToolExecutionResult(true, combined, combined.take(4000))
        }

        val launchCmd = if (launchActivity.isNotBlank()) {
            val comp = if ('/' in launchActivity) launchActivity else "$pkg/$launchActivity"
            "adb -s ${shellQuote(conn.activeSerial)} shell am start -n ${shellQuote(comp)}"
        } else {
            "adb -s ${shellQuote(conn.activeSerial)} shell monkey -p ${shellQuote(pkg)} -c android.intent.category.LAUNCHER 1"
        }
        val launchRes = termuxExec(termuxUrl, termuxToken, launchCmd, timeoutSec = 25)
        val launchOut = listOf(launchRes.stdout, launchRes.stderr).filter { it.isNotBlank() }.joinToString("\n").trim()
        val full = "$combined\n\nUygulama başlatıldı ($pkg · çıkış=${launchRes.exitCode}):\n$launchOut".trim()
        return ToolExecutionResult(true, full, full.take(4000))
    }

    suspend fun logcat(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String,
        packageName: String = "",
        crashOnly: Boolean = false,
        filter: String = "",
        lines: Int = 120,
        clearFirst: Boolean = false,
        serial: String = "",
    ): ToolExecutionResult {
        usbTarget(savedTarget, serial)?.let { target ->
            val cmd = deviceLogcatCommand(packageName, crashOnly, filter, lines.coerceIn(10, 400), clearFirst)
            return withUsb(target) { dev, conn ->
                val r = conn.shell(cmd, 30_000)
                val body = r.output.trim().ifBlank { "(Eşleşen logcat satırı bulunamadı.)" }
                val trimmed = if (body.length > 14_000) "...[kısaltıldı]...\n" + body.takeLast(14_000) else body
                val header = "ADB Logcat (USB · ${dev.label}" + (if (packageName.isNotBlank()) " · $packageName" else "") +
                    (if (crashOnly) " · crash" else "") + ")\n"
                ToolExecutionResult(true, header + trimmed, (header + trimmed).take(5000))
            }.getOrElse(::usbFail)
        }
        val conn = ensureConnected(termuxUrl, termuxToken, savedTarget, preferredSerial = serial)
        if (!conn.ok) return ToolExecutionResult(false, conn.message, conn.message)

        val safeLines = lines.coerceIn(10, 400)
        val s = shellQuote(conn.activeSerial)
        val cmd = buildString {
            if (clearFirst) {
                append("adb -s $s logcat -c && echo 'Logcat tamponu temizlendi.'")
                return@buildString
            }
            if (crashOnly) {
                append("adb -s $s logcat -b crash -d -t $safeLines -v threadtime")
                if (packageName.isNotBlank()) {
                    append(" | grep -i -E ${shellQuote(packageName + "|FATAL EXCEPTION|AndroidRuntime|Caused by|at ")} || true")
                }
            } else if (packageName.isNotBlank()) {
                val pkgQ = shellQuote(packageName.trim())
                append("PID=\$(adb -s $s shell pidof -s $pkgQ 2>/dev/null | tr -d '\\r\\n'); ")
                append("if [ -n \"\$PID\" ]; then ")
                append("adb -s $s logcat -d --pid=\"\$PID\" -t $safeLines -v threadtime; ")
                append("else ")
                append("adb -s $s logcat -d -t ${safeLines * 3} -v threadtime | grep -i -E ${shellQuote(packageName.trim() + "|AndroidRuntime|FATAL EXCEPTION")} | tail -n $safeLines; ")
                append("fi")
            } else {
                append("adb -s $s logcat -d -t $safeLines -v threadtime")
            }
            if (filter.isNotBlank()) {
                append(" | grep -i -E ${shellQuote(filter.trim())} | tail -n $safeLines || true")
            }
        }

        val res = termuxExec(termuxUrl, termuxToken, cmd, timeoutSec = 30)
        val body = res.stdout.trim().ifBlank { res.stderr.trim() }.ifBlank { "(Eşleşen logcat satırı bulunamadı.)" }
        val trimmed = if (body.length > 14_000) "...[kısaltıldı]...\n" + body.takeLast(14_000) else body
        val header = "ADB Logcat (${conn.activeSerial}" +
            (if (packageName.isNotBlank()) " · $packageName" else "") +
            (if (crashOnly) " · crash" else "") + ")\n"
        return ToolExecutionResult(
            ok = res.exitCode == 0 || clearFirst,
            modelOutput = header + trimmed,
            displayOutput = (header + trimmed).take(5000),
        )
    }

    suspend fun uiTree(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String,
        includeAll: Boolean = false,
        serial: String = "",
    ): ToolExecutionResult {
        usbTarget(savedTarget, serial)?.let { target ->
            return withUsb(target) { dev, conn ->
                val r = conn.shell("uiautomator dump /data/local/tmp/kutu_ui.xml >/dev/null 2>&1 && cat /data/local/tmp/kutu_ui.xml", 30_000)
                if (!r.output.contains("<hierarchy")) {
                    val err = "UI ağacı okunamadı: ${r.output.trim().take(500)}"
                    ToolExecutionResult(false, err, err)
                } else {
                    val text = "ADB UI Ağacı (USB · ${dev.label}):\n" + parseUiHierarchy(r.output, includeAll = includeAll)
                    ToolExecutionResult(true, text, text.take(5000))
                }
            }.getOrElse(::usbFail)
        }
        val conn = ensureConnected(termuxUrl, termuxToken, savedTarget, preferredSerial = serial)
        if (!conn.ok) return ToolExecutionResult(false, conn.message, conn.message)

        val s = shellQuote(conn.activeSerial)
        val cmd = "adb -s $s shell uiautomator dump /data/local/tmp/kutu_ui.xml >/dev/null 2>&1 && " +
            "adb -s $s shell cat /data/local/tmp/kutu_ui.xml"
        val res = termuxExec(termuxUrl, termuxToken, cmd, timeoutSec = 30)
        if (res.exitCode != 0 || !res.stdout.contains("<hierarchy")) {
            val err = "UI ağacı okunamadı: ${(res.stderr.ifBlank { res.stdout }).trim().take(500)}"
            return ToolExecutionResult(false, err, err)
        }
        val compact = parseUiHierarchy(res.stdout, includeAll = includeAll)
        val header = "ADB UI Ağacı (${conn.activeSerial}):\n"
        return ToolExecutionResult(
            ok = true,
            modelOutput = header + compact,
            displayOutput = (header + compact).take(5000),
        )
    }

    suspend fun screenshot(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String,
        serial: String = "",
    ): Pair<ToolExecutionResult, AdbScreenshotPayload?> = withContext(Dispatchers.IO) {
        usbTarget(savedTarget, serial)?.let { target ->
            return@withContext withUsb(target) { dev, conn ->
                // USB'de ikili veri doğrudan gelir; base64'e gerek yok.
                val png = conn.runService("exec:screencap -p", timeoutMs = 30_000)
                if (png.size < 100 || png[1] != 'P'.code.toByte() || png[2] != 'N'.code.toByte()) {
                    val err = "Ekran görüntüsü alınamadı: ${String(png.take(300).toByteArray()).trim()}"
                    ToolExecutionResult(false, err, err) to null
                } else {
                    saveScreenshot(png, dev.target)
                }
            }.getOrElse { usbFail(it) to null }
        }
        val conn = ensureConnected(termuxUrl, termuxToken, savedTarget, preferredSerial = serial)
        if (!conn.ok) {
            return@withContext ToolExecutionResult(false, conn.message, conn.message) to null
        }

        val s = shellQuote(conn.activeSerial)
        val cmd = "adb -s $s exec-out screencap -p | base64 | tr -d '\\n'"
        val res = termuxExec(termuxUrl, termuxToken, cmd, timeoutSec = 35, maxStdout = TermuxBridge.MAX_STDOUT_LIMIT)
        val b64 = res.stdout.trim()
        if (res.exitCode != 0 || b64.length < 100) {
            val err = "Ekran görüntüsü alınamadı: ${(res.stderr.ifBlank { res.stdout }).trim().take(400)}"
            return@withContext ToolExecutionResult(false, err, err) to null
        }
        // Eski (v1) köprü stdout'u 16 KB'de keser; PNG imzası olmadan gelen veri bozuktur.
        if (res.truncated || !b64.startsWith(PNG_BASE64_PREFIX)) {
            val err = "Ekran görüntüsü verisi eksik geldi (Termux köprüsü büyük çıktıları kesiyor). " +
                "Ayarlar → Termux → kurulum komutunu yeniden çalıştırarak köprüyü v${TermuxBridge.BRIDGE_VERSION} sürümüne güncelleyin."
            return@withContext ToolExecutionResult(false, err, err) to null
        }

        val pngBytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
        if (pngBytes == null || pngBytes.size < 100) {
            val err = "Ekran görüntüsü verisi çözümlenemedi."
            return@withContext ToolExecutionResult(false, err, err) to null
        }
        saveScreenshot(pngBytes, conn.activeSerial)
    }

    /** PNG'yi küçültüp JPEG olarak önbelleğe kaydeder; model ve arayüz için sonuç üretir. */
    private fun saveScreenshot(pngBytes: ByteArray, serialLabel: String): Pair<ToolExecutionResult, AdbScreenshotPayload?> {
        val outDir = File(cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp"), "adb_screenshots").apply { mkdirs() }
        // Eski ekran görüntülerinden en son 15'ini tut, önbellek şişmesin.
        outDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(15)?.forEach { runCatching { it.delete() } }

        val outFile = File(outDir, "adb_${System.currentTimeMillis()}.jpg")
        var width = 0
        var height = 0
        val savedBytes: ByteArray = try {
            val bmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            if (bmp == null && context != null) {
                val err = "Ekran görüntüsü çözümlenemedi (PNG bozuk). Cihaz ekranı kilitli ya da güvenli (FLAG_SECURE) bir ekran olabilir."
                return ToolExecutionResult(false, err, err) to null
            }
            if (bmp != null) {
                width = bmp.width
                height = bmp.height
                val maxW = 900
                val scaled = if (bmp.width > maxW) {
                    val h = (bmp.height.toFloat() * maxW / bmp.width).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(bmp, maxW, h, true).also { bmp.recycle() }
                } else bmp
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                scaled.recycle()
                baos.toByteArray()
            } else {
                pngBytes
            }
        } catch (_: Throwable) {
            pngBytes
        }
        outFile.writeBytes(savedBytes)
        val sizeKb = (savedBytes.size / 1024).coerceAtLeast(1)
        val payload = AdbScreenshotPayload(
            filePath = outFile.absolutePath,
            width = width,
            height = height,
            sizeKb = sizeKb,
            serial = serialLabel,
        )
        val displayJson = com.kutu.chat.data.api.NvidiaApi.JSON.encodeToString(AdbScreenshotPayload.serializer(), payload)
        val modelText = buildString {
            append("Ekran görüntüsü alındı ($serialLabel): ${width}x${height} px, ${sizeKb} KB.\n")
            append("Yerel dosya: ${outFile.absolutePath}\n")
            append("İpucu: Ekrandaki düğmelerin tam koordinatlarını ve metinlerini görmek için `adb_ui_tree` aracını da kullanabilirsin.")
        }
        return ToolExecutionResult(ok = true, modelOutput = modelText, displayOutput = displayJson) to payload
    }

    suspend fun shell(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String,
        command: String,
        timeoutSec: Int = 45,
        serial: String = "",
    ): ToolExecutionResult {
        val clean = command.trim()
        checkDangerousAdbShell(clean)?.let {
            return ToolExecutionResult(false, it, it)
        }
        usbTarget(savedTarget, serial)?.let { target ->
            return withUsb(target) { dev, conn ->
                val r = conn.shell(clean, timeoutSec.coerceIn(5, 180) * 1000)
                val text = "ADB Shell (USB · ${dev.label}) · çıkış=${r.exitCode}" + if (r.output.isNotBlank()) "\n" + r.output else ""
                ToolExecutionResult(r.exitCode == 0, text.take(14_000), text.take(5_000))
            }.getOrElse(::usbFail)
        }
        val conn = ensureConnected(termuxUrl, termuxToken, savedTarget, preferredSerial = serial)
        if (!conn.ok) return ToolExecutionResult(false, conn.message, conn.message)

        val s = shellQuote(conn.activeSerial)
        val cmd = "adb -s $s shell ${shellQuote(clean)}"
        val res = termuxExec(termuxUrl, termuxToken, cmd, timeoutSec = timeoutSec.coerceIn(5, 180))
        val header = "ADB Shell (${conn.activeSerial}) · çıkış=${res.exitCode} (${res.durationMs} ms)" +
            if (res.timedOut) " [zaman aşımı]" else ""
        val combined = buildString {
            append(header)
            if (res.stdout.isNotBlank()) append('\n').append(res.stdout.trimEnd())
            if (res.stderr.isNotBlank()) append("\n[stderr]\n").append(res.stderr.trimEnd())
        }
        return ToolExecutionResult(
            ok = res.exitCode == 0 && !res.timedOut,
            modelOutput = combined.take(14_000),
            displayOutput = combined.take(5_000),
        )
    }

    /**
     * USB üzerinden APK kurar: `cmd package install -S <boyut>` akışına dosya baytları yazılır (Android 7+).
     * APK uygulamanın okuyabildiği bir yerde (proje klasörü) olmalı; Termux'un özel klasöründeyse köprü üzerinden okunur.
     */
    private suspend fun usbInstall(
        target: String,
        termuxUrl: String,
        termuxToken: String,
        apkPath: String,
        launchPackage: String,
        launchActivity: String,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
    ): ToolExecutionResult {
        if (apkPath.isBlank()) return ToolExecutionResult(false, "apk_path boş olamaz.", "apk_path boş.")
        val local = File(apkPath)
        val bytes: ByteArray = when {
            local.isFile && local.canRead() -> withContext(Dispatchers.IO) { local.readBytes() }
            termuxUrl.isNotBlank() -> {
                // Termux klasöründeki APK'yı köprüden base64 olarak al (en fazla ~6 MB).
                val r = runCatching {
                    termuxExec(termuxUrl, termuxToken, "base64 ${shellPathExpr(apkPath)} | tr -d '\\n'", 60, TermuxBridge.MAX_STDOUT_LIMIT)
                }.getOrNull()
                val decoded = r?.takeIf { it.exitCode == 0 && !it.truncated }?.let { runCatching { Base64.decode(it.stdout.trim(), Base64.DEFAULT) }.getOrNull() }
                decoded ?: return ToolExecutionResult(
                    false,
                    "APK okunamadı: $apkPath. USB kurulumu için APK'yı proje klasörüne kopyalayın (ör. Termux'ta: cp app-debug.apk <proje>/).",
                    "APK okunamadı: $apkPath",
                )
            }
            else -> return ToolExecutionResult(false, "APK bulunamadı: $apkPath", "APK bulunamadı: $apkPath")
        }
        val flags = buildList {
            add("-r")
            if (allowDowngrade) add("-d")
            if (grantPermissions) add("-g")
        }.joinToString(" ")
        return withUsb(target) { dev, conn ->
            val t0 = System.currentTimeMillis()
            val out = String(conn.runService("exec:cmd package install -S ${bytes.size} $flags", timeoutMs = 180_000, input = bytes)).trim()
            val ok = out.contains("Success", ignoreCase = true)
            var text = "ADB (USB · ${dev.label}) install · ${bytes.size / 1024} KB · ${System.currentTimeMillis() - t0} ms\n$out"
            if (!ok && out.contains("Unknown command", ignoreCase = true)) {
                text += "\nBu cihazda akışlı kurulum desteklenmiyor (Android 7 öncesi)."
            }
            if (ok && launchPackage.isNotBlank()) {
                val launch = if (launchActivity.isNotBlank()) {
                    val comp = if ('/' in launchActivity) launchActivity else "$launchPackage/$launchActivity"
                    "am start -n ${shellQuote(comp)}"
                } else {
                    "monkey -p ${shellQuote(launchPackage)} -c android.intent.category.LAUNCHER 1"
                }
                val r = conn.shell(launch, 25_000)
                text += "\n\nUygulama başlatıldı ($launchPackage · çıkış=${r.exitCode}):\n${r.output}"
            }
            ToolExecutionResult(ok, text.take(4000), text.take(4000))
        }.getOrElse(::usbFail)
    }

    /** Cihazın kendi kabuğunda çalışan logcat komutu (USB için; `adb -s` öneki olmadan). */
    private fun deviceLogcatCommand(packageName: String, crashOnly: Boolean, filter: String, n: Int, clearFirst: Boolean): String = buildString {
        if (clearFirst) {
            append("logcat -c && echo 'Logcat tamponu temizlendi.'")
            return@buildString
        }
        val pkg = packageName.trim()
        when {
            crashOnly -> {
                append("logcat -b crash -d -t $n -v threadtime")
                if (pkg.isNotBlank()) append(" | grep -i -E ${shellQuote("$pkg|FATAL EXCEPTION|AndroidRuntime|Caused by|at ")}")
            }
            pkg.isNotBlank() -> {
                append("PID=\$(pidof -s ${shellQuote(pkg)}); ")
                append("if [ -n \"\$PID\" ]; then logcat -d --pid=\$PID -t $n -v threadtime; ")
                append("else logcat -d -t ${n * 3} -v threadtime | grep -i -E ${shellQuote("$pkg|AndroidRuntime|FATAL EXCEPTION")} | tail -n $n; fi")
            }
            else -> append("logcat -d -t $n -v threadtime")
        }
        if (filter.isNotBlank()) append(" | grep -i -E ${shellQuote(filter.trim())} | tail -n $n")
    }

    // ---- Android NsdManager (mDNS) Kablosuz Hata Ayıklama Keşfi ----

    private suspend fun discoverMdnsServices(serviceType: String, timeoutMs: Long, collectAll: Boolean = false): List<AdbEndpoint> = withContext(Dispatchers.IO) {
        val local = localAddresses()
        val ctx = context ?: return@withContext emptyList()
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return@withContext emptyList()
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching {
            wifi?.createMulticastLock("kutu-adb-mdns")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        }.getOrNull()

        val found = java.util.concurrent.CopyOnWriteArrayList<AdbEndpoint>()
        val seenKeys = java.util.Collections.synchronizedSet(HashSet<String>())
        val firstHit = CompletableDeferred<Unit>()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val activeCallbacks = java.util.concurrent.CopyOnWriteArrayList<Any>()
        // NsdManager geri çağrıları kendi arka plan iş parçacığından gelir; kapatılan bir ExecutorService
        // kullanıldığında geciken onServiceInfoCallbackUnregistered / onServiceLost olayları
        // RejectedExecutionException fırlatıp uygulamayı çökertebilir. Bu yüzden asla reddetmeyen
        // doğrudan güvenli yürütücü kullanılır.
        val safeExecutor = java.util.concurrent.Executor { cmd -> runCatching { cmd.run() } }

        fun addFound(host: String, port: Int, name: String) {
            if (port > 0 && seenKeys.add("$host:$port")) {
                found.add(AdbEndpoint(host, port, name, isLocal = host == "127.0.0.1" || host in local))
                firstHit.complete(Unit)
            }
        }

        // Android 13 ve altında NsdManager aynı anda tek bir resolveService çağrısını kabul eder
        // (FAILURE_ALREADY_ACTIVE); bu yüzden ağdaki ikinci cihaz kaybolurdu. Çözümlemeler sıraya alınır.
        val resolveQueue = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        lateinit var resolveNext: () -> Unit
        val legacyListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                synchronized(resolveQueue) { resolving = false }
                resolveNext()
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                if (!closed.get()) runCatching {
                    @Suppress("DEPRECATION")
                    addFound(info.host?.hostAddress?.substringBefore('%') ?: "127.0.0.1", info.port, info.serviceName.orEmpty())
                }
                synchronized(resolveQueue) { resolving = false }
                resolveNext()
            }
        }
        resolveNext = {
            val next = synchronized(resolveQueue) {
                if (resolving || closed.get()) null else resolveQueue.removeFirstOrNull()?.also { resolving = true }
            }
            if (next != null) {
                @Suppress("DEPRECATION")
                runCatching { nsd.resolveService(next, legacyListener) }.onFailure {
                    synchronized(resolveQueue) { resolving = false }
                }
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                firstHit.complete(Unit)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (closed.get()) return
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val cb = object : NsdManager.ServiceInfoCallback {
                            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                            override fun onServiceUpdated(info: NsdServiceInfo) {
                                if (closed.get()) return
                                runCatching {
                                    val addr = info.hostAddresses.firstOrNull { it is java.net.Inet4Address && !it.isLinkLocalAddress }
                                        ?: info.hostAddresses.firstOrNull { !it.isLinkLocalAddress }
                                        ?: info.hostAddresses.firstOrNull()
                                    addFound(addr?.hostAddress?.substringBefore('%') ?: "127.0.0.1", info.port, info.serviceName.orEmpty())
                                }
                            }
                            override fun onServiceLost() = Unit
                            override fun onServiceInfoCallbackUnregistered() = Unit
                        }
                        if (!closed.get()) {
                            activeCallbacks.add(cb)
                            nsd.registerServiceInfoCallback(serviceInfo, safeExecutor, cb)
                        }
                    } else {
                        synchronized(resolveQueue) { resolveQueue.addLast(serviceInfo) }
                        resolveNext()
                    }
                }
            }
        }

        try {
            runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener) }
            // İlk sonuç gelince kısa bir ek bekleme yapıp diğer arayüzleri de topla; toplam süre timeoutMs'i aşmaz.
            withTimeoutOrNull(timeoutMs) {
                firstHit.await()
                // Ayarlar'daki taramada ağdaki tüm cihazları toplamak için süre sonuna kadar beklenir;
                // otomatik bağlanmada ilk sonuçtan sonra diğer cihazların gelmesi için kısa bir pay bırakılır.
                kotlinx.coroutines.delay(if (collectAll) timeoutMs else 900)
            }
        } finally {
            closed.set(true)
            runCatching { nsd.stopServiceDiscovery(discoveryListener) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                for (cb in activeCallbacks) {
                    runCatching { nsd.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback) }
                }
            }
            activeCallbacks.clear()
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        found.toList()
    }

    private fun pickReadyDevice(devices: List<AdbDeviceInfo>, preferredSerial: String): AdbDeviceInfo? {
        if (preferredSerial.isNotBlank()) {
            devices.firstOrNull { it.isReady && it.serial == preferredSerial }?.let { return it }
        }
        return devices.firstOrNull { it.isReady }
    }

    companion object {
        /** Base64 kodlu PNG dosyasının değişmez başlangıcı ("\x89PNG\r\n\x1a\n"). */
        const val PNG_BASE64_PREFIX = "iVBORw0KGgo"
        const val TERMUX_BIN = "/data/data/com.termux/files/usr/bin"
        const val WRONG_ARCH_HINT = "Bulunan adb bu telefonun işlemcisine uygun değil (~/android-sdk/platform-tools/adb masaüstü/x86 sürümü). " +
            "Termux'ta şunu çalıştırın: pkg install -y android-tools && rm -f ~/android-sdk/platform-tools/adb"

        /** `adb connect` çıktısını ve cihaz durumunu kullanıcıya ne yapacağını söyleyen bir cümleye çevirir. */
        fun explainConnectFailure(output: String, state: String, localTarget: Boolean): String {
            val o = output.lowercase()
            return when {
                state == "unauthorized" ->
                    "Hedef cihaz bu telefona henüz izin vermedi. Hedef cihazın ekranındaki 'USB hata ayıklamaya izin ver' penceresini onaylayın."
                "failed to authenticate" in o || "authentication" in o ->
                    "Cihaz bu telefonla eşleştirilmemiş. 'İlk Eşleştirme' bölümünden hedef cihazın 6 haneli koduyla bir kez eşleştirin."
                "connection refused" in o ->
                    if (localTarget) "Port kapalı; Kablosuz Hata Ayıklama kapanmış ya da port değişmiş olabilir. 'Otomatik bul & bağlan'ı deneyin."
                    else "Port kapalı. Hedef cihazda Kablosuz Hata Ayıklama açık mı? Port her açılışta değişir; ekranında görünen 'IP adresi ve bağlantı noktası'nı girin. Eski cihazlarda önce USB ile 'adb tcpip 5555' gerekir."
                "no route" in o || "unreachable" in o || "timed out" in o || "timeout" in o ->
                    "Cihaza ağ üzerinden ulaşılamıyor. İki cihaz aynı Wi-Fi ağında olmalı; misafir ağları ve bazı modemlerdeki 'AP/istemci izolasyonu' cihazların birbirini görmesini engeller. VPN açıksa kapatın."
                state == "offline" ->
                    "Cihaz 'offline' görünüyor. Hedef cihazda Kablosuz Hata Ayıklama'yı kapatıp açın, sonra yeniden bağlanın."
                output.isNotBlank() -> output.take(250)
                else -> "Cihaz hazır değil; Kablosuz Hata Ayıklama açık ve eşleştirilmiş olmalı."
            }
        }

        /** mDNS servis adından okunabilir cihaz adı: "adb-R58N12ABC-xYz12" → "R58N12ABC". */
        fun deviceLabel(serviceName: String): String =
            serviceName.removePrefix("adb-").substringBeforeLast('-').ifBlank { serviceName }

        /** x86 ikilisini ARM'de çalıştırınca kabuğun verdiği hatalar. */
        fun isWrongArchBinary(output: String): Boolean {
            val o = output.lowercase()
            return "exec format error" in o || ("syntax error" in o && "unexpected" in o && "adb" in o) ||
                "not executable: 64-bit elf" in o || "not executable: 32-bit elf" in o
        }
        private const val ADB_VERIFY_TTL_MS = 10 * 60 * 1000L
        const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
        const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."

        fun developerOptionsIntent(): Intent =
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun normalizeHostPort(raw: String): String? {
            val s = raw.trim().removePrefix("adb://").removePrefix("tcp://")
            if (s.isBlank()) return null
            // Sadece port numarası girildiyse 127.0.0.1:<port> olarak tamamla.
            if (s.all { it.isDigit() }) {
                val port = s.toIntOrNull() ?: return null
                return if (port in 1..65535) "127.0.0.1:$port" else null
            }
            // Yalnızca IPv4 girildiyse klasik `adb tcpip` portu 5555 varsayılır (Android 10 ve altı, TV'ler).
            if (Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(s)) return "$s:5555"
            val idx = s.lastIndexOf(':')
            if (idx <= 0 || idx == s.lastIndex) return null
            val host = s.substring(0, idx).trim()
            val port = s.substring(idx + 1).trim().toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            if (!host.matches(Regex("^[a-zA-Z0-9._\\-\\[\\]:]+$"))) return null
            return "$host:$port"
        }

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

        fun shellPathExpr(path: String): String =
            if (path.startsWith("~/")) "\"\$HOME/${path.removePrefix("~/").replace("\"", "\\\"")}\""
            else shellQuote(path)

        /** `adb devices -l` çıktısını yapısal listeye çevirir. */
        fun parseDevicesOutput(output: String): List<AdbDeviceInfo> {
            val list = ArrayList<AdbDeviceInfo>()
            for (raw in output.lineSequence()) {
                val line = raw.trim()
                if (line.isBlank() || line.startsWith("List of devices") || line.startsWith("*")) continue
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 2) continue
                val serial = parts[0]
                val state = parts[1]
                val detail = if (parts.size > 2) parts.drop(2).joinToString(" ") else ""
                val model = parts.firstOrNull { it.startsWith("model:") }?.removePrefix("model:").orEmpty()
                list.add(AdbDeviceInfo(serial = serial, state = state, model = model, detail = detail))
            }
            return list
        }

        /**
         * `uiautomator dump` XML çıktısını model için kompakt, tıklanabilir koordinatlı listeye dönüştürür.
         */
        fun parseUiHierarchy(xml: String, includeAll: Boolean = false, maxItems: Int = 110): String {
            val nodeRegex = Regex("<node\\b([^>]*)/?>")
            val attrRegex = Regex("""([a-zA-Z0-9_\-:]+)="([^"]*)"""")
            val boundsRegex = Regex("""\[(\d+),(\d+)]\[(\d+),(\d+)]""")
            val rows = ArrayList<String>()

            for (m in nodeRegex.findAll(xml)) {
                if (rows.size >= maxItems) break
                val attrs = HashMap<String, String>()
                for (a in attrRegex.findAll(m.groupValues[1])) {
                    attrs[a.groupValues[1]] = a.groupValues[2]
                        .replace("&amp;", "&")
                        .replace("&quot;", "\"")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                }
                val text = attrs["text"].orEmpty().trim()
                val desc = attrs["content-desc"].orEmpty().trim()
                val resId = attrs["resource-id"].orEmpty().substringAfterLast('/').trim()
                val cls = attrs["class"].orEmpty().substringAfterLast('.').trim()
                val clickable = attrs["clickable"] == "true"
                val scrollable = attrs["scrollable"] == "true"
                val focused = attrs["focused"] == "true"
                val checked = attrs["checked"] == "true"
                val bounds = attrs["bounds"].orEmpty()

                val hasMeaning = text.isNotBlank() || desc.isNotBlank() || clickable || scrollable || resId.isNotBlank()
                if (!includeAll && !hasMeaning) continue

                val bMatch = boundsRegex.find(bounds)
                val coordPart = if (bMatch != null) {
                    val x1 = bMatch.groupValues[1].toIntOrNull() ?: 0
                    val y1 = bMatch.groupValues[2].toIntOrNull() ?: 0
                    val x2 = bMatch.groupValues[3].toIntOrNull() ?: 0
                    val y2 = bMatch.groupValues[4].toIntOrNull() ?: 0
                    val cx = (x1 + x2) / 2
                    val cy = (y1 + y2) / 2
                    "@($cx,$cy)"
                } else ""

                val flags = buildList {
                    if (clickable) add("clickable")
                    if (scrollable) add("scrollable")
                    if (focused) add("focused")
                    if (checked) add("checked")
                }.joinToString(",")

                val label = buildString {
                    if (cls.isNotBlank()) append(cls)
                    if (text.isNotBlank()) append(" \"${text.take(60)}\"")
                    if (desc.isNotBlank() && desc != text) append(" desc=\"${desc.take(50)}\"")
                    if (resId.isNotBlank()) append(" id=$resId")
                    if (flags.isNotBlank()) append(" [$flags]")
                    if (coordPart.isNotBlank()) append(" $coordPart")
                }.trim()
                if (label.isNotBlank()) {
                    rows.add("${rows.size + 1}. $label")
                }
            }
            return if (rows.isEmpty()) "(UI öğesi bulunamadı.)" else rows.joinToString("\n").take(8_000)
        }

        private val DANGEROUS_ADB_PATTERNS = listOf(
            Regex("""\brm\s+-[a-zA-Z]*r[a-zA-Z]*f[a-zA-Z]*\s+/($|\s|system|data|vendor|sdcard\b)"""),
            Regex("""\breboot\s+(bootloader|recovery|fastboot|edl)\b""", RegexOption.IGNORE_CASE),
            Regex("""\b(fastboot|mkfs|wipe_data|format)\b""", RegexOption.IGNORE_CASE),
            Regex("""\bdd\s+if=.*of=/dev/""", RegexOption.IGNORE_CASE),
            Regex("""\bpm\s+uninstall\b.*\b(com\.android\.|android\.|com\.google\.android\.gms|com\.kutu\.chat)\b""", RegexOption.IGNORE_CASE),
            Regex("""\bsettings\s+put\s+global\s+adb_enabled\s+0\b""", RegexOption.IGNORE_CASE),
        )

        fun checkDangerousAdbShell(command: String): String? {
            if (command.isBlank()) return "ADB shell komutu boş olamaz."
            ShellRunner.checkDangerous(command)?.let { return it }
            for (p in DANGEROUS_ADB_PATTERNS) {
                if (p.containsMatchIn(command)) {
                    return "Güvenlik engeli: Tehlikeli ADB sistem komutu engellendi."
                }
            }
            return null
        }

        fun loadScreenshotDataUrl(filePath: String): String? {
            val f = File(filePath)
            if (!f.exists() || !f.isFile || f.length() > 4 * 1024 * 1024) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            return "data:image/jpeg;base64,$b64"
        }
    }
}
