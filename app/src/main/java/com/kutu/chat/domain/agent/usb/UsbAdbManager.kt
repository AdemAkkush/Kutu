package com.kutu.chat.domain.agent.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** USB üzerinden görülen bir ADB cihazı. */
data class UsbAdbDevice(
    val deviceName: String,
    val label: String,
    val serial: String,
    val hasPermission: Boolean,
) {
    /** Ayarlar'da ve ajan araçlarında kullanılan hedef kimliği. */
    val target: String get() = UsbAdbManager.TARGET_PREFIX + serial.ifBlank { deviceName }
}

/**
 * OTG kabloyla bağlanan cihazlara uygulama içi ADB istemcisiyle erişir (Termux gerekmez).
 * USB Host API: cihaz listesi → kullanıcı izni → ADB arayüzü (sınıf 0xFF, alt sınıf 0x42, protokol 0x01) → bulk uç noktaları.
 */
class UsbAdbManager(private val context: Context) {
    private val usb: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val mutex = Mutex()
    private var active: Pair<String, AdbConnection>? = null
    private val keys by lazy { AdbKeyStore.loadOrCreate(File(context.filesDir, "adb_keys")) }

    val isSupported: Boolean get() = usb != null && context.packageManager.hasSystemFeature("android.hardware.usb.host")

    fun listDevices(): List<UsbAdbDevice> {
        val mgr = usb ?: return emptyList()
        return mgr.deviceList.values.filter { findAdbInterface(it) != null }.map { d ->
            val perm = mgr.hasPermission(d)
            val serial = if (perm) runCatching { d.serialNumber.orEmpty() }.getOrDefault("") else ""
            val label = listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").ifBlank { "USB cihazı" }
            UsbAdbDevice(d.deviceName, label, serial, perm)
        }
    }

    /** Kullanıcıdan USB erişim izni ister; izin penceresi sonucunu bekler. */
    suspend fun requestPermission(deviceName: String, timeoutMs: Long = 60_000): Boolean {
        val mgr = usb ?: return false
        val device = mgr.deviceList[deviceName] ?: return false
        if (mgr.hasPermission(device)) return true
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == ACTION_USB_PERMISSION) {
                    result.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) || mgr.hasPermission(device))
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags,
            )
            mgr.requestPermission(device, pi)
            withTimeoutOrNull(timeoutMs) { result.await() } ?: mgr.hasPermission(device)
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    /**
     * [target] ("usb:SERİ" ya da yalnızca "usb") için açık bağlantıyı döndürür; yoksa izin ister, bağlanır ve
     * gerekirse hedef cihazdaki "USB hata ayıklamasına izin ver" onayını bekler.
     */
    suspend fun connection(target: String, authWaitMs: Int = 30_000): Pair<UsbAdbDevice, AdbConnection> = mutex.withLock {
        val devices = listDevices()
        if (devices.isEmpty()) {
            throw IOException(
                "USB ile bağlı ADB cihazı bulunamadı. OTG kabloyu takın, hedef cihazda Geliştirici Seçenekleri → USB hata ayıklama'yı açın " +
                    "ve kablonun veri aktarımı desteklediğinden emin olun.",
            )
        }
        val wanted = target.removePrefix(TARGET_PREFIX).removePrefix("usb").trim()
        val dev = devices.firstOrNull { wanted.isNotBlank() && (it.serial == wanted || it.deviceName == wanted) }
            ?: devices.singleOrNull()
            ?: if (wanted.isBlank()) devices.first() else throw IOException(
                "USB hedefi ($wanted) takılı değil. Takılı cihazlar: ${devices.joinToString { it.label }}",
            )

        active?.let { (name, conn) -> if (name == dev.deviceName) return@withLock dev to conn else { conn.close(); active = null } }

        if (!dev.hasPermission && !requestPermission(dev.deviceName)) {
            throw IOException("USB erişim izni verilmedi. Kutu'ya bu cihaz için izin verin.")
        }
        val fresh = listDevices().firstOrNull { it.deviceName == dev.deviceName } ?: dev
        val conn = withContext(Dispatchers.IO) {
            val channel = openChannel(fresh.deviceName)
            val c = AdbConnection(channel, keys, "kutu@${Build.MODEL.replace(' ', '_')}")
            try {
                c.connect(authWaitMs)
            } catch (e: Exception) {
                c.close()
                throw e
            }
            c
        }
        active = fresh.deviceName to conn
        fresh to conn
    }

    /** Bağlantı koptuğunda (kablo çekildi) bir sonraki çağrıda yeniden kurulması için sıfırlar. */
    fun reset() {
        active?.second?.close()
        active = null
    }

    private fun openChannel(deviceName: String): AdbChannel {
        val mgr = usb ?: throw IOException("Bu cihaz USB Host (OTG) desteklemiyor.")
        val device = mgr.deviceList[deviceName] ?: throw IOException("USB cihazı çıkarılmış.")
        val iface = findAdbInterface(device) ?: throw IOException("Cihazda ADB arayüzü yok; hedef cihazda USB hata ayıklama'yı açın.")
        var epIn: UsbEndpoint? = null
        var epOut: UsbEndpoint? = null
        for (i in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(i)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
        }
        if (epIn == null || epOut == null) throw IOException("ADB uç noktaları bulunamadı.")
        val conn = mgr.openDevice(device) ?: throw IOException("USB cihazı açılamadı (izin ya da kablo sorunu).")
        if (!conn.claimInterface(iface, true)) {
            conn.close()
            throw IOException("ADB arayüzü alınamadı; başka bir uygulama cihazı kullanıyor olabilir.")
        }
        return UsbChannel(conn, iface, epIn, epOut)
    }

    private class UsbChannel(
        private val conn: UsbDeviceConnection,
        private val iface: UsbInterface,
        private val epIn: UsbEndpoint,
        private val epOut: UsbEndpoint,
    ) : AdbChannel {
        override fun read(length: Int, timeoutMs: Int): ByteArray {
            val out = ByteArray(length)
            var off = 0
            val deadline = System.currentTimeMillis() + timeoutMs
            while (off < length) {
                val chunk = minOf(MAX_TRANSFER, length - off)
                val wait = (deadline - System.currentTimeMillis()).toInt()
                if (wait <= 0) throw SocketTimeoutException("USB okuma zaman aşımı")
                val n = conn.bulkTransfer(epIn, out, off, chunk, minOf(wait, 1_000))
                if (n > 0) off += n
                // n < 0: bu dilimde veri gelmedi (zaman aşımı) ya da hata; süre dolana kadar tekrar dene.
            }
            return out
        }

        override fun write(data: ByteArray, timeoutMs: Int) {
            var off = 0
            while (off < data.size) {
                val chunk = minOf(MAX_TRANSFER, data.size - off)
                val n = conn.bulkTransfer(epOut, data, off, chunk, timeoutMs)
                if (n < 0) throw IOException("USB yazma hatası (kablo çıkarılmış olabilir).")
                off += n
            }
        }

        override fun close() {
            runCatching { conn.releaseInterface(iface) }
            runCatching { conn.close() }
        }
    }

    companion object {
        const val TARGET_PREFIX = "usb:"
        private const val ACTION_USB_PERMISSION = "com.kutu.chat.USB_PERMISSION"
        private const val MAX_TRANSFER = 16_384

        fun isUsbTarget(target: String): Boolean = target.trim().startsWith("usb", ignoreCase = true)

        fun findAdbInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == 0xFF && iface.interfaceSubclass == 0x42 && iface.interfaceProtocol == 0x01) return iface
            }
            return null
        }
    }
}
