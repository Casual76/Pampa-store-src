package com.pampa.store.wear

import com.pampa.store.wear.protocol.WatchTrust

private const val PC = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"
private const val VM = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"

private val local = mapOf(
    "dev.pampa.fluidify.e4" to setOf(PC),
    "dev.pampa.fluidweather.debug" to setOf(VM),
    "dev.antigravity.classevivaexpressive.debug" to setOf(VM),
    "com.pampa.store.debug" to setOf(PC),
    // Le due app di prova di `:wear-probe`. Nessuna app Pampa usa questi nomi.
    "dev.pampa.fluidweather.dev" to setOf(PC),
    "dev.antigravity.classevivaexpressive.dev" to setOf(PC),
)
internal val watchTrust = WatchTrust.testing(setOf(".debug", ".dev", ".e4"), local)
internal val installable = local.keys
internal val visiblePackages = (appNames.keys - WatchTrust.STORE_PACKAGE).flatMap { base ->
    listOf(".debug", ".dev", ".e4").map { suffix -> base + suffix }
} + BuildConfig.APPLICATION_ID
