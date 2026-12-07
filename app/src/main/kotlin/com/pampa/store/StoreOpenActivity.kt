package com.pampa.store

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClientConfig

class StoreOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == AiAssistClientConfig.StoreActionOpen) {
            val destination = StoreDeepLinks.accountDestination(intent) ?: StoreDestination.Tab.Home
            startActivity(
                Intent(Intent.ACTION_VIEW, StoreDeepLinks.uri(destination), this, MainActivity::class.java),
            )
        }
        finish()
    }
}
