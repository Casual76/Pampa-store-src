package com.pampa.store.watch

import com.pampa.store.data.Channel
import com.pampa.store.data.watchFixture
import com.pampa.store.wear.protocol.WearIds
import com.pampa.store.wear.protocol.WearRelease
import org.junit.Assert.*
import org.junit.Test

class WatchQueueTest {
    private val first = WearIds.newOperationId()
    private val second = WearIds.newOperationId()
    private val build = requireNotNull(watchFixture().wear?.stable)

    private fun job(id: String, app: String) =
        WatchOp(id, app, "dev.pampa.$app", WearIds.newOperationId(), Channel.STABLE, build, true, "r")

    private fun WatchBook.add(op: WatchOp) = requireNotNull(enqueue(op, null, 0))

    @Test fun dueOrologiNonSiBloccanoTraLoro() {
        val a = job(first, "fluidify")
        val b = job(second, "fluidify")
        val next = job(first, "fluidweather")
        val book = WatchBook().add(a).add(b).add(next)
        assertNull(book.enqueue(a, null, 0))
        assertNull(book.enqueue(job(first, "fluidify"), null, 0))
        assertEquals(a, book.operations.head(first))
        assertEquals(b, book.operations.head(second))
        val after = book.operations - a
        assertEquals(next, after.head(first))
        assertNull((after - next).head(first))
        assertEquals(b, after.head(second))
    }

    @Test fun unaVersionePiuNuovaSostituisceSoloIlLavoroInAttesa() {
        val head = job(first, "uno")
        val old = job(first, "due")
        val new = job(first, "due").copy(release = build.copy(versionCode = build.versionCode + 1))
        val book = WatchBook().add(head).add(old)
        assertNull(book.enqueue(new, old.operationId, 0))
        val result = book.add(new)
        assertNull(result.enqueue(job(first, "due"), null, 0))
        assertEquals(listOf(head, new), result.operations)
    }

    @Test fun datiSalvatiNonValidiNonCreanoLavori() {
        val op = job(first, "uno")
        assertFalse(op.copy(watchId = "").valid())
        assertFalse(op.copy(appId = "").valid())
        assertFalse(op.copy(operationId = "rotto").valid())
        assertFalse(op.copy(release = WearRelease()).valid())
    }
}
