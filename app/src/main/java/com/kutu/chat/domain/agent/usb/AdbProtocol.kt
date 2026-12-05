package com.kutu.chat.domain.agent.usb

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

/**
 * ADB kablo protokolünün (Android `adb/protocol.txt`) uygulama içi, bağımlılıksız uygulaması.
 * Termux'taki `adb` USB cihazlara erişemediği için USB (OTG) bağlantısı bu istemciyle yapılır.
 * Taşıma katmanı [AdbChannel] ile soyutlanır: gerçek kullanımda USB bulk uç noktaları, testlerde sahte cihaz.
 */
object AdbProtocol {
    const val CMD_CNXN = 0x4e584e43
    const val CMD_AUTH = 0x48545541
    const val CMD_OPEN = 0x4e45504f
    const val CMD_OKAY = 0x59414b4f
    const val CMD_CLSE = 0x45534c43
    const val CMD_WRTE = 0x45545257

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    const val VERSION = 0x01000001
    const val MAX_PAYLOAD = 256 * 1024
    const val HEADER_SIZE = 24

    data class Message(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = ByteArray(0)) {
        override fun toString(): String = "${name(command)}($arg0, $arg1, ${payload.size}B)"
        override fun equals(other: Any?): Boolean =
            other is Message && other.command == command && other.arg0 == arg0 && other.arg1 == arg1 && other.payload.contentEquals(payload)
        override fun hashCode(): Int = (command * 31 + arg0) * 31 + arg1
    }

    fun name(cmd: Int): String = when (cmd) {
        CMD_CNXN -> "CNXN"; CMD_AUTH -> "AUTH"; CMD_OPEN -> "OPEN"
        CMD_OKAY -> "OKAY"; CMD_CLSE -> "CLSE"; CMD_WRTE -> "WRTE"
        else -> "0x" + Integer.toHexString(cmd)
    }

    fun checksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) sum += (b.toInt() and 0xff)
        return sum
    }

    fun encodeHeader(m: Message): ByteArray = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(m.command)
        putInt(m.arg0)
        putInt(m.arg1)
        putInt(m.payload.size)
        putInt(checksum(m.payload))
        putInt(m.command xor -1)
    }.array()

    data class Header(val command: Int, val arg0: Int, val arg1: Int, val length: Int, val checksum: Int, val magic: Int)

    fun decodeHeader(bytes: ByteArray): Header {
        require(bytes.size >= HEADER_SIZE) { "ADB başlığı eksik (${bytes.size} bayt)" }
        val b = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val h = Header(b.int, b.int, b.int, b.int, b.int, b.int)
        if (h.magic != (h.command xor -1)) throw IOException("Geçersiz ADB paketi (magic uyuşmuyor)")
        if (h.length < 0 || h.length > 16 * 1024 * 1024) throw IOException("Geçersiz ADB paket uzunluğu: ${h.length}")
        return h
    }

    fun cnxn(): Message = Message(CMD_CNXN, VERSION, MAX_PAYLOAD, "host::features=shell_v2,cmd,stat_v2\u0000".toByteArray())

    /**
     * Android'in `android_pubkey` biçimi: modulus kelime sayısı, n0inv, modulus (LE), R^2 mod n (LE), üs;
     * base64 + " kullanıcı@makine" + NUL. adbd yetkilendirme penceresinde bu anahtarın parmak izini gösterir.
     */
    fun encodePublicKey(key: RSAPublicKey, name: String = "kutu@android"): ByteArray {
        val n = key.modulus
        val words = 2048 / 32
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toInt()
        val rr = BigInteger.ONE.shiftLeft(2048 * 2).mod(n)
        val buf = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(words)
        buf.putInt(n0inv)
        buf.put(toLittleEndian(n, 256))
        buf.put(toLittleEndian(rr, 256))
        buf.putInt(key.publicExponent.toInt())
        val b64 = Base64.getEncoder().encodeToString(buf.array())
        return "$b64 $name\u0000".toByteArray()
    }

    fun toLittleEndian(v: BigInteger, size: Int): ByteArray {
        val be = v.toByteArray().let { if (it.size > size) it.copyOfRange(it.size - size, it.size) else it }
        val out = ByteArray(size)
        for (i in be.indices) out[i] = be[be.size - 1 - i]
        return out
    }

    /** adbd, 20 baytlık belirteci SHA-1 özeti gibi kabul edip PKCS#1 v1.5 imzası bekler. */
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    fun signToken(keys: KeyPair, token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keys.private)
        return cipher.doFinal(SHA1_DIGEST_INFO + token)
    }
}

/** Kalıcı RSA anahtarı: hedef cihaz "bu bilgisayara her zaman izin ver" dendiğinde bir daha sormaz. */
object AdbKeyStore {
    fun loadOrCreate(dir: File): KeyPair {
        val priv = File(dir, "adbkey")
        val pub = File(dir, "adbkey.pub.der")
        if (priv.exists() && pub.exists()) {
            runCatching {
                val kf = KeyFactory.getInstance("RSA")
                return KeyPair(
                    kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                    kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())),
                )
            }
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        dir.mkdirs()
        priv.writeBytes(kp.private.encoded)
        pub.writeBytes(kp.public.encoded)
        return kp
    }
}

/** ADB paketlerinin taşındığı ham kanal (USB bulk uç noktaları ya da test için sahte cihaz). */
interface AdbChannel {
    /** Tam olarak [length] bayt okur; [timeoutMs] içinde veri gelmezse [java.net.SocketTimeoutException]. */
    fun read(length: Int, timeoutMs: Int): ByteArray
    fun write(data: ByteArray, timeoutMs: Int)
    fun close()
}

class AdbAuthPendingException(message: String) : IOException(message)

/**
 * Tek bir ADB cihazıyla oturum: el sıkışma (CNXN/AUTH) ve sıralı akışlar (OPEN → WRTE… → CLSE).
 * Akışlar bir kilitle sıralanır; ajan araçları zaten tek tek çalışır.
 */
class AdbConnection(
    private val channel: AdbChannel,
    private val keys: KeyPair,
    private val keyName: String = "kutu@android",
) {
    var deviceBanner: String = ""
        private set
    private var maxPayload = 4096
    private var nextLocalId = 1
    private val lock = Any()

    /**
     * El sıkışma. Cihaz anahtarımızı tanımıyorsa ekranında izin penceresi çıkar; kullanıcı onaylayana kadar
     * [authWaitMs] beklenir. Süre dolarsa [AdbAuthPendingException] fırlatılır (yeniden denendiğinde aynı anahtar kullanılır).
     */
    fun connect(authWaitMs: Int = 30_000) = synchronized(lock) {
        send(AdbProtocol.cnxn())
        var sentSignature = false
        var sentKey = false
        val deadline = System.currentTimeMillis() + authWaitMs + 10_000
        while (true) {
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining <= 0) throw AdbAuthPendingException("Hedef cihazda 'USB hata ayıklamasına izin ver' penceresi onaylanmadı.")
            val m = try {
                receive(if (sentKey) remaining.coerceAtMost(authWaitMs) else 5_000)
            } catch (e: java.net.SocketTimeoutException) {
                if (sentKey) throw AdbAuthPendingException("Hedef cihazın ekranındaki 'USB hata ayıklamasına izin ver' penceresini onaylayın, sonra yeniden deneyin.")
                throw IOException("Cihaz ADB el sıkışmasına yanıt vermedi. Hedef cihazda Geliştirici Seçenekleri → USB hata ayıklama açık mı?", e)
            }
            when (m.command) {
                AdbProtocol.CMD_CNXN -> {
                    maxPayload = m.arg1.coerceIn(1024, AdbProtocol.MAX_PAYLOAD)
                    deviceBanner = String(m.payload).trimEnd('\u0000')
                    return@synchronized
                }
                AdbProtocol.CMD_AUTH -> if (m.arg0 == AdbProtocol.AUTH_TOKEN) {
                    if (!sentSignature) {
                        send(AdbProtocol.Message(AdbProtocol.CMD_AUTH, AdbProtocol.AUTH_SIGNATURE, 0, AdbProtocol.signToken(keys, m.payload)))
                        sentSignature = true
                    } else if (!sentKey) {
                        // İmza reddedildi: anahtar tanınmıyor → açık anahtarı gönder, cihaz kullanıcıya sorar.
                        send(
                            AdbProtocol.Message(
                                AdbProtocol.CMD_AUTH, AdbProtocol.AUTH_RSAPUBLICKEY, 0,
                                AdbProtocol.encodePublicKey(keys.public as RSAPublicKey, keyName),
                            ),
                        )
                        sentKey = true
                    }
                }
                else -> Unit
            }
        }
    }

    /** `shell:` ya da `exec:` servisini çalıştırır, tüm çıktıyı döndürür. [input] verilirse önce akışa yazılır. */
    fun runService(service: String, timeoutMs: Int = 60_000, maxOutput: Int = 8_000_000, input: ByteArray? = null): ByteArray = synchronized(lock) {
        val localId = nextLocalId++
        send(AdbProtocol.Message(AdbProtocol.CMD_OPEN, localId, 0, (service + "\u0000").toByteArray()))
        val deadline = System.currentTimeMillis() + timeoutMs
        fun left(): Int = (deadline - System.currentTimeMillis()).toInt().also {
            if (it <= 0) throw java.net.SocketTimeoutException("ADB komutu ${timeoutMs / 1000} sn içinde bitmedi: ${service.take(80)}")
        }

        var remoteId = 0
        val out = ByteArrayOutputStream()
        // OPEN yanıtı
        while (remoteId == 0) {
            val m = receive(left())
            when {
                m.command == AdbProtocol.CMD_OKAY && m.arg1 == localId -> remoteId = m.arg0
                m.command == AdbProtocol.CMD_CLSE && m.arg1 == localId ->
                    throw IOException("Cihaz '${service.substringBefore(':')}' servisini reddetti.")
                m.command == AdbProtocol.CMD_WRTE -> send(AdbProtocol.Message(AdbProtocol.CMD_OKAY, localId, m.arg0))
            }
        }
        if (input != null) {
            var off = 0
            while (off < input.size) {
                val n = minOf(maxPayload, input.size - off)
                send(AdbProtocol.Message(AdbProtocol.CMD_WRTE, localId, remoteId, input.copyOfRange(off, off + n)))
                off += n
                // Bir sonraki parça için OKAY bekle (arada gelen çıktı da toplanır).
                var acked = false
                while (!acked) {
                    val m = receive(left())
                    when {
                        m.command == AdbProtocol.CMD_OKAY && m.arg1 == localId -> acked = true
                        m.command == AdbProtocol.CMD_WRTE && m.arg1 == localId -> {
                            if (out.size() < maxOutput) out.write(m.payload)
                            send(AdbProtocol.Message(AdbProtocol.CMD_OKAY, localId, remoteId))
                        }
                        m.command == AdbProtocol.CMD_CLSE && m.arg1 == localId -> return@synchronized out.toByteArray()
                    }
                }
            }
        }
        while (true) {
            val m = receive(left())
            if (m.arg1 != localId) continue
            when (m.command) {
                AdbProtocol.CMD_WRTE -> {
                    if (out.size() < maxOutput) out.write(m.payload, 0, minOf(m.payload.size, maxOutput - out.size()))
                    send(AdbProtocol.Message(AdbProtocol.CMD_OKAY, localId, remoteId))
                }
                AdbProtocol.CMD_CLSE -> {
                    send(AdbProtocol.Message(AdbProtocol.CMD_CLSE, localId, remoteId))
                    return@synchronized out.toByteArray()
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        out.toByteArray()
    }

    data class ShellResult(val exitCode: Int, val output: String)

    /** Kabuk komutu; çıkış kodu, komutun sonuna eklenen işaretten okunur (eski `shell:` servisi kod döndürmez). */
    fun shell(command: String, timeoutMs: Int = 60_000): ShellResult {
        val raw = String(runService("shell:$command; echo $EXIT_MARK\$?", timeoutMs, maxOutput = 2_000_000))
            .replace("\r\n", "\n")
        val idx = raw.lastIndexOf(EXIT_MARK)
        if (idx < 0) return ShellResult(-1, raw.trimEnd())
        val code = raw.substring(idx + EXIT_MARK.length).trim().takeWhile { it.isDigit() }.toIntOrNull() ?: -1
        return ShellResult(code, raw.substring(0, idx).trimEnd())
    }

    fun close() = runCatching { channel.close() }

    private fun send(m: AdbProtocol.Message) {
        channel.write(AdbProtocol.encodeHeader(m), 5_000)
        if (m.payload.isNotEmpty()) channel.write(m.payload, 10_000)
    }

    private fun receive(timeoutMs: Int): AdbProtocol.Message {
        val h = AdbProtocol.decodeHeader(channel.read(AdbProtocol.HEADER_SIZE, timeoutMs))
        val payload = if (h.length > 0) channel.read(h.length, 10_000) else ByteArray(0)
        return AdbProtocol.Message(h.command, h.arg0, h.arg1, payload)
    }

    companion object {
        const val EXIT_MARK = "__KUTU_EXIT__"
    }
}
