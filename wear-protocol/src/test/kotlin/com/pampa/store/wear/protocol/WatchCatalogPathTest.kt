package com.pampa.store.wear.protocol

import org.junit.Assert.*
import org.junit.Test

class WatchCatalogPathTest {
    @Test fun ilPercorsoPersonaleRichiedeEntrambeLeCapacita() {
        val a = WearIds.newOperationId()
        val b = WearIds.newOperationId()
        val both = setOf(Capabilities.CATALOG, WatchCatalogPath.CAPABILITY)
        val basic = Capabilities.negotiate(both, setOf(Capabilities.CATALOG))
        assertEquals(Endpoint.CATALOG.path, WatchCatalogPath.forWatch(a, basic))
        assertEquals("/pampa-store/v1/catalog/$a", WatchCatalogPath.forWatch(a, both))
        assertNotEquals(WatchCatalogPath.forWatch(a, both), WatchCatalogPath.forWatch(b, both))
        assertThrows(IllegalArgumentException::class.java) { WatchCatalogPath.forWatch("altro", both) }
        assertThrows(IllegalArgumentException::class.java) { WatchCatalogPath.forWatch(a, emptySet()) }
    }
}
