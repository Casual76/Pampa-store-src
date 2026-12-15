package com.pampa.store.data

import com.pampa.store.BuildConfig
import com.pampa.store.wear.protocol.WatchTrust

// Anche la release R8 di collaudo con ID diverso può consultare il catalogo.
internal fun releaseWatchTrust(applicationId: String): WatchTrust =
    if (applicationId == WatchTrust.STORE_PACKAGE) WatchTrust.published else WatchTrust.preview

internal val currentWatchTrust = releaseWatchTrust(BuildConfig.APPLICATION_ID)
