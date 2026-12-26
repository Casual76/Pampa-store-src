package com.pampa.store.pampai

import android.content.Context
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.StoreEngineFixture
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallEvent
import com.pampa.store.fixtureApp
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class StoreToolsCardTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun appToolReportsInstalledUpdateAvailableAndNotInstalled() = runBlocking<Unit> {
        val installed = fixtureApp("installed")
        val update = fixtureApp("update")
        val missing = fixtureApp("missing")
        installPackage(installed.packageName, "1.4.0")
        installPackage(update.packageName, "1.3.0")
        StoreEngineFixture(context, listOf(installed, update, missing)).use { fixture ->
            fixture.catalogReady()
            val ctx = StoreToolContext(fixture.engine, context)
            for ((query, status) in listOf(installed.packageName to "installed", "update" to "update_available", "missing" to "not_installed")) {
                val fields = assertCard(AppTool().run(args(query), ctx), ToolOutcome.COMPLETED, status)
                assertEquals("1.4.0", fields.getValue("version").jsonPrimitive.content)
                assertEquals("stable", fields.getValue("channel").jsonPrimitive.content)
                assertFalse(fields.containsKey("progress"))
                assertFalse(fields.containsKey("state"))
            }
            assertCard(InstallaTool().run(args("installed"), ctx), ToolOutcome.COMPLETED, "installed")
        }
    }

    @Test
    fun stessoNomeIlBridgeProponeEAccodaIlCodicePiuAlto() = runBlocking<Unit> {
        val app = fixtureApp("nuova")
        val update = app.copy(stable = app.stable!!.copy(versionCode = 8))
        shadowOf(context.packageManager).apply {
            setCanRequestPackageInstalls(true)
            installPackage(PackageInfo().apply {
                packageName = app.packageName
                versionName = update.stable!!.version
                longVersionCode = 7
            })
        }
        StoreEngineFixture(context, listOf(update)).use { fixture ->
            fixture.catalogReady()
            val ctx = StoreToolContext(fixture.engine, context)
            assertCard(AppTool().run(args(app.id), ctx), ToolOutcome.COMPLETED, "update_available")
            assertEquals(ToolOutcome.ACCEPTED, InstallaTool(0).run(args(app.id), ctx).result?.outcome)
            fixture.waitForDownload(app.id)
        }
    }

    @Test
    fun appAndInstallToolsReportRealProgressConfirmationAndSuccess() = runBlocking {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        val app = fixtureApp(sizeBytes = 1024L * 1024L)
        val version = requireNotNull(app.stable)
        val confirm = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("x".repeat(version.sizeBytes.toInt()))
                .throttleBody(16L * 1024, 20, TimeUnit.MILLISECONDS))
            server.start()
            StoreEngineFixture(context, listOf(app), server.url("/apk").toString(), installApk = { _, _ ->
                flow {
                    emit(InstallEvent.AwaitingUserAction("Conferma dal dispositivo."))
                    confirm.await()
                    emit(InstallEvent.Installing("Installazione in corso."))
                    finish.await()
                    emit(InstallEvent.Success)
                }
            }).use { fixture ->
                fixture.catalogReady()
                val ctx = StoreToolContext(fixture.engine, context)
                val attempt = async { InstallaTool().run(args(app.id), ctx) }
                val request = fixture.waitForDownload(app.id).request
                fixture.registerArchive(request.file, app.packageName, version.version)
                val download = async { fixture.transfers.runQueue() }
                fixture.waitForState(app.id) { it is DownloadState.Downloading && it.downloaded > 0 }
                val fields = assertCard(AppTool().run(args(app.id), ctx), ToolOutcome.COMPLETED, "downloading")
                assertTrue(fields.getValue("progress").jsonPrimitive.int in 0..100)
                assertCard(InstallaTool(0).run(args(app.id), ctx), ToolOutcome.ACCEPTED, "downloading")

                download.await()
                assertCard(attempt.await(), ToolOutcome.ACCEPTED, "installing")
                assertCard(AppTool().run(args(app.id), ctx), ToolOutcome.COMPLETED, "installing")

                confirm.complete(Unit)
                fixture.waitForState(app.id) { it is DownloadState.Installing }
                val completion = async(start = CoroutineStart.UNDISPATCHED) { InstallaTool().run(args(app.id), ctx) }
                finish.complete(Unit)
                fixture.waitForState(app.id) { it is DownloadState.Installed }
                assertCard(completion.await(), ToolOutcome.COMPLETED, "installed")
                assertCard(AppTool().run(args(app.id), ctx), ToolOutcome.COMPLETED, "installed")
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun installationFailureHasTypedErrorAndFailureCard() = runBlocking<Unit> {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(false)
        val app = fixtureApp()
        StoreEngineFixture(context, listOf(app)).use { fixture ->
            fixture.catalogReady()
            val ctx = StoreToolContext(fixture.engine, context)
            val output = InstallaTool().run(args(app.id), ctx)
            assertCard(output, ToolOutcome.ERROR, "failed")
            assertEquals("permission", output.result?.error?.code)
            assertFalse(output.result?.error?.retryable == true)
            assertCard(AppTool().run(args(app.id), ctx), ToolOutcome.COMPLETED, "failed")
        }
    }

    @Test
    fun retryableDownloadFailureSetsRetryableErrorFlag() = runBlocking<Unit> {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        val app = fixtureApp(sizeBytes = 3L, sha256 = "0".repeat(64))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            StoreEngineFixture(context, listOf(app), server.url("/apk").toString()).use { fixture ->
                fixture.catalogReady()
                val ctx = StoreToolContext(fixture.engine, context)
                val attempt = async { InstallaTool().run(args(app.id), ctx) }
                fixture.waitForDownload(app.id)
                fixture.transfers.runQueue()
                val output = attempt.await()
                assertCard(output, ToolOutcome.ERROR, "failed")
                assertEquals("download_failed", output.result?.error?.code)
                assertTrue(output.result?.error?.retryable == true)
            }
        }
    }

    @Test
    fun cardsAreOmittedIfRequiredDataIsMissingOrInvalid() = runBlocking {
        val missingName = fixtureApp("noname").copy(name = "")
        val invalidPackage = fixtureApp("invalid", packageName = "invalid")
        val noVersion = fixtureApp("noversion").copy(stable = null)
        val longVersion = fixtureApp("longversion", version = "1".repeat(65))
        installPackage(missingName.packageName, "1.4.0")
        StoreEngineFixture(context, listOf(missingName, invalidPackage, noVersion, longVersion)).use { fixture ->
            fixture.catalogReady()
            val ctx = StoreToolContext(fixture.engine, context)
            for (app in listOf(missingName, invalidPackage, longVersion)) {
                val result = AppTool().run(args(app.id), ctx).result!!
                assertEquals(ToolOutcome.COMPLETED, result.outcome)
                assertNull(result.card)
            }
            // Senza un APK lo Store non la mostra, e nemmeno la racconta.
            assertEquals(ToolOutcome.ERROR, AppTool().run(args(noVersion.id), ctx).result!!.outcome)
            val installed = InstallaTool().run(args(missingName.id), ctx).result!!
            assertEquals(ToolOutcome.COMPLETED, installed.outcome)
            assertNull(installed.card)
        }
    }

    private fun args(app: String) = buildJsonObject { put("app", app) }

    private fun assertCard(output: ToolOutput, outcome: ToolOutcome, status: String): kotlinx.serialization.json.JsonObject {
        val result = requireNotNull(output.result)
        assertEquals(outcome, result.outcome)
        val card = requireNotNull(result.card)
        assertEquals("store", card.domain)
        assertEquals("app", card.view)
        assertEquals(1, card.version)
        assertNotNull(card.validated())
        assertEquals(status, card.fields.getValue("status").jsonPrimitive.content)
        return card.fields
    }

    private fun installPackage(pkg: String, version: String) {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            versionName = version
        })
    }
}
