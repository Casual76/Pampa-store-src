package com.pampa.store.wear

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

private const val HOUR = 60 * 60_000L

class QuietTest {
    @Test fun setteGiorniDiSoloTempoTrascorso() {
        var quiet = Quiet()
        // La prima osservazione non sa da quanto il telefono manca: si comincia da qui, anche con l'orologio acceso da un mese.
        quiet = quiet.at(30 * 24 * HOUR)
        assertEquals(0, quiet.spent)
        for (step in 1..27) quiet = quiet.at(30 * 24 * HOUR + step * 6 * HOUR)
        assertFalse(quiet.due)
        quiet = quiet.at(37 * 24 * HOUR - 1)
        assertFalse(quiet.due)
        assertTrue(quiet.at(37 * 24 * HOUR).due)
    }

    @Test fun unRiavvioNonAvvicinaLaScadenza() {
        val before = Quiet().at(0).at(5 * 24 * HOUR)
        val after = before.at(2 * HOUR)
        assertEquals(5 * 24 * HOUR + 2 * HOUR, after.spent)
        // Se il polso si osserva solo molto dopo il riavvio, la differenza sembra più piccola del vero. Mai più grande.
        assertEquals(6 * 24 * HOUR, before.at(6 * 24 * HOUR).spent)
    }

    @Test fun unGiroAlGiorno() {
        val first = Quiet().at(0).at(8 * 24 * HOUR)
        assertTrue(first.due)
        val started = first.round()
        assertFalse(started.due)
        assertFalse(started.at(9 * 24 * HOUR - 1).due)
        assertTrue(started.at(9 * 24 * HOUR).due)
    }

    @Test fun ilContoNonSuperaMaiIlTempoDaAcceso() {
        val random = Random(7)
        repeat(200) {
            var quiet = Quiet()
            var uptime = random.nextLong(0, 40 * 24 * HOUR)
            var powered = 0L
            quiet = quiet.at(uptime)
            repeat(random.nextInt(1, 60)) {
                val step = random.nextLong(0, 30 * HOUR)
                if (random.nextInt(4) == 0) uptime = step else uptime += step
                powered += step
                if (random.nextBoolean()) quiet = quiet.at(uptime)
                assertTrue(quiet.spent <= powered)
                assertTrue(quiet.spent >= 0)
            }
        }
    }
}
