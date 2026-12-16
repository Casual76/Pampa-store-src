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
        description = "Musica", iconUrl = "https://github.com/icona.png", channel = ReleaseChannel.BETA)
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
        assertEquals("/pampa-store/v1/catalog/$watch", WearPaths.catalog(watch))
        assertThrows(IllegalArgumentException::class.java) { WearPaths.catalog("altro") }
    }

    private fun roundTrip(path: String, message: WearMessage): String {
        val bytes = requireNotNull(WearCodec.encode(message))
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
        val bytes = requireNotNull(WearCodec.encode(offer))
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
        assertEquals(first.id, WearPaths.apkOperationId(WearPaths.apk(first.id)))
        assertEquals(false, first.regenerated)
        dir.resolve("watch-install-id").writeText("")
        val replacement = WearIds.watchInstallId(dir)
        assertTrue(replacement.regenerated)
        assertNotEquals(first.id, replacement.id)
        assertEquals(replacement.id, WearIds.watchInstallId(dir).id)
        roundTrip("hello", Hello(replacement.id, "1", 1, 35, listOf("arm64-v8a"), identityRegenerated = true))
        val wire = requireNotNull(WearCodec.encode(offer)).decodeToString()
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
        val bytes = requireNotNull(WearCodec.encode(offer.copy(notes = text)))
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
            Catalog(listOf(entry, entry)),
            Catalog(listOf(entry.copy(description = "x".repeat(100_000)))),
        )
        bad.forEach { assertNull(WearCodec.encode(it)) }
        val wire = requireNotNull(WearCodec.encode(offer)).decodeToString()
        assertEquals(Decoded.Unreadable, read(Endpoint.OFFER, wire.replace(hash, "abc")))
        assertEquals(Decoded.Unreadable, read(Endpoint.OFFER, wire.replace("5000000001", "0")))
    }

    @Test
    fun riconosceLaVersioneFuturaAncheDalPercorso() {
        for (suffix in listOf("hello", "nuovo", "apk/$operation")) {
            assertEquals(Decoded.FutureVersion(23), WearCodec.decode("/pampa-store/v23/$suffix", byteArrayOf()))
        }
        for (v in listOf("0", "02", "-1", "x", "99999999999")) {
            assertEquals(Decoded.Unreadable, WearCodec.decode("/pampa-store/v$v/hello", byteArrayOf()))
        }
    }

    @Test
    fun ilSalutoDichiaraLeVersioniSupportate() {
        val raw = roundTrip("hello", Hello(watch, "1", 1, 35, listOf("x86")))
        assertTrue(raw.contains(""""minProtocolVersion":1"""))
        assertTrue(raw.contains(""""maxProtocolVersion":1"""))
        for (invalid in listOf("0", "2", "-1")) {
            assertEquals(Decoded.Unreadable, read(Endpoint.HELLO,
                raw.replace("minProtocolVersion\":1", "minProtocolVersion\":$invalid")))
        }
        val newer = Hello(watch, "2", 2, 36, listOf("arm64-v8a"), maxProtocolVersion = 2)
        roundTrip("hello", newer)
        assertNull(WearCodec.encode(newer.copy(maxProtocolVersion = 0)))
        assertEquals("hello-request", Endpoint.HELLO_REQUEST.segment)
        assertEquals(setOf(Capabilities.CATALOG), Capabilities.negotiate(
            listOf(Capabilities.INVENTORY, Capabilities.CATALOG),
            listOf(Capabilities.CATALOG, Capabilities.INSTALL_REQUEST),
        ))
        assertTrue(Capabilities.negotiate(emptyList(), listOf(Capabilities.CATALOG)).isEmpty())
    }

    @Test
    fun unNuovoMotivoRichiedeLaCapacitaSuEntrambiILati() {
        val thermal = "reason-thermal"
        val phone = HelloRequest(listOf(Capabilities.CATALOG))
        val watchHello = Hello(watch, "2", 2, 36, listOf("arm64-v8a"), capabilities = listOf(thermal))
        val common = Capabilities.negotiate(phone.capabilities, watchHello.capabilities)
        assertTrue(thermal !in common)
        val fallback = roundTrip("status", Status(watch, operation, Phase.DECLINE, Reason.UNAVAILABLE))
        assertEquals(Decoded.Unreadable, read(Endpoint.STATUS, fallback.replace("unavailable", "thermal")))
        assertEquals(setOf(thermal), Capabilities.negotiate(phone.capabilities + thermal, watchHello.capabilities))
    }

    @Test
    fun catalogoOltre64KiBNonLancia() {
        val entries = (1..64).map {
            entry.copy(id = "app$it", packageName = "dev.app$it", description = "界".repeat(512),
                iconUrl = "https://github.com/icona")
        }
        val smaller = Catalog(entries.take(32))
        val bytes = requireNotNull(WearCodec.encode(smaller))
        assertTrue(bytes.size <= 64 * 1024)
        assertEquals(Decoded.Valid(smaller), WearCodec.decode(Endpoint.CATALOG.path, bytes))
        assertNull(WearCodec.encode(Catalog(entries)))
    }

    @Test
    fun unIconaNonAmmessaSparisceMaLAppRestaNelCatalogo() {
        val valid = entry.copy(iconUrl = "https://raw.githubusercontent.com/pampa/icona")
        val wire = roundTrip("catalog", Catalog(listOf(valid)))
        assertEquals(Decoded.Unreadable, read(Endpoint.CATALOG, wire.replace("raw.githubusercontent.com", "example.org")))
        for (bad in listOf("https://example.org/i", "https://github.com/a b", "https://github.com:8000/i",
            "https://github.com.evil.test/i", "https://user@github.com/i", "file:///icona")) {
            val other = entry.copy(id = "altra", packageName = "a.b", iconUrl = bad)
            val bytes = requireNotNull(WearCodec.encode(Catalog(listOf(valid, other))))
            assertEquals(Decoded.Valid(Catalog(listOf(valid, other.copy(iconUrl = "")))),
                WearCodec.decode(Endpoint.CATALOG.path, bytes))
        }
    }

    @Test
    fun laRichiestaDiSalutoDichiaraLeVersioniDelTelefono() {
        val raw = roundTrip("hello-request", HelloRequest(listOf(Capabilities.CATALOG), maxProtocolVersion = 3))
        assertTrue(raw, raw.contains(""""minProtocolVersion":1"""))
        assertTrue(raw, raw.contains(""""maxProtocolVersion":3"""))
        // Un telefono che non dichiara l'intervallo parla solo la v1.
        assertEquals(Decoded.Valid(HelloRequest()),
            read(Endpoint.HELLO_REQUEST, """{"type":"hello-request","protocolVersion":1,"capabilities":[]}"""))
        assertNull(WearCodec.encode(HelloRequest(minProtocolVersion = 2, maxProtocolVersion = 2)))
        assertNull(WearCodec.encode(HelloRequest(maxProtocolVersion = 0)))
    }

    @Test
    fun sullaRadiceV1IlCorpoPortaSempreUno() {
        val all = listOf(HelloRequest(), offer, Cancel(watch, operation),
            Status(watch, operation, Phase.ACCEPT), Hello(watch, "9", 9, 36, listOf("arm64-v8a"), maxProtocolVersion = 9))
        for (message in all) {
            assertTrue(message.endpoint.path.startsWith("/pampa-store/v1/"))
            val wire = requireNotNull(WearCodec.encode(message)).decodeToString()
            assertTrue(wire, wire.contains(""""protocolVersion":1,""") || wire.contains(""""protocolVersion":1}"""))
        }
    }

    @Test
    fun gliApkArrivanoSoloDaGithubAncheDopoIRedirect() {
        for (good in listOf(
            "https://github.com/Casual76/Fluidify/releases/download/stable-v1/app-wear.apk",
            "https://release-assets.githubusercontent.com/github-production-release-asset/1?sp=r&sig=a%2Bb",
            "https://objects.githubusercontent.com:443/x",
        )) assertTrue(good, ApkOrigins.isAllowed(good))
        for (bad in listOf("", "http://github.com/x", "https://raw.githubusercontent.com/x", "https://example.org/x",
            "https://github.com.evil.test/x", "https://user@github.com/x", "https://github.com:8443/x",
            "https://github.com/a b", "//github.com/x", "file:///x", "https://evil.githubusercontent.com/x")) {
            assertEquals(bad, false, ApkOrigins.isAllowed(bad))
        }
    }
}
