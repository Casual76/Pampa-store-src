package com.pampa.store.wear

import android.content.Context
import com.pampa.store.wear.protocol.WatchTrust

internal val watchTrust = if (BuildConfig.APPLICATION_ID == WatchTrust.STORE_PACKAGE)
    WatchTrust.published else WatchTrust.preview
internal val installable = if (watchTrust === WatchTrust.published) appNames.keys else emptySet()
internal val visiblePackages = appNames.keys.toList()

@Suppress("UNUSED_PARAMETER")
internal fun releaseSource(context: Context): ReleaseSource = PublishedSource(watchTrust)
