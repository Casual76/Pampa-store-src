package com.pampa.store.wear.protocol

import java.net.URI
import java.net.URISyntaxException

const val MAX_APK_BYTES = 100L * 1024 * 1024
internal const val MAX_NOTES = 600
private const val MAX_APPS = 64
private val digest = Regex("[0-9a-fA-F]{64}")
private val identifier = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")
private val packagePart = Regex("[a-zA-Z][a-zA-Z0-9_]*")

private fun String.isPackage(): Boolean =
    length <= 255 && '.' in this && split('.').all(packagePart::matches)

private fun String.isLabel(): Boolean = length <= 128 && isNotBlank()

private fun List<String>.areTokens(): Boolean = size <= 32 && all(identifier::matches)

private fun String.isHttpsFrom(hosts: Set<String>): Boolean {
    val uri = try {
        URI(this)
    } catch (_: URISyntaxException) {
        return false
    }
    return uri.scheme == "https" && uri.host in hosts && uri.userInfo == null && (uri.port == -1 || uri.port == 443)
}

internal fun String.isIconUrl(): Boolean =
    isEmpty() || length <= 2048 && isHttpsFrom(setOf("github.com", "raw.githubusercontent.com"))

/** Origini degli APK per orologio, uguali per telefono e polso. Si controlla ogni URL, redirect compresi. */
object ApkOrigins {
    private val hosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

    fun isAllowed(url: String): Boolean = url.isHttpsFrom(hosts)
}

private fun InventoryEntry.isValid(): Boolean =
    packageName.isPackage() && versionCode > 0 && versionName.isLabel() &&
        signers.size in 1..8 && signers.all(digest::matches) &&
        (installer == null || installer.isLabel()) && (updateOwner == null || updateOwner.isLabel())

private fun CatalogEntry.isValid(): Boolean =
    identifier.matches(id) && packageName.isPackage() && name.isLabel() && version.isLabel() &&
        versionCode > 0 && sizeBytes in 1..MAX_APK_BYTES && description.length <= 512 && iconUrl.isIconUrl()

internal fun WearMessage.isValid(): Boolean = when (this) {
    is Hello -> WearIds.isValid(watchInstallId) && versionName.isLabel() && versionCode > 0 && sdkInt > 0 &&
        minProtocolVersion in 1..protocolVersion && maxProtocolVersion >= protocolVersion &&
        abis.isNotEmpty() && abis.areTokens() && capabilities.areTokens()
    is HelloRequest -> capabilities.areTokens() &&
        minProtocolVersion in 1..protocolVersion && maxProtocolVersion >= protocolVersion
    is Inventory -> WearIds.isValid(watchInstallId) && apps.size <= MAX_APPS &&
        apps.all { it.isValid() } && apps.distinctBy { it.packageName }.size == apps.size
    is Catalog -> revision.length <= 128 && apps.size <= MAX_APPS && apps.all { it.isValid() } &&
        apps.distinctBy { it.id }.size == apps.size && apps.distinctBy { it.packageName }.size == apps.size
    is Offer -> WearIds.isValid(watchInstallId) && WearIds.isValid(operationId) &&
        packageName.isPackage() && versionCode > 0 && sizeBytes in 1..MAX_APK_BYTES &&
        digest.matches(sha256) && expiresAtEpochMs > 0 && notes.length <= MAX_NOTES &&
        versionName.length <= 128 && catalogRevision.length <= 128
    is Status -> WearIds.isValid(watchInstallId) && WearIds.isValid(operationId) && progress in 0f..1f &&
        ((phase == Phase.FAILED || phase == Phase.DECLINE) == (reason != null))
    is Cancel -> WearIds.isValid(watchInstallId) && WearIds.isValid(operationId)
    is InstallRequest -> WearIds.isValid(watchInstallId) && WearIds.isValid(operationId) &&
        identifier.matches(appId) && catalogRevision.length <= 128
}
