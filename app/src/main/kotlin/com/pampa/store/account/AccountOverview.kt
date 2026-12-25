package com.pampa.store.account

import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.server.SessionKind
import kotlinx.serialization.json.JsonObject

/** Che cosa un'app **può** portare nell'account: lo dice la tabella dei permessi, non il server. */
internal enum class AppGrant { Data, Notes, People, Chat, Backup, Places }

internal data class ConnectedApp(
    val packageName: String,
    val name: String,
    val connected: Boolean,
    /** L'ultimo giorno (UTC, dall'epoca) in cui l'app ha chiesto un accesso. Non è l'ultima sincronizzazione. */
    val lastDay: Long?,
    val grants: List<AppGrant>,
)

internal data class AccountDevice(val id: String, val name: String?, val current: Boolean, val lastSeenDay: Long?, val createdAt: Long? = null)

/** I backup di un'app: il più recente, e lo spazio di tutti quelli tenuti. */
internal data class AppBackup(val packageName: String, val name: String, val createdAt: Long, val size: Long, val total: Long)

internal data class SpaceUse(val bytes: Long, val cap: Long) {
    val fraction: Float get() = if (cap <= 0) 0f else (bytes.toFloat() / cap).coerceIn(0f, 1f)
}

/** Quello che il server sa dell'account. Una parte nulla non è ancora arrivata: si tace, non si inventa. */
internal data class AccountOverview(
    val apps: List<ConnectedApp>? = null,
    val devices: List<AccountDevice>? = null,
    val backups: List<AppBackup>? = null,
    val sync: SpaceUse? = null,
) {
    /** La somma dei backup, a parte: la quota della sincronizzazione non li conta. */
    val backupSpace: SpaceUse? get() = backups?.let { all -> SpaceUse(all.sumOf(AppBackup::total), BackupCap) }

    companion object {
        /** Il tetto dei backup di un account nel contratto v1 (il server non lo ripete nelle risposte). */
        const val BackupCap = 50L * 1024 * 1024
    }
}

internal fun AppPolicy.appName(packageName: String): String? = entryFor(packageName)?.name

internal fun AppPolicy.grants(packageName: String): List<AppGrant> {
    val entry = entryFor(packageName) ?: return emptyList()
    val sync = entry.audiences["sync"].orEmpty()
    return buildList {
        if ("sync.data" in sync) add(AppGrant.Data)
        if ("notes" in entry.audiences) add(AppGrant.Notes)
        if ("persone" in entry.audiences) add(AppGrant.People)
        if (entry.capabilities.isNotEmpty()) add(AppGrant.Chat)
        if ("sync.backup" in sync) add(AppGrant.Backup)
    }
}

/** `GET /v1/apps`: prima le collegate, poi le scollegate, ognuna dalla più usata di recente. */
internal fun parseConnectedApps(body: JsonObject, policy: AppPolicy): List<ConnectedApp> =
    body.rows("apps").mapNotNull { row ->
        val packageName = row.text("package") ?: return@mapNotNull null
        ConnectedApp(
            packageName = packageName,
            name = policy.appName(packageName) ?: row.text("name") ?: packageName,
            connected = !row.flag("disconnected") && row.text("status") != "disconnected" &&
                row["connected"]?.let { row.flag("connected") } != false,
            lastDay = row.number("lastDay"),
            grants = policy.grants(packageName),
        )
    }.sortedWith(compareByDescending(ConnectedApp::connected).thenByDescending { it.lastDay ?: 0 }.thenBy { it.name })

/** `GET /v1/devices`: questo per primo, poi dall'ultimo visto. */
internal fun parseDevices(body: JsonObject): List<AccountDevice> =
    body.rows("devices").mapNotNull { row ->
        AccountDevice(row.text("id") ?: return@mapNotNull null, row.text("name"), row.flag("current"), row.number("lastSeenDay"), row.number("createdAt"))
    }.sortedWith(compareByDescending(AccountDevice::current).thenByDescending { it.lastSeenDay ?: 0 })

internal fun groupBackups(rows: List<Pair<String, BackupInfo>>, policy: AppPolicy): List<AppBackup> =
    rows.groupBy({ it.first }, { it.second }).map { (packageName, versions) ->
        val latest = versions.maxBy(BackupInfo::n)
        AppBackup(packageName, policy.appName(packageName) ?: packageName, latest.createdAt, latest.size, versions.sumOf(BackupInfo::size))
    }.sortedByDescending(AppBackup::createdAt)

internal fun parseSyncUse(body: JsonObject): SpaceUse? = body.obj("account")?.let { account ->
    SpaceUse(account.number("bytes") ?: return null, account.number("cap") ?: return null)
}

internal data class SignInMethods(val passkeys: Int?, val google: Boolean, val recovery: Boolean)

/** I modi per entrare secondo il profilo; [SignInMethods.passkeys] è nullo se il server non ne dice il numero. */
internal val StoreAccountState.methods: SignInMethods
    get() = profile?.obj("methods").let { row ->
        SignInMethods(row?.number("passkeys")?.toInt(), row?.flag("google") == true, hasRecovery)
    }

/**
 * Come sta l'account, dalla cosa più urgente alla più tranquilla: la pagina ne dice **una** alla volta. Ogni voce si ricava da
 * stati che lo Store conosce, e [Protected] vuol dire solo questo: dati cifrati aperti su questo dispositivo e un codice di
 * recupero registrato.
 */
internal enum class AccountStanding { Deleted, SignInAgain, Tampered, Deleting, Recovering, Locked, Confirm, CodeToSave, KeyToChange, Waiting, NotEncrypted, NoRecovery, Protected, Unknown }

internal fun StoreAccountState.standing(kind: SessionKind): AccountStanding = when {
    // Finché non si rientra, il resto non si può né sapere né sistemare.
    sessionEnded -> if (canSignInAgain) AccountStanding.SignInAgain else AccountStanding.Deleted
    tampered -> AccountStanding.Tampered
    deleting -> AccountStanding.Deleting
    kind == SessionKind.RECOVERY -> AccountStanding.Recovering
    // Con le chiavi ancora qui i dati si leggono: manca una conferma, o la chiave che è cambiata altrove.
    needsDoor -> if (hasCustody) AccountStanding.Confirm else AccountStanding.Locked
    activeRecoveryCode != null || hasPendingCode -> AccountStanding.CodeToSave
    keyChangeDue && hasCustody -> AccountStanding.KeyToChange
    // Senza profilo (rete assente al primo avvio) non si sa se manchi qualcosa: si tace.
    profile == null -> AccountStanding.Unknown
    // Una richiesta in attesa può non essere tua: viene prima di ciò che manca.
    pending.isNotEmpty() -> AccountStanding.Waiting
    !hasCustody -> AccountStanding.NotEncrypted
    !hasRecovery -> AccountStanding.NoRecovery
    else -> AccountStanding.Protected
}
