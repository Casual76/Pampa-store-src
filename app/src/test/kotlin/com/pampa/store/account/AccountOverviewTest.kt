package com.pampa.store.account

import com.pampa.store.ui.accountBytes
import com.pampa.store.ui.daysBetween
import com.pampa.store.ui.standingWords
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.host.AppPolicy
import dev.antigravity.fluidengine.account.host.server.SessionKind
import java.util.Calendar
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AccountOverviewTest {
    private val policy = AppPolicy()
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test
    fun connectedAppsComeFirstAndANameCanBeMissing() {
        val apps = parseConnectedApps(json("""{"apps":[
            {"package":"dev.pampa.fluidify","name":null,"lastDay":20400,"connected":false},
            {"package":"dev.pampa.mail","name":"x","lastDay":20300,"connected":true},
            {"package":"org.sconosciuta","name":null,"lastDay":20390,"connected":true},
            {"name":"senza pacchetto"}]}"""), policy)
        assertEquals(listOf("org.sconosciuta", "Pampa Mail", "Fluidify"), apps.map(ConnectedApp::name))
        assertEquals(listOf(true, true, false), apps.map(ConnectedApp::connected))
        assertEquals(emptyList<AppGrant>(), apps.first().grants)
    }

    @Test
    fun whatAnAppCanSaveComesFromTheTable() {
        assertEquals(listOf(AppGrant.Notes), policy.grants("dev.pampa.pampanotes"))
        assertEquals(listOf(AppGrant.Data, AppGrant.Backup), policy.grants("dev.pampa.fluidweather"))
        assertEquals(listOf(AppGrant.Chat, AppGrant.Backup), policy.grants("dev.pampa.mail"))
        assertEquals(emptyList<AppGrant>(), policy.grants("com.p2r3.convert"))
    }

    /** I backup si sommano tutti, tre versioni comprese, e la sincronizzazione resta una voce a parte. */
    @Test
    fun theTwoSpacesNeverBecomeOneNumber() {
        val backups = groupBackups(
            listOf(
                "dev.pampa.mail" to BackupInfo(1, 100, 1_000, 1),
                "dev.pampa.mail" to BackupInfo(2, 200, 2_000, 1),
                AppPolicy.STORE to BackupInfo(9, 300, 10, 1),
            ),
            policy,
        )
        assertEquals(listOf("Pampa Store", "Pampa Mail"), backups.map(AppBackup::name))
        assertEquals(200L, backups.last().createdAt)
        assertEquals(2_000L, backups.last().size)
        assertEquals(3_000L, backups.last().total)
        val sync = parseSyncUse(json("""{"app":{"bytes":1,"cap":2},"account":{"bytes":500,"cap":1000}}"""))
        val overview = AccountOverview(backups = backups, sync = sync)
        assertEquals(SpaceUse(3_010, 50L * 1024 * 1024), overview.backupSpace)
        assertEquals(0.5f, checkNotNull(overview.sync).fraction, 0f)
        assertNull(AccountOverview().backupSpace)
        assertNull(parseSyncUse(json("{}")))
    }

    @Test
    fun thisDeviceIsFirst() {
        val devices = parseDevices(json("""{"devices":[{"id":"a","lastSeenDay":9},{"id":"b","lastSeenDay":12},{"id":"c","current":true,"lastSeenDay":1}]}"""))
        assertEquals(listOf("c", "b", "a"), devices.map(AccountDevice::id))
    }

    @Test
    fun theStandingSaysTheMostUrgentThingAndNeverGuesses() {
        val profile = json("""{"status":"active","methods":{"recovery":true},"e2e":{"enabled":true}}""")
        val good = StoreAccountState(profile = profile, hasCustody = true)
        val full = SessionKind.FULL
        assertEquals(AccountStanding.Protected, good.standing(full))
        assertEquals(AccountStanding.Recovering, good.standing(SessionKind.RECOVERY))
        assertEquals(AccountStanding.NoRecovery, good.copy(profile = json("""{"methods":{"recovery":false}}""")).standing(full))
        assertEquals(AccountStanding.NotEncrypted, good.copy(hasCustody = false).standing(full))
        assertEquals(AccountStanding.CodeToSave, good.copy(hasPendingCode = true).standing(full))
        assertEquals(AccountStanding.Locked, good.copy(needsDoor = true, hasCustody = false).standing(full))
        assertEquals(AccountStanding.Confirm, good.copy(needsDoor = true).standing(full))
        assertEquals(AccountStanding.Waiting, good.copy(wait = SecurityWait("w", 1)).standing(full))
        // Può averla chiesta qualcun altro: viene prima di ciò che manca.
        val bare = json("""{"methods":{"recovery":false}}""")
        assertEquals(AccountStanding.Waiting, good.copy(hasCustody = false, profile = bare, wait = SecurityWait("w", 1)).standing(full))
        assertEquals(AccountStanding.Deleting, good.copy(profile = json("""{"status":"deleting"}""")).standing(full))
        assertEquals(AccountStanding.Tampered, good.copy(tampered = true, needsDoor = true).standing(full))
        // Senza profilo non si sa se manchi il codice: niente avviso, e nemmeno «protetto».
        assertEquals(AccountStanding.Unknown, StoreAccountState(hasCustody = true).standing(full))
        assertNull(standingWords(AccountStanding.Unknown))
        for (standing in AccountStanding.entries - AccountStanding.Unknown) assertNotNull(standing.name, standingWords(standing))
    }

    @Test
    fun theCapReadsAsTheContractWritesIt() {
        assertEquals("50\u00A0MB", accountBytes(50L * 1024 * 1024, Locale.ITALY))
        assertEquals("8,7\u00A0MB", accountBytes(9_120_000, Locale.ITALY))
        assertEquals("18\u00A0kB", accountBytes(18_432, Locale.ITALY))
        assertEquals("1\u00A0kB", accountBytes(3, Locale.ITALY))
        assertEquals("0\u00A0kB", accountBytes(0, Locale.ITALY))
    }

    @Test
    fun yesterdayIsACalendarDayNotTwentyFourHours() {
        val morning = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 20, 0, 10) }.timeInMillis
        assertEquals(1, daysBetween(morning - 20 * 60_000, morning))
        assertEquals(0, daysBetween(morning + 60_000, morning))
        assertEquals(30, daysBetween(Calendar.getInstance().apply { clear(); set(2026, Calendar.NOVEMBER, 20, 23, 0) }.timeInMillis, morning))
    }
}
