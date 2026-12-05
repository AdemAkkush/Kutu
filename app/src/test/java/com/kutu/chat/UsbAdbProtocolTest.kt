package com.kutu.chat

import com.kutu.chat.domain.agent.usb.AdbAuthPendingException
import com.kutu.chat.domain.agent.usb.AdbChannel
import com.kutu.chat.domain.agent.usb.AdbConnection
import com.kutu.chat.domain.agent.usb.AdbKeyStore
import com.kutu.chat.domain.agent.usb.AdbProtocol
import com.kutu.chat.domain.agent.usb.UsbAdbManager
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsbAdbProtocolTest {
    @get:Rule val temp = TemporaryFolder()

    private val keys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /**
     * adbd'yi taklit eden sahte cihaz: CNXN → AUTH TOKEN; tanınan anahtarın imzasını kabul eder,
     * tanınmayan anahtarda açık anahtarı ister ve "kullanıcı onayı" ile kabul eder; shell ve install akışlarını yanıtlar.
     */
    private inner class FakeDevice(
        var trusted: Boolean,
        val userAccepts: Boolean = true,
        val maxData: Int = 4096,
    ) : AdbChannel {
        private val inbox = ByteArrayOutputStream()
        private val outbox = ArrayDeque<Byte>()
        val token = ByteArray(20) { it.toByte() }
        var receivedPublicKey: ByteArray? = null
        val installed = ByteArrayOutputStream()
        var installSize = 0
        private var installStream = 0
        private val remoteId = 77

        override fun write(data: ByteArray, timeoutMs: Int) {
            inbox.write(data)
            while (true) {
                val buf = inbox.toByteArray()
                if (buf.size < AdbProtocol.HEADER_SIZE) return
                val h = AdbProtocol.decodeHeader(buf)
                if (buf.size < AdbProtocol.HEADER_SIZE + h.length) return
                val payload = buf.copyOfRange(AdbProtocol.HEADER_SIZE, AdbProtocol.HEADER_SIZE + h.length)
                assertEquals("checksum", AdbProtocol.checksum(payload), h.checksum)
                inbox.reset()
                inbox.write(buf, AdbProtocol.HEADER_SIZE + h.length, buf.size - AdbProtocol.HEADER_SIZE - h.length)
                handle(AdbProtocol.Message(h.command, h.arg0, h.arg1, payload))
            }
        }

        private fun reply(m: AdbProtocol.Message) {
            AdbProtocol.encodeHeader(m).forEach { outbox.addLast(it) }
            m.payload.forEach { outbox.addLast(it) }
        }

        private fun handle(m: AdbProtocol.Message) {
            when (m.command) {
                AdbProtocol.CMD_CNXN -> reply(AdbProtocol.Message(AdbProtocol.CMD_AUTH, AdbProtocol.AUTH_TOKEN, 0, token))
                AdbProtocol.CMD_AUTH -> when (m.arg0) {
                    AdbProtocol.AUTH_SIGNATURE -> {
                        val dec = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.DECRYPT_MODE, keys.public) }.doFinal(m.payload)
                        assertArrayEquals(token, dec.copyOfRange(dec.size - 20, dec.size))
                        if (trusted) connected() else reply(AdbProtocol.Message(AdbProtocol.CMD_AUTH, AdbProtocol.AUTH_TOKEN, 0, token))
                    }
                    AdbProtocol.AUTH_RSAPUBLICKEY -> {
                        receivedPublicKey = m.payload
                        if (userAccepts) { trusted = true; connected() } // kullanıcı onaylamazsa yanıt gelmez
                    }
                }
                AdbProtocol.CMD_OPEN -> {
                    val service = String(m.payload).trimEnd('\u0000')
                    reply(AdbProtocol.Message(AdbProtocol.CMD_OKAY, remoteId, m.arg0))
                    when {
                        service.startsWith("shell:") -> {
                            val out = if ("echo hi" in service) "hi\n${AdbConnection.EXIT_MARK}0\n" else "sh: nope: not found\n${AdbConnection.EXIT_MARK}127\n"
                            reply(AdbProtocol.Message(AdbProtocol.CMD_WRTE, remoteId, m.arg0, out.toByteArray()))
                            reply(AdbProtocol.Message(AdbProtocol.CMD_CLSE, remoteId, m.arg0))
                        }
                        service.startsWith("exec:cmd package install -S ") -> {
                            installSize = service.removePrefix("exec:cmd package install -S ").substringBefore(' ').toInt()
                            installStream = m.arg0
                        }
                        service == "exec:screencap -p" -> {
                            val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(5000) { 1 }
                            png.toList().chunked(maxData).forEach { reply(AdbProtocol.Message(AdbProtocol.CMD_WRTE, remoteId, m.arg0, it.toByteArray())) }
                            reply(AdbProtocol.Message(AdbProtocol.CMD_CLSE, remoteId, m.arg0))
                        }
                    }
                }
                AdbProtocol.CMD_WRTE -> if (m.arg0 == installStream) {
                    assertTrue("parça cihazın maxdata sınırını aşmamalı", m.payload.size <= maxData)
                    installed.write(m.payload)
                    reply(AdbProtocol.Message(AdbProtocol.CMD_OKAY, remoteId, m.arg0))
                    if (installed.size() == installSize) {
                        reply(AdbProtocol.Message(AdbProtocol.CMD_WRTE, remoteId, m.arg0, "Success\n".toByteArray()))
                        reply(AdbProtocol.Message(AdbProtocol.CMD_CLSE, remoteId, m.arg0))
                    }
                }
                else -> Unit
            }
        }

        private fun connected() = reply(
            AdbProtocol.Message(AdbProtocol.CMD_CNXN, AdbProtocol.VERSION, maxData, "device::ro.product.model=Pixel;\u0000".toByteArray()),
        )

        override fun read(length: Int, timeoutMs: Int): ByteArray {
            if (outbox.size < length) throw SocketTimeoutException("veri yok")
            return ByteArray(length) { outbox.removeFirst() }
        }

        override fun close() = Unit
    }

    @Test fun headerRoundTripAndMagic() {
        val m = AdbProtocol.Message(AdbProtocol.CMD_WRTE, 3, 9, "abc".toByteArray())
        val h = AdbProtocol.decodeHeader(AdbProtocol.encodeHeader(m))
        assertEquals(AdbProtocol.CMD_WRTE, h.command)
        assertEquals(3, h.arg0)
        assertEquals(9, h.arg1)
        assertEquals(3, h.length)
        assertEquals('a'.code + 'b'.code + 'c'.code, h.checksum)
    }

    @Test fun publicKeyUsesAndroidPubkeyFormat() {
        val pub = keys.public as RSAPublicKey
        val raw = String(AdbProtocol.encodePublicKey(pub, "kutu@test"))
        assertTrue(raw.endsWith(" kutu@test\u0000"))
        val bin = Base64.getDecoder().decode(raw.substringBefore(' '))
        assertEquals(524, bin.size)
        val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, b.int)
        val n0inv = b.int
        val modLe = ByteArray(256).also { b.get(it) }
        val rrLe = ByteArray(256).also { b.get(it) }
        assertEquals(65537, b.int)
        val n = BigInteger(1, modLe.reversedArray())
        assertEquals(pub.modulus, n)
        // n0inv * n ≡ -1 (mod 2^32)
        val r32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(r32.subtract(BigInteger.ONE), BigInteger.valueOf(n0inv.toLong() and 0xffffffffL).multiply(n).mod(r32))
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), BigInteger(1, rrLe.reversedArray()))
    }

    @Test fun trustedKeyConnectsWithSignatureOnly() {
        val dev = FakeDevice(trusted = true)
        val conn = AdbConnection(dev, keys)
        conn.connect()
        assertTrue(conn.deviceBanner.contains("Pixel"))
        assertEquals(null, dev.receivedPublicKey)
    }

    @Test fun unknownKeySendsPublicKeyAndConnectsAfterUserAccepts() {
        val dev = FakeDevice(trusted = false)
        AdbConnection(dev, keys).connect()
        assertTrue(String(dev.receivedPublicKey!!).contains(" kutu@"))
    }

    @Test fun userNotAcceptingGivesActionableAuthError() {
        val dev = FakeDevice(trusted = false, userAccepts = false)
        try {
            AdbConnection(dev, keys).connect(authWaitMs = 10)
            throw AssertionError("bağlanmamalıydı")
        } catch (e: AdbAuthPendingException) {
            assertTrue(e.message!!.contains("izin ver"))
        }
    }

    @Test fun shellReturnsOutputAndExitCode() {
        val conn = AdbConnection(FakeDevice(trusted = true), keys).apply { connect() }
        val ok = conn.shell("echo hi")
        assertEquals(0, ok.exitCode)
        assertEquals("hi", ok.output)
        val bad = conn.shell("nope")
        assertEquals(127, bad.exitCode)
        assertFalse(bad.output.contains(AdbConnection.EXIT_MARK))
    }

    @Test fun streamingInstallRespectsDeviceMaxPayload() {
        val dev = FakeDevice(trusted = true, maxData = 4096)
        val conn = AdbConnection(dev, keys).apply { connect() }
        val apk = ByteArray(10_000) { (it % 251).toByte() }
        val out = String(conn.runService("exec:cmd package install -S ${apk.size} -r -g", input = apk))
        assertTrue(out.contains("Success"))
        assertArrayEquals(apk, dev.installed.toByteArray())
    }

    @Test fun binaryScreencapIsCollectedAcrossChunks() {
        val conn = AdbConnection(FakeDevice(trusted = true), keys).apply { connect() }
        val png = conn.runService("exec:screencap -p")
        assertEquals(5004, png.size)
        assertEquals('P'.code.toByte(), png[1])
    }

    @Test fun keyStorePersistsSameKey() {
        val dir = temp.newFolder("keys")
        val a = AdbKeyStore.loadOrCreate(dir)
        val b = AdbKeyStore.loadOrCreate(dir)
        assertEquals((a.public as RSAPublicKey).modulus, (b.public as RSAPublicKey).modulus)
    }

    @Test fun usbTargetDetection() {
        assertTrue(UsbAdbManager.isUsbTarget("usb:R58N12ABC"))
        assertTrue(UsbAdbManager.isUsbTarget("usb"))
        assertFalse(UsbAdbManager.isUsbTarget("192.168.1.5:5555"))
    }
}
