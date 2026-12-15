plugins {
    alias(libs.plugins.androidApplication)
}

android {
    namespace = "com.pampa.store.wearprobe"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pampa.store.wearprobe"
        minSdk = 33
        targetSdk = 36
    }
    flavorDimensions += "versione"
    productFlavors {
        create("v1") {
            dimension = "versione"
            versionCode = 1
            versionName = "1"
        }
        create("v2") {
            dimension = "versione"
            versionCode = 2
            versionName = "2"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
}
