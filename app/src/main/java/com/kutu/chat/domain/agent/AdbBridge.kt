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
) {
    suspend fun discoverConnectEndpoints(timeoutMs: Long = 2_500L): List<AdbEndpoint> {
        discoverConnectOverride?.let { return it() }
        return discoverMdnsServices(SERVICE_TYPE_CONNECT, timeoutMs)
    }

    suspend fun discoverPairingEndpoints(timeoutMs: Long = 2_500L): List<AdbEndpoint> {
        discoverPairingOverride?.let { return it() }
        return discoverMdnsServices(SERVICE_TYPE_PAIRING, timeoutMs)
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
            true to "Eşleştirme başarılı ($target). Şimdi 'Otomatik bul & bağlan' ile bağlanabilirsiniz."
        } else {
            false to "Eşleştirme başarısız ($target): ${combined.ifBlank { "çıkış kodu ${res.exitCode}" }.take(300)}"
        }
    }

    /** Belirli `host:port` hedefine bağlanır (`adb connect`). */
    suspend fun connect(
        termuxUrl: String,
        termuxToken: String,
        hostPort: String,
    ): AdbConnectionResult {
        val target = normalizeHostPort(hostPort)
            ?: return AdbConnectionResult(
                ok = false,
                adbInstalled = true,
                message = "Geçersiz ADB adresi: '$hostPort' (örnek: 127.0.0.1:41235)",
            )
        val (installed, msg) = ensureAdbInstalled(termuxUrl, termuxToken, autoInstall = true)
        if (!installed) {
            return AdbConnectionResult(ok = false, adbInstalled = false, message = msg)
        }
        val res = termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(target)}", timeoutSec = 20)
        val devices = listDevices(termuxUrl, termuxToken)
        val ready = devices.firstOrNull { it.isReady && it.serial == target }
            ?: devices.firstOrNull { it.isReady }
        val out = listOf(res.stdout, res.stderr).filter { it.isNotBlank() }.joinToString(" ").trim()
        return if (ready != null) {
            AdbConnectionResult(
                ok = true,
                adbInstalled = true,
                activeSerial = ready.serial,
                devices = devices,
                message = "ADB bağlı: ${ready.serial}" + if (ready.model.isNotBlank()) " (${ready.model})" else "",
            )
        } else {
            AdbConnectionResult(
                ok = false,
                adbInstalled = true,
                devices = devices,
                message = "Bağlanılamadı ($target): ${out.ifBlank { "Cihaz hazır değil; Kablosuz Hata Ayıklama açık ve eşleştirilmiş olmalı." }}",
            )
        }
    }

    /**
     * Bağlı ADB cihazını bulur; yoksa kayıtlı adresi ve mDNS (`_adb-tls-connect._tcp`) üzerinden
     * keşfedilen portları deneyerek otomatik bağlanır.
     */
    suspend fun ensureConnected(
        termuxUrl: String,
        termuxToken: String,
        savedTarget: String = "",
        preferredSerial: String = "",
        autoInstall: Boolean = true,
    ): AdbConnectionResult {
        val (installed, installMsg) = ensureAdbInstalled(termuxUrl, termuxToken, autoInstall = autoInstall)
        if (!installed) {
            return AdbConnectionResult(ok = false, adbInstalled = false, message = installMsg)
        }

        // 1. Halihazırda bağlı hazır cihaz var mı?
        val current = listDevices(termuxUrl, termuxToken)
        val existingReady = pickReadyDevice(current, preferredSerial)
        if (existingReady != null) {
            return AdbConnectionResult(
                ok = true,
                adbInstalled = true,
                activeSerial = existingReady.serial,
                devices = current,
                message = "ADB bağlı: ${existingReady.serial}" + if (existingReady.model.isNotBlank()) " (${existingReady.model})" else "",
            )
        }

        // Kablosuz Hata Ayıklama portu her açılışta değişir; eski "offline" kayıtlar yeni bağlantıyı
        // karıştırmasın diye önce temizlenir.
        val stale = current.filter { !it.isReady && ':' in it.serial }
        if (stale.isNotEmpty()) {
            val cmd = stale.joinToString("; ") { "adb disconnect ${shellQuote(it.serial)}" }
            runCatching { termuxExec(termuxUrl, termuxToken, "$cmd >/dev/null 2>&1; true", timeoutSec = 10) }
        }

        // 2. Kayıtlı hedef adresini dene
        val normalizedSaved = normalizeHostPort(savedTarget)
        if (normalizedSaved != null) {
            termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(normalizedSaved)}", timeoutSec = 10)
            val afterSaved = listDevices(termuxUrl, termuxToken)
            val ready = pickReadyDevice(afterSaved, preferredSerial)
            if (ready != null) {
                return AdbConnectionResult(
                    ok = true,
                    adbInstalled = true,
                    activeSerial = ready.serial,
                    devices = afterSaved,
                    message = "ADB bağlandı: ${ready.serial}" + if (ready.model.isNotBlank()) " (${ready.model})" else "",
                )
            }
        }

        // 3. mDNS ile Kablosuz Hata Ayıklama portunu otomatik keşfet ve bağlan
        val discovered = runCatching { discoverConnectEndpoints(2_500L) }.getOrDefault(emptyList())
        val candidates = LinkedHashSet<String>()
        for (ep in discovered) {
            candidates.add("127.0.0.1:${ep.port}")
            if (ep.host.isNotBlank() && ep.host != "127.0.0.1") {
                candidates.add(ep.hostPort)
            }
        }
        for (cand in candidates) {
            termuxExec(termuxUrl, termuxToken, "adb connect ${shellQuote(cand)}", timeoutSec = 8)
            val after = listDevices(termuxUrl, termuxToken)
            val ready = pickReadyDevice(after, preferredSerial)
            if (ready != null) {
                return AdbConnectionResult(
                    ok = true,
                    adbInstalled = true,
                    activeSerial = ready.serial,
                    devices = after,
                    discoveredEndpoints = discovered,
                    message = "mDNS ile otomatik bağlandı: ${ready.serial}" + if (ready.model.isNotBlank()) " (${ready.model})" else "",
                )
            }
        }

        val finalDevices = listDevices(termuxUrl, termuxToken)
        val hint = if (discovered.isEmpty()) {
            "Aktif Kablosuz Hata Ayıklama portu bulunamadı. Geliştirici Seçenekleri → Kablosuz Hata Ayıklama'yı açın; ilk kez kullanıyorsanız önce eşleştirin (Pair)."
        } else {
            "Keşfedilen portlara (${discovered.joinToString { it.hostPort }}) bağlanılamadı. Cihaz henüz Termux ADB ile eşleştirilmemiş olabilir — Ayarlar → Ajan → Kablosuz ADB kartından 6 haneli kodla bir kez eşleştirin."
        }
        return AdbConnectionResult(
            ok = false,
            adbInstalled = true,
            devices = finalDevices,
            discoveredEndpoints = discovered,
            message = hint,
        )
    }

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
                return@withContext ToolExecutionResult(false, err, err) to null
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
            serial = conn.activeSerial,
        )
        val displayJson = com.kutu.chat.data.api.NvidiaApi.JSON.encodeToString(AdbScreenshotPayload.serializer(), payload)
        val modelText = buildString {
            append("Ekran görüntüsü alındı (${conn.activeSerial}): ${width}x${height} px, ${sizeKb} KB.\n")
            append("Yerel dosya: ${outFile.absolutePath}\n")
            append("İpucu: Ekrandaki düğmelerin tam koordinatlarını ve metinlerini görmek için `adb_ui_tree` aracını da kullanabilirsin.")
        }
        ToolExecutionResult(ok = true, modelOutput = modelText, displayOutput = displayJson) to payload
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

    // ---- Android NsdManager (mDNS) Kablosuz Hata Ayıklama Keşfi ----

    private suspend fun discoverMdnsServices(serviceType: String, timeoutMs: Long): List<AdbEndpoint> = withContext(Dispatchers.IO) {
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
                                    val host = info.hostAddresses.firstOrNull { !it.isLinkLocalAddress }?.hostAddress
                                        ?: info.hostAddresses.firstOrNull()?.hostAddress
                                        ?: "127.0.0.1"
                                    val port = info.port
                                    if (port > 0 && seenKeys.add("$host:$port")) {
                                        found.add(AdbEndpoint(host, port, info.serviceName.orEmpty()))
                                        firstHit.complete(Unit)
                                    }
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
                        @Suppress("DEPRECATION")
                        nsd.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    if (closed.get()) return
                                    runCatching {
                                        @Suppress("DEPRECATION")
                                        val host = info.host?.hostAddress ?: "127.0.0.1"
                                        val port = info.port
                                        if (port > 0 && seenKeys.add("$host:$port")) {
                                            found.add(AdbEndpoint(host, port, info.serviceName.orEmpty()))
                                            firstHit.complete(Unit)
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        try {
            runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener) }
            // İlk sonuç gelince kısa bir ek bekleme yapıp diğer arayüzleri de topla; toplam süre timeoutMs'i aşmaz.
            withTimeoutOrNull(timeoutMs) {
                firstHit.await()
                kotlinx.coroutines.delay(350)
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
