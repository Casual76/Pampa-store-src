package com.pampa.store.ui

import com.pampa.store.BuildConfig
import dev.antigravity.fluidengine.ui.fluid.FluidLicense

/**
 * Le librerie di Google non libere e il permesso della GPL-3.0 § 7 che le riguarda (`LICENSES/Permesso-librerie-Google.md`): solo nelle
 * build che le portano davvero.
 */
private val GoogleLibraryLicenses: List<FluidLicense> = listOf(
    FluidLicense(
        name = "GPL-3.0 § 7 · Google libraries",
        author = "Alessio Pampaloni",
        licence = "GPL-3.0 section 7 additional permission",
        url = "https://github.com/Casual76/Pampa-store-src/blob/master/LICENSES/Permesso-librerie-Google.md",
        sourceUrl = "https://github.com/Casual76/Pampa-store-src",
        role = "Permette di combinare Pampa Store e Fluid Engine (codice di Alessio Pampaloni) con Google Play services, " +
            "Google Identity, Credential Manager per Play services e Firebase Cloud Messaging. Esclude il codice di " +
            "LibrePods dentro engine-ui.",
    ),
    FluidLicense(
        name = "engine-auth-google",
        author = "Alessio Pampaloni",
        licence = "GPL-3.0 with section 7 additional permission",
        url = "https://github.com/Casual76/Pampa-store-src/blob/master/LICENSES/Permesso-librerie-Google.md",
        sourceUrl = "https://github.com/Casual76/fluid-engine/tree/v4.0.0-r39.4/engine-auth-google",
        role = "Accesso opzionale con Google, disponibile solo con un OAuth client ID configurato esternamente.",
    ),
    FluidLicense(
        name = "engine-push-fcm",
        author = "Alessio Pampaloni",
        licence = "GPL-3.0 with section 7 additional permission",
        url = "https://github.com/Casual76/Pampa-store-src/blob/master/LICENSES/Permesso-librerie-Google.md",
        sourceUrl = "https://github.com/Casual76/fluid-engine/tree/v4.0.0-r39.4/engine-push-fcm",
        role = "Campanello push opzionale, acceso dopo l’accesso all’account solo con una configurazione Firebase completa.",
    ),
    FluidLicense(
        name = "Google Play services, Firebase Cloud Messaging",
        author = "Google LLC",
        licence = "Android Software Development Kit License",
        url = "https://developer.android.com/studio/terms",
        role = "Accesso opzionale con Google e notifiche push, distribuiti ai sensi del permesso GPL-3.0 § 7.",
    ),
    FluidLicense(
        name = "play-services-wearable 20.0.1",
        author = "Google LLC",
        licence = "Android Software Development Kit License",
        url = "https://developer.android.com/studio/terms",
        role = "Wear OS Data Layer · GPL-3.0 § 7",
    ),
)

/**
 * Le opere di terzi che lo Store porta nell'APK oltre a `FluidEngineLicenses` e `FluidQrLicenses`, più l'engine stesso. Identificativi di
 * licenza in inglese e ruoli in italiano, coerenti con `FluidEngineLicenses` e `FluidQrLicenses`.
 */
val StoreThirdPartyLicenses: List<FluidLicense> = listOf(
    FluidLicense(
        name = "Fluid Engine",
        author = "Alessio Pampaloni",
        licence = if (BuildConfig.GOOGLE_LIBRARIES) "GPL-3.0 with section 7 additional permission" else "GPL-3.0",
        url = "https://www.gnu.org/licenses/gpl-3.0.html",
        sourceUrl = "https://github.com/Casual76/fluid-engine/tree/v4.0.0-r39.4",
        role = "Le fondamenta condivise delle app Pampa: design system, vetro, pagine, trasferimenti, account e notifiche.",
    ),
    FluidLicense(
        name = "AndroidX, Jetpack Compose, WorkManager",
        author = "The Android Open Source Project",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Interfaccia utente, navigazione, archiviazione e controlli periodici in background.",
    ),
    FluidLicense(
        name = "Protocol Buffers (in DataStore)",
        author = "Google Inc.",
        licence = "BSD-3-Clause",
        url = "https://github.com/protocolbuffers/protobuf/blob/main/LICENSE",
        sourceUrl = "https://github.com/protocolbuffers/protobuf",
        role = "Formato con cui le impostazioni si salvano sul dispositivo.",
    ),
    FluidLicense(
        name = "CameraX",
        author = "The Android Open Source Project",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Anteprima e acquisizione fotocamera per la scansione dei codici QR.",
    ),
    FluidLicense(
        name = "libadb-android 3.0.0",
        author = "Muntashir Al-Islam, Cameron Gutman",
        licence = "Apache-2.0 (dual GPL-3.0-or-later), BSD-3-Clause",
        sourceUrl = "https://github.com/Casual76/Pampa-store-src/tree/master/LICENSES/adb",
        url = "https://github.com/MuntashirAkon/libadb-android/tree/3.0.0",
        role = "Protocollo ADB per la prima installazione dello Store sull’orologio.",
    ),
    FluidLicense(
        name = "SPAKE2 Android 2.2.1",
        author = "Muntashir Al-Islam, Google e collaboratori",
        licence = "LGPL-3.0, ISC",
        sourceUrl = "https://github.com/Casual76/Pampa-store-src/blob/master/LICENSES/adb/spake2-android-2.2.1-src.tar.gz",
        url = "https://github.com/Casual76/Pampa-store-src/tree/master/LICENSES/adb",
        role = "Abbinamento con codice. Sorgenti e istruzioni per la sostituzione nel repository dello Store.",
    ),
    FluidLicense(
        name = "Bouncy Castle",
        author = "The Legion of the Bouncy Castle Inc.",
        licence = "MIT-style Bouncy Castle License",
        url = "https://www.bouncycastle.org/license.html",
        role = "Crittografia per la custodia E2E, Persone e Chat. La versione 1.85.2 genera anche il certificato temporaneo per ADB.",
    ),
    FluidLicense(
        name = "Kotlin, kotlinx.coroutines, kotlinx.serialization",
        author = "JetBrains s.r.o.",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Linguaggio, concorrenza e serializzazione del catalogo e dei protocolli.",
    ),
    FluidLicense(
        name = "Ktor",
        author = "JetBrains s.r.o.",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Client di rete per catalogo, manifest e scaricamento APK.",
    ),
    FluidLicense(
        name = "OkHttp, Okio",
        author = "Square, Inc.",
        licence = "Apache License 2.0",
        url = "https://github.com/square/okhttp",
        role = "Motore HTTP/TLS sottostante alle connessioni sicure di rete.",
    ),
    FluidLicense(
        name = "SLF4J",
        author = "QOS.ch",
        licence = "MIT License",
        url = "https://www.slf4j.org/license.html",
        role = "Facciata di logging usata dai moduli di rete.",
    ),
    FluidLicense(
        name = "Coil",
        author = "Coil Contributors",
        licence = "Apache License 2.0",
        url = "https://www.apache.org/licenses/LICENSE-2.0",
        role = "Caricamento e cache delle icone e delle schermate delle app.",
    ),
) + if (BuildConfig.GOOGLE_LIBRARIES) GoogleLibraryLicenses else emptyList()
