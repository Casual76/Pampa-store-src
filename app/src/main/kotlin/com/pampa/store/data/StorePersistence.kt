package com.pampa.store.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.host.AccountChangedBroadcaster
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Un file rovinato riparte da vuoto: altrimenti lo Store non si apre più e non risponde alle altre app.
internal val Context.storeDataStore by preferencesDataStore(
    name = "pampa_store",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Dati del download da riprendere se WorkManager riavvia il processo. */
@Serializable
internal data class PendingApkInstall(
    val appId: String,
    val name: String,
    val channel: Channel,
    val packageName: String,
    val url: String,
    val version: VersionInfo,
    val destinationPath: String = "",
)

/** Quello che si era chiesto di installare quando mancava il permesso di Android. [since] è quando si è andati a darlo. */
@Serializable
internal data class BlockedInstalls(val since: Long, val entries: List<BlockedInstall>)

@Serializable
internal data class BlockedInstall(
    val appId: String,
    val name: String,
    val channel: Channel,
    val targetVersion: String,
    val explicitVersion: VersionInfo? = null,
)

class StorePersistence(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val preferences: Flow<StorePreferences> = context.storeDataStore.data.map(::readPreferences)

    private fun readPreferences(values: Preferences): StorePreferences = StorePreferences(
        themeMode = values[Keys.themeMode] ?: AppThemeMode.SYSTEM.name,
        accentSource = values[Keys.accentSource] ?: AccentSource.PRESET.name,
        accentPreset = values[Keys.accentPreset] ?: AccentPresetId.NEBULA_76.storageName,
        defaultChannel = values[Keys.defaultChannel] ?: Channel.STABLE.name,
        storeUpdateChannel = values[Keys.storeUpdateChannel] ?: Channel.STABLE.name,
        autoCheckStoreUpdates = values[Keys.autoCheckStoreUpdates] ?: true,
        pureBlack = values[Keys.pureBlack] ?: false,
        hapticsEnabled = values[Keys.hapticsEnabled] ?: true,
        glassPreference = values[Keys.glassPreference]?.takeIf(Float::isFinite),
        glassMotionLight = values[Keys.glassMotionLight] ?: false,
        accountUnlocked = values[Keys.accountUnlocked] ?: false,
    )

    /** L'interruttore dell'account com'era nell'ultimo indice letto, da chiunque: lo Store aperto o il controllo di fondo. Mai letto: chiuso. */
    val accountOpen: Flow<Boolean> = context.storeDataStore.data.map { it[Keys.accountOpen] == true }.distinctUntilChanged()

    /** Lo Store offre l'account? È anche la risposta alle altre app, che invitano a entrare solo se è vero. */
    suspend fun accountOffered(): Boolean = offered(context.storeDataStore.data.first())

    private fun offered(values: Preferences) = accountOffered(
        open = values[Keys.accountOpen] == true,
        unlocked = values[Keys.accountUnlocked] == true,
    )

    /**
     * Le scritture che possono aprire o chiudere l'account. Se succede, le app già aperte lo sanno subito. L'avviso parte da qui e non
     * dallo schermo, perché il catalogo lo legge anche il controllo di fondo, a Store chiuso.
     */
    private suspend fun editAccountSwitch(change: (MutablePreferences) -> Unit) {
        var changed = false
        context.storeDataStore.edit { values ->
            val before = offered(values)
            change(values)
            changed = offered(values) != before
        }
        if (changed) runCatching { AccountChangedBroadcaster(context).send(listOf(AccountProtocol.What.STATE)) }
    }

    suspend fun updatePreferences(transform: (StorePreferences) -> StorePreferences) {
        editAccountSwitch { values ->
            val updated = transform(readPreferences(values))
            values[Keys.themeMode] = updated.themeMode
            values[Keys.accentSource] = updated.accentSource
            values[Keys.accentPreset] = updated.accentPreset
            values[Keys.defaultChannel] = updated.defaultChannel
            values[Keys.storeUpdateChannel] = updated.storeUpdateChannel
            values[Keys.autoCheckStoreUpdates] = updated.autoCheckStoreUpdates
            values[Keys.pureBlack] = updated.pureBlack
            values[Keys.hapticsEnabled] = updated.hapticsEnabled
            // Nessuna chiave è «di serie»: così chi non ha mai toccato il cursore segue il valore dell'engine
            // anche quando l'engine lo cambierà.
            val glass = updated.glassPreference?.takeIf(Float::isFinite)
            if (glass == null) values.remove(Keys.glassPreference) else values[Keys.glassPreference] = glass
            values[Keys.glassMotionLight] = updated.glassMotionLight
            values[Keys.accountUnlocked] = updated.accountUnlocked
        }
    }

    suspend fun readCachedCatalog(): CachedCatalog? {
        val values = context.storeDataStore.data.first()
        val encoded = values[Keys.catalogJson] ?: return null
        return runCatching { json.decodeFromString<CachedCatalog>(encoded).checkWatchPackages() }.getOrNull()
    }

    suspend fun writeCachedCatalog(catalog: CachedCatalog, accountOpen: Boolean) {
        editAccountSwitch { values ->
            values[Keys.catalogJson] = json.encodeToString(catalog)
            values[Keys.catalogSavedAt] = catalog.savedAt
            values[Keys.accountOpen] = accountOpen
        }
    }

    internal suspend fun readPendingApkInstalls(): List<PendingApkInstall> {
        val values = context.storeDataStore.data.first()
        val listEncoded = values[Keys.pendingApkInstalls]
        if (listEncoded != null) {
            return runCatching { json.decodeFromString<List<PendingApkInstall>>(listEncoded) }
                .getOrDefault(emptyList())
        }
        val legacy = values[Keys.pendingApkInstall]?.let { encoded ->
            runCatching { json.decodeFromString<PendingApkInstall>(encoded) }.getOrNull()
        }
        return listOfNotNull(legacy)
    }

    internal suspend fun writePendingApkInstalls(installs: List<PendingApkInstall>) {
        context.storeDataStore.edit { values ->
            values.remove(Keys.pendingApkInstall)
            if (installs.isEmpty()) values.remove(Keys.pendingApkInstalls)
            else values[Keys.pendingApkInstalls] = json.encodeToString(installs)
        }
    }

    internal suspend fun upsertPendingApkInstall(install: PendingApkInstall) {
        val current = readPendingApkInstalls().filterNot { it.appId == install.appId }
        writePendingApkInstalls(current + install)
    }

    internal suspend fun removePendingApkInstall(appId: String) {
        val current = readPendingApkInstalls()
        val filtered = current.filterNot { it.appId == appId }
        if (filtered.size != current.size) writePendingApkInstalls(filtered)
    }

    /**
     * Quali versioni sono già state annunciate, per app.
     *
     * Il controllo in background gira ogni sei ore e un aggiornamento non installato resta lì per
     * giorni: senza memoria di cosa è già stato detto, la stessa versione della stessa app
     * produrrebbe quattro notifiche al giorno.
     */
    suspend fun readAnnouncedVersions(): Map<String, String> {
        val encoded = context.storeDataStore.data.first()[Keys.announcedVersions] ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(encoded) }.getOrDefault(emptyMap())
    }

    suspend fun writeAnnouncedVersions(versions: Map<String, String>) {
        context.storeDataStore.edit { values ->
            values[Keys.announcedVersions] = json.encodeToString(versions)
        }
    }

    internal suspend fun writeBlockedInstalls(blocked: BlockedInstalls?) {
        context.storeDataStore.edit { values ->
            if (blocked == null) values.remove(Keys.blockedInstalls) else values[Keys.blockedInstalls] = json.encodeToString(blocked)
        }
    }

    /** Legge e dimentica insieme: due rientri vicini non fanno partire la stessa richiesta due volte. */
    internal suspend fun takeBlockedInstalls(): BlockedInstalls? {
        if (context.storeDataStore.data.first()[Keys.blockedInstalls] == null) return null
        var taken: String? = null
        context.storeDataStore.edit { taken = it.remove(Keys.blockedInstalls) }
        return taken?.let { runCatching { json.decodeFromString<BlockedInstalls>(it) }.getOrNull() }
    }

    private object Keys {
        val blockedInstalls = stringPreferencesKey("blocked_installs")
        val themeMode = stringPreferencesKey("theme_mode")
        val accentSource = stringPreferencesKey("accent_source")
        val accentPreset = stringPreferencesKey("accent_preset")
        val defaultChannel = stringPreferencesKey("default_channel")
        val storeUpdateChannel = stringPreferencesKey("store_update_channel")
        val autoCheckStoreUpdates = booleanPreferencesKey("auto_check_store_updates")
        val pureBlack = booleanPreferencesKey("pure_black")
        val hapticsEnabled = booleanPreferencesKey("haptics_enabled")
        val accountOpen = booleanPreferencesKey("account_open")
        val accountUnlocked = booleanPreferencesKey("account_unlocked")
        val glassPreference = floatPreferencesKey("glass_preference")
        val glassMotionLight = booleanPreferencesKey("glass_motion_light")
        val catalogJson = stringPreferencesKey("catalog_json")
        val catalogSavedAt = longPreferencesKey("catalog_saved_at")
        val announcedVersions = stringPreferencesKey("announced_versions")
        val pendingApkInstall = stringPreferencesKey("pending_apk_install")
        val pendingApkInstalls = stringPreferencesKey("pending_apk_installs")
    }
}

inline fun <reified T : Enum<T>> enumOrDefault(value: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == value } ?: fallback
