package com.pampa.store.wear

import com.pampa.store.wear.protocol.*
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SIGNER = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
private const val FLUIDIFY = "dev.pampa.fluidify"
private const val METEO = "dev.pampa.fluidweather"
private const val INDEX = "/Casual76/Pampa-store/main/manifest.json"

/** La fonte della release, con le pagine servite da qui. */
class PublishedSourceTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val server = MockWebServer()
    private val urls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val pages = mutableMapOf(
        INDEX to """{"apps":[
            {"id":"fluidify","repoOwner":"Casual76","repoName":"Fluidify","ref":"master"},
            {"id":"meteo","repoOwner":"Casual76","repoName":"FluidWeather"},
            {"id":"altra","repoOwner":"Casual76","repoName":"Altra"},
            {"id":7,"repoOwner":[]}],
            "storeReleases":{"stable":{"version":"1.9"},"wear":${wear(WatchTrust.STORE_PACKAGE, 30)}}}""",
        "/Casual76/Fluidify/master/manifest.json" to manifest(FLUIDIFY, 20),
        "/Casual76/FluidWeather/main/manifest.json" to manifest(METEO, 10),
    )
    private var answer: (RecordedRequest) -> MockResponse? = { null }
    private val connect: Connect = { url ->
        urls += url
        server.url(URI(url).path).toUrl().openConnection() as HttpURLConnection
    }
    private val source = PublishedSource(WatchTrust.published, timeout = 500)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
                ?: pages[request.path]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
        }
    }

    private fun release(version: Long) = """{"version":"$version","versionCode":$version,"minSdk":33,"targetSdk":36,
        "releaseTag":"v$version","apkAsset":"app.apk","sizeBytes":4,"sha256":"${"ab".repeat(32)}"}"""
    private fun wear(name: String, version: Long) = """{"packageName":"$name","signers":["$SIGNER"],"stable":${release(version)}}"""
    private fun manifest(name: String, version: Long, extra: String = "") =
        """{"app":{"id":"x","packageName":"$name","screenshots":3$extra,"wear":${wear(name, version)}}}"""

    private fun read(vararg names: String) = source.read(names.toSet(), connect) {}
    private fun Map<String, Listing>.version(name: String) = getValue(name).release(ReleaseChannel.STABLE).versionCode
    private fun trouble(block: () -> Any?) = assertThrows(OwnFailure::class.java) { block() }.trouble
    private fun Map<String, Listing>.trouble(name: String) = trouble { version(name) }

    @Test fun unIndiceSoloEISoliManifestDelleAppChieste() {
        val found = read(FLUIDIFY, METEO, WatchTrust.STORE_PACKAGE)
        assertEquals(listOf(20L, 10L, 30L), listOf(FLUIDIFY, METEO, WatchTrust.STORE_PACKAGE).map { found.version(it) })
        assertEquals(setOf("https://raw.githubusercontent.com$INDEX",
            "https://raw.githubusercontent.com/Casual76/Fluidify/master/manifest.json",
            "https://raw.githubusercontent.com/Casual76/FluidWeather/main/manifest.json"), urls.toSet())
        assertEquals(3, urls.size)
        urls.clear()
        assertEquals(30, read(WatchTrust.STORE_PACKAGE).version(WatchTrust.STORE_PACKAGE))
        assertEquals(1, urls.size)
    }

    @Test fun indiceIrraggiungibileOIllegibile() {
        pages -= INDEX
        assertEquals(Trouble.UNREACHABLE, trouble { read(METEO) })
        pages[INDEX] = "[1"
        assertEquals(Trouble.MANIFEST, trouble { read(METEO) })
        pages[INDEX] = "[".repeat(200_000)
        assertEquals(Trouble.MANIFEST, trouble { read(METEO) })
        pages[INDEX] = " ".repeat(1024 * 1024 + 1) + "{}"
        assertEquals(Trouble.MANIFEST, trouble { read(METEO) })
        answer = { MockResponse().setBody("{}").setBodyDelay(2, TimeUnit.SECONDS) }
        assertEquals(Trouble.UNREACHABLE, trouble { read(METEO) })
    }

    /** Ogni lettura riceve qualcosa in tempo, quindi il limite di 500 ms non scatta mai. Tutto insieme durerebbe 9 secondi. */
    @Test fun unElencoCheArrivaAGocceHaUnLimite() {
        for (path in listOf(INDEX, "/Casual76/FluidWeather/main/manifest.json")) {
            val page = pages.getValue(path)
            answer = {
                if (it.path == path) MockResponse().setBody(page).throttleBody(page.length / 30L, 300, TimeUnit.MILLISECONDS) else null
            }
            val start = System.nanoTime()
            assertEquals(path, Trouble.UNREACHABLE, trouble { read(METEO).version(METEO) })
            assertTrue(path, System.nanoTime() - start < 5_000_000_000)
        }
    }

    @Test fun unManifestRottoOMancanteNonTogliLeAltre() {
        for ((page, expected) in listOf("{" to Trouble.MANIFEST, "[]" to Trouble.MANIFEST, null to Trouble.UNREACHABLE,
            """{"app":{"packageName":"$METEO"}}""" to Trouble.NOT_PUBLISHED,
            """{"app":{"packageName":"$METEO","wear":{"stable":{"versionCode":{}}}}}""" to Trouble.MANIFEST,
            manifest("dev.pampa.altro", 10) to Trouble.MANIFEST)) {
            val path = "/Casual76/FluidWeather/main/manifest.json"
            if (page == null) pages -= path else pages[path] = page
            val found = read(FLUIDIFY, METEO)
            assertEquals(20, found.version(FLUIDIFY))
            assertEquals(page, expected, found.trouble(METEO))
        }
    }

    @Test fun fuoriDallIndiceNonEPubblicata() {
        assertEquals(Trouble.NOT_PUBLISHED, read("dev.pampa.pampai").trouble("dev.pampa.pampai"))
        assertEquals(Trouble.NOT_PUBLISHED, read("$METEO.debug").trouble("$METEO.debug"))
        pages[INDEX] = "{}"
        assertEquals(Trouble.NOT_PUBLISHED, read(METEO).trouble(METEO))
        assertEquals(Trouble.NOT_PUBLISHED, read(WatchTrust.STORE_PACKAGE).trouble(WatchTrust.STORE_PACKAGE))
    }

    @Test fun nessunRedirectPerITesti() {
        answer = { request ->
            if (request.path == INDEX) MockResponse().setResponseCode(302).setHeader("Location", server.url("/altrove")) else null
        }
        pages["/altrove"] = pages.getValue(INDEX)
        assertEquals(Trouble.UNREACHABLE, trouble { read(METEO) })
        assertEquals(1, server.requestCount)
    }

    @Test fun ilManifestNonPuoSpostareLaFonteELIndiceNonPuoUscireDalRepository() {
        pages["/Casual76/FluidWeather/main/manifest.json"] =
            manifest(METEO, 10, ""","repository":{"repoOwner":"altri","repoName":"FluidWeather"}""")
        assertEquals(Trouble.MANIFEST, read(METEO).trouble(METEO))
        pages[INDEX] = """{"apps":[{"id":"m","repoOwner":"Casual76","repoName":"FluidWeather","manifestPath":"../../../altri/x/main/m.json"}]}"""
        urls.clear()
        assertEquals(Trouble.MANIFEST, read(METEO).trouble(METEO))
        assertEquals(1, urls.size)
        pages[INDEX] = """{"apps":[{"id":"m","repoOwner":"altri","repoName":"FluidWeather"}]}"""
        assertEquals(Trouble.NOT_PUBLISHED, read(METEO).trouble(METEO))
    }

    @Test fun laFiduciaVieneSoloDallaTabella() {
        pages["/Casual76/FluidWeather/main/manifest.json"] = manifest(METEO, 10).replace(SIGNER, "c".repeat(64))
        val found = read(FLUIDIFY, METEO)
        assertEquals(Reason.SIGNERS, assertThrows(OwnFailure::class.java) { found.version(METEO) }.reason)
        assertEquals(20, found.version(FLUIDIFY))
        // Con una fiducia diversa da quella pubblicata la stessa release si legge, ma non si installa.
        val preview = PublishedSource(WatchTrust.preview).read(setOf(FLUIDIFY), connect) {}
        assertEquals(Reason.POLICY, assertThrows(OwnFailure::class.java) { preview.version(FLUIDIFY) }.reason)
    }

    @Test fun dueVociPerLaStessaAppLeInvalidano() {
        pages[INDEX] = """{"apps":[{"id":"a","repoOwner":"Casual76","repoName":"FluidWeather"},
            {"id":"b","repoOwner":"Casual76","repoName":"FluidWeather","ref":"altro"},
            {"id":"fluidify","repoOwner":"Casual76","repoName":"Fluidify","ref":"master"}]}"""
        pages["/Casual76/FluidWeather/altro/manifest.json"] = manifest(METEO, 99)
        val found = read(FLUIDIFY, METEO)
        assertEquals(Trouble.MANIFEST, found.trouble(METEO))
        assertEquals(20, found.version(FLUIDIFY))
    }

    @Test fun annullareFermaFraUnaPaginaELAltra() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            source.read(setOf(FLUIDIFY, METEO), connect) { if (++calls == 4) throw CancellationException() }
        }
        assertTrue(urls.size < 3)
    }

    @Test fun lIndirizzoDellApkVieneDallaTabellaEOgniSaltoSiControlla() {
        val found = read(METEO).getValue(METEO)
        val release = found.release(ReleaseChannel.STABLE)
        urls.clear()
        val target = folder.newFile()
        val page = "/Casual76/FluidWeather/releases/download/v10/app.apk"
        answer = { request ->
            if (request.path == page) MockResponse().setResponseCode(302)
                .setHeader("Location", "https://release-assets.githubusercontent.com/file") else null
        }
        pages["/file"] = "byte"
        source.download(METEO, found, release, target, connect) {}
        assertEquals("byte", target.readText())
        assertEquals(listOf("https://github.com$page", "https://release-assets.githubusercontent.com/file"), urls)
        answer = { MockResponse().setResponseCode(302).setHeader("Location", "https://example.com/app.apk") }
        assertEquals(Reason.POLICY, assertThrows(DeliveryFailure::class.java) {
            source.download(METEO, found, release, target, connect) {}
        }.reason)
        assertFalse(urls.any { "example.com" in it })
        assertThrows(DeliveryFailure::class.java) {
            source.download(METEO, Listing(RepositoryRef("altri", "FluidWeather")), release, target, connect) {}
        }
    }
}
