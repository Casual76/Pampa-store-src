package com.pampa.store.wear

import com.pampa.store.wear.protocol.WatchTrust
import org.junit.Assert.*
import org.junit.Test

class ReleaseTrustTest {
    @Test fun laReleaseNonAccettaPacchettiLocaliENellaQaNonInstallaNulla() {
        assertFalse(BuildConfig.DEBUG)
        val public = BuildConfig.APPLICATION_ID == WatchTrust.STORE_PACKAGE
        assertSame(if (public) WatchTrust.published else WatchTrust.preview, watchTrust)
        assertEquals(if (public) appNames.keys else emptySet<String>(), installable)
        assertEquals(5, appNames.size)
        for (name in appNames.keys) {
            assertEquals(name, watchTrust.catalogPackageName(name))
            for (suffix in listOf(".debug", ".dev", ".e4")) {
                assertNull(watchTrust.catalogPackageName(name + suffix))
                assertFalse(name + suffix in visiblePackages)
            }
        }
    }

    @Test fun laReleaseLeggeSoloLaFontePubblicata() {
        assertTrue(releaseSource(android.app.Application()) is PublishedSource)
        assertThrows(ClassNotFoundException::class.java) { Class.forName("com.pampa.store.wear.LocalSource") }
    }
}
