package com.pampa.store.account

import android.app.Activity
import android.content.Context
import dev.antigravity.fluidengine.auth.AuthResult

// La build che si pubblica: nessuna libreria di Google non libera, nemmeno spenta. L'altra metà è in `src/google`.

interface StorePushHost {
    suspend fun onBell(data: Map<String, String>)
    suspend fun onPushToken(token: String)
}

/** Senza Firebase il gettone non arriva mai, e resta il controllo ogni 15 minuti. */
internal class FirebasePushBackend(@Suppress("UNUSED_PARAMETER") context: Context) : StorePushBackend {
    override fun enable(config: StoreFcmConfig) = Unit
    override suspend fun token(): String? = null
    override suspend fun disable() = Unit
}

@Suppress("UNUSED_PARAMETER")
internal suspend fun googleIdToken(activity: Activity, webClientId: String, nonce: String): AuthResult<String> =
    AuthResult.Unsupported(AuthResult.Why.NoProvider)
