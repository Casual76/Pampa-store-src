package com.pampa.store.wear

import com.pampa.store.wear.protocol.Reason
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReceiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val partial get() = File(folder.root, "ricezione.apk")
    private fun receive(input: InputStream, close: () -> Unit = {}) = runBlocking {
        receiveApk(partial, 3, { input }, close, timeout = 120) {}
    }
    @Test fun cortoLungoEInterruzioneCancellanoIlParziale() {
        for ((input, reason) in listOf(
            byteArrayOf(1, 2).inputStream() to Reason.SIZE,
            ByteArray(4).inputStream() to Reason.SIZE,
            object : InputStream() { override fun read(): Int = throw IOException() } to Reason.NETWORK,
        )) {
            var closed = false
            assertEquals(reason, assertThrows(Rejected::class.java) { receive(input) { closed = true } }.reason)
            assertFalse(partial.exists())
            assertTrue(closed)
        }
    }
    @Test fun nuovoInvioRiparteDaZero() {
        partial.writeBytes(ByteArray(42))
        val bytes = byteArrayOf(3, 1, 2)
        receive(bytes.inputStream())
        assertArrayEquals(bytes, partial.readBytes())
    }
    @Test fun unaLetturaBloccataSiInterrompeChiudendoIlCanale() {
        val closed = CountDownLatch(1)
        val input = object : InputStream() {
            override fun read(): Int {
                assertTrue(closed.await(5, TimeUnit.SECONDS))
                return -1
            }
        }
        assertEquals(Reason.STALLED, assertThrows(Rejected::class.java) {
            receive(input) { closed.countDown() }
        }.reason)
        assertFalse(partial.exists())
    }
    @Test fun ogniPassaggioDiUnIconaRichiedeHttpsEOrigineAmmessa() {
        assertTrue(iconAllowed("https://raw.githubusercontent.com/a/b"))
        assertTrue(iconAllowed("https://github.com:443/a"))
        for (url in listOf("https://altro.test/a", "https://github.com.evil.test", "https://user@github.com/",
            "http://github.com", "https://github.com:444", "https://github.com\\@altro.test")) {
            assertFalse(url, iconAllowed(url))
        }
    }
}
