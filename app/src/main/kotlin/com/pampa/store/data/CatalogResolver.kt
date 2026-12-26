package com.pampa.store.data

import com.pampa.store.util.isVersionNewer
import com.pampa.store.util.isPreviewVersion

/**
 * Come si chiede ad Android che versione di un pacchetto è installata.
 *
 * Un'interfaccia invece della chiamata diretta perché è l'unica riga di [resolveStoreApps] che ha
 * bisogno di un dispositivo: astraendola, la definizione di "questa app è aggiornabile" si prova
 * senza emulatore.
 */
fun interface InstalledVersionLookup {
    fun installedVersion(packageName: String): VersionInfo?
}

/**
 * Dalle voci del catalogo alle app con lo stato di installazione addosso.
 *
 * Vive qui e non nel ViewModel perché non ha un solo lettore: il worker che controlla gli
 * aggiornamenti in background deve rispondere **esattamente** alla stessa domanda della schermata.
 * Due implementazioni della stessa definizione divergono, e il modo in cui te ne accorgi è una
 * notifica per un aggiornamento che poi l'app non ti mostra — o, peggio, il contrario.
 *
 * Lo Store stesso è escluso: si aggiorna per conto suo tramite [StoreReleaseChannels], perché è
 * l'unica app del catalogo che deve sostituire il processo che sta eseguendo l'aggiornamento.
 */
fun resolveStoreApps(
    entries: List<AppEntry>,
    lookup: InstalledVersionLookup,
): List<StoreApp> = entries
    .filterNot { it.id == STORE_APP_ID }
    .map { entry ->
        val installed = lookup.installedVersion(entry.packageName)
        val installedVersion = installed?.version
        val installedCode = installed?.versionCode
        // Il caso null va tolto di mezzo per primo. Scritto come `when (installedVersion)` con
        // `entry.beta?.version ->` in cima, un'app **non installata** di un'app **senza beta**
        // confronta null con null e finisce sul canale beta: da lì `versionFor` ripiega sulla
        // stabile e la voce dichiara una versione disponibile che nessuno ha chiesto.
        val installedChannel = when {
            installedVersion == null -> null
            isPreviewVersion(installedVersion) -> Channel.BETA
            entry.beta != null && installedVersion == entry.beta.version && installedVersion != entry.stable?.version -> Channel.BETA
            entry.beta != null && entry.stable != null &&
                !isPreviewVersion(entry.beta.version) &&
                // Solo i nomi: una stabile reinstallata con un codice più alto non è una beta.
                isVersionNewer(entry.beta.version, entry.stable.version) &&
                isVersionNewer(installedVersion, entry.stable.version) &&
                !isVersionNewer(installedVersion, entry.beta.version) -> Channel.BETA
            else -> Channel.STABLE
        }
        val latest = installedChannel?.let(entry::versionFor)
        StoreApp(
            entry = entry,
            installedVersion = installedVersion,
            installedVersionCode = installedCode,
            installedChannel = installedChannel,
            availableVersion = latest?.version,
            hasUpdate = installedVersion != null && latest != null &&
                isVersionNewer(latest.version, installedVersion, latest.versionCode, installedCode),
        )
    }
    // Una voce senza nessun APK non si può né installare né aggiornare: resta nel catalogo, e si vede quando ne avrà uno.
    .filter { it.installedVersion != null || it.entry.hasApk }
    .sortedBy { it.entry.name.lowercase() }

internal val AppEntry.hasApk: Boolean
    get() = packageName.isNotBlank() && (listOfNotNull(stable, beta) + history).any { it.apkAsset.isNotBlank() && it.releaseTag.isNotBlank() }

/**
 * Se lo Store stesso ha una versione più recente di quella in esecuzione.
 *
 * Sta qui accanto a [resolveStoreApps] per lo stesso identico motivo, e per un pezzo di storia non
 * ci stava: la domanda viveva dentro il ViewModel, quindi il controllo in background — che è poi
 * l'unico che gira quando lo Store è chiuso, cioè quando serve — non poteva farsela, e l'unico
 * aggiornamento che nessun'altra app può annunciare al posto suo era anche l'unico di cui non
 * arrivava mai una notifica.
 *
 * `installedVersion` è la versione del processo che sta eseguendo questo codice, non una lettura del
 * PackageManager: qui si sa già, ed è l'unico caso in cui la risposta è in `BuildConfig`.
 */
fun resolveStoreUpdate(
    releases: StoreReleaseChannels,
    channel: Channel,
    installedVersion: String,
    installedVersionCode: Long? = null,
): StoreUpdate? = releases.versionFor(channel)
    ?.takeIf { it.version.isNotBlank() && isVersionNewer(it.version, installedVersion, it.versionCode, installedVersionCode) }
    ?.let { StoreUpdate(repository = releases.repository, version = it) }

/**
 * Un aggiornamento in attesa, di qualunque cosa — Store compreso.
 *
 * Le due sorgenti non si assomigliano: le app del catalogo sono [StoreApp], lo Store è [StoreUpdate]
 * e per costruzione non compare fra le app. Senza una forma comune la notifica dovrebbe conoscerle
 * tutte e due, e la memoria di cosa è già stato annunciato ne conoscerebbe una sola — che è
 * esattamente com'era finché lo Store non veniva annunciato affatto.
 */
data class PendingUpdate(
    val id: String,
    val name: String,
    val installedVersion: String?,
    val availableVersion: String,
    val installedCode: Long? = null,
    val availableCode: Long? = null,
) {
    val announcementKey: String get() = availableCode?.let { "$availableVersion ($it)" } ?: availableVersion
}

fun List<StoreApp>.pendingUpdates(): List<PendingUpdate> = mapNotNull { app ->
    if (!app.hasUpdate) return@mapNotNull null
    val target = app.availableVersion ?: return@mapNotNull null
    PendingUpdate(
        id = app.entry.id,
        name = app.entry.name,
        installedVersion = app.installedVersion,
        availableVersion = target,
        installedCode = app.installedVersionCode,
        availableCode = app.availableVersionCode,
    )
}

fun StoreUpdate.pendingUpdate(installedVersion: String, installedCode: Long? = null): PendingUpdate = PendingUpdate(
    id = STORE_APP_ID,
    name = STORE_APP_NAME,
    installedVersion = installedVersion,
    availableVersion = version.version,
    installedCode = installedCode,
    availableCode = version.versionCode,
)

/**
 * Cosa vale la pena annunciare, dato cosa è già stato annunciato.
 *
 * La mappa è `id dell'app` → `versione per cui è già uscita una notifica`. Serve perché il controllo
 * gira ogni sei ore e un aggiornamento che nessuno installa resta disponibile per giorni: senza
 * questo confronto la stessa versione della stessa app produrrebbe quattro notifiche al giorno
 * finché non la installi, che è il modo più rapido di far spegnere le notifiche a qualcuno.
 *
 * Il confronto è sulla **versione**, non sull'id: se esce una versione ancora più nuova di un
 * aggiornamento già annunciato, quella è una notizia nuova e si annuncia.
 */
fun updatesToAnnounce(
    updates: List<PendingUpdate>,
    alreadyAnnounced: Map<String, String>,
): List<PendingUpdate> = updates.filter { alreadyAnnounced[it.id] != it.announcementKey }

/**
 * Il registro degli annunci dopo un giro.
 *
 * Ricostruito dall'insieme aggiornabile invece che accumulato: un'app che è stata installata, o
 * tolta dal catalogo, esce dalla mappa da sola. Accumulando, il registro sarebbe cresciuto per
 * sempre e avrebbe zittito l'annuncio di una reinstallazione della stessa versione.
 */
fun announcedVersions(updates: List<PendingUpdate>): Map<String, String> =
    updates.associate { it.id to it.announcementKey }

/**
 * Se rimettere questa release richiede prima di disinstallare l'app.
 *
 * Android rifiuta di sovrascrivere un pacchetto con uno di `versionCode` inferiore e la deroga è
 * riservata al sistema, quindi tornare a una versione precedente è un'operazione diversa
 * dall'installarne una: costa i dati dell'app. Sta qui, e non nel ViewModel, perché la decisione ha
 * due lettori — chi la esegue e il pannello che la annuncia prima del tocco — e se divergono uno dei
 * due mente.
 */
fun requiresUninstallFirst(
    installedVersion: String?,
    targetVersion: String,
    installedCode: Long? = null,
    targetCode: Long? = null,
): Boolean = installedVersion != null &&
    (isVersionNewer(installedVersion, targetVersion, installedCode, targetCode) || installedCode != null && targetCode != null && targetCode < installedCode)
