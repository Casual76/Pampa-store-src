package com.pampa.store.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = AccountTestApplication::class)
class AgeGateTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = Calendar.getInstance().apply { set(2026, Calendar.JUNE, 15, 12, 0) }.timeInMillis

    @Test
    fun theYearAloneIsTreatedAsNotYet() {
        assertTrue(gate("a").allows(2011))
        assertFalse("Compie 14 anni quest'anno, ma non si sa se li ha già", gate("b").allows(2012))
        assertFalse(gate("c").allows(2020))
        assertFalse(gate("d").plausible(2027))
        assertFalse(gate("d").plausible(206))
    }

    @Test
    fun aNoIsRememberedForSevenDaysWithoutTheYear() {
        val file = File(folder.root, "no")
        val gate = AgeGate(file) { now }
        val at = now
        assertFalse(gate.allows(2015))
        assertEquals("Si scrive solo quando, non l'anno", at.toString(), file.readText())
        assertFalse("Riscrivere un altro anno non basta", gate.allows(1990))
        assertEquals(at + TimeUnit.DAYS.toMillis(7), gate.reopensAt)
        now = at + TimeUnit.DAYS.toMillis(6)
        assertTrue("Nemmeno riaprendo lo Store", AgeGate(file) { now }.closed)
        now = at - TimeUnit.DAYS.toMillis(30)
        assertTrue("Né con l'orologio indietro", AgeGate(file) { now }.closed)
        now = at + TimeUnit.DAYS.toMillis(7)
        assertFalse(AgeGate(file) { now }.closed)
        assertTrue(AgeGate(file) { now }.allows(1990))
    }

    @Test
    fun whoIsTooYoungNeverReachesTheServerAndTheYearNeverLeaves() = runBlocking {
        val server = HubTestServer()
        val phone = TestPhone(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder(), server, this)
        val controller = phone.host.controller
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        assertEquals(false, controller.perform { controller.register("Ada", thisYear - 10, TestCredentials()) })
        assertTrue(server.requests.isEmpty())
        assertEquals(false, controller.perform { controller.register("Ada", 1990, TestCredentials()) })
        assertTrue(server.requests.isEmpty())

        val other = TestPhone(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder(), server, this)
        assertEquals(true, other.host.controller.perform { other.host.controller.register("Ada", 1990, TestCredentials()) })
        assertTrue(server.requests.none { it.body?.decodeToString().orEmpty().contains("1990") })
    }

    private fun gate(name: String) = AgeGate(File(folder.root, name)) { now }
}
