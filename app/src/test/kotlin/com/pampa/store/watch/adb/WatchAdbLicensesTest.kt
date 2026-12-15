package com.pampa.store.watch.adb

import com.pampa.store.ui.StoreThirdPartyLicenses
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAdbLicensesTest {
    @Test fun `crediti comprendono le dipendenze della prima installazione`() {
        for (name in listOf("libadb-android", "SPAKE2", "Conscrypt", "BoringSSL", "Bouncy Castle")) {
            assertTrue(name, StoreThirdPartyLicenses.any { name in it.name })
        }
    }
}
