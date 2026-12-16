package com.pampa.store.watch.adb

import com.pampa.store.ui.StoreThirdPartyLicenses
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAdbLicensesTest {
    @Test fun `crediti comprendono le dipendenze della prima installazione`() {
        for (name in listOf("libadb-android", "SPAKE2", "Bouncy Castle", "play-services-wearable 20.0.1")) {
            assertTrue(name, StoreThirdPartyLicenses.any { name in it.name })
        }
        val adb = StoreThirdPartyLicenses.single { it.name.startsWith("libadb-android") }
        val spake = StoreThirdPartyLicenses.single { it.name.startsWith("SPAKE2") }
        assertTrue(adb.licence.startsWith("Apache-2.0") && "BSD-3-Clause" in adb.licence)
        assertTrue("LGPL-3.0" in spake.licence && "ISC" in spake.licence)
        StoreThirdPartyLicenses.filter { "GPL" in it.licence }.forEach {
            assertTrue(it.name, !it.sourceUrl.isNullOrBlank())
        }
        assertTrue(StoreThirdPartyLicenses.none { "Conscrypt" in it.name || "BoringSSL" in it.name })
    }
}
