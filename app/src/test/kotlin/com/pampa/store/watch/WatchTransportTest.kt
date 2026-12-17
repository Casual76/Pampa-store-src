package com.pampa.store.watch

import com.google.android.gms.wearable.ChannelClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTransportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun ilPolsoPuoChiudereIlCanaleDopoLUltimoByte() = runTest {
        val file = folder.newFile().apply { writeBytes(ByteArray(80_000)) }
        val finished = CompletableDeferred(ChannelClient.ChannelCallback.CLOSE_REASON_REMOTE_CLOSE)
        val output = object : ByteArrayOutputStream() {
            override fun close() { throw IOException() }
        }
        sendWatchFile(file, output, finished, {}, {})
        assertEquals(file.length(), output.size().toLong())
    }

    @Test fun dopoLUltimoByteSiLasciaAlPolsoIlTempoDiChiudere() = runTest {
        val file = folder.newFile().apply { writeBytes(ByteArray(80_000)) }
        for ((after, expected) in listOf(5_000L to 5_000L, 60_000L to 10_000L)) {
            // I byte li scrive un thread vero: il tempo virtuale deve partire quando il telefono comincia ad aspettare.
            val closed = async(start = CoroutineStart.LAZY) { delay(after); 0 }
            val began = currentTime
            sendWatchFile(file, ByteArrayOutputStream(), closed, {}, {})
            assertEquals(expected, currentTime - began)
            closed.cancel()
        }
    }

    @Test fun unCanaleInterrottoPrimaDellUltimoByteFallisce() = runTest {
        val file = folder.newFile().apply { writeBytes(ByteArray(80_000)) }
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (size() > 0) throw IOException()
                super.write(bytes, offset, length)
            }
        }
        val finished = CompletableDeferred(ChannelClient.ChannelCallback.CLOSE_REASON_REMOTE_CLOSE)
        val error = runCatching { sendWatchFile(file, output, finished, {}, {}) }.exceptionOrNull()
        assertTrue(error.toString(), error is IOException)
        assertTrue(output.size() in 1 until file.length().toInt())
    }
}
