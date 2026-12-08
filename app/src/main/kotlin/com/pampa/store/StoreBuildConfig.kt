package com.pampa.store

import java.net.URI
import java.net.URISyntaxException

/**
 * Configurazione di build non-segreta dello Store, letta da [BuildConfig] con fallback sicuri.
 */
object StoreBuildConfig {
    const val DEFAULT_ACCOUNT_BASE_URL = "https://account.pampa-apps.com"

    fun resolveAccountBaseUrl(overrideUrl: String?): String {
        val candidate = overrideUrl?.trim()?.trimEnd('/') ?: return DEFAULT_ACCOUNT_BASE_URL
        val uri = try {
            URI(candidate).parseServerAuthority()
        } catch (_: URISyntaxException) {
            return DEFAULT_ACCOUNT_BASE_URL
        }
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host == null ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)
        ) return DEFAULT_ACCOUNT_BASE_URL
        return "https" + uri.toASCIIString().substring(uri.scheme.length)
    }
}
