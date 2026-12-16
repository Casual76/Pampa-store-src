package com.pampa.store.wear

import com.pampa.store.wear.protocol.*

internal val capabilities = listOf(Capabilities.CATALOG, Capabilities.INVENTORY, Capabilities.INSTALL_REQUEST,
    WatchCatalogPath.CAPABILITY)

internal class Delivery(
    private val identity: WatchIdentity,
    var node: String? = null,
    var common: Set<String> = emptySet(),
    var catalog: Catalog? = null,
) {
    var offer: Offer? = null
        set(value) {
            field = value
            claimed = false
        }
    private var claimed = false

    fun restoreVerified(value: Offer) {
        offer = value
        claimed = true
    }

    fun message(sender: String, path: String, bytes: ByteArray, nearby: Boolean): WearMessage? {
        if (sender.isBlank() || !nearby) return null
        val message = (WearCodec.decode(path, bytes) as? Decoded.Valid)?.message ?: return null
        if (message is HelloRequest) {
            if (node != sender) {
                if (offer != null) return null
                catalog = null
            }
            node = sender
            common = Capabilities.negotiate(capabilities, message.capabilities)
            return message
        }
        if (sender != node) return null
        return when (message) {
            is Offer -> message.takeIf { it.watchInstallId == identity.id }
            is Cancel -> message.takeIf { it.watchInstallId == identity.id }
            else -> null
        }
    }

    fun data(sender: String, path: String, bytes: ByteArray): Catalog? {
        if (node != sender || Capabilities.CATALOG !in common) return null
        val next = (WearCodec.decode(path, bytes) as? Decoded.Valid)?.message as? Catalog ?: return null
        return next.takeUnless { it == catalog }?.also { catalog = it }
    }

    fun claim(sender: String, path: String, now: Long): Offer? =
        offer?.takeIf {
            !claimed && sender == node && it.watchInstallId == identity.id &&
                it.operationId == WearPaths.apkOperationId(path) && now < it.expiresAtEpochMs
        }?.also { claimed = true }
}
