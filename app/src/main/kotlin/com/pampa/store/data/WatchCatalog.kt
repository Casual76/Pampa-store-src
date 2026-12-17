package com.pampa.store.data

import com.pampa.store.wear.protocol.ReleaseChannel
import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.duplicateWatchPackages
import com.pampa.store.wear.protocol.publishedRelease

// Le regole su `app.wear` stanno in :wear-protocol, le stesse del polso. Qui solo i tipi del telefono.

internal val Channel.watch: ReleaseChannel get() = ReleaseChannel.valueOf(name)

/** Si ricalcola anche sulle vecchie cache. Il manifest non può impostare o rimuovere il rifiuto. */
internal fun CachedCatalog.checkWatchPackages(): CachedCatalog {
    val store = if (storeReleases.wear != null) listOf(WatchTrust.STORE_PACKAGE) else emptyList()
    val duplicates = duplicateWatchPackages(apps.map { it.packageName } + store)
    if (duplicates.isEmpty()) return this
    return copy(
        apps = apps.map { app ->
            if (app.packageName in duplicates) app.copy(wear = app.wear?.copy(duplicatePackage = true)) else app
        },
        storeReleases = if (WatchTrust.STORE_PACKAGE in duplicates) {
            storeReleases.copy(wear = storeReleases.wear?.copy(duplicatePackage = true))
        } else storeReleases,
    )
}

fun AppEntry.watchRelease(channel: Channel, trust: WatchTrust = currentWatchTrust): WatchReleaseResult =
    wear.publishedRelease(packageName, repository, channel.watch, trust)

fun StoreReleaseChannels.watchRelease(channel: Channel, trust: WatchTrust = currentWatchTrust): WatchReleaseResult =
    wear.publishedRelease(WatchTrust.STORE_PACKAGE, repository, channel.watch, trust)
