package com.pampa.store.wear

import com.pampa.store.wear.protocol.Reason
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

/** La lettura di ChannelClient può bloccarsi anche se la coroutine è stata annullata. */
internal suspend fun receiveApk(
    partial: File,
    size: Long,
    open: () -> InputStream,
    close: () -> Unit,
    timeout: Long = 30_000L,
    progress: (Float) -> Unit,
) = coroutineScope {
    val last = AtomicLong(System.nanoTime())
    val stalled = AtomicBoolean()
    val stream = AtomicReference<InputStream?>()
    val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            while (isActive) {
                delay(minOf(1000L, timeout))
                if ((System.nanoTime() - last.get()) / 1_000_000L >= timeout) {
                    stalled.set(true)
                    break
                }
            }
        } finally {
            runCatching(close)
            runCatching { stream.get()?.close() }
        }
    }
    var complete = false
    try {
        withContext(Dispatchers.IO) {
            open().use { input ->
                stream.set(input)
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var count = 0L
                    var sent = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size + 1 - count).toInt())
                        if (n == -1) break
                        if (n == 0) continue
                        last.set(System.nanoTime())
                        count += n
                        if (count > size) throw Rejected(Reason.SIZE)
                        try {
                            output.write(buffer, 0, n)
                        } catch (_: IOException) {
                            throw Rejected(Reason.SPACE)
                        }
                        if (count == size || count - sent >= maxOf(65536, size / 50)) {
                            sent = count
                            progress(count.toFloat() / size)
                        }
                    }
                    if (count != size) throw Rejected(Reason.SIZE)
                    output.fd.sync()
                }
            }
        }
        if (stalled.get()) throw Rejected(Reason.STALLED)
        complete = true
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        throw Rejected(if (stalled.get()) Reason.STALLED else (error as? Rejected)?.reason ?: Reason.NETWORK)
    } finally {
        guard.cancel()
        if (!complete) partial.delete()
    }
}
