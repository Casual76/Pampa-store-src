package com.pampa.store.wear.protocol

/** Identità comuni ai due Store. Nessuna impronta di prova viene dal catalogo o dal protocollo. */
class WatchTrust private constructor(
    private val suffixes: Set<String>,
    private val pins: Map<String, Set<String>>,
) {
    /** Solo per la ricerca. Un nome normalizzato non è un'autorizzazione a installare. */
    fun catalogPackageName(packageName: String): String? {
        val base = if (suffixes.isEmpty()) packageName else {
            val suffix = suffixes.firstOrNull(packageName::endsWith) ?: return null
            packageName.removeSuffix(suffix)
        }
        return base.takeIf { it in repositories }
    }

    fun matchesRepository(packageName: String, owner: String, repository: String): Boolean =
        owner == "Casual76" && repositories[catalogPackageName(packageName)] == repository

    /** Il solo repository da cui leggere e scaricare un pacchetto. */
    fun repository(packageName: String): RepositoryRef? =
        repositories[catalogPackageName(packageName)]?.let { RepositoryRef("Casual76", it) }

    /** Sul polso usare il nome completo e tutti i firmatari correnti letti dall'APK. */
    fun matches(packageName: String, signers: List<String>): Boolean {
        if (catalogPackageName(packageName) == null) return false
        val expected = pins[packageName] ?: return false
        return expected.isNotEmpty() && signers.size == expected.size &&
            signers.map { it.lowercase() }.toSet() == expected
    }

    companion object {
        const val STORE_PACKAGE = "com.pampa.store"

        // apksigner verify --print-certs sugli APK telefono pubblicati da Casual76, 15/12/2026.
        private const val PAMPA = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
        private val repositories = mapOf(
            STORE_PACKAGE to "Pampa-store", // 1.9.1
            "dev.antigravity.classevivaexpressive" to "classeviva-expressive", // 7.17.1
            "dev.pampa.fluidify" to "Fluidify", // 2.1.0-beta.7 e 2.0.1
            "dev.pampa.fluidweather" to "FluidWeather", // 2.2.0-beta.1 e 2.1.3
            "dev.pampa.pampai" to "PampAI", // 1.4.0
        )
        val published = WatchTrust(emptySet(), repositories.mapValues { setOf(PAMPA) })
        val preview = WatchTrust(emptySet(), emptyMap())

        /** Iniettare solo dati costanti del source set di prova dell'app chiamante. */
        fun testing(suffixes: Set<String>, pins: Map<String, Set<String>>): WatchTrust {
            require(suffixes.isNotEmpty() && suffixes.all { it.matches(Regex("\\.[a-z][a-z0-9]*")) })
            val local = pins.mapValues { (_, signers) -> signers.map { it.lowercase() }.toSet() }
            require(local.values.all { keys -> keys.all { it != PAMPA && it.matches(Regex("[a-f0-9]{64}")) } })
            return WatchTrust(suffixes.toSet(), local)
        }
    }
}
