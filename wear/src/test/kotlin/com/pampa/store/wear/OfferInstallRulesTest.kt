package com.pampa.store.wear

import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.ReleaseChannel
import com.pampa.store.wear.protocol.WearIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfferInstallRulesTest {
    private val offer = Offer(WearIds.newOperationId(), WearIds.newOperationId(), "dev.pampa.fluidify",
        3, "a".repeat(64), 100, 3000)
    private val policy = OfferPolicy(1000, true, true, 200, 30, false, 1, null)

    @Test fun scadenzaInclusiva() = assertEquals(Reason.EXPIRED, policy.copy(now = 3000).decline(offer))
    @Test fun origineNonAbilitata() = assertEquals(Reason.PERMISSION, policy.copy(allowed = false).decline(offer))
    @Test fun maiUnAppNuovaInAutomatico() {
        assertEquals(Reason.POLICY, policy.copy(installed = null).decline(offer))
        assertNull(policy.copy(installed = null).decline(offer.copy(manual = true)))
    }
    @Test fun preferenze() {
        assertEquals(Reason.AUTO_UPDATE_OFF, policy.copy(automatic = false).decline(offer))
        assertNull(policy.copy(automatic = false).decline(offer.copy(manual = true)))
        assertEquals(Reason.POLICY, policy.copy(channel = ReleaseChannel.STABLE)
            .decline(offer.copy(channel = ReleaseChannel.BETA)))
    }
    @Test fun serveSpazioAnchePerLaSessione() {
        assertEquals(Reason.SPACE, policy.copy(availableBytes = 199).decline(offer))
        assertNull(policy.decline(offer))
    }
    @Test fun batteriaBassaFuoriCarica() {
        assertEquals(Reason.BATTERY, policy.copy(battery = 14).decline(offer))
        assertNull(policy.copy(battery = 14, charging = true).decline(offer))
    }
    @Test fun confrontoPerCodice() {
        assertEquals(Reason.DOWNGRADE, policy.copy(installed = 4).decline(offer))
        assertEquals(Reason.ALREADY_INSTALLED, policy.copy(installed = 3).decline(offer))
        assertNull(policy.decline(offer))
    }
}
