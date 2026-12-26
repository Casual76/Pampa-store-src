package com.pampa.store

import android.content.Context
import android.content.pm.PackageInfo
import com.pampa.store.account.StoreAccountHost
import com.pampa.store.data.AppEntry
import com.pampa.store.data.CatalogClient
import com.pampa.store.data.DownloadState
import com.pampa.store.data.InstallEvent
import com.pampa.store.data.StoreManifest
import com.pampa.store.data.VersionInfo
import com.pampa.store.engine.StoreEngine
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.transfer.FluidTransferConfig
import dev.antigravity.fluidengine.transfer.FluidTransferRecord
import dev.antigravity.fluidengine.transfer.FluidTransfers
import dev.antigravity.fluidengine.transfer.InMemoryFluidTransferStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.robolectric.Shadows.shadowOf

internal class StoreEngineFixture(
    private val context: Context,
    apps: List<AppEntry>,
    releaseUrl: String = "https://example.test/test.apk",
    installApk: (File, String) -> Flow<InstallEvent> = { _, _ -> flowOf(InstallEvent.Success) },
    val records: InMemoryFluidTransferStore = InMemoryFluidTransferStore(),
    val transfers: FluidTransfers = FluidTransfers(
        store = records,
        config = FluidTransferConfig(maxAutoRetries = 0, progressIntervalMillis = 20L),
        conditions = { FluidConditions() },
        conditionChanges = null,
    ),
    readTransfers: () -> List<FluidTransferRecord> = records::load,
    catalogJson: String = Json.encodeToString(StoreManifest(apps)),
    /** Il catalogo com'è quando lo si chiede: può cambiare mentre lo Store è aperto. */
    catalogNow: () -> String = { catalogJson },
    accountHost: (() -> StoreAccountHost)? = null,
    /** Quanto ci mette la rete a rispondere col catalogo. */
    beforeCatalog: suspend () -> Unit = {},
) : AutoCloseable {
    private val catalog = CatalogClient(httpClient = HttpClient(MockEngine { beforeCatalog(); respond(catalogNow()) }))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val engine = StoreEngine(
        context = context,
        scope = scope,
        catalogClient = catalog,
        transfers = transfers,
        installApk = installApk,
        releaseUrl = { _, _ -> releaseUrl },
        accountHost = accountHost,
    )

    suspend fun catalogReady() {
        withTimeout(10_000) { engine.uiState.first { !it.isLoading && !it.isRefreshing } }
    }

    suspend fun waitForDownload(appId: String): FluidTransferRecord = withTimeout(10_000) {
        transfers.items.first { readRecordsFor(appId) != null }
        checkNotNull(readRecordsFor(appId))
    }

    private fun readRecordsFor(appId: String): FluidTransferRecord? =
        records.load().singleOrNull { it.request.tag == appId }

    /** [versionCode] serve per lo Store: qui è installato davvero, e un APK con un codice più basso si rifiuta. */
    fun registerArchive(file: File, packageName: String, version: String, versionCode: Long = 0L) {
        // Il fake di Robolectric intercetta l'overload con i flag int, usato fino all'API 32.
        shadowOf(context.packageManager).setPackageArchiveInfo(file.absolutePath, PackageInfo().apply {
            this.packageName = packageName
            versionName = version
            longVersionCode = versionCode
        })
    }

    suspend fun waitForState(appId: String, predicate: (DownloadState) -> Boolean): DownloadState =
        withTimeout(10_000) {
            val state = engine.uiState.first { state ->
                state.updateQueue.any { it.appId == appId && (predicate(it.state) || it.isFinished) }
            }.updateQueue.single { it.appId == appId }.state
            check(predicate(state)) { "Stato inatteso per $appId: $state" }
            state
        }

    override fun close() {
        scope.cancel()
        catalog.close()
        transfers.close()
    }
}

internal fun fixtureApp(
    id: String = "pampai",
    packageName: String = "dev.pampa.$id",
    version: String = "1.4.0",
    sizeBytes: Long = 0L,
    sha256: String = "",
) = AppEntry(
    id = id,
    name = id.replaceFirstChar(Char::uppercase),
    packageName = packageName,
    stable = VersionInfo(version, releaseTag = "v$version", apkAsset = "test.apk", sizeBytes = sizeBytes, sha256 = sha256),
)
