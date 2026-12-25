package com.pampa.store.wear.protocol

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Le regole complete sono provate in :app (WatchCatalogTest, WatchDownloadTest, WatchDeliveryTest), dove sono nate.
class PublishedCatalogTest {
    @get:Rule val folder = TemporaryFolder()
    private val pkg = "dev.pampa.fluidify"
    private val repository = RepositoryRef("Casual76", "Fluidify")
    private val release = WearRelease("2.1", 7, 33, 36, listOf("arm64-v8a"), "stable-v2.1", "app-wear.apk", 4, "ab".repeat(32))

    @Test fun `il repository del manifest vale solo se configurato`() {
        val entry = StoreIndexEntry("a", "Casual76", "Fluidify", ref = "master")
        assertEquals("https://raw.githubusercontent.com/Casual76/Fluidify/master/manifest.json", entry.repository().rawUrl())
        assertEquals(entry.repository(), entry.distribution(RepositoryRef()))
        assertEquals(entry.repository(), entry.distribution(RepositoryRef(repoOwner = "Casual76")))
        assertEquals(RepositoryRef("Casual76", "PampAI"), entry.distribution(RepositoryRef("Casual76", "PampAI")))
    }

    @Test fun `una voce ferma a un commit vale solo per gli Store di prima`() {
        fun url(ref: String) = StoreIndexEntry("a", "Casual76", "Fluidify", ref = ref).repository().rawUrl()
        val root = "https://raw.githubusercontent.com/Casual76/Fluidify"
        assertEquals("$root/HEAD/manifest.json", url("c6162addeae721d0ef33843c34b13a686b52e21a"))
        assertEquals("$root/main/manifest.json", url(""))
        assertEquals("Un nome di ramo resta un ramo", "$root/c6162add/manifest.json", url("c6162add"))
    }

    @Test fun `ogni pacchetto ha il solo repository che la tabella ammette`() {
        for (name in listOf(WatchTrust.STORE_PACKAGE, pkg, "dev.pampa.pampai")) {
            val home = checkNotNull(WatchTrust.published.repository(name))
            assertEquals(true, WatchTrust.published.matchesRepository(name, home.repoOwner, home.repoName))
        }
        assertEquals(repository, WatchTrust.published.repository(pkg))
        assertNull(WatchTrust.published.repository("$pkg.debug"))
        assertNull(WatchTrust.published.repository("altro.app"))
    }

    @Test fun `solo i pacchetti Pampa ripetuti sono un conflitto`() {
        assertEquals(setOf(pkg), duplicateWatchPackages(listOf(pkg, "altro.app", pkg, "altro.app", WatchTrust.STORE_PACKAGE)))
        assertEquals(emptySet<String>(), duplicateWatchPackages(listOf("$pkg.debug", "$pkg.debug")))
    }

    @Test fun `sdk e architettura si guardano prima di scaricare`() {
        assertEquals(Reason.SDK, release.problemOn(32, listOf("arm64-v8a")))
        assertEquals(Reason.ABI, release.problemOn(36, listOf("armeabi-v7a")))
        assertNull(release.problemOn(33, listOf("armeabi-v7a", "arm64-v8a")))
        assertNull(release.copy(abis = emptyList()).problemOn(33, listOf("x86")))
    }

    @Test fun `la scelta usa il canale del protocollo e un profilo di prova resta solo da vedere`() {
        val beta = release.copy(version = "2.2", versionCode = 8)
        val info = WearInfo(pkg, listOf("825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"), release, beta)
        fun read(channel: ReleaseChannel, trust: WatchTrust = WatchTrust.published) =
            info.publishedRelease(pkg, repository, channel, trust)
        assertEquals(WatchReleaseResult.Valid(release), read(ReleaseChannel.STABLE))
        assertEquals(WatchReleaseResult.Valid(beta), read(ReleaseChannel.BETA))
        assertEquals(WatchReleaseResult.DisplayOnly(release), read(ReleaseChannel.STABLE, WatchTrust.preview))
        assertEquals(WatchReleaseResult.Invalid(WatchProblem.DUPLICATE),
            info.copy(duplicatePackage = true).publishedRelease(pkg, repository, ReleaseChannel.STABLE, WatchTrust.published))
    }

    @Test fun `la copia si ferma al controllo e ai byte attesi`() {
        val target = folder.newFile()
        val bytes = byteArrayOf(1, 2, 3, 4)
        val progress = mutableListOf<Float>()
        bytes.inputStream().writeApk(target, 4, {}, progress::add)
        assertEquals(bytes.toList(), target.readBytes().toList())
        assertEquals(listOf(1f), progress)
        for (expected in listOf(3L, 5L)) {
            val error = assertThrows(DeliveryFailure::class.java) { bytes.inputStream().writeApk(target, expected, {}, {}) }
            assertEquals(Reason.SIZE, error.reason)
        }
        assertThrows(CancellationException::class.java) {
            bytes.inputStream().writeApk(target, 4, { throw CancellationException() }, {})
        }
        // Un guasto della rete resta un IOException: lo traduce downloadApk, non la copia.
        val broken = object : java.io.InputStream() { override fun read(): Int = throw IOException() }
        assertThrows(IOException::class.java) { broken.writeApk(target, 4, {}, {}) }
    }
}
