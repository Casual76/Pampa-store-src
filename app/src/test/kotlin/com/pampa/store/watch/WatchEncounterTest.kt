package com.pampa.store.watch

import com.pampa.store.data.*
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Evento.*
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class WatchEncounterTest(private val script: Copione) : WatchPhoneFixture() {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases() = copioniConsegna
    }

    @Test fun telefonoControIlCopione() = runTest {
        val info = app.wear!!
        val beta = info.stable!!.copy(version = "3", versionCode = 5_000_000_000, sha256 = "c".repeat(64))
        val second = watchFixture("dev.pampa.fluidweather").copy(repository = RepositoryRef("Casual76", "FluidWeather"))
        data = WatchReleases(CachedCatalog(listOf(app.copy(wear = info.copy(beta = beta)), second)), WatchTrust.published,
            inherited = mapOf(app.id to if (POLSO_CHIEDE_BETA in script.eventi) Channel.BETA else Channel.STABLE))
        start()
        val shown = catalogs.values.single().apps.single { it.id == app.id }
        val request = wish(shown.channel)
        val steps = ArrayDeque(script.eventi)
        fun expect(event: Evento) = assertEquals(steps.removeFirst(), event)
        if (steps.first() == TELEFONO_ACCODA_B) {
            expect(TELEFONO_ACCODA_B)
            phone.install(id, second.id)
        }
        expect(if (request.channel == ReleaseChannel.BETA) POLSO_CHIEDE_BETA else POLSO_CHIEDE_A)
        receive(request)
        onPrepare = {
            when (steps.first()) {
                RETE_ASSENTE -> { expect(RETE_ASSENTE); throw IOException() }
                DOWNLOAD_FALLITO -> { expect(DOWNLOAD_FALLITO); throw DeliveryFailure(Reason.UNAVAILABLE) }
                POLSO_ANNULLA_A -> {
                    expect(POLSO_ANNULLA_A)
                    receive(Cancel(id, request.operationId))
                    expect(ANNULLATA)
                    receive(Status(id, request.operationId, Phase.CANCELLED))
                }
                else -> Unit
            }
        }
        onOffer = {
            if (it.packageName == second.packageName) expect(OFFERTA_B) else {
                assertEquals(app.packageName, it.packageName)
                assertEquals(shown.versionCode, it.versionCode)
                assertEquals(shown.channel, it.channel)
                expect(when {
                    it.operationId != request.operationId -> OFFERTA_A2
                    it.channel == ReleaseChannel.BETA -> OFFERTA_BETA
                    else -> OFFERTA_A
                })
            }
            expect(ACCETTA)
            answer(it, Phase.ACCEPT)
        }
        onSend = { offer ->
            when (steps.first()) {
                CANALE_INTERROTTO -> { expect(CANALE_INTERROTTO); throw IOException() }
                INVIO_205_SECONDI -> {
                    expect(INVIO_205_SECONDI)
                    repeat(41) { delay(5_000); report((it + 1) / 41f) }
                }
                else -> expect(INVIO)
            }
            if (steps.first() == INSTALLAZIONE) {
                expect(INSTALLAZIONE)
                answer(offer, Phase.INSTALLING)
                phone.cancel(id, app.id)
            } else {
                expect(INSTALLATA)
                answer(offer, Phase.INSTALLED)
            }
        }
        onCancel = {
            expect(TELEFONO_ANNULLA_A)
            assertEquals(request.operationId, it.operationId)
            if (steps.firstOrNull() == ANNULLATA) {
                expect(ANNULLATA)
                receive(Status(id, it.operationId, Phase.CANCELLED))
            }
        }
        repeat(scheduled.size) { phone.runNext(id) }
        if (steps.firstOrNull() == INSTALLATA) {
            expect(INSTALLATA)
            answer(offers.single(), Phase.INSTALLED)
        }
        assertTrue(steps.toString(), steps.isEmpty())
        assertEquals(script.telefono, last().phase)
        if (TELEFONO_ACCODA_B in script.eventi) assertTrue(phone.state.value.operations.all { it.phase == Phase.INSTALLED })
    }
}
