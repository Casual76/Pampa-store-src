pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter {
                includeModule("com.github.MuntashirAkon", "libadb-android")
                includeModule("com.github.MuntashirAkon.spake2-java", "spake2-android")
            }
        }
    }
}

rootProject.name = "PampaStore"

include(":app", ":wear", ":wear-probe")
include(":wear-protocol")

// fluid-engine (inizio)
val engineDir = file("engine")
check(engineDir.exists()) {
    "Fluid Engine non trovato. Esegui git submodule update --init --recursive."
}

listOf(
    "engine-foundation",
    "engine-ui",
    "engine-storage",
    "engine-net",
    "engine-config",
    "engine-update",
    "engine-ai",
    "engine-ai-bridge",
    "engine-vault",
    "engine-security",
    "engine-auth",
    "engine-auth-google",
    "engine-sync",
    "engine-account",
    "engine-account-sync",
    "engine-account-host",
    "engine-account-ui",
    "engine-people",
    "engine-push-fcm",
    "engine-qr",
    "engine-transfer",
    "engine-notify",
    "engine-account-testing",
    "engine-wear-sync",
    "engine-wear",
).forEach { moduleName ->
    include(":$moduleName")
    project(":$moduleName").projectDir = engineDir.resolve(moduleName)
}
// fluid-engine (fine)
