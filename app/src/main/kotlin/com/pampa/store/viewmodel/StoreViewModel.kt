package com.pampa.store.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.pampa.store.data.Channel
import com.pampa.store.data.OwnershipFilter
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreEvent
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.VersionInfo
import com.pampa.store.engine.StoreEngine
import dev.antigravity.fluidengine.foundation.transfer.FluidTransferControls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Il guscio della UI intorno a [StoreEngine]: stesso stato, stesse azioni, nessuna logica. La
 * logica sta nell'engine perche' la usa anche il provider del bridge (PampAI/Aria), nello stesso
 * processo e sullo stesso stato — e perche' un download non deve morire con la schermata.
 */
class StoreViewModel internal constructor(application: Application, private val engine: StoreEngine) : AndroidViewModel(application) {
  constructor(application: Application) : this(application, StoreEngine.get(application))

  val uiState: StateFlow<StoreUiState> = engine.uiState
  val events: SharedFlow<StoreEvent> = engine.events
  val transfers = engine.transfers
  val transferControls = object : FluidTransferControls by transfers {
    override fun force(id: String) = engine.forceTransfer(id)
  }

  fun pauseTransfer(id: String) = engine.pauseTransfer(id)
  fun resumeTransfer(id: String) = engine.resumeTransfer(id)
  fun cancelTransfer(id: String) = engine.cancelTransfer(id)
  fun forceTransfer(id: String) = engine.forceTransfer(id)

  fun refreshCatalog(initial: Boolean = false) = engine.refreshCatalog(initial)
  /** Torna sul filo principale, perché dopo si naviga. */
  internal suspend fun settled(asked: (StoreUiState) -> Boolean): Boolean = withContext(Dispatchers.Main.immediate) { engine.settled(asked) }
  fun refreshInstalledApps() = engine.refreshInstalledApps()
  fun refreshPrerequisites() = engine.refreshPrerequisites()
  fun refreshNotificationPermission() = engine.refreshNotificationPermission()
  fun app(appId: String): StoreApp? = engine.app(appId)
  fun setSearchQuery(query: String) = engine.setSearchQuery(query)
  fun setCategory(category: String?) = engine.setCategory(category)
  fun setOwnershipFilter(filter: OwnershipFilter) = engine.setOwnershipFilter(filter)
  /** Le preferenze cambiate da chi ha il modello sotto mano (la sezione Aspetto passa dalle impostazioni dell'engine). */
  fun updatePreferences(transform: (StorePreferences) -> StorePreferences) = engine.updatePreferences(transform)
  fun setDefaultChannel(channel: Channel) = engine.updatePreferences { it.copy(defaultChannel = channel.name) }
  fun setStoreUpdateChannel(channel: Channel) = engine.updatePreferences { it.copy(storeUpdateChannel = channel.name) }
  fun unlockAccount() = engine.updatePreferences { it.copy(accountUnlocked = true) }
  fun announceAccountClosed() = engine.announceAccountClosed()
  fun setAutoCheckStoreUpdates(enabled: Boolean) = engine.updatePreferences { it.copy(autoCheckStoreUpdates = enabled) }
  fun setGlassPreference(value: Float) = engine.updatePreferences { it.copy(glassPreference = value) }
  fun setGlassMotionLight(enabled: Boolean) = engine.updatePreferences { it.copy(glassMotionLight = enabled) }
  fun openInstallSettings() = engine.openInstallSettings()
  fun openNotificationSettings() = engine.openNotificationSettings()
  fun openApp(packageName: String) {
    engine.openApp(packageName)
  }
  fun installApp(appId: String, channel: Channel?) = engine.installApp(appId, channel)
  fun enqueueRestoredApps(packages: Set<String>) = engine.enqueueRestoredApps(packages)
  fun updateOne(appId: String) = engine.updateOne(appId)
  fun installVersion(appId: String, version: VersionInfo) = engine.installVersion(appId, version)
  fun cancelPendingReinstall() = engine.cancelPendingReinstall()
  fun updateAll() {
    engine.updateAll()
  }
  /** Solo le app scelte con le caselle della scheda Aggiornamenti (lo Store compreso, col suo id). */
  fun updateSelected(appIds: Set<String>) {
    engine.updateSelected(appIds)
  }
  fun installStoreUpdate() = engine.installStoreUpdate()
  fun retryFailed() = engine.retryFailed()
  fun retryApp(appId: String): Boolean = engine.retryApp(appId)
  fun clearQueue() = engine.clearQueue()
  fun checkStoreUpdateNow() = engine.checkStoreUpdateNow()
  fun clearMessage() = engine.clearMessage()
}
