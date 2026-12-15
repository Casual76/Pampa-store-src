package com.pampa.store.data

import com.pampa.store.wear.protocol.WearIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchQueueTest {
    @Test
    fun dueOrologiNonSiBloccanoTraLoroENonEntranoNellaCodaTelefono() {
        val first = WearIds.newOperationId()
        val second = WearIds.newOperationId()
        val build = requireNotNull(watchFixture().wear?.stable)
        val a = WatchJob(first, "fluidify", build, Channel.BETA)
        val b = WatchJob(second, "fluidify", build, Channel.BETA)
        val next = WatchJob(first, "fluidweather", build, Channel.STABLE)
        val phone = QueueEntry("fluidify", "Fluidify", Channel.STABLE, "2.0")
        val queue = WatchQueue().enqueue(a).enqueue(b).enqueue(next)
            .enqueue(a.copy(operationId = WearIds.newOperationId()))
        assertEquals(a, queue.head(first))
        assertEquals(b, queue.head(second))
        assertEquals(a, queue.remove(second, a.operationId).head(first))
        val after = queue.remove(first, a.operationId)
        assertEquals(next, after.head(first))
        assertNull(after.remove(first, next.operationId).head(first))
        assertEquals(b, after.head(second))
        assertEquals(listOf(phone), emptyList<QueueEntry>().enqueue(listOf(phone)))
    }
}
