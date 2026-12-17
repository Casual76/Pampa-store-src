package com.pampa.store.watch

import android.content.Context
import com.pampa.store.data.currentWatchTrust
import com.pampa.store.engine.StoreInstallWork
import com.pampa.store.platform.verifyApkFileMetadata
import com.pampa.store.watch.adb.inspect
import com.pampa.store.watch.adb.StoreArchive
import com.pampa.store.wear.protocol.DeliveryFailure
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearRelease
import com.pampa.store.wear.protocol.apkUrl
import com.pampa.store.wear.protocol.downloadApk
import com.pampa.store.wear.protocol.writeApk
import dev.antigravity.fluidengine.transfer.FluidTransferConfig
import dev.antigravity.fluidengine.transfer.FluidTransferRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val config = FluidTransferConfig(maxAutoRetries = 0, readTimeoutMillis = 30_000)

// R38 crea la HttpURLConnection dentro TransferHttp e non espone i salti.
// Si esegue la stessa richiesta con il GET del polso, che li controlla uno per uno.
internal suspend fun downloadWatchApk(
    pkg: String,
    repository: RepositoryRef,
    release: WearRelease,
    target: File,
    progress: (Float) -> Unit = {},
    readTimeout: Int = config.readTimeoutMillis,
    open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
) = withContext(Dispatchers.IO) {
    val request = FluidTransferRequest.download(apkUrl(pkg, repository, release), target, pkg,
        expectedBytes = release.sizeBytes, sha256 = release.sha256, work = StoreInstallWork, maxIntegrityRetries = 0)
    downloadApk(request.url, request.file, release.sizeBytes,
        open = { url -> open(url).apply { setRequestProperty("User-Agent", config.userAgent) } },
        readTimeout = readTimeout, check = { ensureActive() }, progress = progress)
}

internal class PreparedApk(val file: File, private val release: () -> Unit = {}) : AutoCloseable {
    override fun close() = release()
}

internal class WatchApks(
    context: Context,
    private val readArchive: (File) -> StoreArchive = { inspect(context, it) },
) {
    private val readers = mutableMapOf<File, Int>()
    private val latest = mutableMapOf<String, File>()
    private val cache = context.cacheDir.resolve("watch-delivery")
    private val locks = mutableMapOf<String, Mutex>()

    init {
        cache.mkdirs()
        cache.listFiles()?.filter { it.name.startsWith("partial-") }?.forEach { it.delete() }
    }

    suspend fun prepare(source: WatchReleases, app: WatchApp, progress: (Float) -> Unit): PreparedApk {
        val release = app.available?.release ?: throw DeliveryFailure(Reason.POLICY)
        val lock = synchronized(locks) { locks.getOrPut(app.packageName) { Mutex() } }
        return lock.withLock {
            val file = cache.resolve("${app.packageName}-${release.sha256}.apk")
            if (file.isFile) {
                try {
                    checkBytes(file, release)
                    verify(file, app.packageName, release)
                    return@withLock acquire(app.packageName, file)
                } catch (_: DeliveryFailure) {
                    file.delete()
                }
            }
            val temp = File.createTempFile("partial-", ".apk", cache)
            try {
                if (currentWatchTrust === WatchTrust.published) {
                    downloadWatchApk(app.packageName, source.repository(app), release, temp, progress)
                } else {
                    val local = source.localFile(app) ?: throw DeliveryFailure(Reason.UNAVAILABLE)
                    val context = currentCoroutineContext()
                    local.inputStream().use { it.writeApk(temp, release.sizeBytes, context::ensureActive, progress) }
                }
                currentCoroutineContext().ensureActive()
                checkBytes(temp, release)
                verify(temp, app.packageName, release)
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                acquire(app.packageName, file)
            } finally {
                temp.delete()
            }
        }
    }

    // Due polsi possono usare contemporaneamente versioni diverse dello stesso pacchetto.
    @Synchronized private fun acquire(pkg: String, file: File): PreparedApk {
        latest[pkg] = file
        readers[file] = readers.getOrDefault(file, 0) + 1
        cache.listFiles()?.filter { it.name.startsWith("$pkg-") && it.name.endsWith(".apk") && it !in readers }
            ?.forEach { it.delete() }
        return PreparedApk(file) {
            synchronized(this) {
                val remaining = readers.getValue(file) - 1
                if (remaining > 0) readers[file] = remaining else {
                    readers.remove(file)
                    if (latest[pkg] != file) file.delete()
                }
            }
        }
    }

    private fun checkBytes(file: File, release: WearRelease) {
        if (file.length() != release.sizeBytes) throw DeliveryFailure(Reason.SIZE)
        val valid = try {
            verifyApkFileMetadata(file, release.sizeBytes, release.sha256)
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!valid) throw DeliveryFailure(Reason.SHA256)
    }

    private fun verify(file: File, pkg: String, release: WearRelease) {
        val archive = runCatching { readArchive(file) }.getOrNull() ?: throw DeliveryFailure(Reason.NOT_WEAR)
        archive.problem(pkg, release, currentWatchTrust)?.let { throw DeliveryFailure(it) }
    }
}
