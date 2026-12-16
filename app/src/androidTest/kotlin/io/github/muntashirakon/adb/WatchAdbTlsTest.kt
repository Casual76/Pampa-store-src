package io.github.muntashirakon.adb

import android.net.ssl.SSLSockets
import androidx.test.filters.SdkSuppress
import com.pampa.store.watch.adb.LibAdbSession
import com.pampa.store.watch.adb.WatchAdbHost
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test

/** Solo loopback. Il client è quello dell'APK sotto test, anche nella release QA. */
@SdkSuppress(minSdkVersion = 31)
class WatchAdbTlsTest {
    @Test fun primaChiaveTls13EAbbinamentoSpake2() {
        LibAdbSession().use { client ->
            WatchAdbHost().use { host ->
                val loopback = InetAddress.getLoopbackAddress()
                val server = serverContext(host).serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
                server.use {
                    it.needClientAuth = true
                    it.enabledProtocols = arrayOf("TLSv1.3")
                    it.soTimeout = 10_000
                    val peer = FutureTask {
                        (server.accept() as SSLSocket).use { socket ->
                            socket.soTimeout = 10_000
                            socket.startHandshake()
                            assertEquals("TLSv1.3", socket.session.protocol)
                            assertNotEquals(host.certificate, socket.session.peerCertificates.single())
                            reply(socket)
                        }
                    }
                    Thread(peer).start()
                    Socket(loopback, server.localPort).use { socket ->
                        socket.soTimeout = 10_000
                        assertEquals("adb-orologio", client.pairOverTls(socket, "123456"))
                    }
                    peer.get(15, TimeUnit.SECONDS)
                }
            }
        }
    }

    private fun reply(socket: SSLSocket) {
        val material = requireNotNull(SSLSockets.exportKeyingMaterial(socket, "adb-label\u0000", null, 64))
        val password = "123456".toByteArray() + material
        material.fill(0)
        val bob = try {
            requireNotNull(PairingAuthCtx.createBob(password))
        } finally {
            password.fill(0)
        }
        try {
            val input = DataInputStream(socket.inputStream)
            val output = DataOutputStream(socket.outputStream)
            fun exchange(type: Int, payload: ByteArray): ByteArray {
                assertEquals(1, input.readUnsignedByte())
                assertEquals(type, input.readUnsignedByte())
                assertEquals(payload.size, input.readInt())
                val request = ByteArray(payload.size).also { input.readFully(it) }
                output.writeByte(1)
                output.writeByte(type)
                output.writeInt(payload.size)
                output.write(payload)
                output.flush()
                return request
            }
            assertTrue(bob.initCipher(exchange(0, bob.msg)))
            val info = ByteArray(8192)
            info[0] = 1
            "adb-orologio".toByteArray().copyInto(info, 1)
            val remote = requireNotNull(bob.decrypt(exchange(1, requireNotNull(bob.encrypt(info)))))
            assertEquals(0, remote[0].toInt())
            assertTrue("PampaStore" in remote.decodeToString())
        } finally {
            bob.destroy()
        }
    }
}
