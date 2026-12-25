package com.pampa.store.watch

import android.content.Context
import com.pampa.store.wear.protocol.DeliveryFailure
import com.pampa.store.wear.protocol.Reason
import java.io.File

/** Senza Play services nessun orologio risponde: come su un telefono che non li ha. */
internal class PlayWatchLink(@Suppress("UNUSED_PARAMETER") context: Context) : WatchLink {
    override suspend fun nodes(): List<WatchNode> = unavailable()
    override suspend fun nearby(node: String): Boolean = unavailable()
    override suspend fun send(node: String, path: String, bytes: ByteArray): Unit = unavailable()
    override suspend fun publish(path: String, bytes: ByteArray): Unit = unavailable()
    override suspend fun delete(path: String): Unit = unavailable()
    override suspend fun transfer(node: String, path: String, file: File, openWithinMs: Long, progress: (Float) -> Unit): Unit = unavailable()

    private fun unavailable(): Nothing = throw DeliveryFailure(Reason.UNAVAILABLE)
}
