package com.pampa.store

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class UnavailableDowngradeTest {
    @Test
    fun ilMotoreFermaAncheLaRichiestaDiretta() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val entry = fixtureApp()
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = entry.packageName
            versionName = "2.0"
        })
        StoreEngineFixture(app, listOf(entry)).use { fixture ->
            fixture.catalogReady()
            val engine = fixture.engine
            val notice = async(Dispatchers.Unconfined) { engine.events.first() }
            engine.installVersion(entry.id, entry.stable!!)
            assertNull(shadowOf(app).nextStartedActivity)
            assertNull(engine.uiState.value.pendingReinstall)
            assertTrue(engine.uiState.value.updateQueue.isEmpty())
            assertTrue(notice.isCompleted)
            assertTrue(notice.await().message.isNotBlank())
        }
    }
}
