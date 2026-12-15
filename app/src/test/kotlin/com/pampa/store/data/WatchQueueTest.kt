package com.pampa.store.data

import com.pampa.store.wear.protocol.WearIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchQueueTest {
    private val first = WearIds.newOperationId()
    private val second = WearIds.newOperationId()
    private val build = requireNotNull(watchFixture().wear?.stable)

    @Test
    fun dueOrologiNonSiBloccanoTraLoro() {
        val a = requireNotNull(WatchJob.create(first, "fluidify", build, Channel.BETA))
        val b = requireNotNull(WatchJob.create(second, "fluidify", build, Channel.BETA))
        val next = requireNotNull(WatchJob.create(first, "fluidweather", build, Channel.STABLE))
        val queue = WatchQueue().enqueue(a).queue.enqueue(b).queue.enqueue(next).queue
        assertEquals(EnqueueOutcome.DUPLICATE_OPERATION, queue.enqueue(a).outcome)
        val active = requireNotNull(WatchJob.create(first, "fluidify", build, Channel.BETA))
        assertEquals(EnqueueOutcome.ACTIVE, queue.enqueue(active).outcome)
        assertEquals(a, queue.head(first))
        assertEquals(b, queue.head(second))
        assertEquals(a, queue.remove(second, a.operationId).head(first))
        val after = queue.remove(first, a.operationId)
        assertEquals(next, after.head(first))
        assertNull(after.remove(first, next.operationId).head(first))
        assertEquals(b, after.head(second))
    }

    @Test
    fun unaVersionePiuNuovaSostituisceSoloIlLavoroInAttesa() {
        val head = requireNotNull(WatchJob.create(first, "uno", build, Channel.STABLE))
        val old = requireNotNull(WatchJob.create(first, "due", build, Channel.STABLE))
        val new = requireNotNull(WatchJob.create(first, "due", build.copy(versionCode = build.versionCode + 1), Channel.STABLE))
        val added = WatchQueue().enqueue(head).queue.enqueue(old)
        assertEquals(EnqueueOutcome.ADDED, added.outcome)
        val result = added.queue.enqueue(new)
        assertEquals(EnqueueOutcome.REPLACED, result.outcome)
        assertEquals(EnqueueOutcome.ALREADY_QUEUED, result.queue.enqueue(old).outcome)
        assertEquals(new, result.queue.remove(first, old.operationId).remove(first, head.operationId).head(first))
    }

    @Test
    fun datiSalvatiNonValidiNonCreanoLavori() {
        assertNull(WatchJob.create("", "uno", build, Channel.STABLE))
        assertNull(WatchJob.create(first, "", build, Channel.STABLE))
        assertNull(WatchJob.create(first, "uno", build, Channel.STABLE, "rotto"))
        assertNull(WatchJob.create(first, "uno", WearRelease(), Channel.STABLE))
    }
}
