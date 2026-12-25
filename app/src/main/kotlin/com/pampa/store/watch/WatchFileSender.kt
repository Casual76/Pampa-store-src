package com.pampa.store.watch

import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun sendWatchFile(
    file: File,
    output: OutputStream,
    finished: Deferred<Int>,
    progress: (Float) -> Unit,
    close: () -> Unit,
) {
    // Solo la chiusura del canale può interrompere una write nativa bloccata.
    suspendCancellableCoroutine<Unit> { continuation ->
        continuation.invokeOnCancellation { runCatching { close() } }
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            continuation.resumeWith(runCatching {
                try {
                    file.inputStream().use { input ->
                        val size = input.channel.size()
                        val buffer = ByteArray(64 * 1024)
                        var sent = 0L
                        while (continuation.isActive) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            output.write(buffer, 0, n)
                            sent += n
                            progress(if (sent == size) 1f else (sent.toFloat() / size).coerceAtMost(.999999f))
                        }
                        if (sent != size) throw IOException()
                    }
                } finally {
                    runCatching { output.close() }
                }
            })
        }
    }
    // Dopo l'ultimo byte decide la ricevuta, anche se il polso chiude per primo.
    withTimeoutOrNull(10_000) { finished.await() }
}
