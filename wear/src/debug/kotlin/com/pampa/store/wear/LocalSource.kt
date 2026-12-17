package com.pampa.store.wear

import android.content.Context
import com.pampa.store.wear.protocol.*
import java.io.File
import java.io.IOException
import kotlinx.serialization.builtins.ListSerializer

internal fun releaseSource(context: Context): ReleaseSource = LocalSource(context, watchTrust)

/**
 * La build di prova chiede il Wi-Fi come quella vera, ma non ci passa nessun byte. Legge `watch-catalog.json` e gli APK
 * dalla sua cartella esterna, con la stessa forma del telefono. I file scelgono una versione, mai un'impronta ammessa.
 */
internal class LocalSource(private val context: Context, private val trust: WatchTrust) : ReleaseSource {
    private val directory get() = context.getExternalFilesDir(null)

    // Nasce con lo Store, prima di `adb push`: una cartella creata da adb l'app non la legge.
    init { directory }

    override fun read(packages: Set<String>, connect: Connect, check: () -> Unit): Map<String, Listing> {
        val file = directory?.resolve("watch-catalog.json")
        val entries = try {
            if (file == null || file.length() > 1024 * 1024) throw OwnFailure(Trouble.UNREACHABLE)
            diskJson.decodeFromString(ListSerializer(WearInfoSerializer), file.readText())
        } catch (_: IOException) {
            throw OwnFailure(Trouble.UNREACHABLE)
        } catch (_: IllegalArgumentException) {
            throw OwnFailure(Trouble.MANIFEST)
        }
        check()
        return packages.associateWith { name ->
            val mine = entries.filter { it.packageName == name }
            val repository = trust.repository(name)
            if (repository == null) Listing(trouble = Trouble.NOT_PUBLISHED) else Listing(repository) { channel ->
                mine.firstOrNull()?.copy(duplicatePackage = mine.size > 1).select(name, repository, channel, trust)
            }
        }
    }

    override fun download(name: String, listing: Listing, release: WearRelease, target: File, connect: Connect,
        check: () -> Unit) {
        val home = directory?.canonicalFile ?: throw DeliveryFailure(Reason.UNAVAILABLE)
        val file = home.resolve(release.apkAsset).canonicalFile
        if (file.parentFile != home || !file.isFile) throw DeliveryFailure(Reason.UNAVAILABLE)
        try {
            file.inputStream().use { it.writeApk(target, release.sizeBytes, check) {} }
        } catch (_: IOException) {
            throw DeliveryFailure(Reason.NETWORK)
        }
    }
}
