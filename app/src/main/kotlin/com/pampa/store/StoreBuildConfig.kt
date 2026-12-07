package com.pampa.store

/**
 * Configurazione di build non-segreta dello Store, letta da [BuildConfig] con fallback sicuri.
 */
object StoreBuildConfig {
    const val DEFAULT_ACCOUNT_BASE_URL = "https://account.pampa-apps.com"

    fun resolveAccountBaseUrl(overrideUrl: String?): String =
        overrideUrl?.trim()?.trimEnd('/')?.takeIf(String::isNotBlank) ?: DEFAULT_ACCOUNT_BASE_URL
}
