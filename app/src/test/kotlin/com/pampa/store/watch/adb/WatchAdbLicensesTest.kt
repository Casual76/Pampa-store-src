package com.pampa.store.watch.adb

import com.pampa.store.ui.StoreThirdPartyLicenses
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAdbLicensesTest {
    @Test fun `crediti comprendono le dipendenze della prima installazione`() {
        for (name in listOf("libadb-android", "SPAKE2", "Bouncy Castle")) {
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

    @Test fun `il formato delle impostazioni ha la sua licenza, col testo dentro l'app`() {
        assertEquals("BSD-3-Clause", StoreThirdPartyLicenses.single { it.name.startsWith("Protocol Buffers") }.licence)
        val text = checkNotNull(File("src/main/assets/licenses/protobuf.txt").takeIf(File::exists)).readText()
        assertTrue("Copyright 2008 Google Inc." in text && "Redistributions in binary form must reproduce" in text)
    }
}
