package com.pampa.store.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallRulesTest {
    @Test fun primaInstallazione() {
        assertEquals(InstallFlags(false, false), InstallRules.flags(33, update = false))
        for (api in 34..36) assertEquals(InstallFlags(true, false), InstallRules.flags(api, update = false))
    }

    @Test fun aggiornamentoSenzaRichiedereLaProprieta() {
        for (api in 33..36) assertEquals(InstallFlags(false, true), InstallRules.flags(api, update = true))
    }

    @Test fun laConfermaPuoArrivareAncheDuranteUnAggiornamento() {
        assertEquals(Phase.CONFIRM, InstallRules.outcome(-1, hasIntent = true))
        assertEquals(Phase.FAILED, InstallRules.outcome(-1, hasIntent = false))
        assertTrue(Phase.CONFIRM.active)
    }

    @Test fun unAbortoNonIdentificaChiHaInterrotto() {
        assertEquals(Phase.ABORTED, InstallRules.outcome(3))
        assertEquals(Phase.INSTALLED, InstallRules.outcome(0))
        for (code in listOf(1, 2, 4, 5, 6, 7, 99)) assertEquals(Phase.FAILED, InstallRules.outcome(code))
        assertFalse(Phase.ABORTED.active)
    }

    private fun restore(
        phase: Phase = Phase.CONFIRM,
        installed: Long? = 1,
        sealed: Boolean? = true,
        confirmation: Boolean = false,
        rebooted: Boolean = false,
    ) = InstallRules.restore(phase, 2, installed, sealed, confirmation, rebooted)

    @Test fun dopoLaMorteDelProcessoLaConfermaRichiedeLaSessioneEIlToken() {
        assertEquals(Phase.CONFIRM, restore(confirmation = true))
        assertEquals(Phase.INTERRUPTED, restore(confirmation = true, sealed = null))
        assertEquals(Phase.INTERRUPTED, restore(confirmation = false))
    }

    @Test fun riavvioDaContatoriValidiOppureDaEpocaOltreLaTolleranza() {
        val epoch = 1_700_000_000_000L
        assertTrue(InstallRules.rebooted(0, 1, epoch, epoch))
        assertFalse(InstallRules.rebooted(-1, 1, epoch, epoch))
        assertFalse(InstallRules.rebooted(1, -1, epoch, epoch))
        assertFalse(InstallRules.rebooted(1, 1, null, epoch))
        for (sign in listOf(-1, 1)) {
            assertFalse(InstallRules.rebooted(-1, -1, epoch, epoch + sign * 60_000))
            assertTrue(InstallRules.rebooted(-1, -1, epoch, epoch + sign * 60_001))
            assertFalse(InstallRules.rebooted(1, 1, epoch, epoch + sign * 60_001))
        }
    }

    @Test fun dopoIlRiavvioNonAspettiamoUnCallbackPerso() {
        assertEquals(Phase.RESUMABLE, restore(Phase.COMMITTED, rebooted = true))
        assertEquals(Phase.RESUMABLE, restore(rebooted = true))
        assertEquals(Phase.INTERRUPTED, restore(sealed = null, rebooted = true))
        assertEquals(Phase.INTERRUPTED, restore(sealed = false, rebooted = true))
        // La finestra di prima del riavvio non vale più: serve un nuovo commit.
        assertEquals(Phase.RESUMABLE, restore(confirmation = true, rebooted = true))
    }

    @Test fun recuperaSoloLaVersioneAttesa() {
        assertEquals(Phase.INSTALLED, restore(installed = 2, sealed = null, rebooted = true))
        assertEquals(Phase.SUPERSEDED, restore(installed = 3))
        assertEquals(Phase.INTERRUPTED, restore(installed = null, sealed = null))
    }

    @Test fun unaScritturaInterrottaNonEUnCommit() {
        assertEquals(Phase.INTERRUPTED, restore(Phase.WRITING, sealed = false))
        assertEquals(Phase.COMMITTED, restore(Phase.WRITING, sealed = true))
        assertEquals(Phase.COMMITTED, restore(Phase.COMMITTED))
        assertEquals(Phase.CONFIRM, restore(Phase.COMMITTED, confirmation = true))
    }

    @Test fun nonRiscriveUnEsitoDefinitivo() {
        for (phase in Phase.entries.filterNot { it.active }) assertEquals(phase, restore(phase, installed = 2))
    }
}
