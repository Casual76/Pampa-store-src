package com.pampa.store.data

import com.pampa.store.BuildConfig

/** La variante dello Store sceglie una sola lista. Il catalogo non può aggiungere pacchetti o chiavi. */
class WatchTrust private constructor(private val testBuild: Boolean) {
    /** Identità per cercare la voce del catalogo. Il controllo della firma usa sempre il nome completo. */
    fun catalogPackageName(packageName: String): String? {
        if (!testBuild) return packageName.takeIf { it in publishedPins }
        val suffix = testSuffixes.firstOrNull(packageName::endsWith) ?: return null
        return packageName.removeSuffix(suffix).takeIf { it in publishedPins }
    }

    fun matches(packageName: String, signers: List<String>): Boolean {
        if (catalogPackageName(packageName) == null) return false
        val expected = (if (testBuild) testPins else publishedPins)[packageName] ?: return false
        return expected.isNotEmpty() && signers.size == expected.size &&
            signers.map { it.lowercase() }.toSet() == expected
    }

    companion object {
        // apksigner verify --print-certs sugli APK telefono pubblicati da Casual76, 15/12/2026.
        // Le versioni sono nei nomi degli asset. Anche le due beta hanno lo stesso certificato.
        private const val PAMPA = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
        private val publishedPins = mapOf(
            "com.pampa.store" to setOf(PAMPA), // pampa-store-1.9.1.apk
            "dev.antigravity.classevivaexpressive" to setOf(PAMPA), // classeviva-expressive-7.17.1.apk
            "dev.pampa.fluidify" to setOf(PAMPA), // fluidify-2.1.0-beta.7.apk e fluidify-2.0.1.apk
            "dev.pampa.fluidweather" to setOf(PAMPA), // fluidweather-2.2.0-beta.1.apk e fluidweather-2.1.3.apk
            "dev.pampa.pampai" to setOf(PAMPA), // pampai-1.4.0.apk
        )

        private val testSuffixes = listOf(".debug", ".dev", ".e4")
        private val testPins = if (BuildConfig.DEBUG) {
            // Impronte locali del PC di sviluppo e della VM. Ogni chiave vale solo per le varianti indicate.
            val pc = "d7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e"
            val vm = "f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe"
            mapOf(
                "dev.pampa.fluidify.e4" to setOf(pc),
                "dev.pampa.fluidweather.debug" to setOf(vm),
                "com.pampa.store.debug" to setOf(vm),
                // ClasseViva Expressive e PampAI restano senza chiavi di prova fino alla conferma delle app.
            )
        } else {
            emptyMap()
        }

        internal val published = WatchTrust(testBuild = false)
        val current = if (BuildConfig.DEBUG) WatchTrust(testBuild = true) else published
    }
}
