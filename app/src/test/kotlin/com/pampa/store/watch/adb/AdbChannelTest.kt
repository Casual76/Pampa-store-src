package com.pampa.store.watch.adb

import io.github.muntashirakon.adb.AdbChannel
import io.github.muntashirakon.adb.readPairingFrame
import io.github.muntashirakon.adb.serverContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test

class AdbChannelTest {
    private fun Any.field(name: String): Any = requireNotNull(javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this))

    @Test fun `abort senza close rilascia comunque la chiave privata`() {
        val session = LibAdbSession()
        val host = session.field("host") as WatchAdbHost
        assertNotNull(host.privateKey)
        session.abort()
        assertTrue(host.privateKey == null)
    }

    @Test fun `un tentativo in ritardo non chiude il socket del successivo`() {
        val session = LibAdbSession()
        val first = session.newConnection()
        val second = session.newConnection()
        val old = first.field("socket") as Socket
        val current = second.field("socket") as Socket
        first.abort()
        assertTrue(old.isClosed)
        assertFalse(current.isClosed)
        session.close()
        assertTrue(current.isClosed)
    }

    private val out = ByteArrayOutputStream()
    private fun frame(type: String, body: String = "", remote: Int = 9, local: Int = 1): ByteArray =
        ByteBuffer.allocate(24 + body.length).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(type.toByteArray())
            putInt(remote)
            putInt(local)
            putInt(body.length)
            putInt(body.sumOf { it.code })
            putInt(getInt(0).inv())
            put(body.toByteArray())
        }.array()

    @Test fun `stream in blocchi e risposta fino alla chiusura del servizio`() {
        val ok = frame("OKAY")
        val response = ok + ok + ok + frame("WRTE", "Suc") + frame("WRTE", "cess\n") + frame("CLSE")
        val stream = AdbChannel(response.inputStream(), out, 4)
        assertEquals("Success", stream.exec("pm install", "123456".byteInputStream()))
        val bytes = out.toString(Charsets.ISO_8859_1.name())
        assertTrue(bytes.contains("exec:pm install\u0000"))
        assertTrue(bytes.contains("1234WRTE"))
        assertTrue(bytes.contains("56OKAY"))
        assertTrue(bytes.contains("CLSE"))
    }

    @Test fun `una risposta su un canale diverso va respinta`() {
        val response = frame("OKAY") + frame("WRTE", "Success", remote = 4) + frame("CLSE")
        assertThrows(IOException::class.java) {
            AdbChannel(response.inputStream(), out, 4096).exec("pm list packages")
        }
    }

    @Test fun `output troncato non diventa successo`() {
        val response = frame("OKAY") + frame("WRTE", "Success")
        assertThrows(IOException::class.java) {
            AdbChannel(response.inputStream(), out, 4096).exec("pm list packages")
        }
    }

    @Test fun `nessun comando in chiaro se manca STLS`() {
        for (command in listOf("CNXN", "AUTH", "OKAY")) {
            out.reset()
            val socket = object : java.net.Socket() {
                override fun getInputStream() = frame(command).inputStream()
                override fun getOutputStream() = out
            }
            assertThrows(IOException::class.java) {
                AdbChannel.connect(socket) { error("Upgrade senza STLS") }
            }
            assertEquals("CNXN", out.toByteArray().decodeToString(0, 4))
            assertFalse(out.toString("UTF-8").contains("STLS"))
        }
    }

    @Test fun `STLS richiede upgrade e un errore TLS interrompe la connessione`() {
        val socket = object : java.net.Socket() {
            override fun getInputStream() = (frame("STLS") + frame("CNXN")).inputStream()
            override fun getOutputStream() = out
        }
        assertThrows(javax.net.ssl.SSLException::class.java) {
            AdbChannel.connect(socket) { throw javax.net.ssl.SSLException("handshake") }
        }
        assertTrue(out.toString("UTF-8").contains("STLS"))
    }

    @Test fun `abbinamento rifiuta versione tipo lunghezza e troncamento`() {
        fun read(version: Int = 1, type: Int = 0, size: Int = 32): ByteArray {
            val frame = ByteBuffer.allocate(6 + 32).put(version.toByte()).put(type.toByte()).putInt(size)
            return readPairingFrame(DataInputStream(frame.array().inputStream()), 0, 32)
        }
        assertEquals(32, read().size)
        assertThrows(IOException::class.java) { read(version = 2) }
        assertThrows(IOException::class.java) { read(type = 1) }
        for (size in listOf(0, -1, 31, 33, 16385)) {
            assertThrows(IOException::class.java) { read(size = size) }
        }
        val truncated = byteArrayOf(1, 1, 0, 0, 32, 16, 1)
        assertThrows(IOException::class.java) {
            readPairingFrame(DataInputStream(truncated.inputStream()), 1, 8208)
        }
    }

    @Test fun `proprietà illeggibile richiede esattamente il servizio abbinato`() {
        checkWatchIdentity("adb-42", "adb-42", null)
        checkWatchIdentity("adb-42", "", "adb-42")
        checkWatchIdentity("adb-42", "Permission denied", "adb-42")
    }

    @Test fun `GUID diverso o assente blocca anche con un nome simile`() {
        for ((property, name) in listOf("adb-41" to "adb-42", "" to null, "" to "adb-420", "error" to "adb-42")) {
            val error = assertThrows(WatchFailure::class.java) {
                checkWatchIdentity("adb-42", property, name)
            }
            assertEquals(WatchAdbFailure.Identity, error.failure)
        }
    }

    @Test fun `CNXN dopo STLS passa nel tunnel TLS 1 3 con certificato client`() {
        WatchAdbHost().use { host ->
            val tls = serverContext(host)
            val loopback = InetAddress.getLoopbackAddress()
            ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 5000
                val peer = FutureTask {
                    server.accept().use { raw ->
                        raw.soTimeout = 5000
                        val input = DataInputStream(raw.getInputStream())
                        val header = ByteArray(24)
                        input.readFully(header)
                        assertEquals("CNXN", header.decodeToString(0, 4))
                        input.readFully(ByteArray(ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(12)))
                        raw.getOutputStream().write(frame("STLS"))
                        input.readFully(header)
                        assertEquals("STLS", header.decodeToString(0, 4))
                        (tls.socketFactory.createSocket(raw, "localhost", raw.port, true) as SSLSocket).use { socket ->
                            socket.useClientMode = false
                            socket.needClientAuth = true
                            socket.startHandshake()
                            assertEquals("TLSv1.3", socket.session.protocol)
                            assertNotEquals(host.certificate, socket.session.peerCertificates.single())
                            socket.outputStream.write(frame("CNXN", local = 4096))
                        }
                    }
                }
                Thread(peer).start()
                LibAdbSession().use { session ->
                    Socket(loopback, server.localPort).use { raw ->
                        raw.soTimeout = 5000
                        AdbChannel.connect(raw) { session.upgrade(raw) }
                        peer.get(8, TimeUnit.SECONDS)
                    }
                }
            }
        }
    }
}
