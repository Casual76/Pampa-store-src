import java.net.URI
import java.net.URISyntaxException
import java.util.Properties
import org.gradle.api.GradleException
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf(File::exists)?.inputStream()?.use(::load)
}

fun releaseProperty(propertyName: String, envName: String): String? =
    localProperties.getProperty(propertyName)?.trim()?.takeIf(String::isNotBlank)
        ?: System.getenv(envName)?.trim()?.takeIf(String::isNotBlank)

val releaseStoreFile = releaseProperty("pampa.release.storeFile", "PAMPA_RELEASE_STORE_FILE")
val releaseStorePassword = releaseProperty("pampa.release.storePassword", "PAMPA_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = releaseProperty("pampa.release.keyAlias", "PAMPA_RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseProperty("pampa.release.keyPassword", "PAMPA_RELEASE_KEY_PASSWORD")
fun validateAccountBaseUrl(raw: String): String {
    val candidate = raw.trim().trimEnd('/')
    val uri = try {
        URI(candidate).parseServerAuthority()
    } catch (e: URISyntaxException) {
        throw GradleException("pampa.account.baseUrl / PAMPA_ACCOUNT_BASE_URL non valido: '$raw'", e)
    }
    val valid = "https".equals(uri.scheme, ignoreCase = true) &&
        uri.host != null &&
        uri.rawUserInfo == null &&
        uri.rawQuery == null &&
        uri.rawFragment == null &&
        !uri.rawAuthority.endsWith(':') &&
        (uri.port == -1 || uri.port in 1..65535)
    if (!valid) {
        throw GradleException(
            "pampa.account.baseUrl / PAMPA_ACCOUNT_BASE_URL deve essere un URL HTTPS valido senza credenziali, query o frammento: '$raw'",
        )
    }
    return "https" + uri.toASCIIString().substring(uri.scheme.length)
}

val accountBaseUrl = releaseProperty("pampa.account.baseUrl", "PAMPA_ACCOUNT_BASE_URL")
    ?.let(::validateAccountBaseUrl)
    ?: "https://account.pampa-apps.com"
// Le librerie di Google che non sono libere (Play services, googleid, Firebase): fuori da ogni build finché `engine-ui` porta codice GPL
// di LibrePods, che il permesso della GPL-3.0 § 7 non copre. `-Ppampa.googleLibraries=true` le rimette, per lavorarci.
val googleLibraries = providers.gradleProperty("pampa.googleLibraries").orNull.toBoolean()
val googleWebClientId = releaseProperty("pampa.google.webClientId", "PAMPA_GOOGLE_WEB_CLIENT_ID").orEmpty()
val fcmAppId = releaseProperty("pampa.fcm.appId", "PAMPA_FCM_APP_ID").orEmpty()
val fcmApiKey = releaseProperty("pampa.fcm.apiKey", "PAMPA_FCM_API_KEY").orEmpty()
val fcmProjectId = releaseProperty("pampa.fcm.projectId", "PAMPA_FCM_PROJECT_ID").orEmpty()
val fcmSenderId = releaseProperty("pampa.fcm.senderId", "PAMPA_FCM_SENDER_ID").orEmpty()

fun String.asBuildConfigString(): String =
    "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { !it.isNullOrBlank() }

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.kotlinSerialization)
}

// Le passkey vere vogliono la firma dichiarata sul sito: per quella prova anche la variante di sviluppo usa la chiave di rilascio.
val debugWithReleaseKey = providers.gradleProperty("pampa.debugWithReleaseKey").orNull == "true"
val qaRelease = providers.gradleProperty("pampa.qaReleaseAsDebugId").orNull == "true"

android {
    namespace = "com.pampa.store"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pampa.store"
        minSdk = 26
        targetSdk = 36
        versionCode = 37
        versionName = "2.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        buildConfigField("String", "ACCOUNT_BASE_URL", accountBaseUrl.asBuildConfigString())
        buildConfigField("boolean", "GOOGLE_LIBRARIES", googleLibraries.toString())
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", googleWebClientId.takeIf { googleLibraries }.orEmpty().asBuildConfigString())
        buildConfigField("String", "FCM_APP_ID", fcmAppId.takeIf { googleLibraries }.orEmpty().asBuildConfigString())
        buildConfigField("String", "FCM_API_KEY", fcmApiKey.takeIf { googleLibraries }.orEmpty().asBuildConfigString())
        buildConfigField("String", "FCM_PROJECT_ID", fcmProjectId.takeIf { googleLibraries }.orEmpty().asBuildConfigString())
        buildConfigField("String", "FCM_SENDER_ID", fcmSenderId.takeIf { googleLibraries }.orEmpty().asBuildConfigString())
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = rootProject.file(checkNotNull(releaseStoreFile))
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            if (debugWithReleaseKey) {
                if (!hasReleaseSigning) throw GradleException("pampa.debugWithReleaseKey vuole pampa.release.* in local.properties")
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (qaRelease) {
                proguardFiles("watch-qa.pro")
                applicationIdSuffix = ".debug"
                versionNameSuffix = "-r8qa"
                signingConfig = signingConfigs.getByName("debug")
            } else if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    // La release pubblica non compila la fonte locale. Nella QA manca del tutto il download ADB.
    sourceSets.getByName("debug").java.srcDir("src/localWatch/kotlin")
    sourceSets.getByName("release").java.srcDir(if (qaRelease) "src/localWatch/kotlin" else "src/publishedWatch/kotlin")
    sourceSets.getByName("main").java.srcDir(if (googleLibraries) "src/google/kotlin" else "src/noGoogle/kotlin")
    sourceSets.getByName("test").java.srcDir("src/watchTest/kotlin")
    sourceSets.getByName("androidTest").java.srcDir("src/watchTest/kotlin")
    if (qaRelease) {
        testBuildType = "release"
        sourceSets.getByName("testRelease").java.srcDir("src/testQa/kotlin")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Le prove Robolectric della UI disegnano il vetro vero (GraphicsMode.NATIVE): 512 MB, il tetto di
        // serie di Gradle, non bastano a tenere le schermate di vetro di una suite intera.
        unitTests.all { it.maxHeapSize = "2048m" }
        animationsDisabled = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        // local.properties is intentionally untracked and can contain Windows-native paths.
        disable += "PropertyEscape"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

// engine-ui exposes the legacy Material icon set. Store and its engine modules use FluidIcons.
configurations.configureEach {
    exclude(group = "androidx.compose.material", module = "material-icons-extended")
}

dependencies {
    if (googleLibraries) {
        implementation("com.google.android.gms:play-services-wearable:20.0.1")
        implementation(project(":engine-auth-google"))
        implementation(project(":engine-push-fcm"))
    }
    implementation(project(":wear-protocol"))
    testImplementation(testFixtures(project(":wear-protocol")))
    // Solo sul telefono. SPAKE2 2.2.1 ha i segmenti ELF a 16 KiB, bcprov è comune con engine-account.
    implementation("com.github.MuntashirAkon:libadb-android:3.0.0") {
        exclude(group = "com.github.MuntashirAkon.spake2-java", module = "android")
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    }
    implementation("com.github.MuntashirAkon.spake2-java:spake2-android:2.2.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.85.2")
    implementation(project(":engine-foundation"))
    implementation(project(":engine-ui"))
    implementation(project(":engine-storage"))
    implementation(project(":engine-net"))
    implementation(project(":engine-config"))
    implementation(project(":engine-update"))
    // I tipi dei tool e il bridge: lo Store espone i suoi strumenti a PampAI/Aria.
    implementation(project(":engine-ai"))
    implementation(project(":engine-ai-bridge"))
    // Hub Pampa Account, sicurezza, persone, chat, campanello, QR, trasferimenti e notifiche (4.0 R35).
    implementation(project(":engine-vault"))
    implementation(project(":engine-security"))
    implementation(project(":engine-auth"))
    implementation(project(":engine-sync"))
    implementation(project(":engine-account"))
    implementation(project(":engine-account-sync"))
    implementation(project(":engine-account-host"))
    implementation(project(":engine-account-ui"))
    implementation(project(":engine-people"))
    implementation(project(":engine-qr"))
    implementation(project(":engine-transfer"))
    implementation(project(":engine-notify"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.material3)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.ktor)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    testImplementation(platform(libs.compose.bom))
    testImplementation(project(":engine-account-testing"))
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation("androidx.work:work-testing:${libs.versions.work.get()}")
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    if (qaRelease) add("testReleaseImplementation", "com.android.tools.build:apksig:${libs.versions.agp.get()}")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.compose.ui.test.junit4)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}

if (qaRelease) {
    // Solo la QA firmata VM richiede per questa prova anche l'APK Wear minificato.
    val wearApk = rootProject.file("wear/build/outputs/apk/release/wear-release.apk")
    tasks.withType<Test>().matching { it.name == "testReleaseUnitTest" }.configureEach {
        dependsOn(":wear:assembleRelease")
        inputs.file(wearApk)
        systemProperty("pampa.watchTestApk", wearApk.absolutePath)
    }
}

if (googleLibraries) {
    androidComponents.onVariants { it.sources.manifests.addStaticManifestFile("src/google/AndroidManifest.xml") }
} else {
    // Una dipendenza nuova può riportarne una senza che nessuno se ne accorga: la release si ferma prima di compilare.
    val nonFree = listOf(
        "com.google.android.gms", "com.google.firebase", "com.google.mlkit", "com.google.ar", "com.google.android.libraries",
        "com.google.android.datatransport", "com.google.android.play", "com.google.android.ump", "com.google.android.odml", "com.google.android.recaptcha",
        "com.android.billingclient", "androidx.credentials:credentials-play-services-auth",
    )
    val checkFreeLibraries = tasks.register("checkFreeLibraries") {
        val modules = configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent }.map { root ->
            val seen = linkedSetOf<ResolvedComponentResult>()
            fun visit(component: ResolvedComponentResult) {
                if (seen.add(component)) component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { visit(it.selected) }
            }
            visit(root)
            seen.mapNotNull { it.moduleVersion?.toString() }.sorted()
        }
        inputs.property("modules", modules)
        doLast {
            val found = modules.get().filter { module -> nonFree.any { module.startsWith("$it:") || module.startsWith("$it.") } }
            if (found.isNotEmpty()) throw GradleException("Librerie di Google non libere nella release: $found")
            logger.lifecycle("Nessuna libreria di Google non libera fra ${modules.get().size} moduli della release.")
        }
    }
    tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkFreeLibraries) }
}

tasks.register("verifyReleaseSigning") {
    group = "verification"
    description = "Verifica che la configurazione di firma release sia completa."
    doLast {
        if (!hasReleaseSigning) {
            throw GradleException(
                "Configura pampa.release.storeFile, storePassword, keyAlias e keyPassword " +
                    "oppure le equivalenti variabili PAMPA_RELEASE_*.",
            )
        }
        val keyStore = rootProject.file(checkNotNull(releaseStoreFile))
        if (!keyStore.exists()) {
            throw GradleException("Keystore release non trovato: ${keyStore.absolutePath}")
        }
    }
}
