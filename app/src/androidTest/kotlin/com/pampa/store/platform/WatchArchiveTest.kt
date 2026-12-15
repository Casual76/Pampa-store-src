package com.pampa.store.platform

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.pampa.store.data.InstallEvent
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchArchiveTest {
    @Test
    fun androidLeggeEntrambiIMarcatoriENonApreSessioni() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val pm = context.packageManager
        val apk = File(instrumentation.context.applicationInfo.sourceDir)
        val info = requireNotNull(pm.archivePackageInfo(apk.absolutePath))
        assertTrue(info.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH })
        assertTrue(info.applicationInfo?.metaData?.getBoolean("com.pampa.store.WEAR_APK") == true)
        val before = pm.packageInstaller.mySessions.map { it.sessionId }
        val refusal = AndroidAppService(context).validateApk(apk, info.packageName)
        assertTrue(refusal.exceptionOrNull() is WatchApkException)
        val event = AppInstaller(context).install(apk, info.packageName).first { it !is InstallEvent.Preparing }
        assertEquals("watch_apk", (event as InstallEvent.Failure).code)
        assertEquals(before, pm.packageInstaller.mySessions.map { it.sessionId })
    }
}
