package com.pampa.store.data

import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.wear.protocol.StoreIndexEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacyWindowsFieldIsIgnored() {
        val version = json.decodeFromString<VersionInfo>(
            """{"version":"1.2.3","releaseTag":"stable-v1.2.3","apkAsset":"app.apk","exeAsset":"old.exe"}""",
        )
        assertEquals("app.apk", version.apkAsset)
        assertFalse(json.encodeToString(version).contains("exeAsset"))
    }

    @Test
    fun androidOnlyManifestParsesWithoutLegacyFields() {
        val version = json.decodeFromString<VersionInfo>(
            """{"version":"2.0.0","releaseTag":"stable-v2.0.0","apkAsset":"pampa.apk","sizeBytes":42}""",
        )
        assertEquals("2.0.0", version.version)
        assertEquals("pampa.apk", version.apkAsset)
        assertEquals(42L, version.sizeBytes)
    }

    @Test
    fun storeReleaseRepositoryBuildsThePublicDistributionAssetUrl() {
        val channels = json.decodeFromString<StoreReleaseChannels>(
            """{
                "repository":{"repoOwner":"Casual76","repoName":"Pampa-store"},
                "stable":{"version":"1.5.0","releaseTag":"stable-pampa-store-v1.5.0","apkAsset":"pampa-store-1.5.0.apk"}
            }""",
        )
        val stable = requireNotNull(channels.stable)

        assertEquals("Pampa-store", channels.repository.repoName)
        assertEquals(
            "https://github.com/Casual76/Pampa-store/releases/download/" +
                "stable-pampa-store-v1.5.0/pampa-store-1.5.0.apk",
            channels.repository.releaseAssetUrl(stable),
        )
    }

    @Test
    fun historicalStoreReleaseManifestFallsBackToThePublicDistributionRepository() {
        val channels = json.decodeFromString<StoreReleaseChannels>(
            """{"stable":{"version":"1.4.0"}}""",
        )

        assertEquals(STORE_RELEASE_OWNER, channels.repository.repoOwner)
        assertEquals(STORE_RELEASE_REPOSITORY, channels.repository.repoName)
    }

    @Test
    fun indexedAppKeepsTheDistributionRepositoryDeclaredByItsManifest() {
        val decoded = fixtureApp("voice", "com.example.voice").copy(
            repository = RepositoryRef("PampaDistribution", "android-downloads"),
        )
        val indexed = decoded.withIndexIdentity(
            StoreIndexEntry("keyvoice", "Casual76", "KeyVoice"),
        )

        assertEquals("keyvoice", indexed.id)
        assertEquals("PampaDistribution", indexed.repository.repoOwner)
        assertEquals("android-downloads", indexed.repository.repoName)
        assertEquals(
            "https://github.com/PampaDistribution/android-downloads/releases/download/" +
                "stable-voice-v1.0/voice.apk",
            indexed.repository.releaseAssetUrl(requireNotNull(indexed.stable)),
        )
    }

    @Test
    fun indexedAppFallsBackToItsSourceRepositoryForHistoricalManifests() {
        val indexed = fixtureApp("voice", "com.example.voice").withIndexIdentity(
            StoreIndexEntry("keyvoice", "Casual76", "KeyVoice"),
        )

        assertEquals("Casual76", indexed.repository.repoOwner)
        assertEquals("KeyVoice", indexed.repository.repoName)
    }

    @Test
    fun cachedCatalogRoundTrips() {
        val catalog = CachedCatalog(
            apps = listOf(fixtureApp("one", installedPackage = "com.example.one")),
            savedAt = 42L,
        )
        assertEquals(catalog, json.decodeFromString<CachedCatalog>(json.encodeToString(catalog)))
    }

    @Test
    fun uiStateFiltersInstalledAndSearch() {
        val installed = StoreApp(fixtureApp("voice", "com.example.voice"), installedVersion = "1.0")
        val available = StoreApp(fixtureApp("gallery", "com.example.gallery"))
        val state = StoreUiState(
            apps = listOf(installed, available),
            ownershipFilter = OwnershipFilter.INSTALLED,
            searchQuery = "voice",
        )
        assertEquals(listOf("voice"), state.visibleApps.map { it.entry.id })
        assertTrue(state.installedCount == 1)
    }

    @Test
    fun uiStateCountsAndFiltersUpdatesAndCategories() {
        val installed = StoreApp(
            fixtureApp("voice", "com.example.voice").copy(category = "Utility", beta = VersionInfo("1.1-beta")),
            installedVersion = "1.0",
            hasUpdate = true,
        )
        val current = StoreApp(
            fixtureApp("school", "com.example.school").copy(category = "Education"),
            installedVersion = "1.0",
        )
        val available = StoreApp(fixtureApp("gallery", "com.example.gallery").copy(category = "Utility"))
        val state = StoreUiState(apps = listOf(installed, current, available), isLoading = false)

        assertEquals(2, state.installedCount)
        assertEquals(1, state.updateCount)
        assertEquals(1, state.betaCount)
        assertEquals(listOf("Education", "Utility"), state.categories)
        assertEquals(
            listOf("voice"),
            state.copy(ownershipFilter = OwnershipFilter.UPDATABLE).visibleApps.map { it.entry.id },
        )
        assertEquals(
            listOf("voice", "gallery"),
            state.copy(selectedCategory = "Utility").visibleApps.map { it.entry.id },
        )
    }

    @Test
    fun pesoDellaSelezioneComprendeStoreECanaleGiustoESaltaIlTotaleSeIncompleto() {
        val entry = fixtureApp("voice", "com.example.voice").copy(
            stable = VersionInfo("1.0", sizeBytes = 1_000_000),
            beta = VersionInfo("1.1-beta", sizeBytes = 2_000_000),
        )
        val beta = StoreApp(entry, installedChannel = Channel.BETA, hasUpdate = true)
        val store = StoreUpdate(RepositoryRef(), VersionInfo("2.0", sizeBytes = 3_000_000))
        val state = StoreUiState(apps = listOf(beta), storeUpdate = store)
        assertEquals(5_000_000L, state.updateDownloadBytes())
        assertEquals(2_000_000L, state.updateDownloadBytes(setOf(entry.id)))
        assertEquals(3_000_000L, state.updateDownloadBytes(setOf(STORE_APP_ID)))
        val unknown = state.copy(storeUpdate = store.copy(version = VersionInfo("2.0")))
        assertEquals(null, unknown.updateDownloadBytes())
        assertEquals(2_000_000L, unknown.updateDownloadBytes(setOf(entry.id)))
    }

    @Test
    fun channelsPreferencesAndInstallStatesHaveSafeFallbacks() {
        val stable = VersionInfo(version = "1.0", apkAsset = "stable.apk")
        val beta = VersionInfo(version = "1.1-beta", apkAsset = "beta.apk")
        val app = fixtureApp("voice", "com.example.voice").copy(stable = stable, beta = beta)

        assertEquals(stable, app.versionFor(Channel.STABLE))
        assertEquals(beta, app.versionFor(Channel.BETA))
        assertEquals(stable, app.copy(beta = null).versionFor(Channel.BETA))
        assertEquals(AppThemeMode.SYSTEM, enumOrDefault("REMOVED_MODE", AppThemeMode.SYSTEM))
        assertEquals(AccentPresetId.NEBULA_76.storageName, StorePreferences().accentPreset)
        val downloading = DownloadState.Downloading(0.5f, 5, 10)
        val failure = InstallEvent.Failure("permission", "missing")
        assertEquals(0.5f, downloading.progress)
        assertEquals("permission", failure.code)
    }

    private fun fixtureApp(id: String, installedPackage: String) = AppEntry(
        id = id,
        name = id.replaceFirstChar(Char::uppercase),
        description = "Test app",
        packageName = installedPackage,
        stable = VersionInfo(version = "1.0", releaseTag = "stable-$id-v1.0", apkAsset = "$id.apk"),
    )
}
