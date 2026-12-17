package com.pampa.store.watch.adb

import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearRelease
import org.junit.Assert.*
import org.junit.Test

class StoreArchiveTest {
    private val digest = "a".repeat(64)
    private val pkg = "com.pampa.store.debug"
    private val trust = WatchTrust.testing(setOf(".debug"), mapOf(pkg to setOf(digest)))
    private val release = WearRelease(versionCode = 4, minSdk = 33, targetSdk = 36)
    private val valid = StoreArchive(pkg, listOf(digest), 4, 33, 36, emptySet(), watch = true, marked = true)

    @Test fun `solo lo Store della variante selezionata firmato con la chiave ammessa`() {
        assertTrue(valid.matches(pkg, release, trust))
        for (apk in listOf(valid.copy(packageName = "com.pampa.store"), valid.copy(signers = emptyList()),
            valid.copy(signers = listOf("b".repeat(64))), valid.copy(signers = listOf(digest, digest)),
            valid.copy(version = 3), valid.copy(minSdk = 34), valid.copy(targetSdk = 34), valid.copy(marked = false),
            valid.copy(watch = false), valid.copy(abis = setOf("arm64-v8a")))) {
            assertFalse(apk.toString(), apk.matches(pkg, release, trust))
        }
        val app = "dev.pampa.fluidweather.debug"
        assertFalse(valid.copy(packageName = app).matches(app, release,
            WatchTrust.testing(setOf(".debug"), mapOf(app to setOf(digest)))))
    }
}
