package com.pampa.store.wear.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WearCodecTest {
    @get:Rule val folder = TemporaryFolder()

    private val watch = "87551fc5-3b07-4db0-9c79-b16689f1efd1"
    private val operation = "9a7f33fa-ec58-4030-8023-bde7096d540c"
    private val pkg = "dev.pampa.fluidify"
    private val hash = "ab".repeat(32)
    private val offer = Offer(watch, operation, pkg, 5_000_000_001, hash, 42, 1_800_000_000_000,
        channel = ReleaseChannel.BETA, manual = true, notes = "Novità", catalogRevision = "r12")
    private val entry = CatalogEntry("fluidify", pkg, "Fluidify", "2.3", 42, 123,
        description = "Musica", iconUrl = "https://example.org/icona.png")
    private val installed = InventoryEntry(pkg, 41, "2.2", listOf(hash), "com.pampa.store", "com.pampa.store")

    @Test
    fun tuttiIMessaggiELeFasiFannoAndataERitornoSulProprioPercorso() {
        val messages = mapOf(
            "hello" to Hello(watch, "1.9", 38, 35, listOf("arm64-v8a"), true, true, listOf("catalog")),
            "hello-request" to HelloRequest(),
            "inventory" to Inventory(watch, listOf(installed)),
            "catalog" to Catalog(listOf(entry), "r12"),
            "offer" to offer,
            "cancel" to Cancel(watch, operation),
            "install-request" to InstallRequest(watch, operation, "fluidify"),
        )
        assertEquals("pampa_store_wear", WearPaths.CAPABILITY)
        for ((path, message) in messages) roundTrip(path, message)
        val names = listOf("accept", "decline", "receiving", "verifying", "installing",
            "awaiting-confirmation", "installed", "failed", "cancelled")
        assertEquals(names.size, Phase.entries.size)
        for ((phase, name) in Phase.entries.zip(names)) {
            val reason = if (phase == Phase.FAILED || phase == Phase.DECLINE) Reason.SPACE else null
            val raw = roundTrip("status", Status(watch, operation, phase, reason))
            assertTrue(raw, raw.contains(""""phase":"$name""""))
        }
        assertEquals("/pampa-store/v1/apk/$operation", WearPaths.apk(operation))
        assertEquals(operation, WearPaths.apkOperationId(WearPaths.apk(operation)))
        assertNull(WearPaths.apkOperationId("/altro/apk/$operation"))
    }

    private fun roundTrip(path: String, message: WearMessage): String {
        val bytes = WearCodec.encode(message)
        val wire = bytes.decodeToString()
        assertTrue(wire, wire.contains(""""protocolVersion":1"""))
        assertEquals("/pampa-store/v1/$path", message.endpoint.path)
        assertEquals(Decoded.Valid(message), WearCodec.decode(message.endpoint.path, bytes))
        return wire
    }

    private fun read(endpoint: Endpoint, text: String) = WearCodec.decode(endpoint.path, text.encodeToByteArray())

    @Test
    fun campiFuturiSiIgnoranoEVersioniFutureSiDistinguonoAncheConUnCorpoDiverso() {
        val raw = """{"protocolVersion":1,"type":"hello","watchInstallId":"$watch","versionName":"1",
            "versionCode":1,"sdkInt":35,"abis":["x86"],"nuovo":{"campo":true}}"""
        assertEquals(Decoded.Valid(Hello(watch, "1", 1, 35, listOf("x86"))), read(Endpoint.HELLO, raw))
        Endpoint.entries.forEach {
            assertEquals(Decoded.FutureVersion(2), read(it, """{"protocolVersion":2,"nuovo":true}"""))
        }
        for (invalid in listOf("0", "-1", "null", "true", "\"2\"", "1.5")) {
            assertEquals(Decoded.Unreadable, read(Endpoint.HELLO, raw.replace("Version\":1", "Version\":$invalid")))
        }
    }

    @Test
    fun maiEccezioniPerTipoOPercorsoErratoByteRottiCampiAssentiOLimitiSuperati() {
        for (endpoint in Endpoint.entries) {
            for (bad in listOf("", "null", "[]", "{}", "{", """{"protocolVersion":1}""", "[".repeat(5000))) {
                assertEquals(Decoded.Unreadable, read(endpoint, bad))
            }
            assertEquals(Decoded.Unreadable, WearCodec.decode(endpoint.path, byteArrayOf(0xC3.toByte(), 0x28)))
            val padded = """{"protocolVersion":2}""".padEnd(endpoint.maxBytes)
            assertEquals(Decoded.FutureVersion(2), read(endpoint, padded))
            assertEquals(Decoded.Unreadable, read(endpoint, padded + " "))
        }
        val bytes = WearCodec.encode(offer)
        assertEquals(Decoded.Unreadable, WearCodec.decode(Endpoint.CANCEL.path, bytes))
        assertEquals(Decoded.Unreadable, WearCodec.decode("/altro", bytes))
        val badUtf8 = bytes.copyOf().apply { this[bytes.decodeToString().indexOf("Novit")] = 0xff.toByte() }
        assertEquals(Decoded.Unreadable, WearCodec.decode(Endpoint.OFFER.path, badUtf8))
    }

    @Test
    fun idCasualiPersistenzaPerInstallazioneERifiutoDiPercorsiAmbigui() {
        val dir = folder.newFolder()
        val first = WearIds.watchInstallId(dir)
        assertEquals(first, WearIds.watchInstallId(dir))
        assertNotEquals(first, WearIds.watchInstallId(folder.newFolder()))
        assertNotEquals(WearIds.newOperationId(), WearIds.newOperationId())
        assertEquals(first, WearPaths.apkOperationId(WearPaths.apk(first)))
        val wire = WearCodec.encode(offer).decodeToString()
        for (bad in listOf("", " ", "..", "../$operation", "$operation/", "abc", operation + "0", "é".repeat(36))) {
            assertNull(WearPaths.apkOperationId("/pampa-store/v1/apk/$bad"))
            assertThrows(IllegalArgumentException::class.java) { WearPaths.apk(bad) }
            for (id in listOf(watch, operation)) {
                assertEquals(Decoded.Unreadable, read(Endpoint.OFFER, wire.replace(id, bad)))
            }
        }
    }

    @Test
    fun noteCorteSenzaSpezzareLeEmoji() {
        val text = "a".repeat(598) + "🎶🎶"
        val bytes = WearCodec.encode(offer.copy(notes = text))
        assertEquals(Decoded.Valid(offer.copy(notes = "a".repeat(598) + "…")), WearCodec.decode(Endpoint.OFFER.path, bytes))
    }

    @Test
    fun rifiutaDatiIncoerentiAncheInInvio() {
        val bad = listOf(
            offer.copy(operationId = "x"), offer.copy(watchInstallId = "x"), offer.copy(versionCode = 0),
            offer.copy(sha256 = "g".repeat(64)), offer.copy(sizeBytes = 0), offer.copy(sizeBytes = 104857601),
            offer.copy(packageName = "../foo"), offer.copy(expiresAtEpochMs = 0),
            Cancel("x", operation), InstallRequest(watch, "", "app"), InstallRequest(watch, operation, "../x"),
            Status(watch, operation, Phase.FAILED), Status(watch, operation, Phase.RECEIVING, progress = 1.5f),
            Inventory(watch, listOf(installed.copy(signers = listOf("x")))),
            Inventory(watch, listOf(installed, installed)),
            Catalog(listOf(entry.copy(iconUrl = "file:///icona"))), Catalog(listOf(entry, entry)),
            Catalog(listOf(entry.copy(description = "x".repeat(100_000)))),
        )
        bad.forEach { assertThrows(IllegalArgumentException::class.java) { WearCodec.encode(it) } }
        val wire = WearCodec.encode(offer).decodeToString()
        assertEquals(Decoded.Unreadable, read(Endpoint.OFFER, wire.replace(hash, "abc")))
        assertEquals(Decoded.Unreadable, read(Endpoint.OFFER, wire.replace("5000000001", "0")))
    }
}
