package com.pampa.store.data

import com.pampa.store.wear.protocol.WatchTrust

// Certificati comunicati per queste sole varianti. Le altre attendono conferma dalle app.
private const val PC = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"
private const val VM = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"

internal val currentWatchTrust = WatchTrust.testing(
    suffixes = setOf(".debug", ".dev", ".e4"),
    pins = mapOf(
        "dev.pampa.fluidify.e4" to setOf(PC),
        "dev.pampa.fluidweather.debug" to setOf(VM),
        "dev.antigravity.classevivaexpressive.debug" to setOf(VM),
        "com.pampa.store.debug" to setOf(VM),
    ),
)
