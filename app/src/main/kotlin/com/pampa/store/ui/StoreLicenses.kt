package com.pampa.store.ui

import dev.antigravity.fluidengine.ui.fluid.FluidLicense

/**
 * Le opere di terzi che lo Store porta nell'APK oltre a quelle dell'engine (`FluidEngineLicenses`) e del
 * QR (`FluidQrLicenses`), più l'engine stesso e il permesso della GPL-3.0 § 7.
 *
 * Il permesso sta qui come voce e non solo in un file del repository: `engine-auth-google` ed
 * `engine-push-fcm` uniscono l'app con Google Play services e Firebase Cloud Messaging, che non sono
 * liberi, e la GPL-3.0 da sola non permetterebbe di distribuire l'opera che li contiene. Chi riceve
 * l'APK deve poterlo leggere (`engine/LICENSES/Permesso-librerie-Google.md`). Nomi e ruoli in inglese,
 * come quelli dell'engine: sono avvisi legali, non interfaccia.
 */
val StoreThirdPartyLicenses: List<FluidLicense> = listOf(
    FluidLicense(
        name = "Fluid Engine",
        author = "Alessio Pampaloni",
        licence = "GPL-3.0 with the section 7 additional permission",
        url = "https://www.gnu.org/licenses/gpl-3.0.html",
        role = "The shared foundations of the Pampa apps: design system, glass, pages, transfers, notifications.",
    ),
    FluidLicense(
        name = "GPL-3.0 § 7 · Google libraries",
        author = "Alessio Pampaloni",
        licence = "GPL-3.0 section 7 additional permission",
        url = "https://www.gnu.org/licenses/gpl-faq.html#GPLIncompatibleLibs",
        role = "Lets the optional modules engine-auth-google and engine-push-fcm be combined with Google Play " +
            "services, Google Identity, Credential Manager for Play services and Firebase Cloud Messaging. " +
            "They stay off until you sign in. It does not cover the LibrePods code inside engine-ui.",
    ),
    FluidLicense(
        name = "Google Play services, Firebase Cloud Messaging",
        author = "Google LLC",
        licence = "Android Software Development Kit License",
        url = "https://developer.android.com/studio/terms",
        role = "Optional Google sign-in and push notifications, conveyed under the section 7 permission.",
    ),
    FluidLicense(
        name = "AndroidX, Jetpack Compose, CameraX, WorkManager",
        author = "The Android Open Source Project",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "The interface toolkit, the camera for QR codes and the background update checks.",
    ),
    FluidLicense(
        name = "Kotlin, kotlinx.coroutines, kotlinx.serialization",
        author = "JetBrains s.r.o.",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "The language, background work and the catalogue format.",
    ),
    FluidLicense(
        name = "Ktor",
        author = "JetBrains s.r.o.",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Reads the catalogue and the app manifests from the network.",
    ),
    FluidLicense(
        name = "Coil",
        author = "Coil Contributors",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Loads app icons and screenshots.",
    ),
)
