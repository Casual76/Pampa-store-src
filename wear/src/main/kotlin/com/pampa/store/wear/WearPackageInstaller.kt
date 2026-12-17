package com.pampa.store.wear

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.core.util.writeText
import com.pampa.store.wear.protocol.InventoryEntry
import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearCodec
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class InstallKind { FIRST, ADOPTION, UPDATE }

@Serializable
internal data class InstallSession(
    val sessionId: Int,
    val node: String,
    val offer: Offer,
    val version: String,
    val kind: InstallKind,
    val bootCount: Int,
    val bootEpoch: Long,
    val phase: Phase,
    val expires: Long,
    val lastSilent: Long,
    val reason: Reason? = null,
    /** L'intent di conferma di Android: un PendingIntent che nessuno trattiene può sparire prima del tocco. */
    val confirmation: String? = null,
    val schema: Int = 1,
)

internal const val CONFIRM_ACTION = "android.content.pm.action.CONFIRM_INSTALL"
internal const val CONFIRM_WINDOW = 24 * 60 * 60 * 1000L
internal val diskJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun Intent.validConfirmation(context: Context): Boolean =
    action == CONFIRM_ACTION && component?.packageName != context.packageName &&
        `package` != context.packageName && selector == null

/** Si apre solo dal gesto nella schermata visibile. */
internal fun InstallSession.confirmationIntent(context: Context): Intent? =
    confirmation?.let { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }?.takeIf { it.validConfirmation(context) }

/** Chiamato sulla coda seriale del processo. Solo la copia dei byte lascia la coda. */
internal class WearPackageInstaller(
    private val context: Context,
    private val trust: WatchTrust,
    private val report: (InstallSession) -> Unit,
) {
    private val pm = context.packageManager
    private val manager = pm.packageInstaller
    private val directory = context.noBackupFilesDir
    private val bootCount get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val bootEpoch get() = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    val allowed get() = pm.canRequestPackageInstalls()
    private val records = mutableMapOf<String, InstallSession>()
    val sessions: Map<String, InstallSession> get() = records
    private val writing = mutableSetOf<Int>()

    init {
        directory.listFiles().orEmpty().filter { it.name.startsWith("session-") && it.extension == "json" }
            .forEach { file ->
                val saved = runCatching {
                    val text = AtomicFile(file).readFully().decodeToString()
                    diskJson.decodeFromString<InstallSession>(text)
                }.getOrNull()
                if (saved != null && saved.schema == 1 && WearCodec.encode(saved.offer) != null &&
                    file == registry(saved.offer.packageName).baseFile && trust.catalogPackageName(saved.offer.packageName) != null
                ) records[saved.offer.packageName] = saved
            }
    }

    private fun registry(name: String) = AtomicFile(File(directory, "session-$name.json"))

    private fun record(session: InstallSession) {
        val name = session.offer.packageName
        try {
            registry(name).writeText(diskJson.encodeToString(session))
        } catch (_: IOException) {
            Log.w("PampaStore", "Registro sessione non scrivibile id=${session.sessionId}")
            if (session.phase == Phase.WRITING || session.phase == Phase.COMMITTED) throw Rejected(Reason.SPACE)
        }
        records[name] = session
        report(session)
    }

    fun installed(name: String): InventoryEntry? {
        val info = try {
            pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val source = runCatching { pm.getInstallSourceInfo(name) }.getOrNull()
        return InventoryEntry(name, info.longVersionCode,
            info.versionName?.take(128)?.takeIf(String::isNotBlank) ?: info.longVersionCode.toString(),
            info.signingInfo?.apkContentsSigners.orEmpty().map { it.sha256() },
            source?.installingPackageName, if (Build.VERSION.SDK_INT >= 34) source?.updateOwnerPackageName else null)
    }

    private fun checkTarget(apk: VerifiedApk): InstallKind {
        if (!allowed) throw Rejected(Reason.PERMISSION)
        val offer = apk.offer
        val name = offer.packageName
        if (!trust.matches(name, apk.signers)) throw Rejected(Reason.SIGNERS)
        val previous = installed(name) ?: return if (offer.manual) InstallKind.FIRST else throw Rejected(Reason.POLICY)
        if (previous.versionCode > offer.versionCode) throw Rejected(Reason.DOWNGRADE)
        if (previous.versionCode == offer.versionCode) throw Rejected(Reason.ALREADY_INSTALLED)
        if (previous.signers.toSet() != apk.signers.toSet()) {
            val old = previous.signers.singleOrNull()
            if (old == null || apk.signers.size != 1 || old !in apk.lineage ||
                !pm.hasSigningCertificate(name, old.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                    PackageManager.CERT_INPUT_SHA256)
            ) throw Rejected(Reason.SIGNERS)
        }
        return if (previous.managed()) InstallKind.UPDATE else InstallKind.ADOPTION
    }

    private fun InventoryEntry.managed() =
        packageName == context.packageName || (updateOwner ?: installer) == context.packageName

    /** Falso anche per un'app installata da altri: aggiornarla è una presa in carico e chiede una conferma. */
    fun managed(name: String): Boolean = installed(name)?.managed() == true

    suspend fun install(apk: VerifiedApk, node: String, checkPolicy: () -> Unit = {}) {
        val offer = apk.offer
        val name = offer.packageName
        val saved = records[name]
        if (saved?.phase?.active == true) throw Rejected(Reason.BUSY)
        checkPolicy()
        val kind = checkTarget(apk)
        val now = System.currentTimeMillis()
        val lastSilent = saved?.lastSilent?.takeIf { it <= now } ?: 0L
        val silent = kind == InstallKind.UPDATE && now - lastSilent >= 60_000
        val flags = InstallRules.flags(Build.VERSION.SDK_INT, kind != InstallKind.FIRST)
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(name)
            setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            setSize(offer.sizeBytes)
            if (Build.VERSION.SDK_INT >= 34 && flags.requestOwnership) setRequestUpdateOwnership(true)
            if (silent && flags.noUserAction) setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
            else if (kind != InstallKind.FIRST) setRequireUserAction(SessionParams.USER_ACTION_REQUIRED)
        }
        val id = try {
            manager.createSession(params)
        } catch (_: java.io.IOException) {
            throw Rejected(if (directory.usableSpace < offer.sizeBytes) Reason.SPACE else Reason.INSTALLER)
        } catch (_: SecurityException) {
            throw Rejected(Reason.PERMISSION)
        }
        val session = InstallSession(id, node, offer, apk.version, kind, bootCount, bootEpoch, Phase.WRITING,
            now + CONFIRM_WINDOW, if (silent) now else lastSilent)
        writing.add(id)
        try {
            val info = manager.getSessionInfo(id)
            val ownership = if (Build.VERSION.SDK_INT >= 34) info?.isRequestUpdateOwnership else null
            Log.i("PampaStore", "Sessione id=$id tipo=$kind requireUserAction=${info?.requireUserAction} " +
                "ownership=$ownership packageSource=${info?.packageSource}")
            record(session)
            manager.openSession(id).use { opened ->
                withContext(Dispatchers.IO) {
                    apk.file.inputStream().use { input ->
                        opened.openWrite("base.apk", 0, offer.sizeBytes).use { output ->
                            writeChecked(input, output, offer) { isActive }
                            opened.fsync(output)
                        }
                    }
                }
                if (records[name] != session) return
                currentCoroutineContext().ensureActive()
                checkPolicy()
                if (checkTarget(apk) != kind) throw Rejected(Reason.POLICY)
                commit(opened, session)
            }
        } catch (cancelled: CancellationException) {
            if (records[name] == session) {
                abandon(id)
                discardWrite(session)
            }
            throw cancelled
        } catch (error: Exception) {
            if (records[name]?.sessionId != id) {
                abandon(id)
                throw error
            }
            if (records[name]?.phase?.active == true) fail(session, (error as? Rejected)?.reason ?: Reason.INSTALLER)
        } finally {
            writing.remove(id)
        }
    }

    private fun commit(opened: PackageInstaller.Session, session: InstallSession) {
        // L'aggiornamento dello Store può chiudere il processo dentro commit.
        record(session.copy(phase = Phase.COMMITTED, bootCount = bootCount, bootEpoch = bootEpoch, confirmation = null))
        opened.commit(InstallResultReceiver.callback(context, session.sessionId).intentSender)
    }

    private fun observed(session: InstallSession): Phase? {
        val actual = installed(session.offer.packageName) ?: return null
        return when {
            actual.versionCode < session.offer.versionCode -> null
            !trust.matches(actual.packageName, actual.signers) -> Phase.FAILED
            actual.versionCode == session.offer.versionCode -> Phase.INSTALLED
            else -> Phase.SUPERSEDED
        }
    }

    fun onResult(id: Int, result: Intent) {
        val status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        // Il testo libero di Android può includere percorsi e nomi di altre app.
        val message = result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val code = Regex("""\b(?:INSTALL|DELETE|STATUS)_[A-Z0-9_]{2,96}\b""").find(message)?.value
        Log.i("PampaStore", "Esito id=$id status=$status messaggio=${code ?: "-"}")
        val session = records.values.singleOrNull { it.sessionId == id } ?: return
        val confirmation = IntentCompat.getParcelableExtra(result, Intent.EXTRA_INTENT, Intent::class.java)
        val phase = InstallRules.outcome(status, confirmation?.validConfirmation(context) == true)
        // Anche un errore o un annullamento possono incrociare un commit già applicato.
        val applied = !session.phase.active && session.phase != Phase.INSTALLED &&
            phase == Phase.INSTALLED && observed(session) == Phase.INSTALLED
        if (!session.phase.active && !(session.phase == Phase.INTERRUPTED && !phase.active) && !applied) return
        when (phase) {
            Phase.CONFIRM -> {
                if (session.phase == Phase.CONFIRM) return
                if (System.currentTimeMillis() >= session.expires) return fail(session, Reason.EXPIRED)
                try {
                    record(session.copy(phase = Phase.CONFIRM,
                        confirmation = checkNotNull(confirmation).toUri(Intent.URI_INTENT_SCHEME)))
                } catch (_: Exception) {
                    fail(session)
                }
            }
            Phase.INSTALLED -> if (observed(session) == Phase.INSTALLED) record(session.copy(phase = phase, reason = null))
                else fail(session)
            Phase.ABORTED -> record(session.copy(phase = phase,
                reason = if (session.confirmation != null) Reason.USER_DECLINED else Reason.INSTALLER))
            else -> fail(session, when (status) {
                PackageInstaller.STATUS_FAILURE_STORAGE -> Reason.SPACE
                PackageInstaller.STATUS_FAILURE_BLOCKED -> Reason.POLICY
                else -> Reason.INSTALLER
            })
        }
    }

    private fun abandon(id: Int) = runCatching { manager.abandonSession(id) }.isSuccess

    fun cancel(operationId: String, reason: Reason? = null) {
        val session = records.values.find { it.offer.operationId == operationId && it.phase.active } ?: return
        val abandoned = abandon(session.sessionId)
        if (!abandoned) {
            reconcile()
            return
        }
        val observed = observed(session)
        record(session.copy(phase = observed ?: Phase.ABORTED, reason = reason.takeIf { observed == null }))
    }

    private fun discardWrite(session: InstallSession) {
        registry(session.offer.packageName).delete()
        records.remove(session.offer.packageName)
    }

    fun reconcile(retry: Offer? = null) {
        val system = manager.mySessions.associateBy { it.sessionId }
        val known = records.values.filter { it.phase.active }.associateBy { it.sessionId }
        for (orphan in system.keys - known.keys) abandon(orphan)
        for ((id, session) in known) {
            if (id in writing) continue
            val info = system[id]?.takeIf { it.appPackageName == session.offer.packageName }
            val rebooted = InstallRules.rebooted(session.bootCount, bootCount, session.bootEpoch, bootEpoch)
            val expired = System.currentTimeMillis() >= session.expires
            val actual = observed(session)
            if (session.phase == Phase.WRITING && session.offer == retry && actual == null && !expired &&
                info?.isSealed != true && info?.isCommitted != true && (info == null || abandon(id))) {
                discardWrite(session)
                continue
            }
            val phase = actual ?: if (expired) Phase.FAILED else InstallRules.restore(
                session.phase, session.offer.versionCode, null, info?.let { it.isSealed || it.isCommitted },
                session.confirmation != null, rebooted,
            )
            if (phase != session.phase) {
                if (!phase.active && info != null && phase != Phase.INSTALLED) abandon(id)
                record(session.copy(phase = phase, reason = when (phase) {
                    Phase.FAILED -> if (expired) Reason.EXPIRED else Reason.SIGNERS
                    Phase.SUPERSEDED -> Reason.DOWNGRADE
                    // Il processo era morto con la finestra di Android davanti, e quasi sempre è un rifiuto che ha tolto la
                    // sessione. Lo si dice subito: l'esito vero arriva dopo, e il telefono tiene il primo che riceve.
                    Phase.INTERRUPTED -> if (session.phase == Phase.CONFIRM && session.confirmation != null &&
                        info == null && !rebooted) Reason.USER_DECLINED else Reason.INSTALLER
                    else -> null
                }))
            }
        }
    }

    fun resume(id: Int) {
        reconcile()
        val session = records.values.find { it.sessionId == id && it.phase == Phase.RESUMABLE } ?: return
        if (!allowed) return
        try {
            manager.openSession(id).use { commit(it, session) }
        } catch (_: Exception) {
            fail(session)
        }
    }

    fun confirmationFailed(id: Int, error: Exception) {
        val session = records.values.find { it.sessionId == id && it.phase == Phase.CONFIRM } ?: return
        android.util.Log.w("PampaStore", "Conferma $id: ${error.javaClass.name}")
        fail(session)
    }

    private fun fail(session: InstallSession, reason: Reason = Reason.INSTALLER) {
        abandon(session.sessionId)
        record(session.copy(phase = Phase.FAILED, reason = reason))
    }
}
