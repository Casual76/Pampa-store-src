package com.pampa.store.data

import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WatchReleaseTest {
    @Test
    fun releasePubblicataEReleaseQaR8() {
        val app = watchFixture()
        val store = StoreReleaseChannels(wear = watchFixture(WatchTrust.STORE_PACKAGE).wear)
        val release = requireNotNull(app.wear?.stable)
        val published = releaseWatchTrust("com.pampa.store")
        val qa = releaseWatchTrust("com.pampa.store.debug")
        assertEquals(WatchReleaseResult.Valid(release), app.watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.Valid(release), store.watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.DisplayOnly(release), app.watchRelease(Channel.STABLE, qa))
        assertEquals(WatchReleaseResult.DisplayOnly(release), store.watchRelease(Channel.STABLE, qa))
        assertFalse(qa.matches(app.packageName, listOf(PUBLIC_SIGNER)))
        assertNull(currentWatchTrust.catalogPackageName("dev.pampa.fluidify.e4"))
    }
}
