package com.pampa.store.wear.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTrustTest {
    private val signer = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
    private val published = WatchTrust.published
    private val repositories = mapOf(
        "com.pampa.store" to "Pampa-store",
        "dev.antigravity.classevivaexpressive" to "classeviva-expressive",
        "dev.pampa.fluidify" to "Fluidify",
        "dev.pampa.fluidweather" to "FluidWeather",
        "dev.pampa.pampai" to "PampAI",
    )

    @Test
    fun tabellaUnicaPerTelefonoEPolso() {
        for ((pkg, repo) in repositories) {
            assertEquals(pkg, published.catalogPackageName(pkg))
            assertTrue(published.matchesRepository(pkg, "Casual76", repo))
            assertFalse(published.matchesRepository(pkg, "altri", repo))
            assertFalse(published.matchesRepository(pkg, "Casual76", "$repo/falso"))
            assertTrue(published.matches(pkg, listOf(signer.uppercase())))
            for (bad in listOf(emptyList(), listOf(signer, signer.uppercase()), listOf("f".repeat(64)),
                listOf(signer, "a".repeat(64)), listOf(" $signer"), listOf(signer.chunked(2).joinToString(":")))) {
                assertFalse(published.matches(pkg, bad))
            }
            for (suffix in listOf(".debug", ".dev", ".e4")) {
                assertNull(published.catalogPackageName(pkg + suffix))
                assertFalse(published.matches(pkg + suffix, listOf(signer)))
            }
        }
        assertFalse(published.matches("dev.pampa.altra", listOf(signer)))
    }

    @Test
    fun leChiaviIniettateValgonoSoloPerLaVarianteEsatta() {
        val pkg = "dev.pampa.fluidify"
        val local = "ab".repeat(32)
        val pins = mutableMapOf("$pkg.local" to setOf(local), pkg to setOf(local))
        val trust = WatchTrust.testing(setOf(".local"), pins)
        pins.clear()
        assertTrue(trust.matches("$pkg.local", listOf(local.uppercase())))
        assertFalse(trust.matches(pkg, listOf(local)))
        assertFalse(trust.matches(pkg, listOf(signer)))
        assertFalse(trust.matches("$pkg.local", listOf(signer)))
        assertFalse(trust.matches("$pkg.local", listOf(local, local)))
        assertNull(trust.catalogPackageName("$pkg.local.local"))
        assertNull(trust.catalogPackageName("other.app.local"))
    }
}
