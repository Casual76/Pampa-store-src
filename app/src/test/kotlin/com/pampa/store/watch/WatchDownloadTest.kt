package com.pampa.store.watch

import com.pampa.store.data.watchFixture
import com.pampa.store.wear.protocol.DeliveryFailure
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.apkUrl
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WatchDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val server = MockWebServer()
    private val app = watchFixture()
    private val release = app.wear!!.stable!!
    private val urls = mutableListOf<String>()

    private fun download(timeout: Int = 5_000) = runBlocking {
        val target = folder.newFile()
        downloadWatchApk(app.packageName, app.repository, release, target, readTimeout = timeout, open = {
            urls += it
            server.url("/apk").toUrl().openConnection() as HttpURLConnection
        })
        target.readText()
    }

    @Test fun ilRedirectAutomaticoNonPuoUscireDalleOriginiAmmesse() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/vietato")))
        server.enqueue(MockResponse().setBody("x"))
        assertEquals(Reason.POLICY, assertThrows(DeliveryFailure::class.java) { download() }.reason)
        assertEquals(1, server.requestCount)
        assertEquals(1, urls.size)
    }

    @Test fun controllaAncheIlSecondoUrlEScaricaTuttiIByte() {
        val cdn = "https://release-assets.githubusercontent.com/file.apk"
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", cdn))
        server.enqueue(MockResponse().setBody("x"))
        assertEquals("x", download())
        assertEquals(listOf(apkUrl(app.packageName, app.repository, release), cdn), urls)
    }

    @Test fun unaLunghezzaDichiarataErrataSiRifiutaPrimaDiLeggere() {
        server.enqueue(MockResponse().setBody("xy").setBodyDelay(2, TimeUnit.SECONDS))
        assertEquals(Reason.SIZE, assertThrows(DeliveryFailure::class.java) { download(500) }.reason)
    }

    @Test fun ancheSenzaLunghezzaIlCorpoDeveEssereEsatto() {
        server.enqueue(MockResponse().setChunkedBody("xy", 1))
        assertEquals(Reason.SIZE, assertThrows(DeliveryFailure::class.java) { download() }.reason)
    }

    @Test fun laLetturaFermaHaUnLimite() {
        server.enqueue(MockResponse().setBody("x").setBodyDelay(2, TimeUnit.SECONDS))
        assertEquals(Reason.STALLED, assertThrows(DeliveryFailure::class.java) { download(500) }.reason)
    }
}
