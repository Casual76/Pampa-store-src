package com.pampa.store.wear

import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Phase as WirePhase

internal val capabilities = listOf(Capabilities.CATALOG, Capabilities.INVENTORY, Capabilities.INSTALL_REQUEST)

/** C'è un'operazione aperta col telefono associato. Quelle del polso non lo riguardano. */
internal val StoreRecord.serving get() = transfer?.own == false || request?.own == false

internal fun StoreRecord.ownId(id: String) = transfer?.own == true && transfer.offer.operationId == id ||
    request?.own == true && request.message.operationId == id

internal fun StoreRecord.message(sender: String, path: String, bytes: ByteArray, nearby: Boolean): WearMessage? {
    if (sender.isBlank() || !nearby) return null
    val message = (WearCodec.decode(path, bytes) as? Decoded.Valid)?.message ?: return null
    if (message is HelloRequest) return message.takeIf { node == sender || !serving }
    if (sender != node) return null
    return when (message) {
        is Offer -> message.takeIf { it.watchInstallId == watch }
        is Cancel -> message.takeIf { it.watchInstallId == watch }
        else -> null
    }
}

internal fun StoreRecord.data(sender: String, path: String, bytes: ByteArray): Catalog? {
    if (node != sender || Capabilities.CATALOG !in common) return null
    val next = (WearCodec.decode(path, bytes) as? Decoded.Valid)?.message as? Catalog ?: return null
    return next.takeUnless { it == catalog }
}

internal fun StoreRecord.channelOffer(sender: String, path: String, phase: WirePhase): Offer? =
    transfer?.offer?.takeIf {
        !transfer.own && transfer.status.phase == phase && sender == node && it.watchInstallId == watch &&
            it.operationId == WearPaths.apkOperationId(path)
    }

internal fun StoreRecord.claim(sender: String, path: String, now: Long): Offer? =
    channelOffer(sender, path, WirePhase.ACCEPT)?.takeIf { now < it.expiresAtEpochMs }
