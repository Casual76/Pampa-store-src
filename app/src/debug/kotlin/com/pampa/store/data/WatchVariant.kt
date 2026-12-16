package com.pampa.store.data

import com.pampa.store.wear.protocol.WatchTrust

// Certificati comunicati per queste sole varianti. Le altre attendono conferma dalle app.
private const val PC = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"

internal val currentWatchTrust = WatchTrust.testing(
    suffixes = setOf(".debug", ".dev", ".e4"),
    pins = mapOf(
        "dev.pampa.fluidify.e4" to setOf(PC),
        "dev.pampa.fluidweather.debug" to setOf(WATCH_VM_SIGNER),
        "dev.antigravity.classevivaexpressive.debug" to setOf(WATCH_VM_SIGNER),
        "com.pampa.store.debug" to setOf(WATCH_VM_SIGNER),
    ),
)
