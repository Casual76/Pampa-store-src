package com.pampa.store.wear

import com.pampa.store.wear.protocol.WatchTrust

internal val appNames = mapOf(
    WatchTrust.STORE_PACKAGE to "Pampa Store",
    "dev.antigravity.classevivaexpressive" to "ClasseViva Expressive",
    "dev.pampa.fluidify" to "Fluidify",
    "dev.pampa.fluidweather" to "FluidWeather",
    "dev.pampa.pampai" to "PampAI",
)

internal fun appName(name: String, other: String = name): String = appNames[watchTrust.catalogPackageName(name) ?: name] ?: other
