package com.pampa.store.data

import android.content.Context
import com.pampa.store.watch.LocalReleases
import com.pampa.store.wear.protocol.WatchTrust

// Certificati comunicati per queste sole varianti. Le altre attendono conferma dalle app.
private const val VM = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"

internal val currentWatchTrust = WatchTrust.testing(
    suffixes = setOf(".debug", ".dev", ".e4"),
    pins = mapOf(
        "dev.pampa.fluidify.e4" to setOf(WATCH_PC_SIGNER),
        "dev.pampa.fluidweather.debug" to setOf(VM),
        "dev.antigravity.classevivaexpressive.debug" to setOf(VM),
        "com.pampa.store.debug" to setOf(WATCH_PC_SIGNER),
        // Le due app di prova di `:wear-probe`. Nessuna app Pampa usa questi nomi.
        "dev.pampa.fluidweather.dev" to setOf(WATCH_PC_SIGNER),
        "dev.antigravity.classevivaexpressive.dev" to setOf(WATCH_PC_SIGNER),
    ),
)

internal fun localReleases(context: Context): LocalReleases? = object : LocalReleases {
    private val source = LocalWatchCatalog.load(context)
    override val packages get() = source.packages
    override fun select(catalog: CachedCatalog, pkg: String, channel: Channel) = source.select(catalog, pkg, channel)
    override fun verifiedApk(catalog: CachedCatalog, pkg: String, channel: Channel) = source.verifiedApk(catalog, pkg, channel)
}
