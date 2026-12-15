package com.pampa.store.watch.adb

import android.content.Context
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.WearRelease
import java.io.File
import com.pampa.store.data.LocalWatchCatalog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun obtainStore(context: Context, catalog: CachedCatalog, channel: Channel, target: File): WearRelease {
    val local = LocalWatchCatalog.load(context)
    val pkg = "com.pampa.store.debug"
    val release = local.select(catalog, pkg, channel).requireStoreRelease()
    val source = local.verifiedApk(catalog, pkg, channel) ?: throw WatchFailure(WatchAdbFailure.InvalidApk)
    source.inputStream().use { input ->
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var remaining = release.sizeBytes
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) throw WatchFailure(WatchAdbFailure.InvalidApk)
                output.write(buffer, 0, count)
                remaining -= count
            }
            if (input.read() != -1) throw WatchFailure(WatchAdbFailure.InvalidApk)
        }
    }
    return release
}
