package com.pampa.store.data

import com.pampa.store.wear.protocol.RepositoryRef
import com.pampa.store.wear.protocol.StoreIndexEntry
import com.pampa.store.wear.protocol.WatchProblem
import com.pampa.store.wear.protocol.WatchReleaseResult
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WatchVerdict
import com.pampa.store.wear.protocol.WatchVersions
import com.pampa.store.wear.protocol.WearInfo
import com.pampa.store.wear.protocol.WearRelease
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal const val PUBLIC_SIGNER = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"

internal fun watchFixture(
    pkg: String = "dev.pampa.fluidify",
    signer: String = PUBLIC_SIGNER,
): AppEntry {
    val release = WearRelease(
        version = "2.1-polso", versionCode = 4_000_000_001, minSdk = 33, targetSdk = 36,
        abis = listOf("arm64-v8a"), releaseTag = "stable-v2.1", apkAsset = "app-wear.apk",
        sizeBytes = 1, sha256 = "ab".repeat(32), changelog = "Novità", releaseDate = "2026-12-10",
    )
    return AppEntry(
        id = pkg.substringAfterLast('.'), name = "Musica", packageName = pkg, stable = VersionInfo("2.0"),
        repository = RepositoryRef("Casual76", "Fluidify"),
        wear = WearInfo(pkg, listOf(signer), stable = release),
    )
}

class WatchCatalogTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val published = WatchTrust.published
    private val app = watchFixture()
    private val info = requireNotNull(app.wear)
    private val release = requireNotNull(info.stable)

    @Test
    fun vecchiManifestENuoviAncheInCache() {
        assertNull(json.decodeFromString<AppEntry>("""{"id":"storica"}""").wear)
        assertNull(json.decodeFromString<StoreIndexManifest>("{}").storeReleases.wear)
        val store = StoreReleaseChannels(
            wear = watchFixture("com.pampa.store").wear,
        )
        val cache = CachedCatalog(listOf(app), store)
        val decoded = json.decodeFromString<CachedCatalog>(json.encodeToString(cache))
        assertEquals(cache, decoded)
        assertEquals(WatchReleaseResult.Valid(release), decoded.storeReleases.watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.NotPublished, app.copy(wear = null).watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.NotPublished, app.copy(wear = info.copy(stable = null)).watchRelease(Channel.BETA, published))
    }

    @Test
    fun sezioneRottaNonScartaIndiceTelefonoAltreAppOCache() = runBlocking {
        val root = """{"apps":[{"id":"uno","repoOwner":"a","repoName":"uno"},
            {"id":"due","repoOwner":"a","repoName":"due"}],
            "storeReleases":{"stable":{"version":"1"},"wear":[]}}"""
        val http = HttpClient(MockEngine { request ->
            when {
                "/a/uno/" in request.url.toString() -> respond("""{"app":{"id":"a","stable":{"version":"2"},"wear":{"stable":{"versionCode":{}}}}}""")
                "/a/due/" in request.url.toString() -> respond("""{"app":{"id":"b","stable":{"version":"3"}}}""")
                else -> respond(root)
            }
        })
        val result = CatalogClient(httpClient = http).use { it.fetchCatalog() }
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(listOf("2", "3"), result.apps.map { it.stable?.version })
        assertEquals("1", result.storeReleases.stable?.version)
        assertTrue(result.storeReleases.watchRelease(Channel.STABLE, published) is WatchReleaseResult.Invalid)
        assertTrue(result.apps.first().watchRelease(Channel.STABLE, published) is WatchReleaseResult.Invalid)
        assertNull(result.apps.last().wear)
        for (broken in listOf("true", "[]", "42", """{"signers":{}}""", """{"history":false}""")) {
            val cache = json.decodeFromString<CachedCatalog>("""{"apps":[{"id":"a","wear":$broken},{"id":"b"}]}""")
            assertEquals(2, cache.apps.size)
            assertTrue(cache.apps.first().watchRelease(Channel.STABLE, published) is WatchReleaseResult.Invalid)
        }
    }

    @Test
    fun tipiSbagliatiNelSingoloCanaleSiIsolanoAncheNelManifestStorico() {
        val raw = json.encodeToString(app)
        for (invalid in listOf("true", "1.5", "[]", "{}", "null", "\"4000000001\"", "9223372036854775808")) {
            val parsed = json.decodeFromString<AppEntry>(raw.replace("4000000001", invalid))
            assertEquals("2.0", parsed.stable?.version)
            assertTrue(parsed.watchRelease(Channel.STABLE, published) is WatchReleaseResult.Invalid)
        }
        val both = json.encodeToString(app.copy(wear = info.copy(beta = release.copy(versionCode = 4521))))
        val parsed = json.decodeFromString<AppEntry>(both.replace("4521", "{}"))
        assertEquals(WatchReleaseResult.Valid(release), parsed.watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.Valid(release), parsed.watchRelease(Channel.BETA, published))
    }

    @Test
    fun codiceMassimoIndipendenteDalNomeENessunaRetroversione() {
        val beta = release.copy(version = "0.1", versionCode = release.versionCode + 1)
        val both = app.copy(wear = info.copy(beta = beta))
        assertEquals(WatchReleaseResult.Valid(release), both.watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.Valid(beta), both.watchRelease(Channel.BETA, published))
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = beta.copy(versionCode = 1))).watchRelease(Channel.BETA, published))
        assertEquals(WatchReleaseResult.NotPublished,
            app.copy(wear = info.copy(stable = null, beta = beta)).watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.Valid(release), app.watchRelease(Channel.BETA, published))
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = beta.copy(sizeBytes = 0))).watchRelease(Channel.STABLE, published))
        assertEquals(WatchVerdict.UNKNOWN, WatchVersions.verdict(null, release))
        assertEquals(WatchVerdict.UNKNOWN, WatchVersions.verdict(0, release))
        assertEquals(WatchVerdict.UNKNOWN, WatchVersions.verdict(1, null))
        assertEquals(WatchVerdict.UPDATE_AVAILABLE, WatchVersions.verdict(1, release))
        assertEquals(WatchVerdict.UP_TO_DATE, WatchVersions.verdict(release.versionCode, release))
        assertEquals(WatchVerdict.WATCH_AHEAD, WatchVersions.verdict(beta.versionCode, release))
    }

    @Test
    fun digestDiversiPerLoStessoCodiceSonoUnErroreAncheNelloStorico() {
        val other = release.copy(sha256 = "f".repeat(64))
        for (bad in listOf(info.copy(beta = other), info.copy(history = listOf(other)))) {
            for (channel in Channel.entries) {
                assertEquals(WatchReleaseResult.Invalid(WatchProblem.CONFLICT), app.copy(wear = bad).watchRelease(channel, published))
            }
        }
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = release.copy(sha256 = release.sha256.uppercase()))).watchRelease(Channel.BETA, published))
    }

    @Test
    fun tuttiICampiCriticiSonoObbligatoriEIlMotivoIdentificaIlCampo() {
        fun expect(problem: WatchProblem, bad: WearRelease) {
            assertEquals(WatchReleaseResult.Invalid(problem), app.copy(wear = info.copy(stable = bad)).watchRelease(Channel.STABLE, published))
        }
        expect(WatchProblem.VERSION, release.copy(version = " "))
        expect(WatchProblem.VERSION_CODE, release.copy(versionCode = 0))
        expect(WatchProblem.MIN_SDK, release.copy(minSdk = 32))
        expect(WatchProblem.TARGET_SDK, release.copy(targetSdk = 34))
        for (size in listOf(0L, -1L, 104857601L, Long.MAX_VALUE)) expect(WatchProblem.SIZE, release.copy(sizeBytes = size))
        val max = release.copy(sizeBytes = 104857600L, abis = emptyList())
        assertEquals(WatchReleaseResult.Valid(max), app.copy(wear = info.copy(stable = max)).watchRelease(Channel.STABLE, published))
        for (sha in listOf("", "g".repeat(64), "a".repeat(63), "a".repeat(65), " ${release.sha256}")) {
            expect(WatchProblem.SHA256, release.copy(sha256 = sha))
        }
        for (path in listOf("", "..", ".", "../x", "a/b", "%2F", "a\\b", "a?b", "a#b", "a b", "https://x")) {
            expect(WatchProblem.TAG, release.copy(releaseTag = path))
            expect(WatchProblem.ASSET, release.copy(apkAsset = "$path.apk"))
        }
        expect(WatchProblem.ASSET, release.copy(apkAsset = "a.zip"))
        assertEquals(WatchReleaseResult.Invalid(WatchProblem.PACKAGE),
            app.copy(packageName = "dev.pampa.pampai").watchRelease(Channel.STABLE, published))
        assertEquals(WatchReleaseResult.Invalid(WatchProblem.SIGNERS),
            app.copy(wear = info.copy(signers = listOf("a".repeat(64)))).watchRelease(Channel.STABLE, published))
    }

    @Test
    fun fiduciaEsplicitaPerAppStoreEAnteprimaQa() {
        val store = StoreReleaseChannels(wear = watchFixture("com.pampa.store").wear)
        val local = WatchTrust.testing(setOf(".test"), emptyMap())
        for (trust in listOf(WatchTrust.preview, local)) {
            assertEquals(WatchReleaseResult.DisplayOnly(release), app.watchRelease(Channel.STABLE, trust))
            assertEquals(WatchReleaseResult.DisplayOnly(release), store.watchRelease(Channel.STABLE, trust))
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.SIGNERS),
                app.copy(wear = info.copy(signers = emptyList())).watchRelease(Channel.STABLE, trust))
        }
    }

    @Test
    fun isolaOgniElementoDelloStoricoESalvaIConflittiValidi() {
        val other = release.copy(sha256 = "f".repeat(64))
        fun read(broken: String, valid: WearRelease): AppEntry {
            val raw = json.encodeToString(app.copy(wear = info.copy(history = listOf(valid))))
            return json.decodeFromString<AppEntry>(raw.replace("\"history\":[", "\"history\":[$broken,"))
        }
        val invalid = listOf("null", "false", "[]", """{"versionCode":12345.0}""",
            json.encodeToString(other).replace("\"minSdk\":33", "\"minSdk\":\"33\""))
        for (broken in invalid) {
            for (channel in Channel.entries) {
                assertEquals(WatchReleaseResult.Valid(release), read(broken, release).watchRelease(channel, published))
                assertEquals(WatchReleaseResult.Invalid(WatchProblem.CONFLICT),
                    read(broken, other).watchRelease(channel, published))
            }
        }
    }

    @Test
    fun unaReleaseStoricaCheOggiNonSarebbeAmmessaContaComunqueNeiConflitti() {
        val sha = "f".repeat(64)
        for (old in listOf(release.copy(sha256 = sha, targetSdk = 34), release.copy(sha256 = sha, abis = listOf("armeabi-v7a")),
            release.copy(sha256 = sha, apkAsset = "a.zip"))) {
            for (channel in Channel.entries) {
                assertEquals(WatchReleaseResult.Invalid(WatchProblem.CONFLICT),
                    app.copy(wear = info.copy(history = listOf(old))).watchRelease(channel, published))
            }
        }
    }

    @Test
    fun soloAbiNoteConAlmenoUnaA64Bit() {
        for (abis in listOf(listOf("armeabi-v7a"), listOf("foo", "arm64-v8a"), listOf("x86"))) {
            val entry = app.copy(wear = info.copy(stable = release.copy(abis = abis)))
            assertEquals(WatchReleaseResult.Invalid(WatchProblem.ABI), entry.watchRelease(Channel.STABLE, published))
        }
        for (abis in listOf(emptyList(), listOf("arm64-v8a", "armeabi-v7a"), listOf("x86_64", "x86"))) {
            val good = release.copy(abis = abis)
            assertEquals(WatchReleaseResult.Valid(good),
                app.copy(wear = info.copy(stable = good)).watchRelease(Channel.STABLE, published))
        }
    }

    @Test
    fun rifiutaUnRepositoryEstraneoAncheConFirmaGiusta() {
        val other = RepositoryRef("Casual76", "PampAI")
        val invalid = WatchReleaseResult.Invalid(WatchProblem.REPOSITORY)
        assertEquals(invalid, app.copy(repository = other).watchRelease(Channel.STABLE, published))
        val store = StoreReleaseChannels(repository = other, wear = watchFixture("com.pampa.store").wear)
        assertEquals(invalid, store.watchRelease(Channel.STABLE, published))
        val index = StoreIndexEntry(id = app.id, repoOwner = "Casual76", repoName = "Fluidify")
        val overridden = app.copy(repository = other).withIndexIdentity(index)
        assertEquals(invalid, overridden.watchRelease(Channel.STABLE, published))
        val fromIndex = app.copy(repository = RepositoryRef()).withIndexIdentity(index)
        assertEquals(WatchReleaseResult.Valid(release), fromIndex.watchRelease(Channel.STABLE, published))
    }

    @Test
    fun dueVociPerLoStessoPacchettoInvalidanoEntrambeLeSezioniWear() = runBlocking {
        val raw = json.encodeToString(StoreManifest(listOf(app, app.copy(id = "clone"))))
        val http = HttpClient(MockEngine { respond(raw) })
        val result = CatalogClient(httpClient = http).use { it.fetchCatalog() }
        assertEquals(2, result.apps.size)
        val invalid = WatchReleaseResult.Invalid(WatchProblem.DUPLICATE)
        assertTrue(result.apps.all { it.watchRelease(Channel.STABLE, published) == invalid })
        val cache = CachedCatalog(result.apps)
        val restored = json.decodeFromString<CachedCatalog>(json.encodeToString(cache)).checkWatchPackages()
        assertTrue(restored.apps.all { it.watchRelease(Channel.STABLE, published) == invalid })
        val store = watchFixture("com.pampa.store").copy(repository = RepositoryRef("Casual76", "Pampa-store"))
        val duplicateStore = CachedCatalog(listOf(store), StoreReleaseChannels(wear = store.wear)).checkWatchPackages()
        assertEquals(invalid, duplicateStore.apps.single().watchRelease(Channel.STABLE, published))
        assertEquals(invalid, duplicateStore.storeReleases.watchRelease(Channel.STABLE, published))
    }
}
