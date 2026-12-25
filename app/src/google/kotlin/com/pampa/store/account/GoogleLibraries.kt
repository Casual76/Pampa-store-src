package com.pampa.store.account

import android.app.Activity
import android.content.Context
import dev.antigravity.fluidengine.auth.AuthResult
import dev.antigravity.fluidengine.auth.google.FluidGoogleSignIn
import dev.antigravity.fluidengine.push.PampaPush
import dev.antigravity.fluidengine.push.PampaPushHost

/** Chi riceve il campanello: `PampaFcmService` cerca un [PampaPushHost] nell'Application. */
interface StorePushHost : PampaPushHost

/** Il campanello vero: `engine-push-fcm`. Firebase nasce solo qui, dopo l'accesso (R9). */
internal class FirebasePushBackend(private val context: Context) : StorePushBackend {
    override fun enable(config: StoreFcmConfig) {
        PampaPush.enable(context, PampaPush.options(config.appId, config.apiKey, config.projectId, config.senderId))
    }

    override suspend fun token(): String? = PampaPush.token(context)

    override suspend fun disable() = PampaPush.disable(context)
}

internal suspend fun googleIdToken(activity: Activity, webClientId: String, nonce: String): AuthResult<String> =
    when (val result = FluidGoogleSignIn.idToken(activity, webClientId, nonce, returning = false)) {
        is AuthResult.Ok -> AuthResult.Ok(result.value.idToken())
        AuthResult.Cancelled -> AuthResult.Cancelled
        AuthResult.NoCredential -> AuthResult.NoCredential
        is AuthResult.Unsupported -> result
        is AuthResult.Failed -> result
    }
