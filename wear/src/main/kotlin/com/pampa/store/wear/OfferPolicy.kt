package com.pampa.store.wear

import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.ReleaseChannel

internal data class OfferPolicy(
    val now: Long, val allowed: Boolean, val automatic: Boolean, val availableBytes: Long,
    val battery: Int, val charging: Boolean, val installed: Long?, val channel: ReleaseChannel?,
) {
    fun decline(offer: Offer): Reason? = when {
        now >= offer.expiresAtEpochMs -> Reason.EXPIRED
        !allowed -> Reason.PERMISSION
        !offer.manual && !automatic -> Reason.AUTO_UPDATE_OFF
        !offer.manual && installed == null -> Reason.POLICY
        !offer.manual && channel == ReleaseChannel.STABLE && offer.channel == ReleaseChannel.BETA -> Reason.POLICY
        installed == offer.versionCode -> Reason.ALREADY_INSTALLED
        installed != null && installed > offer.versionCode -> Reason.DOWNGRADE
        availableBytes < 2 * offer.sizeBytes -> Reason.SPACE
        !charging && battery !in 15..100 -> Reason.BATTERY
        else -> null
    }
}
