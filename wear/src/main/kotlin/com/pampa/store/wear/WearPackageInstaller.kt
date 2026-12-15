package com.pampa.store.wear

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import androidx.core.util.writeText
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class WearApk(val name: String, val packageName: String, val versionCode: Long, val signerSha256: String)

@Serializable
internal data class InstallSession(
    val sessionId: Int,
    val apk: WearApk,
    val flags: InstallFlags,
    val bootCount: Int,
    val phase: Phase,
    val bootEpoch: Long? = null,
)

internal data class Installed(
    val versionCode: Long,
    val signerSha256: String?,
    val initiatingPackageName: String?,
    val installingPackageName: String?,
    val updateOwnerPackageName: String?,
    val packageSource: Int?,
    val sourceError: String?,
)

internal data class InstallEvent(
    val step: String,
    val session: InstallSession? = null,
    val status: Int? = null,
    val message: String? = null,
    val installed: Installed? = null,
    val file: String? = session?.apk?.name,
    val sessionId: Int? = session?.sessionId,
    val sessionInfo: PackageInstaller.SessionInfo? = null,
    val sessionInfoError: String? = null,
    val extras: Bundle? = null,
)

internal fun Signature.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(toByteArray()).joinToString("") { "%02x".format(it) }

/** Un solo scrittore, sulla coda IO dell'app. Il chiamante verifica l'APK prima di consegnarlo qui. */
internal class WearPackageInstaller(private val context: Context, private val report: (InstallEvent) -> Unit) {
    private val pm = context.packageManager
    private val manager = pm.packageInstaller
    private val registry = AtomicFile(File(context.noBackupFilesDir, "install-session.json"))
    val bootCount get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    val bootEpoch get() = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    val allowed get() = pm.canRequestPackageInstalls()

    private fun saved(): InstallSession? =
        if (registry.baseFile.exists()) Json.decodeFromString<InstallSession>(registry.readFully().decodeToString()) else null

    private fun record(event: InstallEvent) {
        val session = checkNotNull(event.session)
        registry.writeText(Json.encodeToString(session))
        if (!session.phase.active) InstallConfirmationActivity.find(context, session.sessionId)?.cancel()
        report(event)
    }

    fun installed(name: String): Installed? {
        val info = try {
            pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        // Un errore di provenienza non rende assente un pacchetto altrimenti visibile.
        val source = runCatching { pm.getInstallSourceInfo(name) }
        return Installed(
            info.longVersionCode,
            info.signingInfo?.apkContentsSigners?.singleOrNull()?.sha256(),
            source.getOrNull()?.initiatingPackageName,
            source.getOrNull()?.installingPackageName,
            if (Build.VERSION.SDK_INT >= 34) source.getOrNull()?.updateOwnerPackageName else null,
            source.getOrNull()?.packageSource,
            source.exceptionOrNull()?.toString(),
        )
    }

    fun install(file: File, apk: WearApk) {
        require(apk.packageName != context.packageName) { "Autoaggiornamento escluso" }
        check(allowed) { "Origine non autorizzata" }
        check(saved()?.phase?.active != true) { "Sessione già attiva" }
        val previous = installed(apk.packageName)
        if (previous != null) {
            require(previous.signerSha256 == apk.signerSha256) { "Firma installata diversa" }
            require(previous.versionCode < apk.versionCode) { "Versione uguale o più recente già installata" }
        }
        val flags = InstallRules.flags(Build.VERSION.SDK_INT, update = previous != null)
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(apk.packageName)
            setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 34 && flags.requestOwnership) setRequestUpdateOwnership(true)
            if (flags.noUserAction) setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = manager.createSession(params)
        val session = InstallSession(id, apk, flags, bootCount, Phase.WRITING, bootEpoch)
        try {
            val info = runCatching { checkNotNull(manager.getSessionInfo(id)) { "SessionInfo assente" } }
            record(InstallEvent(
                "creazione", session, installed = previous, sessionInfo = info.getOrNull(),
                sessionInfoError = info.exceptionOrNull()?.toString(),
            ))
            manager.openSession(id).use { opened ->
                file.inputStream().use { input ->
                    opened.openWrite("base.apk", 0, file.length()).use { output ->
                        input.copyTo(output)
                        opened.fsync(output)
                    }
                }
                report(InstallEvent("fsync", session))
                opened.commit(InstallResultReceiver.callback(context, id).intentSender)
            }
        } catch (error: Exception) {
            fail(session, error)
            return
        }
        record(InstallEvent("commit", session.copy(phase = Phase.COMMITTED)))
    }

    fun onResult(id: Int, result: Intent) {
        val status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        // getExtras restituisce una copia. L'intent di conferma non finisce nel rapporto.
        val extras = result.extras?.apply { remove(Intent.EXTRA_INTENT) }
        val session = saved()
        if (session == null || session.sessionId != id) {
            report(InstallEvent("esito di altra sessione", status = status, message = message, sessionId = id, extras = extras))
            return
        }
        val confirmation = result.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        val outcome = InstallRules.outcome(status, confirmation != null)
        // Il ritorno in primo piano può osservare la rimozione della sessione prima del broadcast.
        if (!session.phase.active && !(session.phase == Phase.INTERRUPTED && !outcome.active)) {
            report(InstallEvent("esito tardivo", session, status, message, installed(session.apk.packageName), extras = extras))
            return
        }
        if (outcome == Phase.CONFIRM) {
            try {
                InstallConfirmationActivity.save(context, id, checkNotNull(confirmation))
            } catch (error: Exception) {
                fail(session, error, status, extras)
                return
            }
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            fail(session, IllegalStateException("Conferma senza intent di sistema"), status, extras)
            return
        }
        val actual = installed(session.apk.packageName)
        val verified = outcome != Phase.INSTALLED ||
            (actual?.versionCode == session.apk.versionCode && actual.signerSha256 == session.apk.signerSha256)
        val phase = if (verified) outcome else Phase.FAILED
        val detail = if (verified) message else "Versione o firma installata diversa da quella attesa"
        record(InstallEvent("esito", session.copy(phase = phase), status, detail, actual, extras = extras))
    }

    fun confirmationStep(id: Int, step: String) {
        val session = saved()?.takeIf { it.sessionId == id && it.phase == Phase.CONFIRM } ?: return
        report(InstallEvent(step, session))
    }

    fun confirmationFailed(id: Int, error: Exception) {
        val session = saved()?.takeIf { it.sessionId == id && it.phase == Phase.CONFIRM } ?: return
        fail(session, error)
    }

    fun cancel(id: Int) {
        val session = saved()?.takeIf { it.sessionId == id && it.phase.active } ?: return
        manager.abandonSession(id)
        record(InstallEvent("annullamento", session.copy(phase = Phase.ABORTED), installed = installed(session.apk.packageName)))
    }

    fun reconcile(): InstallSession? {
        val session = saved() ?: return null
        if (!session.phase.active) return session
        val id = session.sessionId
        val info = manager.getSessionInfo(id)?.takeIf {
            it.installerPackageName == context.packageName && it.appPackageName == session.apk.packageName
        }
        val actual = installed(session.apk.packageName)
        val token = InstallConfirmationActivity.find(context, id)
        val rebooted = InstallRules.rebooted(session.bootCount, bootCount, session.bootEpoch, bootEpoch)
        val sealed = info?.let { it.isSealed || it.isCommitted }
        val phase = if (actual != null && actual.signerSha256 != session.apk.signerSha256) {
            Phase.FAILED
        } else {
            InstallRules.restore(session.phase, session.apk.versionCode, actual?.versionCode, sealed, token != null, rebooted)
        }
        val restored = session.copy(phase = phase)
        val detail = buildString {
            append("sigillata=$sealed, conferma=${token != null}, riavvio=$rebooted")
            if (info != null && !phase.active && phase != Phase.INSTALLED) {
                runCatching { manager.abandonSession(id) }.onFailure { append(", abbandono fallito: $it") }
            }
        }
        record(InstallEvent("riconciliazione", restored, message = detail, installed = actual))
        return restored
    }

    /** Android consente un nuovo commit sulla stessa sessione non finalizzata dopo un riavvio. */
    fun resume(id: Int) {
        val session = reconcile()?.takeIf { it.sessionId == id && it.phase == Phase.RESUMABLE } ?: return
        check(allowed) { "Origine non autorizzata" }
        try {
            manager.openSession(id).use { it.commit(InstallResultReceiver.callback(context, id).intentSender) }
        } catch (error: Exception) {
            fail(session, error)
            return
        }
        record(InstallEvent("ripresa", session.copy(phase = Phase.COMMITTED, bootCount = bootCount, bootEpoch = bootEpoch)))
    }

    private fun fail(session: InstallSession, error: Exception, status: Int? = null, extras: Bundle? = null) {
        val abandon = runCatching { manager.abandonSession(session.sessionId) }
        val message = listOfNotNull(error, abandon.exceptionOrNull()).joinToString()
        record(InstallEvent(
            "errore", session.copy(phase = Phase.FAILED), status, message, installed(session.apk.packageName), extras = extras,
        ))
    }
}
