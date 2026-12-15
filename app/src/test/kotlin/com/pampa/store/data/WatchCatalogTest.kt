package com.pampa.store.data

import com.pampa.store.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PUBLIC_SIGNER = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
private const val PC = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"
private const val VM = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"

internal fun watchFixture(
    pkg: String = if (BuildConfig.DEBUG) "dev.pampa.fluidify.e4" else "dev.pampa.fluidify",
    signer: String = if (BuildConfig.DEBUG) PC else PUBLIC_SIGNER,
): AppEntry {
    val release = WearRelease(
        version = "2.1-polso", versionCode = 4_000_000_001, minSdk = 33, targetSdk = 36,
        abis = listOf("arm64-v8a"), releaseTag = "stable-v2.1", apkAsset = "app-wear.apk",
        sizeBytes = 1, sha256 = "ab".repeat(32), changelog = "Novità", releaseDate = "2026-12-10",
    )
    return AppEntry(
        id = pkg.removeSuffix(".e4").removeSuffix(".debug").substringAfterLast('.'), name = "Musica", packageName = pkg, stable = VersionInfo("2.0"),
        wear = WearInfo(pkg, listOf(signer), stable = release),
    )
}

class WatchCatalogTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val app = watchFixture()
    private val info = requireNotNull(app.wear)
    private val release = requireNotNull(info.stable)

    @Test
    fun vecchiManifestENuoviAncheInCache() {
        assertNull(json.decodeFromString<AppEntry>("""{"id":"storica"}""").wear)
        assertNull(json.decodeFromString<StoreIndexManifest>("{}").storeReleases.wear)
        val store = StoreReleaseChannels(
            wear = watchFixture(BuildConfig.APPLICATION_ID, if (BuildConfig.DEBUG) VM else PUBLIC_SIGNER).wear,
        )
        val cache = CachedCatalog(listOf(app), store)
        val decoded = json.decodeFromString<CachedCatalog>(json.encodeToString(cache))
        assertEquals(cache, decoded)
        assertEquals(WatchReleaseResult.Valid(release), decoded.storeReleases.watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.NotPublished, app.copy(wear = null).watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.NotPublished, app.copy(wear = info.copy(stable = null)).watchRelease(Channel.BETA))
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
        assertTrue(result.storeReleases.watchRelease(Channel.STABLE) is WatchReleaseResult.Invalid)
        assertTrue(result.apps.first().watchRelease(Channel.STABLE) is WatchReleaseResult.Invalid)
        assertNull(result.apps.last().wear)
        for (broken in listOf("true", "[]", "42", """{"signers":{}}""", """{"history":false}""")) {
            val cache = json.decodeFromString<CachedCatalog>("""{"apps":[{"id":"a","wear":$broken},{"id":"b"}]}""")
            assertEquals(2, cache.apps.size)
            assertTrue(cache.apps.first().watchRelease(Channel.STABLE) is WatchReleaseResult.Invalid)
        }
    }

    @Test
    fun tipiSbagliatiNelSingoloCanaleSiIsolanoAncheNelManifestStorico() {
        val raw = json.encodeToString(app)
        for (invalid in listOf("true", "1.5", "[]", "{}", "null", "\"4000000001\"", "9223372036854775808")) {
            val parsed = json.decodeFromString<AppEntry>(raw.replace("4000000001", invalid))
            assertEquals("2.0", parsed.stable?.version)
            assertTrue(parsed.watchRelease(Channel.STABLE) is WatchReleaseResult.Invalid)
        }
        val both = json.encodeToString(app.copy(wear = info.copy(beta = release.copy(versionCode = 4521))))
        val parsed = json.decodeFromString<AppEntry>(both.replace("4521", "{}"))
        assertEquals(WatchReleaseResult.Valid(release), parsed.watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.Valid(release), parsed.watchRelease(Channel.BETA))
    }

    @Test
    fun codiceMassimoIndipendenteDalNomeENessunaRetroversione() {
        val beta = release.copy(version = "0.1", versionCode = release.versionCode + 1)
        val both = app.copy(wear = info.copy(beta = beta))
        assertEquals(WatchReleaseResult.Valid(release), both.watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.Valid(beta), both.watchRelease(Channel.BETA))
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = beta.copy(versionCode = 1))).watchRelease(Channel.BETA))
        assertEquals(WatchReleaseResult.NotPublished,
            app.copy(wear = info.copy(stable = null, beta = beta)).watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.Valid(release), app.watchRelease(Channel.BETA))
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = beta.copy(sizeBytes = 0))).watchRelease(Channel.STABLE))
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
                assertEquals(WatchReleaseResult.Invalid(WatchProblem.CONFLICT), app.copy(wear = bad).watchRelease(channel))
            }
        }
        assertEquals(WatchReleaseResult.Valid(release),
            app.copy(wear = info.copy(beta = release.copy(sha256 = release.sha256.uppercase()))).watchRelease(Channel.BETA))
    }

    @Test
    fun tuttiICampiCriticiSonoObbligatoriEIlMotivoIdentificaIlCampo() {
        fun expect(problem: WatchProblem, bad: WearRelease) {
            assertEquals(WatchReleaseResult.Invalid(problem), app.copy(wear = info.copy(stable = bad)).watchRelease(Channel.STABLE))
        }
        expect(WatchProblem.VERSION, release.copy(version = " "))
        expect(WatchProblem.VERSION_CODE, release.copy(versionCode = 0))
        expect(WatchProblem.MIN_SDK, release.copy(minSdk = 32))
        expect(WatchProblem.TARGET_SDK, release.copy(targetSdk = 34))
        for (size in listOf(0L, -1L, 104857601L, Long.MAX_VALUE)) expect(WatchProblem.SIZE, release.copy(sizeBytes = size))
        val max = release.copy(sizeBytes = 104857600L, abis = emptyList())
        assertEquals(WatchReleaseResult.Valid(max), app.copy(wear = info.copy(stable = max)).watchRelease(Channel.STABLE))
        for (sha in listOf("", "g".repeat(64), "a".repeat(63), "a".repeat(65), " ${release.sha256}")) {
            expect(WatchProblem.SHA256, release.copy(sha256 = sha))
        }
        for (path in listOf("", "..", ".", "../x", "a/b", "%2F", "a\\b", "a?b", "a#b", "a b", "https://x")) {
            expect(WatchProblem.TAG, release.copy(releaseTag = path))
            expect(WatchProblem.ASSET, release.copy(apkAsset = "$path.apk"))
        }
        expect(WatchProblem.ASSET, release.copy(apkAsset = "a.zip"))
        assertEquals(WatchReleaseResult.Invalid(WatchProblem.PACKAGE),
            app.copy(packageName = "dev.pampa.pampai").watchRelease(Channel.STABLE))
        assertEquals(WatchReleaseResult.Invalid(WatchProblem.SIGNERS),
            app.copy(wear = info.copy(signers = listOf(VM))).watchRelease(Channel.STABLE))
    }

    @Test
    fun elencoChiusoPerPacchettoVarianteEFirmatari() {
        val published = WatchTrust.published
        val current = WatchTrust.current
        for (pkg in listOf("com.pampa.store", "dev.antigravity.classevivaexpressive", "dev.pampa.fluidify",
            "dev.pampa.fluidweather", "dev.pampa.pampai")) {
            assertEquals(pkg, published.catalogPackageName(pkg))
            assertTrue(published.matches(pkg, listOf(PUBLIC_SIGNER.uppercase())))
            assertFalse(published.matches(pkg, listOf(PUBLIC_SIGNER, VM)))
            assertFalse(published.matches(pkg, emptyList()))
            assertFalse(published.matches(pkg, listOf(PC)))
            if (BuildConfig.DEBUG) assertFalse(current.matches(pkg, listOf(PUBLIC_SIGNER)))
            for (suffix in listOf(".debug", ".e4", ".dev")) {
                assertNull(published.catalogPackageName(pkg + suffix))
                assertFalse(published.matches(pkg + suffix, listOf(PUBLIC_SIGNER)))
                if (BuildConfig.DEBUG) assertEquals(pkg, current.catalogPackageName(pkg + suffix))
                assertFalse(current.matches(pkg + suffix, listOf(PUBLIC_SIGNER)))
            }
            assertNull(current.catalogPackageName("$pkg.debug.dev"))
            assertNull(current.catalogPackageName("$pkg.other"))
        }
        assertFalse(published.matches("dev.pampa.altra", listOf(PUBLIC_SIGNER)))
        assertEquals(BuildConfig.DEBUG, current.matches("dev.pampa.fluidify.e4", listOf(PC)))
        assertFalse(current.matches("dev.pampa.fluidify.dev", listOf(PC)))
        assertFalse(current.matches("dev.pampa.fluidify.e4", listOf(VM)))
        assertEquals(BuildConfig.DEBUG, current.matches("dev.pampa.fluidweather.debug", listOf(VM)))
        assertEquals(BuildConfig.DEBUG, current.matches("com.pampa.store.debug", listOf(VM)))
        assertFalse(current.matches("dev.pampa.pampai.debug", listOf(VM)))
        assertFalse(current.matches("dev.antigravity.classevivaexpressive.debug", listOf(PC)))
    }
}
