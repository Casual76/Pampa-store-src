package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import java.io.File
import java.net.URI
import java.security.MessageDigest

internal interface LocalReleases {
    val packages: Set<String>
    fun select(catalog: CachedCatalog, pkg: String, channel: Channel): WatchReleaseResult
    fun verifiedApk(catalog: CachedCatalog, pkg: String, channel: Channel): File?
}

internal data class WatchApp(
    val id: String,
    val name: String,
    val packageName: String,
    val channel: Channel,
    val available: WatchReleaseResult.Valid?,
    val installed: Long?,
    val problem: Reason?,
    val description: String = "",
    val iconUrl: String = "",
) {
    val actionable get() = available != null && problem == null && (installed ?: 0) < available.release.versionCode
    val update get() = actionable && installed != null

    fun entry(): CatalogEntry? {
        val release = available?.release ?: return null
        if (problem != null) return null
        return CatalogEntry(id, packageName, name.short(128), release.version.short(128),
            release.versionCode, release.sizeBytes, description.short(512), iconUrl,
            ReleaseChannel.valueOf(channel.name))
    }
}

internal fun String.short(limit: Int): String =
    if (length <= limit) this else take(if (limit > 0 && this[limit - 1].isHighSurrogate()) limit - 1 else limit)

internal class WatchReleases(
    val catalog: CachedCatalog,
    val trust: WatchTrust,
    private val inherited: Map<String, Channel> = emptyMap(),
    private val local: LocalReleases? = null,
) {
    fun apps(hello: Hello, inventory: List<InventoryEntry>, choices: Map<String, Channel>): List<WatchApp> {
        val apps = mutableListOf<WatchApp>()
        fun add(base: String, app: AppEntry?) {
            val store = app == null
            val id = app?.id ?: STORE_APP_ID
            val channel = choices[id] ?: inherited[id] ?: Channel.STABLE
            val variant = local?.packages?.singleOrNull { trust.catalogPackageName(it) == base }
            val pkg = variant ?: base
            val result = when {
                variant != null -> local!!.select(catalog, variant, channel)
                store -> catalog.storeReleases.watchRelease(channel, trust)
                else -> app!!.watchRelease(channel, trust)
            }
            val valid = result as? WatchReleaseResult.Valid
            val existing = inventory.singleOrNull { it.packageName == pkg }
            if (!store && existing == null && result == WatchReleaseResult.NotPublished && app?.wear == null &&
                (variant == null || local!!.select(catalog, variant, Channel.BETA) !is WatchReleaseResult.Valid)) return
            val release = valid?.release
            val problem = when {
                existing != null && !trust.matches(pkg, existing.signers) -> Reason.SIGNERS
                result is WatchReleaseResult.Invalid -> if (result.reason == WatchProblem.SIGNERS) Reason.SIGNERS else Reason.POLICY
                release == null -> Reason.UNAVAILABLE
                hello.sdkInt < release.minSdk -> Reason.SDK
                release.abis.isNotEmpty() && release.abis.none { it in hello.abis } -> Reason.ABI
                else -> null
            }
            apps += WatchApp(id, app?.name?.ifBlank { base } ?: STORE_APP_NAME, pkg, channel, valid,
                if (store) hello.versionCode else existing?.versionCode, problem,
                app?.description.orEmpty(), app?.iconUrl.orEmpty())
        }
        add(WatchTrust.STORE_PACKAGE, null)
        val counts = catalog.apps.groupingBy { it.id }.eachCount()
        for (app in catalog.apps) {
            if (app.id == STORE_APP_ID || counts[app.id] != 1 || app.packageName == WatchTrust.STORE_PACKAGE ||
                WatchTrust.published.catalogPackageName(app.packageName) == null) continue
            add(app.packageName, app)
        }
        for (entry in inventory) {
            val base = trust.catalogPackageName(entry.packageName) ?: continue
            if (base == WatchTrust.STORE_PACKAGE || apps.any { it.packageName == entry.packageName }) continue
            apps += WatchApp("installed:${entry.packageName}", base, entry.packageName, Channel.STABLE, null, entry.versionCode,
                if (trust.matches(entry.packageName, entry.signers)) Reason.UNAVAILABLE else Reason.SIGNERS)
        }
        return apps
    }

    fun localFile(app: WatchApp): File? = local?.verifiedApk(catalog, app.packageName, app.channel)

    fun repository(app: WatchApp): RepositoryRef {
        if (trust !== WatchTrust.published) throw DeliveryFailure(Reason.POLICY)
        return if (app.id == STORE_APP_ID) catalog.storeReleases.repository
        else catalog.apps.single { it.id == app.id && it.packageName == app.packageName }.repository
    }
}

internal class DeliveryFailure(val reason: Reason) : Exception()

internal fun apkUrl(pkg: String, repo: RepositoryRef, release: WearRelease): String {
    if (!WatchTrust.published.matchesRepository(pkg, repo.repoOwner, repo.repoName) || release.problem() != null) {
        throw DeliveryFailure(Reason.POLICY)
    }
    return "https://github.com/${repo.repoOwner}/${repo.repoName}/releases/download/${release.releaseTag}/${release.apkAsset}"
}

internal inline fun followApk(initial: String, visit: (String) -> String?) {
    var url = initial
    repeat(6) {
        if (!ApkOrigins.isAllowed(url)) throw DeliveryFailure(Reason.POLICY)
        val location = visit(url) ?: return
        url = try {
            URI(url).resolve(location).toString()
        } catch (_: IllegalArgumentException) {
            throw DeliveryFailure(Reason.POLICY)
        }
    }
    throw DeliveryFailure(Reason.POLICY)
}

internal fun compactCatalog(rows: List<CatalogEntry>): ByteArray? {
    fun encode(apps: List<CatalogEntry>): ByteArray? {
        val payload = WearCodec.encode(Catalog(apps, "0".repeat(64))) ?: return null
        val revision = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        return WearCodec.encode(Catalog(apps, revision))
    }
    encode(rows)?.let { return it }
    for (limit in listOf(256, 128, 64, 0)) {
        encode(rows.map { it.copy(description = it.description.short(limit)) })?.let { return it }
    }
    return encode(rows.map { it.copy(description = "", iconUrl = "") })
}

internal fun AppEntry.watchVersions(local: LocalReleases? = null): Map<Channel, String> {
    val variant = local?.packages?.singleOrNull { currentWatchTrust.catalogPackageName(it) == packageName }
    return Channel.entries.mapNotNull { channel ->
        val build = if (variant == null) watchRelease(channel)
        else local!!.select(CachedCatalog(listOf(this)), variant, channel)
        val version = when (build) {
            is WatchReleaseResult.Valid -> build.release.version
            is WatchReleaseResult.DisplayOnly -> build.release.version
            else -> return@mapNotNull null
        }
        channel to version
    }.toMap()
}
