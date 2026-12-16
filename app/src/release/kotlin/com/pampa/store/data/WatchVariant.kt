package com.pampa.store.data

import com.pampa.store.BuildConfig
import android.content.Context
import com.pampa.store.watch.LocalReleases
import com.pampa.store.wear.protocol.WatchTrust

// Anche la release R8 di collaudo con ID diverso può consultare il catalogo.
internal fun releaseWatchTrust(applicationId: String): WatchTrust =
    if (applicationId == WatchTrust.STORE_PACKAGE) WatchTrust.published else WatchTrust.preview

internal val currentWatchTrust = releaseWatchTrust(BuildConfig.APPLICATION_ID)

internal fun localReleases(context: Context): LocalReleases? = null
