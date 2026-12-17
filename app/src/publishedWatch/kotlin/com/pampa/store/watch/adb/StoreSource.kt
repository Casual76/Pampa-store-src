package com.pampa.store.watch.adb

import android.content.Context
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.watchRelease
import com.pampa.store.watch.downloadWatchApk
import com.pampa.store.wear.protocol.DeliveryFailure
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearRelease
import java.io.File

internal const val AdbStorePackage = WatchTrust.STORE_PACKAGE
internal val adbStoreTrust = WatchTrust.published

internal suspend fun obtainStore(context: Context, catalog: CachedCatalog, channel: Channel, target: File): WearRelease {
    val release = catalog.storeReleases.watchRelease(channel).requireStoreRelease()
    try {
        downloadWatchApk(WatchTrust.STORE_PACKAGE, catalog.storeReleases.repository, release, target)
    } catch (e: DeliveryFailure) {
        throw WatchFailure(when (e.reason) {
            Reason.NETWORK, Reason.STALLED -> WatchAdbFailure.Network
            Reason.SIZE, Reason.POLICY, Reason.SHA256 -> WatchAdbFailure.InvalidApk
            else -> WatchAdbFailure.Download
        })
    }
    return release
}
