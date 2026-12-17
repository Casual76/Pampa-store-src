import java.util.Random

plugins {
    alias(libs.plugins.androidApplication)
}

// Due app vuote per provare lo Store sull'orologio. I pacchetti sono ammessi solo dalle sue build di prova.
android {
    namespace = "com.pampa.store.wearprobe"
    compileSdk = 36

    defaultConfig {
        minSdk = 33
        targetSdk = 36
    }
    flavorDimensions += listOf("app", "versione")
    productFlavors {
        create("a") {
            dimension = "app"
            applicationId = "dev.pampa.fluidweather.dev"
            manifestPlaceholders["nome"] = "Prova Store A"
        }
        create("b") {
            dimension = "app"
            applicationId = "dev.antigravity.classevivaexpressive.dev"
            manifestPlaceholders["nome"] = "Prova Store B"
        }
        for (number in 1..5) create("v$number") {
            dimension = "versione"
            versionCode = number
            versionName = "$number"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

/** Byte che non si comprimono, per avere il tempo di interrompere un invio e misurarne la velocità. */
abstract class Ballast : DefaultTask() {
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun write() {
        val bytes = ByteArray(24 * 1024 * 1024)
        Random(24).nextBytes(bytes)
        output.file("ballast.bin").get().asFile.writeBytes(bytes)
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
    for (heavy in listOf("aV2Debug", "bV3Debug")) onVariants(selector().withName(heavy)) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(tasks.register<Ballast>("${heavy}Ballast"), Ballast::output)
    }
}
