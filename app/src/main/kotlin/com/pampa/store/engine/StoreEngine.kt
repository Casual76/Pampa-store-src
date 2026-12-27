package com.pampa.store.engine

import android.content.Context
import com.pampa.store.BuildConfig
import com.pampa.store.PampaStoreApplication
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.account.restoreCandidates
import com.pampa.store.R
import com.pampa.store.data.AppEntry
import com.pampa.store.data.BlockedInstall
import com.pampa.store.data.BlockedInstalls
import com.pampa.store.data.BuildVersion
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.CatalogClient
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.INSTALL_PERMISSION
import com.pampa.store.data.InstallEvent
import com.pampa.store.data.PendingApkInstall
import com.pampa.store.data.PendingUpdate
import com.pampa.store.data.QueueEntry
import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.data.STORE_APP_ID
import com.pampa.store.data.STORE_APP_NAME
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreEvent
import com.pampa.store.data.StoreEventAction
import com.pampa.store.data.StoreEventTone
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.StoreUpdate
import com.pampa.store.data.VersionInfo
import com.pampa.store.data.clearPending
import com.pampa.store.data.enqueue
import com.pampa.store.data.enumOrDefault
import com.pampa.store.data.pendingUpdate
import com.pampa.store.data.pendingUpdates
import com.pampa.store.data.releaseAssetUrl
import com.pampa.store.data.resolveStoreApps
import com.pampa.store.data.resolveStoreUpdate
import com.pampa.store.data.retryFailed
import com.pampa.store.data.versionFor
import com.pampa.store.data.withState
import com.pampa.store.platform.AndroidAppService
import com.pampa.store.platform.WatchApkException
import com.pampa.store.platform.AppInstaller
import com.pampa.store.platform.StoreNotifications
import com.pampa.store.platform.normalizeApkSha256
import dev.antigravity.fluidengine.foundation.FluidConditionPhrases
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.foundation.FluidWork
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferFailure
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferItem
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferState
import dev.antigravity.fluidengine.transfer.FluidTransferRequest
import dev.antigravity.fluidengine.transfer.FluidTransfers
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel as SignalChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Le app chieste a mano si scaricano anche su rete a consumo. In roaming e con il risparmio
 * dati si aspetta, a meno che la persona scelga «Scarica comunque».
 */
internal val StoreInstallWork: FluidWork = FluidWork.custom(
  name = "store-apk-download",
  needsNetwork = true,
  avoidsExpensive = false,
  avoidsConstrained = true,
  avoidsLowPower = false,
  avoidsHeat = false,
)

/**
 * Il cuore dello Store, uno per processo: il catalogo, lo stato delle app, la coda delle
 * installazioni. Era dentro `StoreViewModel`; da quando lo Store espone i suoi strumenti a
 * PampAI/Aria (che chiama dal proprio processo mentre lo Store puo' non avere una schermata
 * aperta) la logica vive qui, e il ViewModel e' un guscio che la mostra. Un solo stato per UI e
 * bridge: la coda che parte da Aria si vede nella scheda Aggiornamenti, e viceversa.
 */
class StoreEngine internal constructor(
  private val context: Context,
  val transfers: FluidTransfers,
  private val appService: AndroidAppService = AndroidAppService(context),
  private val installApk: (File, String) -> Flow<InstallEvent> = AppInstaller(context)::install,
  private val catalogClient: CatalogClient = CatalogClient(),
  private val persistence: StorePersistence = StorePersistence(context),
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
  private val releaseUrl: (RepositoryRef, VersionInfo) -> String = RepositoryRef::releaseAssetUrl,
  private val accountHost: (() -> StoreAccountHost)? = null,
) {
  private val notifications = StoreNotifications(context)

  // Chiuso finché la copia salvata o la rete non dicono il contrario.
  private val _uiState = MutableStateFlow(StoreUiState(accountOpen = false))
  val uiState: StateFlow<StoreUiState> = _uiState.asStateFlow()

  /**
   * I fatti che meritano un avviso in cima allo schermo.
   *
   * Un flusso e non un campo dello stato: un avviso e' un *evento*, e messo dentro lo stato
   * sopravvive alla propria utilita' — riappare a ogni ricomposizione finche' qualcuno non si
   * ricorda di azzerarlo, e quel qualcuno prima o poi se ne dimentica.
   */
  private val _events = MutableSharedFlow<StoreEvent>(extraBufferCapacity = 8)
  val events: SharedFlow<StoreEvent> = _events.asSharedFlow()

  private val accountSwitch = Mutex()

  // Un consumatore solo può attendere l'esito di PackageInstaller e passare alla voce successiva.
  private val queueSignals = SignalChannel<Unit>(SignalChannel.CONFLATED)

  // Download messi in pausa o in attesa di rete/condizioni: liberano il consumatore sequenziale
  // così le altre app (e lo Store stesso) continuano a installarsi, e quando il download riprende
  // e termina vengono ri-accodati per la verifica e il PackageInstaller.
  private val parkedInstalls = ConcurrentHashMap<String, PendingApkInstall>()

  // Installazioni parcheggiate che hanno finito il download e attendono solo il turno sequenziale.
  private val readyInstalls = ConcurrentHashMap<String, PendingApkInstall>()

  init {
    BuildVersion.name = BuildConfig.VERSION_NAME
    scope.launch {
      persistence.preferences.collect { preferences ->
        _uiState.update { it.copy(preferences = preferences) }
        checkStoreUpdate()
      }
    }
    // Il controllo di fondo può aprire o chiudere l'account mentre lo Store è in memoria: le altre app lo sanno, e lo sa anche lui.
    scope.launch { persistence.accountOpen.collect { readAccountSwitch() } }
    scope.launch { bootstrap() }
    scope.launch { observeParkedTransfers() }
    scope.launch { processInstallQueue() }
  }

  /**
   * L'interruttore dell'account, sempre dal disco e uno alla volta: chi arriva dopo legge il valore più nuovo, e nessuno rimette quello
   * di prima. Si aspetta qui, e non solo il giro del flusso, perché [settled] risponde appena il catalogo è stato chiesto.
   */
  private suspend fun readAccountSwitch() = accountSwitch.withLock {
    val open = persistence.accountOpen.first()
    _uiState.update { it.copy(accountOpen = open) }
  }

  private suspend fun bootstrap() {
    // Prima della rete: chi arriva da un link non deve trovare un «no» solo perché il disco non aveva ancora risposto.
    runCatching {
      val saved = persistence.preferences.first()
      _uiState.update { it.copy(preferences = saved) }
      readAccountSwitch()
    }
    val cached = withContext(Dispatchers.IO) { runCatching { persistence.readCachedCatalog() }.getOrNull() }
    if (cached != null && cached.apps.isNotEmpty()) {
      applyCatalog(cached, usingCache = true)
    }
    refreshNotificationPermission()
    resumeAfterPermission()
    refreshCatalogInternal(initial = cached == null)
    resumeAfterPermission()
  }

  private suspend fun observeParkedTransfers() {
    transfers.items.collect { items ->
      if (parkedInstalls.isEmpty()) return@collect
      val byId = items.associateBy(FluidTransferItem::id)
      val snapshot = parkedInstalls.entries.toList()
      for ((transferId, pending) in snapshot) {
        val item = byId[transferId]
        when (item?.state) {
          FluidTransferState.Queued -> setInstallState(pending.appId, DownloadState.Queued)
          FluidTransferState.Running -> setInstallState(
            pending.appId,
            DownloadState.Downloading(item.progress, item.bytesDone, item.bytesTotal, transferId = transferId),
          )
          FluidTransferState.Paused -> setInstallState(
            pending.appId,
            DownloadState.Paused(item.progress, item.bytesDone, item.bytesTotal, transferId = transferId),
          )
          FluidTransferState.Waiting -> {
            setInstallState(pending.appId, DownloadState.Waiting(waitingText(item), transferId, item.canForce))
            forceIfRequested(transferId, pending)
          }
          FluidTransferState.Completed -> {
            if (parkedInstalls.remove(transferId, pending)) {
              readyInstalls[pending.appId] = pending
              requeueForInstall(pending)
            }
          }
          FluidTransferState.Failed -> {
            if (parkedInstalls.remove(transferId, pending)) {
              scope.launch { runCatching { persistence.removePendingApkInstall(pending.appId) } }
              setInstallState(pending.appId, DownloadState.Error(transferError(item.failure), "download_failed"))
              queueSignals.trySend(Unit)
            }
          }
          null, FluidTransferState.Cancelled -> {
            if (parkedInstalls.remove(transferId, pending)) {
              scope.launch { runCatching { persistence.removePendingApkInstall(pending.appId) } }
              if (_uiState.value.updateQueue.any { it.appId == pending.appId }) {
                setInstallState(pending.appId, DownloadState.Error("Download annullato.", "download_cancelled"))
              }
              queueSignals.trySend(Unit)
            }
          }
        }
      }
    }
  }

  private fun requeueForInstall(pending: PendingApkInstall) {
    val entry = QueueEntry(
      appId = pending.appId,
      name = pending.name,
      channel = pending.channel,
      targetVersion = pending.version.version,
      state = DownloadState.Queued,
      explicitVersion = pending.version,
      started = false,
    )
    _uiState.update { state ->
      val updatedQueue = if (state.updateQueue.any { it.appId == pending.appId }) {
        state.updateQueue.map { if (it.appId == pending.appId) entry else it }
      } else {
        state.updateQueue + entry
      }
      state.copy(
        updateQueue = updatedQueue,
        apps = state.apps.map { app ->
          if (app.entry.id == pending.appId) app.copy(downloadState = DownloadState.Queued) else app
        },
      )
    }
    queueSignals.trySend(Unit)
  }

  private suspend fun processInstallQueue() {
    try {
      transfers.isLoaded.first { it }
      transfers.settle()
      val persisted = withContext(Dispatchers.IO) {
        runCatching { persistence.readPendingApkInstalls() }.getOrDefault(emptyList())
      }
      val persistedByTransfer = persisted.associateBy { it.transferId() }

      // Rimuove eventuali record Failed rimasti orfani da versioni/URL precedenti così non accumulano .part.
      val orphanFailed = transfers.items.value.filter { item ->
        item.state == FluidTransferState.Failed && item.id !in persistedByTransfer
      }
      if (orphanFailed.isNotEmpty()) {
        orphanFailed.forEach { transfers.remove(it.id) }
        transfers.settle()
      }

      // WorkManager può avere già ripreso un download. Proteggiamo sia gli APK sia i `.part`
      // dei trasferimenti attivi/in pausa/in attesa e dei pending da consegnare al PackageInstaller.
      withContext(Dispatchers.IO) {
        runCatching {
          val downloadsDir = appService.downloadsDirectory()
          val protected = linkedSetOf<File>()
          transfers.items.value.filterNot { it.state.finished }.forEach { item ->
            val target = persistedByTransfer[item.id]?.destinationFile(downloadsDir)
              ?: File(downloadsDir, "${item.id}.apk")
            protected += target
            protected += partFileFor(target, item.id)
          }
          persisted.forEach { pending ->
            val target = pending.destinationFile(downloadsDir)
            protected += target
            protected += partFileFor(target, pending.transferId())
          }
          appService.pruneDownloads(protected)
        }
      }

      for (pending in persisted) {
        try {
          val transferId = pending.transferId()
          val item = transfers.item(transferId)
          val destination = pending.destinationFile(appService.downloadsDirectory())
          when (item?.state) {
            FluidTransferState.Paused -> {
              val state = DownloadState.Paused(item.progress, item.bytesDone, item.bytesTotal, transferId = transferId)
              restoreQueueEntry(pending, state)
              parkedInstalls[transferId] = pending
            }
            FluidTransferState.Waiting -> {
              val state = DownloadState.Waiting(waitingText(item), transferId = transferId, canForce = item.canForce)
              restoreQueueEntry(pending, state)
              parkedInstalls[transferId] = pending
            }
            null -> {
              if (!destination.isFile) {
                runCatching { persistence.removePendingApkInstall(pending.appId) }
              } else {
                restoreQueueEntry(pending, DownloadState.Queued)
                runInstall(pending, restoring = true)
              }
            }
            else -> {
              restoreQueueEntry(pending, DownloadState.Queued)
              runInstall(pending, restoring = true)
            }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          runCatching { persistence.removePendingApkInstall(pending.appId) }
          setInstallState(pending.appId, DownloadState.Error(error.message ?: "Impossibile ripristinare il download."))
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // L'avvio non riuscito della pulizia/ripristino non deve impedire i nuovi download della sessione.
    }

    for (signal in queueSignals) {
      while (true) {
        val next = takeNextQueueEntry() ?: break
        try {
          runQueueEntry(next)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          setInstallState(next.appId, DownloadState.Error(error.message ?: "Download o installazione non riusciti."))
        }
      }
    }
  }

  private fun restoreQueueEntry(pending: PendingApkInstall, downloadState: DownloadState) {
    val restored = QueueEntry(
      appId = pending.appId,
      name = pending.name,
      channel = pending.channel,
      targetVersion = pending.version.version,
      state = downloadState,
      explicitVersion = pending.version,
      started = true,
    )
    _uiState.update { state ->
      state.copy(
        updateQueue = listOf(restored) + state.updateQueue.filterNot { it.appId == pending.appId },
        apps = state.apps.map { app ->
          if (app.entry.id == pending.appId) app.copy(downloadState = downloadState) else app
        },
      )
    }
  }

  fun refreshCatalog(initial: Boolean = false) {
    scope.launch { refreshCatalogInternal(initial) }
  }

  /**
   * [asked] com'è davvero: subito se è già sì, altrimenti dopo aver chiesto il catalogo adesso, riuscito o no. Lo Store può essere in
   * memoria da ore, e quello che sapeva allora può non valere più.
   */
  suspend fun settled(asked: (StoreUiState) -> Boolean): Boolean {
    if (asked(_uiState.value)) return true
    val again = if (_uiState.value.catalogChecked) scope.launch { refreshCatalogInternal(initial = false) } else null
    withTimeoutOrNull(8_000L) { if (again != null) again.join() else _uiState.first { asked(it) || it.catalogChecked } }
    return asked(_uiState.value)
  }

  /** Per il bridge: un catalogo in mano prima di rispondere. Vero se c'e' (dalla rete o dalla cache). */
  suspend fun ensureCatalog(): Boolean {
    if (_uiState.value.apps.isNotEmpty()) return true
    withTimeoutOrNull(4_000L) { _uiState.first { !it.isLoading } }
    if (_uiState.value.apps.isNotEmpty()) return true
    refreshCatalogInternal(initial = true)
    return _uiState.value.apps.isNotEmpty()
  }

  private suspend fun refreshCatalogInternal(initial: Boolean): Boolean {
    _uiState.update {
      it.copy(
        isLoading = initial && it.apps.isEmpty(),
        isRefreshing = !initial || it.apps.isNotEmpty(),
        error = null,
      )
    }
    val outcome = runCatching { catalogClient.fetchCatalog() }
      .onSuccess { result ->
        val cached = CachedCatalog(
          apps = result.apps,
          storeReleases = result.storeReleases,
          warnings = result.warnings,
          savedAt = System.currentTimeMillis(),
        )
        withContext(Dispatchers.IO) { persistence.writeCachedCatalog(cached, result.accountOpen) }
        readAccountSwitch()
        applyCatalog(cached, usingCache = false)
        if (BuildConfig.GOOGLE_LIBRARIES) (context.applicationContext as? PampaStoreApplication)?.watches?.refresh(auto = true)
      }
      .onFailure { error ->
        if (error is CancellationException) throw error
        // Il controllo di fondo può aver salvato una copia mentre aspettavamo la rete.
        val saved = withContext(Dispatchers.IO) { runCatching { persistence.readCachedCatalog() }.getOrNull() }
        val visibleSince = _uiState.value.lastUpdatedAt
        if (saved != null && (visibleSince == null || saved.savedAt > visibleSince)) {
          applyCatalog(saved, usingCache = true)
        }
        _uiState.update { state ->
          state.copy(
            error = if (state.apps.isEmpty()) context.getString(R.string.catalog_load_error) else null,
            warning = if (state.apps.isNotEmpty()) context.getString(R.string.catalog_offline_warning) else null,
            isUsingCache = state.apps.isNotEmpty(),
          )
        }
      }
    _uiState.update { it.copy(isLoading = false, isRefreshing = false, catalogChecked = true) }
    return outcome.isSuccess
  }

  private suspend fun applyCatalog(catalog: CachedCatalog, usingCache: Boolean) {
    val resolved = withContext(Dispatchers.IO) { resolveInstalledApps(catalog.apps) }
    _uiState.update { state ->
      state.copy(
        apps = resolved.map { app ->
          val download = state.updateQueue.firstOrNull { it.appId == app.entry.id }?.state
            ?: state.apps.firstOrNull { it.entry.id == app.entry.id }?.downloadState
            ?: DownloadState.Idle
          app.copy(downloadState = download)
        },
        selectedCategory = state.selectedCategory?.takeIf { selected ->
          resolved.any { it.entry.category == selected }
        },
        storeReleases = catalog.storeReleases,
        isUsingCache = usingCache,
        lastUpdatedAt = catalog.savedAt,
        warning = catalog.warnings.takeIf(List<String>::isNotEmpty)?.joinToString("\n"),
        error = null,
      )
    }
    checkStoreUpdate()
  }

  private fun resolveInstalledApps(entries: List<AppEntry>): List<StoreApp> = resolveStoreApps(entries, appService::installedVersion)

  fun refreshInstalledApps() {
    scope.launch {
      val current = _uiState.value.apps
      if (current.isEmpty()) {
        refreshPrerequisites()
        return@launch
      }
      val resolved = withContext(Dispatchers.IO) { resolveInstalledApps(current.map(StoreApp::entry)) }
      _uiState.update { state ->
        state.copy(
          apps = resolved.map { refreshed ->
            refreshed.copy(downloadState = state.apps.firstOrNull { it.entry.id == refreshed.entry.id }?.downloadState ?: DownloadState.Idle)
          },
          prerequisites = appService.installPrerequisites(),
        )
      }
      checkStoreUpdate()
      // Quello che e' stato appena installato non e' piu' un aggiornamento in attesa, e la
      // notifica che lo annunciava non ha piu' niente da dire.
      notifications.syncWithUpdates(pendingUpdates())
      resumePendingReinstall()
      resumeAfterPermission()
    }
  }

  fun refreshPrerequisites() {
    _uiState.update { it.copy(prerequisites = appService.installPrerequisites()) }
  }

  fun refreshNotificationPermission() {
    _uiState.update { it.copy(notificationsEnabled = notifications.canPost()) }
  }

  fun app(appId: String): StoreApp? = _uiState.value.apps.firstOrNull { it.entry.id == appId }

  fun setSearchQuery(query: String) = _uiState.update { it.copy(searchQuery = query) }

  fun setCategory(category: String?) = _uiState.update { it.copy(selectedCategory = category) }

  fun setOwnershipFilter(filter: com.pampa.store.data.OwnershipFilter) = _uiState.update { it.copy(ownershipFilter = filter) }

  fun updatePreferences(transform: (StorePreferences) -> StorePreferences) {
    scope.launch {
      val host = accountHost?.invoke()
      if (host == null) persistence.updatePreferences(transform)
      else if (host.appearance.update(transform) && host.signedIn() != null) host.syncAppearanceLater()
    }
  }

  private val appLock get() = (context.applicationContext as? PampaStoreApplication)?.appLock

  /**
   * La pagina di Android dove si dà il permesso di installare. Quello che si era chiesto si segna prima di uscire: da Android 11 il sistema
   * può chiudere lo Store proprio mentre lo concede.
   */
  fun openInstallSettings() {
    val blocked = _uiState.value.updateQueue.filter(QueueEntry::needsPermission)
      .map { BlockedInstall(it.appId, it.name, it.channel, it.targetVersion, it.explicitVersion) }
    if (blocked.isNotEmpty()) scope.launch { runCatching { persistence.writeBlockedInstalls(BlockedInstalls(System.currentTimeMillis(), blocked)) } }
    appLock?.allowLeaving()
    appService.openInstallSettings()
  }

  /**
   * Chi torna col permesso dato ritrova partito quello che aveva chiesto. Solo se era andato a darlo dal tasto dello Store e da poco: un
   * permesso arrivato per altre strade, o ore dopo, non fa partire niente da solo.
   */
  private suspend fun resumeAfterPermission() {
    if (_uiState.value.apps.isEmpty() || !appService.installPrerequisites().canInstallPackages) return
    val blocked = runCatching { persistence.takeBlockedInstalls() }.getOrNull() ?: return
    if (System.currentTimeMillis() - blocked.since !in 0L..PERMISSION_RETURN_MILLIS) return
    enqueueAll(blocked.entries.map { QueueEntry(it.appId, it.name, it.channel, it.targetVersion, explicitVersion = it.explicitVersion) })
  }

  fun openNotificationSettings() {
    appLock?.allowLeaving()
    notifications.openSettings()
  }

  fun openApp(packageName: String): Boolean {
    appLock?.allowLeaving()
    val launched = appService.launch(packageName)
    if (!launched) {
      appLock?.cancelLeaving()
      _uiState.update { it.copy(warning = "L’app non espone un’attività avviabile.") }
    }
    return launched
  }

  // ---------------------------------------------------------------------------------------
  // Installazioni. Tutto passa dalla coda, anche quando la coda ha una voce sola.
  // ---------------------------------------------------------------------------------------

  /** Installa o aggiorna una singola app. `channel` null significa "quello da cui e' installata". */
  fun installApp(appId: String, channel: Channel?) {
    val app = app(appId) ?: return
    val target = channel ?: app.installedChannel ?: enumOrDefault(_uiState.value.preferences.defaultChannel, Channel.STABLE)
    val version = app.entry.versionFor(target) ?: run {
      setInstallState(appId, DownloadState.Error("Nessuna versione disponibile."))
      return
    }
    if (app.isDowngrade(version)) return warnDowngrade(app)
    enqueueAll(listOf(QueueEntry(appId = appId, name = app.entry.name, channel = target, targetVersion = version.version)))
  }

  fun enqueueRestoredApps(packages: Set<String>) {
    enqueueAll(_uiState.value.apps.restoreCandidates(packages).mapNotNull { app ->
      if (appService.isInstalled(app.entry.packageName)) return@mapNotNull null
      val version = app.entry.versionFor(Channel.STABLE) ?: return@mapNotNull null
      QueueEntry(app.entry.id, app.entry.name, Channel.STABLE, version.version)
    })
  }

  /** Aggiorna una sola app sul canale da cui e' installata. */
  fun updateOne(appId: String) = installApp(appId, channel = null)

  /** Finché manca la verifica preventiva, tornare indietro rischia di lasciare la persona senza app. */
  fun installVersion(appId: String, version: VersionInfo) {
    val app = app(appId) ?: return
    if (_uiState.value.updateQueue.any { it.appId == appId && !it.isFinished }) {
      announce(
        id = "install-busy-$appId",
        title = context.getString(R.string.history_busy_title),
        message = context.getString(R.string.history_busy_message, app.entry.name),
        tone = StoreEventTone.Warning,
      )
      return
    }
    if (version.apkAsset.isBlank() || version.releaseTag.isBlank()) {
      setInstallState(appId, DownloadState.Error("Questa release non contiene un APK."))
      return
    }
    if (app.isDowngrade(version)) return warnDowngrade(app)
    enqueueAll(listOf(QueueEntry(appId = appId, name = app.entry.name, channel = app.installedChannel ?: Channel.STABLE, targetVersion = version.version, explicitVersion = version)))
  }

  private fun warnDowngrade(app: StoreApp) = announce(
    id = "downgrade-unavailable-${app.entry.id}",
    title = context.getString(R.string.downgrade_unavailable_title),
    message = context.getString(R.string.downgrade_unavailable_message, app.entry.name),
    tone = StoreEventTone.Warning,
  )

  fun cancelPendingReinstall() = _uiState.update { it.copy(pendingReinstall = null) }

  private fun resumePendingReinstall() {
    val pending = _uiState.value.pendingReinstall ?: return
    if (appService.isInstalled(pending.packageName)) {
      cancelPendingReinstall()
      return
    }
    cancelPendingReinstall()
    enqueueAll(listOf(QueueEntry(appId = pending.appId, name = pending.appName, channel = Channel.STABLE, targetVersion = pending.version.version, explicitVersion = pending.version)))
  }

  /**
   * Accoda tutto quello che e' aggiornabile. Lo Store va per ultimo di proposito: installare se
   * stessi termina il processo, e qualunque cosa fosse ancora in coda dietro non partirebbe mai.
   */
  fun updateAll(): Int = updateSelected(selection = null)

  /**
   * Aggiorna solo le app scelte nella scheda Aggiornamenti ([selection] sono gli id, [STORE_APP_ID]
   * compreso per lo Store stesso); `null` vuol dire tutte, cioè [updateAll]. Le regole sono quelle di
   * sempre: il canale da cui l'app è installata, una alla volta nella coda.
   */
  fun updateSelected(selection: Set<String>?): Int {
    val state = _uiState.value
    val apps = state.updatableApps.filter { selection == null || it.entry.id in selection }.mapNotNull { app ->
      val channel = app.installedChannel ?: return@mapNotNull null
      val version = app.entry.versionFor(channel) ?: return@mapNotNull null
      QueueEntry(appId = app.entry.id, name = app.entry.name, channel = channel, targetVersion = version.version)
    }
    val store = state.storeUpdate?.takeIf { selection == null || STORE_APP_ID in selection }?.let { update ->
      QueueEntry(appId = STORE_APP_ID, name = STORE_APP_NAME, channel = enumOrDefault(state.preferences.storeUpdateChannel, Channel.STABLE), targetVersion = update.version.version)
    }
    val all = apps + listOfNotNull(store)
    enqueueAll(all)
    return all.size
  }

  fun installStoreUpdate() {
    val state = _uiState.value
    val update = state.storeUpdate ?: return
    enqueueAll(listOf(QueueEntry(appId = STORE_APP_ID, name = STORE_APP_NAME, channel = enumOrDefault(state.preferences.storeUpdateChannel, Channel.STABLE), targetVersion = update.version.version)))
  }

  fun retryFailed() {
    _uiState.update { state ->
      val queue = state.updateQueue.retryFailed()
      val queued = queue.filter(QueueEntry::isWaiting).map(QueueEntry::appId).toSet()
      state.copy(
        updateQueue = queue,
        apps = state.apps.map { app -> if (app.entry.id in queued) app.copy(downloadState = DownloadState.Queued) else app },
      )
    }
    queueSignals.trySend(Unit)
  }

  /**
   * Riprova una singola voce fallita della coda mantenendo esattamente canale e `explicitVersion`
   * (es. una release scelta dalla cronologia). Ritorna `true` se esisteva una voce fallita per [appId].
   */
  fun retryApp(appId: String): Boolean {
    var retried = false
    _uiState.update { state ->
      val hasFailed = state.updateQueue.any { it.appId == appId && it.isFailed }
      if (!hasFailed) return@update state
      retried = true
      state.copy(
        updateQueue = state.updateQueue.map { entry ->
          if (entry.appId == appId && entry.isFailed) entry.copy(state = DownloadState.Queued, started = false) else entry
        },
        apps = state.apps.map { app ->
          if (app.entry.id == appId) app.copy(downloadState = DownloadState.Queued) else app
        },
      )
    }
    if (retried) queueSignals.trySend(Unit)
    return retried
  }

  fun clearQueue() {
    val dropped = _uiState.value.updateQueue.filterNot(QueueEntry::isRunning).map(QueueEntry::appId).toSet()
    if (dropped.isEmpty()) return
    _uiState.update { state ->
      state.copy(
        updateQueue = state.updateQueue.clearPending(),
        apps = state.apps.map { app -> if (app.entry.id in dropped) app.copy(downloadState = DownloadState.Idle) else app },
      )
    }
    val parkedToCancel = parkedInstalls.entries.filter { it.value.appId in dropped }
    parkedToCancel.forEach { (transferId, pending) ->
      parkedInstalls.remove(transferId, pending)
      transfers.cancel(transferId)
      scope.launch { runCatching { persistence.removePendingApkInstall(pending.appId) } }
    }
    dropped.forEach { readyInstalls.remove(it) }
    // Con i download non riusciti se ne va anche il loro «comunque»: chi li richiede dopo riparte da capo.
    transfers.items.value.filter { it.state == FluidTransferState.Failed }.forEach { transfers.remove(it.id) }
    scope.launch { runCatching { persistence.writeBlockedInstalls(null) } }
    queueSignals.trySend(Unit)
  }

  private fun enqueueAll(candidates: List<QueueEntry>) {
    if (candidates.isEmpty()) return
    val toEnqueue = mutableListOf<QueueEntry>()
    val replaced = mutableSetOf<String>()
    for (candidate in candidates) {
      val parked = parkedInstalls.entries.firstOrNull { it.value.appId == candidate.appId }
      if (parked != null) {
        val target = candidate.explicitVersion ?: if (candidate.appId == STORE_APP_ID) {
          _uiState.value.storeUpdate?.version
        } else {
          app(candidate.appId)?.entry?.versionFor(candidate.channel)
        }
        val old = parked.value.version
        // Lo stesso file, anche se intanto il catalogo ha imparato a dirne il codice: il parziale resta buono.
        val sameFile = target == null ||
          old.releaseTag == target.releaseTag && old.apkAsset == target.apkAsset && old.sha256 == target.sha256 &&
          (old.versionCode == null || target.versionCode == null || old.versionCode == target.versionCode)
        if (old.version == candidate.targetVersion && sameFile) {
          if (transfers.item(parked.key)?.state == FluidTransferState.Paused) transfers.resume(parked.key)
          continue
        }
        // La nuova richiesta sostituisce la copia su disco. Togliere la vecchia in parallelo rischia di cancellare la nuova.
        if (!parkedInstalls.remove(parked.key, parked.value)) continue
        transfers.cancel(parked.key)
        replaced += candidate.appId
      }
      toEnqueue += candidate
    }
    if (toEnqueue.isEmpty()) return
    _uiState.update { state ->
      val queue = state.updateQueue.filterNot { it.appId in replaced }.enqueue(toEnqueue)
      val queued = queue.filter(QueueEntry::isWaiting).map(QueueEntry::appId).toSet()
      state.copy(
        updateQueue = queue,
        apps = state.apps.map { app -> if (app.entry.id in queued) app.copy(downloadState = DownloadState.Queued) else app },
      )
    }
    queueSignals.trySend(Unit)
  }

  private fun takeNextQueueEntry(): QueueEntry? {
    while (true) {
      val state = _uiState.value
      // Precedenza assoluta alle altre app rispetto all'auto-aggiornamento dello Store:
      // installare se stessi termina il processo, quindi lo Store parte solo quando non ci sono
      // altre app in attesa, in corso o sospese (Paused/Waiting) nella coda.
      val appNext = state.updateQueue.firstOrNull { it.isWaiting && it.appId != STORE_APP_ID }
      val otherAppsPending = state.updateQueue.any { it.appId != STORE_APP_ID && !it.isFinished } ||
        parkedInstalls.values.any { it.appId != STORE_APP_ID }
      val next = appNext ?: if (!otherAppsPending) {
        state.updateQueue.firstOrNull { it.isWaiting && it.appId == STORE_APP_ID }
      } else {
        null
      } ?: return null
      val started = next.copy(started = true)
      val updated = state.copy(updateQueue = state.updateQueue.map { if (it === next) started else it })
      if (_uiState.compareAndSet(state, updated)) return started
    }
  }

  fun pauseTransfer(id: String) = transfers.pause(id)
  fun resumeTransfer(id: String) = transfers.resume(id)
  fun cancelTransfer(id: String) = transfers.cancel(id)
  fun forceTransfer(id: String) = transfers.force(id)

  /** «Scarica comunque» per le app ferme adesso, comprese quelle che partono dopo. Chi è in pausa o si accoda dopo no. */
  fun forceQueue() {
    _uiState.update { state ->
      state.copy(updateQueue = state.updateQueue.map { if (it.isHeld) it.copy(forceDownload = true) else it })
    }
    parkedInstalls.forEach { (id, pending) -> forceIfRequested(id, pending) }
  }

  private fun forceIfRequested(id: String, pending: PendingApkInstall) {
    if (transfers.item(id)?.canForce != true) return
    if (_uiState.value.updateQueue.any { it.appId == pending.appId && it.forceDownload }) transfers.force(id)
  }

  private suspend fun runQueueEntry(entry: QueueEntry) {
    val ready = readyInstalls.remove(entry.appId)
    if (ready != null) {
      runInstall(ready, restoring = false)
      return
    }
    val state = _uiState.value
    if (entry.appId == STORE_APP_ID) {
      val update = state.storeUpdate
      if (update == null) {
        setInstallState(entry.appId, DownloadState.Error("L’aggiornamento non è più disponibile."))
        return
      }
      prepareInstall(entry, context.packageName, update.repository, update.version)
      return
    }
    val app = state.apps.firstOrNull { it.entry.id == entry.appId }
    val version = entry.explicitVersion ?: app?.entry?.versionFor(entry.channel)
    if (app == null || version == null) {
      setInstallState(entry.appId, DownloadState.Error("L’app non è più nel catalogo."))
      return
    }
    if (app.isDowngrade(version)) {
      setInstallState(entry.appId, DownloadState.Error(context.getString(R.string.downgrade_unavailable_title)))
      return
    }
    prepareInstall(entry, app.entry.packageName, app.entry.repository, version)
  }

  private suspend fun prepareInstall(entry: QueueEntry, packageName: String, repository: RepositoryRef, version: VersionInfo) {
    if (version.apkAsset.isBlank() || version.releaseTag.isBlank()) {
      setInstallState(entry.appId, DownloadState.Error("Questa release non contiene un APK."))
      return
    }
    if (entry.targetVersion != version.version) {
      _uiState.update { state ->
        state.copy(updateQueue = state.updateQueue.map {
          if (it.appId == entry.appId) it.copy(targetVersion = version.version) else it
        })
      }
    }
    val draft = PendingApkInstall(
      appId = entry.appId,
      name = entry.name,
      channel = entry.channel,
      packageName = packageName,
      url = releaseUrl(repository, version),
      version = version,
    )
    val destination = draft.destinationFile(appService.downloadsDirectory())
    val pending = draft.copy(destinationPath = destination.absolutePath)
    runInstall(pending, restoring = false)
  }

  private sealed interface DownloadOutcome {
    data object Completed : DownloadOutcome
    data object Parked : DownloadOutcome
    data class Failed(val error: DownloadState.Error) : DownloadOutcome
  }

  private suspend fun runInstall(pending: PendingApkInstall, restoring: Boolean) {
    val (stateId, name, _, packageName, _, version) = pending
    val destination = pending.destinationFile(appService.downloadsDirectory())
    try {
      when (val outcome = downloadApk(pending, destination, restoring)) {
        DownloadOutcome.Parked -> return
        is DownloadOutcome.Failed -> {
          runCatching { persistence.removePendingApkInstall(stateId) }
          setInstallState(stateId, outcome.error)
          return
        }
        DownloadOutcome.Completed -> {
          // Da qui l'APK è sotto la responsabilità del PackageInstaller. Un riavvio del processo
          // durante un prompt di Android non deve aprire un secondo prompt per la stessa sessione.
          runCatching { persistence.removePendingApkInstall(stateId) }
        }
      }
      if (!appService.installPrerequisites().canInstallPackages) {
        setInstallState(stateId, DownloadState.Error("Autorizza l’installazione da Pampa Store e riprova.", INSTALL_PERMISSION))
        return
      }
      setInstallState(stateId, DownloadState.Verifying("Controllo del pacchetto…"))
      withContext(Dispatchers.IO) {
        appService.validateApk(
          destination,
          packageName,
          expectedVersionName = version.version,
          expectedVersionCode = version.versionCode,
          expectedSizeBytes = version.sizeBytes,
          expectedSha256 = version.sha256,
        ).getOrElse { error ->
          appService.discardDownload(destination)
          throw error
        }
      }
      installApk(destination, packageName).collect { event ->
        when (event) {
          InstallEvent.Preparing -> setInstallState(stateId, DownloadState.Verifying("Preparazione…"))
          is InstallEvent.AwaitingUserAction -> setInstallState(stateId, DownloadState.AwaitingUser(event.message))
          is InstallEvent.Installing -> setInstallState(stateId, DownloadState.Installing(event.message))
          InstallEvent.Success -> {
            withContext(Dispatchers.IO) { appService.discardDownload(destination) }
            setInstallState(stateId, DownloadState.Installed(version.version))
            announce(id = "installed-$stateId-${version.version}", title = "Installata la ${version.version}", message = name, tone = StoreEventTone.Success)
            refreshInstalledApps()
            accountHost?.invoke()?.let { host ->
              withContext(Dispatchers.IO) { runCatching { host.onPolicyPackageChanged(packageName) } }
            }
          }
          is InstallEvent.Failure -> {
            setInstallState(stateId, DownloadState.Error(event.message, event.code))
            if (event.code != INSTALL_PERMISSION) announce(id = "failed-$stateId-${version.version}", title = "Installazione non riuscita", message = event.message, tone = StoreEventTone.Error)
          }
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      runCatching { persistence.removePendingApkInstall(stateId) }
      val failure = if (error is WatchApkException) {
        DownloadState.Error(error.message.orEmpty(), WatchApkException.CODE)
      } else {
        DownloadState.Error(error.message ?: "Download o installazione non riusciti.")
      }
      setInstallState(stateId, failure)
    }
  }

  private suspend fun downloadApk(pending: PendingApkInstall, destination: File, restoring: Boolean): DownloadOutcome {
    val (stateId, name, _, _, url, version) = pending
    if (!restoring && !appService.installPrerequisites().canInstallPackages) {
      return DownloadOutcome.Failed(DownloadState.Error("Autorizza l’installazione da Pampa Store e riprova.", INSTALL_PERMISSION))
    }
    val id = pending.transferId()
    val request = FluidTransferRequest.download(
      id = id,
      url = url,
      target = destination,
      title = "$name ${version.version}",
      subtitle = version.releaseDate.takeIf { it.isNotBlank() },
      expectedBytes = version.sizeBytes.takeIf { it > 0L } ?: -1L,
      sha256 = normalizeApkSha256(version.sha256),
      work = StoreInstallWork,
      tag = stateId,
    )
    if (!restoring) runCatching { persistence.upsertPendingApkInstall(pending) }
    transfers.settle()
    val existing = transfers.item(id)
    when {
      existing == null -> transfers.enqueue(request)
      !restoring && existing.state == FluidTransferState.Paused -> transfers.resume(id)
      !restoring && existing.state == FluidTransferState.Failed -> transfers.retry(id)
      !restoring && existing.state == FluidTransferState.Cancelled -> {
        transfers.remove(id)
        transfers.settle()
        transfers.enqueue(request)
      }
      !restoring && existing.state == FluidTransferState.Completed && !destination.isFile -> {
        transfers.remove(id)
        transfers.settle()
        transfers.enqueue(request)
      }
    }
    transfers.settle()
    var parked = false
    val terminal = transfers.items.first { items ->
      val item = items.firstOrNull { it.id == id } ?: return@first true
      when (item.state) {
        FluidTransferState.Queued -> {
          setInstallState(stateId, DownloadState.Queued)
          false
        }
        FluidTransferState.Running -> {
          setInstallState(stateId, DownloadState.Downloading(item.progress, item.bytesDone, item.bytesTotal, transferId = id))
          false
        }
        FluidTransferState.Paused -> {
          parked = true
          parkTransfer(id, pending, DownloadState.Paused(item.progress, item.bytesDone, item.bytesTotal, transferId = id))
          true
        }
        FluidTransferState.Waiting -> {
          parked = true
          parkTransfer(id, pending, DownloadState.Waiting(waitingText(item), transferId = id, canForce = item.canForce))
          true
        }
        else -> true
      }
    }.firstOrNull { it.id == id }
    if (parked) return DownloadOutcome.Parked
    return when (terminal?.state) {
      FluidTransferState.Completed -> DownloadOutcome.Completed
      null, FluidTransferState.Cancelled -> DownloadOutcome.Failed(DownloadState.Error("Download annullato.", "download_cancelled"))
      else -> DownloadOutcome.Failed(DownloadState.Error(transferError(terminal.failure), "download_failed"))
    }
  }

  private fun parkTransfer(transferId: String, pending: PendingApkInstall, downloadState: DownloadState) {
    parkedInstalls[transferId] = pending
    _uiState.update { state ->
      state.copy(
        updateQueue = state.updateQueue.map { entry ->
          if (entry.appId == pending.appId) entry.copy(state = downloadState) else entry
        },
        apps = state.apps.map { app ->
          if (app.entry.id == pending.appId) app.copy(downloadState = downloadState) else app
        },
      )
    }
    if (downloadState is DownloadState.Waiting) forceIfRequested(transferId, pending)
  }

  // La stessa release riprende il suo parziale; asset omonimi di app o versioni diverse hanno file distinti.
  private fun PendingApkInstall.transferId(): String = UUID.nameUUIDFromBytes(
    listOf(appId, packageName, url, version.version, version.sizeBytes, version.sha256)
      .joinToString("\u0000").toByteArray(),
  ).toString()

  private fun PendingApkInstall.destinationFile(downloadsDir: File): File =
    destinationPath.takeIf { it.isNotBlank() }?.let(::File) ?: File(downloadsDir, "${transferId()}.apk")

  private fun partFileFor(target: File, transferId: String): File = FluidTransfers.partFile(
    FluidTransferRequest.download(url = "https://local.invalid", target = target, title = "", id = transferId),
  )

  private fun waitingText(item: FluidTransferItem): String {
    val words = FluidConditionPhrases.of(FluidLanguage.of(context))
    return item.waitingFor.joinToString(" · ", transform = words::reason).ifBlank { item.waitingPhrase ?: words.waitNetwork }
  }

  private fun transferError(failure: FluidTransferFailure?): String = failure?.phrase ?: when (failure?.kind) {
    FluidTransferFailure.Network -> "Connessione interrotta durante il download."
    FluidTransferFailure.Server -> "Il server non ha completato il download."
    FluidTransferFailure.NotFound -> "L’APK non è più disponibile sul server."
    FluidTransferFailure.Unauthorized -> "Il server ha negato l’accesso all’APK."
    FluidTransferFailure.Storage -> "Impossibile salvare l’APK. Controlla lo spazio disponibile."
    FluidTransferFailure.Integrity -> "La dimensione o l’impronta SHA-256 dell’APK non corrisponde."
    else -> "Download non riuscito."
  }

  /** Un solo posto in cui lo stato di un'installazione si scrive: riga dell'app e voce della coda insieme. */
  private fun setInstallState(appId: String, downloadState: DownloadState) {
    _uiState.update { state ->
      state.copy(
        updateQueue = state.updateQueue.withState(appId, downloadState),
        apps = state.apps.map { app -> if (app.entry.id == appId) app.copy(downloadState = downloadState) else app },
        warning = if (appId == STORE_APP_ID && downloadState is DownloadState.Error) downloadState.message else state.warning,
      )
    }
    if ((downloadState as? DownloadState.Error)?.code == INSTALL_PERMISSION) {
      refreshPrerequisites()
      // Da qui, e non dalle pagine: si può chiedere un'installazione da molti posti, e chi tocca deve saperlo dov'è.
      announce(
        id = "install-permission",
        title = context.getString(R.string.permission_needed),
        message = context.getString(R.string.permission_needed_resume),
        tone = StoreEventTone.Warning,
        action = StoreEventAction.InstallSettings,
      )
    }
  }

  /**
   * Per il bridge: aspetta che la voce [appId] arrivi a un esito (installata, in attesa
   * dell'utente, errore), o che scada il tempo. Torna lo stato in cui l'ha lasciata.
   */
  suspend fun awaitOutcome(appId: String, timeoutMillis: Long): DownloadState {
    val settled = withTimeoutOrNull(timeoutMillis) {
      _uiState.first { state ->
        val entry = state.updateQueue.firstOrNull { it.appId == appId } ?: return@first true
        entry.state is DownloadState.Installed || entry.state is DownloadState.Error ||
          entry.state is DownloadState.AwaitingUser || entry.state is DownloadState.Paused ||
          entry.state is DownloadState.Waiting
      }
    }
    val state = settled ?: _uiState.value
    return state.updateQueue.firstOrNull { it.appId == appId }?.state
      ?: state.apps.firstOrNull { it.entry.id == appId }?.downloadState
      ?: DownloadState.Idle
  }

  /** Per il bridge: aspetta che la coda si svuoti (o scada il tempo). Vero se ha finito. */
  suspend fun awaitQueueIdle(timeoutMillis: Long): Boolean =
    withTimeoutOrNull(timeoutMillis) {
      _uiState.first { state -> state.updateQueue.none { it.isWaiting || it.isRunning } }
    } != null

  private fun announce(id: String, title: String, message: String, tone: StoreEventTone, action: StoreEventAction? = null) {
    _events.tryEmit(StoreEvent(id = id, title = title, message = message, tone = tone, action = action))
  }

  /**
   * Ricalcola se lo Store ha una versione piu' recente di quella in esecuzione. `force` e' per il
   * controllo chiesto a mano: spegnere il controllo automatico vuol dire "non cercare da solo",
   * non "non cercare".
   *
   * Si calcola dentro l'aggiornamento dello stato: all'avvio le preferenze e il catalogo arrivano insieme, e chi aveva letto prima
   * cancellava la proposta appena trovata.
   */
  private fun checkStoreUpdate(force: Boolean = false): StoreUpdate? = _uiState.updateAndGet { state ->
    state.copy(
      storeUpdate = if (!force && !state.preferences.autoCheckStoreUpdates) null else resolveStoreUpdate(
        releases = state.storeReleases,
        channel = enumOrDefault(state.preferences.storeUpdateChannel, Channel.STABLE),
        installedVersion = BuildConfig.VERSION_NAME,
        installedVersionCode = BuildConfig.VERSION_CODE.toLong(),
      ),
    )
  }.storeUpdate

  /** Chi arriva da un'altra app cercando l'account, quando per tutti è ancora chiuso. */
  fun announceAccountClosed() = announce(
    id = "account-closed", title = context.getString(R.string.acct_not_open_title),
    message = context.getString(R.string.acct_not_open_text), tone = StoreEventTone.Info,
  )

  /** Il controllo dello Store chiesto a mano, che **risponde sempre**. */
  fun checkStoreUpdateNow() {
    scope.launch {
      val reachable = refreshCatalogInternal(initial = false)
      val update = checkStoreUpdate(force = true)
      val channel = enumOrDefault(_uiState.value.preferences.storeUpdateChannel, Channel.STABLE)
      when {
        update != null -> announce(id = "store-update-${update.version.version}", title = "C'è la ${update.version.version}", message = "Installala da Aggiornamenti.", tone = StoreEventTone.Info)
        !reachable -> announce(id = "store-check-unreachable", title = "Controllo non riuscito", message = "Il catalogo non risponde. Riprova quando c'è rete.", tone = StoreEventTone.Error)
        else -> announce(id = "store-up-to-date", title = "Pampa Store è aggiornato", message = "La ${BuildConfig.VERSION_NAME} è l'ultima sul canale ${channel.label}.", tone = StoreEventTone.Success)
      }
    }
  }

  /** Tutto quello che una notifica avrebbe motivo di nominare, Store compreso. */
  private fun pendingUpdates(): List<PendingUpdate> {
    val state = _uiState.value
    return state.updatableApps.pendingUpdates() + listOfNotNull(state.storeUpdate?.pendingUpdate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()))
  }

  fun clearMessage() = _uiState.update { it.copy(warning = null, error = null) }

  companion object {
    private const val PERMISSION_RETURN_MILLIS = 15 * 60_000L

    @Volatile private var instance: StoreEngine? = null

    /** Uno per processo: lo chiede per primo chi arriva per primo, la UI o il provider del bridge. */
    fun get(context: Context): StoreEngine = instance ?: synchronized(this) {
      instance ?: context.applicationContext.let { app ->
        StoreEngine(
          context = app,
          transfers = FluidTransfers.from(app),
          accountHost = (app as? PampaStoreApplication)?.let { store -> { store.accountHost } },
        ).also { instance = it }
      }
    }
  }
}
