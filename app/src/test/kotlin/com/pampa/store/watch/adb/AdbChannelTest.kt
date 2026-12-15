package com.pampa.store.watch.adb

import io.github.muntashirakon.adb.AdbChannel
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class AdbChannelTest {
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
}
