package com.pampa.store.wear

import com.pampa.store.wear.protocol.*
import org.junit.Assert.*
import org.junit.Test

class DeliveryInstallRulesTest {
    private val id = WatchIdentity(WearIds.newOperationId(), false)
    private val phone = "telefono"
    private val hello = HelloRequest(listOf(Capabilities.CATALOG, Capabilities.INVENTORY))
    private val offer = Offer(id.id, WearIds.newOperationId(), "dev.pampa.fluidify", 3, "a".repeat(64), 100, 3000)
    private val path = WearPaths.apk(offer.operationId)
    private var watch = StoreRecord(id.id)

    private fun send(value: WearMessage, sender: String = phone, nearby: Boolean = true) =
        watch.message(sender, value.endpoint.path, checkNotNull(WearCodec.encode(value)), nearby)?.also {
            if (it is HelloRequest) watch = watch.copy(node = sender, common = it.capabilities.toSet())
        }

    @Test fun ilNodoDeveSalutareEConoscereLIdentita() {
        assertNull(send(offer))
        assertNull(send(hello, nearby = false))
        assertEquals(hello, send(hello))
        assertNull(send(offer.copy(watchInstallId = WearIds.newOperationId())))
        assertNull(send(offer, "altro"))
        assertNull(send(offer, nearby = false))
        assertNull(watch.message(phone, Endpoint.OFFER.path, ByteArray(8193), true))
        assertEquals(offer, send(offer))
    }

    @Test fun ilCanaleSiConsumaUnaVoltaSolaDopoAccept() {
        send(hello)
        send(offer)
        assertNull(watch.claim(phone, path, 1))
        val accepted = Status(id.id, offer.operationId, com.pampa.store.wear.protocol.Phase.ACCEPT)
        watch = watch.copy(transfer = Transfer(offer, accepted, 3000, 3000))
        assertNull(watch.claim("altro", path, 1))
        assertNull(watch.claim(phone, WearPaths.apk(WearIds.newOperationId()), 1))
        assertNull(watch.claim(phone, path, 3000))
        assertEquals(offer, watch.claim(phone, path, 1))
        val receiving = accepted.copy(phase = com.pampa.store.wear.protocol.Phase.RECEIVING)
        watch = watch.copy(transfer = Transfer(offer, receiving, 3000, 3000))
        assertNull(watch.claim(phone, path, 1))
    }

    @Test fun catalogoSoloDaDataItemDelNodoConCapacita() {
        val catalog = Catalog(listOf(CatalogEntry("f", offer.packageName, "Fluidify", "3", 3, 100)), "r")
        val bytes = checkNotNull(WearCodec.encode(catalog))
        val endpoint = Endpoint.CATALOG.path
        assertNull(watch.data(phone, endpoint, bytes))
        send(HelloRequest())
        assertNull(watch.data(phone, endpoint, bytes))
        send(hello)
        assertNull(send(catalog))
        assertNull(watch.data("altro", endpoint, bytes))
        val decoded = watch.data(phone, endpoint, bytes)
        assertEquals(catalog, decoded)
        watch = watch.copy(catalog = decoded)
        assertNull(watch.data(phone, endpoint, bytes))
        assertNull(watch.data(phone, endpoint, byteArrayOf(1)))
        assertEquals(catalog, watch.catalog)
    }
}
