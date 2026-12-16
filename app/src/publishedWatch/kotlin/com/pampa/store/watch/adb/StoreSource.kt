package com.pampa.store.watch.adb

import android.content.Context
import com.pampa.store.R
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.WearRelease
import com.pampa.store.data.watchRelease
import com.pampa.store.engine.StoreInstallWork
import com.pampa.store.wear.protocol.WatchTrust
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferFailure
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferState
import dev.antigravity.fluidengine.transfer.FluidTransferRequest
import dev.antigravity.fluidengine.transfer.FluidTransfers
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal val adbStoreTrust = WatchTrust.published

internal suspend fun obtainStore(context: Context, catalog: CachedCatalog, channel: Channel, target: File): WearRelease {
    val release = catalog.storeReleases.watchRelease(channel).requireStoreRelease()
    // watchRelease ha già controllato il repository, la variante, il tag e il nome dell'asset.
    val url = "https://github.com/Casual76/Pampa-store/releases/download/${release.releaseTag}/${release.apkAsset}"
    val queue = FluidTransfers.from(context)
    val request = FluidTransferRequest.download(
        url, target, context.getString(R.string.watch_title), expectedBytes = release.sizeBytes,
        sha256 = release.sha256, work = StoreInstallWork, tag = "watch-store", maxIntegrityRetries = 0,
    )
    val id = queue.enqueue(request)
    try {
        queue.settle()
        val end = queue.items.map { list -> list.firstOrNull { it.id == id } }.first {
            it == null || it.state.finished || it.state == FluidTransferState.Failed || it.bytesDone > release.sizeBytes || it.bytesTotal > release.sizeBytes
        }
        when {
            end?.state == FluidTransferState.Completed -> return release
            end?.state == FluidTransferState.Cancelled -> throw CancellationException()
            end?.failure?.kind == FluidTransferFailure.Network -> throw WatchFailure(WatchAdbFailure.Network)
            end?.failure?.kind == FluidTransferFailure.Integrity ||
                (end != null && maxOf(end.bytesDone, end.bytesTotal) > release.sizeBytes) ->
                throw WatchFailure(WatchAdbFailure.InvalidApk)
            else -> throw WatchFailure(WatchAdbFailure.Download)
        }
    } finally {
        queue.remove(id)
    }
}
