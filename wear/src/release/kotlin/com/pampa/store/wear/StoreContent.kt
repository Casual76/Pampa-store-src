package com.pampa.store.wear

import androidx.compose.runtime.Composable
import dev.antigravity.fluidengine.wear.components.FluidWearList
import dev.antigravity.fluidengine.wear.components.noticeItem

@Composable
internal fun StoreContent() {
    FluidWearList(title = "Pampa Store") {
        noticeItem("Catalogo non disponibile")
    }
}
