package com.pampa.store.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.InstallEvent
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class ApkIntegrityTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun acceptsKnownHashAndPrefixedUppercaseHash() {
        val file = folder.newFile("example.apk").apply { writeText("abc") }
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, sha256Hex(file))
        verifyApkFileMetadata(file, 3L, expected)
        verifyApkFileMetadata(file, expectedSha256 = "  SHA256:${expected.uppercase()}  ")
        verifyApkFileMetadata(file)
    }

    @Test
    fun rejectsIncorrectAndMalformedHashesAndIncorrectSize() {
        val file = folder.newFile("example.apk").apply { writeText("abc") }
        assertThrows(IllegalArgumentException::class.java) {
            verifyApkFileMetadata(file, expectedSha256 = "0".repeat(64))
        }
        for (invalid in listOf("sha256:abc", "g".repeat(64), "0".repeat(63), "0".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) {
                verifyApkFileMetadata(file, expectedSha256 = invalid)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { verifyApkFileMetadata(file, 2L) }
    }

    @Test
    fun rejectsMissingEmptyAndNonRegularFiles() {
        val empty = folder.newFile("empty.apk")
        for (file in listOf(empty, File(folder.root, "missing.apk"), folder.root)) {
            assertThrows(IllegalArgumentException::class.java) { verifyApkFileMetadata(file) }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ApkArchiveValidationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    @Config(sdk = [26, 32, 35])
    fun laLetturaChiedeAdAndroidFeatureEMetadati() {
        val pm = ApplicationProvider.getApplicationContext<Context>().packageManager
        var flags = 0
        val expected = PackageInfo()
        val actual = pm.archivePackageInfo("esempio.apk") { path, requested ->
            assertEquals("esempio.apk", path)
            flags = requested
            expected
        }
        assertEquals(expected, actual)
        assertTrue(flags and PackageManager.GET_META_DATA != 0)
        assertTrue(flags and PackageManager.GET_CONFIGURATIONS != 0)
    }

    @Test
    @Config(sdk = [32, 35])
    fun rifiutaAncheUnSoloMarcatoreWearConHashCorretto() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = folder.newFile("wear.apk").apply { writeText("abc") }
        val manager = shadowOf(context.packageManager)
        val service = AndroidAppService(context)
        val pkg = "dev.pampa.fluidify"
        val feature = FeatureInfo().apply { name = PackageManager.FEATURE_WATCH; flags = 0 }
        val marker = ApplicationInfo().apply {
            metaData = Bundle().apply { putBoolean("com.pampa.store.WEAR_APK", true) }
        }
        for (apk in listOf(
            PackageInfo().apply { reqFeatures = arrayOf(feature) },
            PackageInfo().apply { applicationInfo = marker },
            PackageInfo().apply {
                applicationInfo = ApplicationInfo().apply {
                    metaData = Bundle().apply { putBoolean("com.google.android.wearable.standalone", false) }
                }
            },
        )) {
            apk.packageName = pkg
            manager.setPackageArchiveInfo(file.absolutePath, apk)
            val result = service.validateApk(file, pkg, expectedSha256 = sha256Hex(file))
            assertTrue(result.exceptionOrNull()?.message?.contains("orologio") == true)
        }
    }

    @Test
    fun ancheInstallazioneDirettaRifiutaPrimaDiAprireLaSessione() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = folder.newFile("wear.apk").apply { writeText("abc") }
        val manager = shadowOf(context.packageManager)
        manager.setCanRequestPackageInstalls(true)
        val pkg = "dev.pampa.fluidify"
        manager.setPackageArchiveInfo(file.absolutePath, PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply {
                metaData = Bundle().apply { putBoolean("com.pampa.store.WEAR_APK", false) }
            }
        })
        val event = AppInstaller(context).install(file, pkg).first { it !is InstallEvent.Preparing }
        assertTrue(event is InstallEvent.Failure && event.code == "watch_apk" && event.message.contains("orologio"))
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test
    fun dopoLaVerificaAccettaStessoCodiceONuovoMaNonUnRitornoIndietro() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = folder.newFile("example.apk").apply { writeText("abc") }
        val manager = shadowOf(context.packageManager)
        val service = AndroidAppService(context)
        fun apk(code: Long) = PackageInfo().apply {
            packageName = "dev.pampa.example"
            versionName = "1.2.0"
            longVersionCode = code
        }
        manager.installPackage(apk(7))
        fun check(code: Long, expected: Long?) = apk(code).let {
            manager.setPackageArchiveInfo(file.absolutePath, it)
            service.validateApk(file, it.packageName, it.versionName, 3L, sha256Hex(file), expected)
        }
        assertTrue(check(7, 7).isSuccess)
        assertTrue(check(8, 8).isSuccess)
        assertTrue(check(6, null).isFailure)
        assertTrue(check(7, 8).isFailure)
    }

    @Test
    fun validatesAndroidPackageAndVersionAfterCheckingFileMetadata() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = folder.newFile("example.apk").apply { writeText("abc") }
        val manager = shadowOf(context.packageManager)
        val service = AndroidAppService(context)
        assertTrue(service.validateApk(file, "dev.pampa.example").isFailure)

        manager.setPackageArchiveInfo(file.absolutePath, PackageInfo().apply {
            packageName = "dev.pampa.example"
            versionName = "v1.4.0-beta.2"
        })
        val result = service.validateApk(file, "dev.pampa.example", "1.4.0-beta.2", 3L, sha256Hex(file))
        assertEquals("dev.pampa.example", result.getOrThrow().packageName)
        assertTrue(service.validateApk(file, "dev.pampa.other").isFailure)
        assertTrue(service.validateApk(file, "dev.pampa.example", "1.4.0-beta.1").isFailure)
        assertTrue(service.validateApk(file, "dev.pampa.example", expectedSizeBytes = 4L).isFailure)
        assertTrue(service.validateApk(file, "", "v1.4.0-beta.2").isSuccess)
        assertTrue(service.validateApk(file, "dev.pampa.example", "").isSuccess)

        manager.setPackageArchiveInfo(file.absolutePath, PackageInfo().apply { packageName = "dev.pampa.example" })
        assertTrue(service.validateApk(file, "dev.pampa.example", "1.4.0-beta.2").isSuccess)

        // Equivalenza SemVer senza sha256 (`beta2` == `beta.2`, `+build` ignorato).
        manager.setPackageArchiveInfo(file.absolutePath, PackageInfo().apply {
            packageName = "dev.pampa.example"
            versionName = "1.4.0-beta2+35"
        })
        assertTrue(service.validateApk(file, "dev.pampa.example", "1.4.0-beta.2").isSuccess)

        // Con sha256 verificato crittograficamente, un override della versione nel manifest non causa falsi rifiuti,
        // mentre un packageName errato viene comunque respinto.
        manager.setPackageArchiveInfo(file.absolutePath, PackageInfo().apply {
            packageName = "dev.pampa.example"
            versionName = "1.4.0"
        })
        assertTrue(service.validateApk(file, "dev.pampa.example", "1.4.0-beta.1", 3L, sha256Hex(file)).isSuccess)
        assertTrue(service.validateApk(file, "dev.pampa.other", "1.4.0-beta.1", 3L, sha256Hex(file)).isFailure)

        // I download devono stare in memoria interna privata `noBackupFilesDir`, mai in external storage.
        assertTrue(service.downloadsDirectory().canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath))
    }
}
