import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.kotlinSerialization)
}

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
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { !it.isNullOrBlank() }

android {
    namespace = "com.pampa.store.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pampa.store"
        minSdk = 33
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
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
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (providers.gradleProperty("pampa.qaReleaseAsDebugId").orNull == "true") {
                applicationIdSuffix = ".debug"
                versionNameSuffix = "-r8qa"
                signingConfig = signingConfigs.getByName("debug")
            } else if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric su API 36 usa SharedSecrets per ApplicationSharedMemory.
        unitTests.all { it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED") }
    }
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.packaging.dex.useLegacyPackaging.set(true)
        // Solo per provare l'aggiornamento dello Store stesso sul polso.
        val version = providers.gradleProperty("pampa.wear.debugVersionCode").orNull?.toInt()
        if (version != null) variant.outputs.forEach { it.versionCode.set(version) }
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":wear-protocol"))
    implementation(project(":engine-wear"))
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(testFixtures(project(":wear-protocol")))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
