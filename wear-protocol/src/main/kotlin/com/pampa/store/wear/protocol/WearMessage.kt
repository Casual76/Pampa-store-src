package com.pampa.store.wear.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val PROTOCOL_VERSION = 1

object Capabilities {
    const val INVENTORY = "inventory"
    const val CATALOG = "catalog"
    const val INSTALL_REQUEST = "install-request"

    fun negotiate(local: Collection<String>, remote: Collection<String>): Set<String> = local.intersect(remote.toSet())
}

@Serializable
sealed class WearMessage {
    /** Versione del messaggio. Sulla radice v1 resta 1 anche se [PROTOCOL_VERSION] cresce. */
    val protocolVersion: Int = 1
}

@Serializable
@SerialName("hello")
data class Hello(
    val watchInstallId: String,
    val versionName: String,
    val versionCode: Long,
    val sdkInt: Int,
    val abis: List<String>,
    val canRequestPackageInstalls: Boolean = false,
    val autoUpdate: Boolean = false,
    val capabilities: List<String> = emptyList(),
    val minProtocolVersion: Int = 1,
    val maxProtocolVersion: Int = PROTOCOL_VERSION,
    val identityRegenerated: Boolean = false,
) : WearMessage()

@Serializable
@SerialName("hello-request")
data class HelloRequest(
    val capabilities: List<String> = emptyList(),
    val minProtocolVersion: Int = 1,
    val maxProtocolVersion: Int = PROTOCOL_VERSION,
) : WearMessage()

@Serializable
@SerialName("inventory")
data class Inventory(
    val watchInstallId: String,
    val apps: List<InventoryEntry> = emptyList(),
) : WearMessage()

@Serializable
data class InventoryEntry(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val signers: List<String>,
    val installer: String? = null,
    val updateOwner: String? = null,
)

@Serializable
@SerialName("catalog")
data class Catalog(
    val apps: List<CatalogEntry> = emptyList(),
    val revision: String = "",
) : WearMessage()

@Serializable
data class CatalogEntry(
    val id: String,
    val packageName: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val description: String = "",
    val iconUrl: String = "",
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
)

@Serializable
enum class ReleaseChannel {
    @SerialName("stable") STABLE,
    @SerialName("beta") BETA,
}

@Serializable
@SerialName("offer")
data class Offer(
    val watchInstallId: String,
    val operationId: String,
    val packageName: String,
    val versionCode: Long,
    val sha256: String,
    val sizeBytes: Long,
    val expiresAtEpochMs: Long,
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    val manual: Boolean = false,
    val notes: String = "",
    val versionName: String = "",
    val catalogRevision: String = "",
) : WearMessage()

@Serializable
@SerialName("install-request")
data class InstallRequest(
    val watchInstallId: String,
    val operationId: String,
    val appId: String,
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    val catalogRevision: String = "",
) : WearMessage()

@Serializable
@SerialName("cancel")
data class Cancel(val watchInstallId: String, val operationId: String) : WearMessage()

@Serializable
@SerialName("status")
data class Status(
    val watchInstallId: String,
    val operationId: String,
    val phase: Phase,
    val reason: Reason? = null,
    val progress: Float = 0f,
) : WearMessage()

@Serializable
enum class Phase {
    @SerialName("accept") ACCEPT,
    @SerialName("decline") DECLINE,
    @SerialName("receiving") RECEIVING,
    @SerialName("verifying") VERIFYING,
    @SerialName("installing") INSTALLING,
    @SerialName("awaiting-confirmation") AWAITING_CONFIRMATION,
    @SerialName("installed") INSTALLED,
    @SerialName("failed") FAILED,
    @SerialName("cancelled") CANCELLED,
}

@Serializable
enum class Reason {
    @SerialName("busy") BUSY,
    @SerialName("expired") EXPIRED,
    @SerialName("permission") PERMISSION,
    @SerialName("auto-update-off") AUTO_UPDATE_OFF,
    @SerialName("already-installed") ALREADY_INSTALLED,
    @SerialName("downgrade") DOWNGRADE,
    @SerialName("space") SPACE,
    @SerialName("battery") BATTERY,
    @SerialName("network") NETWORK,
    @SerialName("stalled") STALLED,
    @SerialName("package") PACKAGE,
    @SerialName("signers") SIGNERS,
    @SerialName("sha256") SHA256,
    @SerialName("size") SIZE,
    @SerialName("version") VERSION,
    @SerialName("sdk") SDK,
    @SerialName("abi") ABI,
    @SerialName("not-wear") NOT_WEAR,
    @SerialName("policy") POLICY,
    @SerialName("user-declined") USER_DECLINED,
    @SerialName("installer") INSTALLER,
    @SerialName("unavailable") UNAVAILABLE,
}
