package com.pampa.store.account

import com.pampa.store.data.AccentPresetId
import com.pampa.store.data.AccentSource
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.enumOrDefault
import dev.antigravity.fluidengine.account.host.AppearanceStore
import dev.antigravity.fluidengine.account.host.sync.AppearanceSync
import dev.antigravity.fluidengine.account.host.sync.StoreSyncResult
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val Mode = "appearance.mode"
private const val Accent = "appearance.accent"
private const val Glass = "appearance.glass"
internal val sharedAccentColor = Regex("#[0-9a-fA-F]{6}")

private fun AccentPresetId.wireColor(): String = String.format(Locale.US, "#%06x", lightSeed and 0xffffffL)

internal fun StorePreferences.sharedAppearance(): Map<String, String> {
    val preset = AccentPresetId.entries.firstOrNull { it.storageName == accentPreset }
    return mapOf(
        Mode to enumOrDefault(themeMode, AppThemeMode.SYSTEM).name.lowercase(Locale.ROOT),
        Accent to when {
            accentSource == AccentSource.DYNAMIC.name -> "system"
            sharedAccentColor.matches(accentPreset) -> accentPreset.lowercase(Locale.ROOT)
            preset == null || preset == AccentPresetId.NEBULA_76 -> "app"
            else -> preset.wireColor()
        },
        Glass to String.format(Locale.US, "%.2f", FluidGlassPreference.clarityOf(glassPreference ?: FluidGlassPreference.Default)),
    )
}

internal fun StorePreferences.applySharedAppearance(global: Map<String, String>): StorePreferences {
    val mode = AppThemeMode.entries.firstOrNull { it.name.equals(global[Mode], ignoreCase = true) }
    val accent = global[Accent]
    val preset = when {
        accent == "app" -> AccentPresetId.NEBULA_76.storageName
        accent != null && sharedAccentColor.matches(accent) ->
            AccentPresetId.entries.firstOrNull { it.wireColor().equals(accent, ignoreCase = true) }?.storageName
                ?: accent.lowercase(Locale.ROOT)
        else -> accentPreset
    }
    val source = when {
        accent == "system" -> AccentSource.DYNAMIC.name
        accent == "app" || accent?.matches(sharedAccentColor) == true -> AccentSource.PRESET.name
        else -> accentSource
    }
    val glass = global[Glass]?.toFloatOrNull()?.takeIf { it in 0f..1f }?.let(FluidGlassPreference::fromClarity)
    return copy(
        themeMode = mode?.name ?: themeMode,
        accentSource = source,
        accentPreset = preset,
        glassPreference = if (glass == FluidGlassPreference.Default && glassPreference == null) null else glass ?: glassPreference,
    )
}

internal class StoreAppearanceBridge(
    private val persistence: StorePersistence,
    private val store: AppearanceStore,
    private val sync: AppearanceSync,
) {
    private val changes = Mutex()
    private val remote = Mutex()
    private var initialized = false

    suspend fun initialize() = changes.withLock {
        if (initialized) return@withLock
        val stored = store.snapshot().global
        val preferences = persistence.preferences.first()
        if (stored.isEmpty()) {
            val defaults = StorePreferences().sharedAppearance()
            store.setGlobal(preferences.sharedAppearance().filter { (key, value) -> defaults[key] != value })
        } else {
            persistence.updatePreferences { it.applySharedAppearance(stored) }
        }
        initialized = true
    }

    /** Aggiorna solo le righe toccate, così un cursore non riscrive il tema arrivato da un altro dispositivo. */
    suspend fun update(transform: (StorePreferences) -> StorePreferences): Boolean {
        initialize()
        return changes.withLock {
            var changed = false
            persistence.updatePreferences { current ->
                val next = transform(current)
                val before = current.sharedAppearance()
                val edits = next.sharedAppearance().filter { (key, value) -> before[key] != value }
                if (edits.isNotEmpty()) {
                    store.setGlobal(edits)
                    changed = true
                }
                next
            }
            changed
        }
    }

    suspend fun synchronize(): StoreSyncResult = remote.withLock {
        initialize()
        val result = sync.sync()
        // Il pull può essere riuscito anche se l'invio successivo è caduto.
        changes.withLock {
            val global = store.snapshot().global
            if (global.isNotEmpty()) persistence.updatePreferences { it.applySharedAppearance(global) }
        }
        result
    }
}
