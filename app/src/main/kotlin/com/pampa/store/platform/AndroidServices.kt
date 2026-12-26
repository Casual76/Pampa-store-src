package com.pampa.store.platform

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import com.pampa.store.R
import com.pampa.store.data.InstallEvent
import com.pampa.store.data.InstallPrerequisites
import com.pampa.store.data.VersionInfo
import com.pampa.store.util.areVersionsEquivalent
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile

internal fun Context.mobileDownloadSize(bytes: Long?): String = when {
    bytes == null -> getString(R.string.updates_size_unknown)
    bytes < 100_000 -> getString(R.string.updates_size_small)
    else -> getString(R.string.updates_size, bytes / 1_000_000.0)
}

class AndroidAppService(private val context: Context) {
    fun installPrerequisites(): InstallPrerequisites {
        val allowed = context.packageManager.canRequestPackageInstalls()
        return if (allowed) {
            InstallPrerequisites()
        } else {
            InstallPrerequisites(
                canInstallPackages = false,
                message = "Abilita Pampa Store tra le origini consentite per installare gli APK.",
            )
        }
    }

    fun installedVersion(packageName: String): VersionInfo? {
        if (packageName.isBlank()) return null
        return runCatching {
            val info = context.packageManager.installedPackageInfo(packageName)
            val code = info.longVersionCodeCompat()
            VersionInfo(info.versionName ?: code.toString(), versionCode = code)
        }.getOrNull()
    }

    fun openInstallSettings() {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun launch(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun isInstalled(packageName: String): Boolean = installedVersion(packageName) != null

    /**
     * Chiede ad Android di disinstallare un pacchetto.
     *
     * `ACTION_DELETE` e non `PackageInstaller.uninstall`: il secondo pretende che lo Store sia
     * l'installer di record del pacchetto, cioè funziona solo per le app che ha installato lui e
     * lancia `SecurityException` per tutte le altre. Questo intent apre lo stesso dialogo di sistema
     * e vale per qualunque pacchetto.
     *
     * Non torna un esito: la conferma è del sistema e la risposta arriva dal fatto che, al rientro
     * in primo piano, il pacchetto non c'è più.
     */
    fun requestUninstall(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_DELETE, "package:$packageName".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    /**
     * Cartella privata per gli APK scaricati: sta in `noBackupFilesDir` (memoria interna privata,
     * esclusa dai backup cloud/D2D e non scrivibile da altre app su Android 8-9).
     */
    fun downloadsDirectory(): File = File(context.noBackupFilesDir, "downloads").also(File::mkdirs)

    /**
     * Butta l’APK che ha finito il suo lavoro: una volta consegnato al PackageInstaller il file
     * non serve più a niente — tenerlo lascia decine di megabyte a ogni installazione.
     */
    fun discardDownload(file: File) {
        runCatching { file.delete() }
    }

    /** Elimina APK e file parziali `.part` orfani (anche dalla vecchia cartella esterna pre-4.0). */
    fun pruneDownloads(protectedFiles: Set<File>) {
        val protectedPaths = protectedFiles.mapTo(hashSetOf()) { file ->
            runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        }
        pruneDirectory(downloadsDirectory(), protectedPaths)
        val legacyDir = context.getExternalFilesDir(null)?.let { File(it, "downloads") }
        if (legacyDir != null && legacyDir.isDirectory) {
            pruneDirectory(legacyDir, protectedPaths)
        }
    }

    private fun pruneDirectory(directory: File, protectedPaths: Set<String>) {
        directory.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val isManagedArtifact = file.extension.equals("apk", ignoreCase = true) ||
                file.extension.equals("part", ignoreCase = true)
            val path = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            if (isManagedArtifact && path !in protectedPaths) {
                discardDownload(file)
            }
        }
    }

    fun validateApk(
        file: File,
        expectedPackageName: String,
        expectedVersionName: String? = null,
        expectedSizeBytes: Long = 0L,
        expectedSha256: String = "",
        expectedVersionCode: Long? = null,
    ): Result<PackageInfo> = runCatching {
        val verifiedSha256 = verifyApkFileMetadata(file, expectedSizeBytes, expectedSha256)
        val info = context.packageManager.archivePackageInfo(file.absolutePath)
            ?: error("Android non riesce a leggere l’APK scaricato.")
        if (info.isWatchApk()) throw WatchApkException()
        if (expectedPackageName.isNotBlank()) {
            require(info.packageName == expectedPackageName) {
                "Il pacchetto ${info.packageName} non corrisponde a $expectedPackageName."
            }
        }
        val actualVersion = info.versionName
        val code = info.longVersionCodeCompat()
        require(expectedVersionCode == null || code == expectedVersionCode) {
            context.getString(R.string.download_wrong_version)
        }
        // Anche per i vecchi cataloghi senza codice, prima di consegnare il file ad Android.
        val current = installedVersion(info.packageName)
        if (current != null && (current.version == actualVersion || current.version == expectedVersionName)) {
            require(current.versionCode == null || code >= current.versionCode) {
                context.getString(R.string.downgrade_unavailable_title)
            }
        }
        // Se lo SHA-256 è stato verificato crittograficamente, l'identità del file è garantita
        // anche se il publisher ha pubblicato una tag/versione diversa dal versionName di Gradle.
        if (!verifiedSha256 && !expectedVersionName.isNullOrBlank() && !actualVersion.isNullOrBlank()) {
            require(areVersionsEquivalent(actualVersion, expectedVersionName)) {
                "La versione $actualVersion dell’APK non corrisponde a $expectedVersionName."
            }
        }
        info
    }
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Verifica esistenza, dimensione e (se presente) SHA-256. Ritorna `true` se lo SHA-256 è stato verificato. */
fun verifyApkFileMetadata(file: File, expectedSizeBytes: Long = 0L, expectedSha256: String = ""): Boolean {
    val size = file.length()
    require(file.isFile && size > 0L) { "Il file scaricato è vuoto o mancante." }
    require(expectedSizeBytes <= 0L || size == expectedSizeBytes) {
        "Dimensione dell’APK diversa da quella attesa ($size di $expectedSizeBytes byte)."
    }
    val expected = normalizeApkSha256(expectedSha256) ?: return false
    require(sha256Hex(file) == expected) { "L’impronta SHA-256 dell’APK non corrisponde." }
    return true
}

private val sha256Pattern = Regex("[0-9a-f]{64}")

internal fun normalizeApkSha256(value: String): String? {
    if (value.isBlank()) return null
    return value.trim().lowercase().removePrefix("sha256:").trim().also {
        require(sha256Pattern.matches(it)) { "L’impronta SHA-256 nel catalogo non è valida." }
    }
}

class AppInstaller(private val context: Context) {
    fun install(file: File, expectedPackageName: String): Flow<InstallEvent> = flow {
        emit(InstallEvent.Preparing)

        if (!file.exists()) {
            emit(InstallEvent.Failure("missing_file", "APK non trovato."))
            return@flow
        }
        val packageInfo = context.packageManager.archivePackageInfo(file.absolutePath)
        if (packageInfo?.isWatchApk() == true) {
            emit(InstallEvent.Failure(WatchApkException.CODE, WATCH_APK_ERROR))
            return@flow
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            emit(InstallEvent.Failure("permission", "Autorizza Pampa Store a installare app e riprova."))
            return@flow
        }

        if (packageInfo == null ||
            (expectedPackageName.isNotBlank() && packageInfo.packageName != expectedPackageName)
        ) {
            emit(InstallEvent.Failure("invalid_apk", "L’APK non è valido per questa app."))
            return@flow
        }

        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageInfo.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            }
        }
        val sessionId = runCatching { packageInstaller.createSession(params) }.getOrElse { error ->
            emit(InstallEvent.Failure("session", error.message ?: "Impossibile preparare l’installazione."))
            return@flow
        }
        val events = PackageInstallSessionRegistry.register(sessionId)

        try {
            packageInstaller.openSession(sessionId).use { session ->
                file.inputStream().use { input ->
                    session.openWrite(file.name, 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                emit(InstallEvent.Installing("Invio del pacchetto ad Android…"))
                val callback = Intent(context, PackageInstallResultReceiver::class.java).apply {
                    action = PackageInstallResultReceiver.ACTION_INSTALL_STATUS
                    putExtra(PackageInstallResultReceiver.EXTRA_SESSION_ID, sessionId)
                    putExtra(PackageInstallResultReceiver.EXTRA_PACKAGE_NAME, packageInfo.packageName)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callback, flags)
                session.commit(pendingIntent.intentSender)
            }

            var terminal: InstallEvent? = null
            events.takeWhile { event ->
                val keepGoing = event !is InstallEvent.Success && event !is InstallEvent.Failure
                if (!keepGoing) terminal = event
                keepGoing
            }.collect(::emit)
            terminal?.let { emit(it) }
        } catch (error: Exception) {
            runCatching { packageInstaller.abandonSession(sessionId) }
            PackageInstallSessionRegistry.unregister(sessionId)
            if (error is CancellationException) throw error
            emit(InstallEvent.Failure("installer", error.message ?: "Installazione non riuscita."))
        }
    }
}

@Suppress("DEPRECATION")
private fun PackageManager.installedPackageInfo(packageName: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        getPackageInfo(packageName, 0)
    }

private const val WATCH_APK_ERROR = "Questo APK è per orologio e non si può installare sul telefono."

internal class WatchApkException : IllegalArgumentException(WATCH_APK_ERROR) {
    companion object {
        const val CODE = "watch_apk"
    }
}

private fun PackageInfo.isWatchApk(): Boolean =
    reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH } ||
        applicationInfo?.metaData?.let {
            it.containsKey("com.pampa.store.WEAR_APK") || it.containsKey("com.google.android.wearable.standalone")
        } == true

@Suppress("DEPRECATION")
internal fun PackageManager.archivePackageInfo(
    path: String,
    extraFlags: Int = 0,
    read: (String, Int) -> PackageInfo? = this::getPackageArchiveInfo,
): PackageInfo? = read(path, PackageManager.GET_CONFIGURATIONS or PackageManager.GET_META_DATA or extraFlags)

private fun PackageInfo.longVersionCodeCompat(): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else {
        @Suppress("DEPRECATION")
        versionCode.toLong()
    }
