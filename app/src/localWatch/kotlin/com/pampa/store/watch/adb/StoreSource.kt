package com.pampa.store.watch.adb

import android.content.Context
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.Channel
import com.pampa.store.data.LocalWatchCatalog
import com.pampa.store.data.WATCH_PC_SIGNER
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearRelease
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val AdbStorePackage = "com.pampa.store.debug"

// Profilo dedicato alla prima installazione. Il catalogo pubblico della QA resta in anteprima.
internal val adbStoreTrust = WatchTrust.testing(
    suffixes = setOf(".debug"),
    pins = mapOf(AdbStorePackage to setOf(WATCH_PC_SIGNER)),
)

internal suspend fun obtainStore(context: Context, catalog: CachedCatalog, channel: Channel, target: File): WearRelease {
    val local = LocalWatchCatalog.load(context, adbStoreTrust)
    val release = local.select(catalog, AdbStorePackage, channel).requireStoreRelease()
    val source = local.verifiedApk(catalog, AdbStorePackage, channel) ?: throw WatchFailure(WatchAdbFailure.InvalidApk)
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
