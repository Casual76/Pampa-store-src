package com.pampa.store.wear

import android.app.Application
import com.pampa.store.wear.protocol.*
import com.pampa.store.wear.protocol.Evento.*
import com.pampa.store.wear.protocol.Phase as WirePhase
import java.io.FileOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Lo stesso copione che il telefono esegue in WatchEncounterTest di :app. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
internal class WatchEncounterTest(private val script: Copione) : WatchFixture() {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = copioniConsegna.map { arrayOf<Any>(it) }
    }

    private suspend fun status(id: String, phase: WirePhase) =
        waitFor<Status> { it.operationId == id && it.phase == phase }

    @Test fun polsoControIlCopione() = scenario { model ->
        val beta = POLSO_CHIEDE_BETA in script.eventi
        val shown = entry.copy(channel = if (beta) ReleaseChannel.BETA else ReleaseChannel.STABLE)
        val published = Catalog(listOf(shown), "copione")
        val address = WearPaths.catalog(model.watchInstallId)
        link.catalogs[address] = published
        catalogChanged(phone, address)
        lateinit var wish: InstallRequest
        lateinit var current: Offer
        val arrived = mutableSetOf<String>()

        suspend fun offer(id: String, name: String = shown.packageName) {
            current = model.complete().copy(operationId = id, packageName = name, channel = shown.channel,
                catalogRevision = published.revision, expiresAtEpochMs = now + 30_000)
            send(current)
        }
        suspend fun transfer(write: suspend () -> Unit) {
            val path = WearPaths.apk(current.operationId)
            shadowOf(app.packageManager).setPackageArchiveInfo(current.copied().path,
                watchPackageInfo(current.packageName, 2, signature))
            channel(phone, path, {}, {})
            write()
            inputClosed(phone, path, true)
            runInstall(current.operationId)
            assertEquals(Phase.COMMITTED, installer.sessions[current.packageName]?.phase)
        }

        for (event in script.eventi) when (event) {
            TELEFONO_ACCODA_B -> Unit
            POLSO_CHIEDE_A, POLSO_CHIEDE_BETA -> {
                request(shown)
                wish = waitFor()
                assertEquals(shown.channel, wish.channel)
            }
            DOWNLOAD_FALLITO, RETE_ASSENTE -> assertEquals(wish, state.value.request?.message)
            TELEFONO_ANNULLA_A -> send(Cancel(wish.watchInstallId, wish.operationId))
            POLSO_ANNULLA_A -> {
                cancel(wish.operationId)
                waitFor<Cancel> { it.operationId == wish.operationId }
            }
            OFFERTA_B -> offer(WearIds.newOperationId(), OTHER)
            OFFERTA_A, OFFERTA_BETA -> offer(wish.operationId)
            OFFERTA_A2 -> offer(WearIds.newOperationId())
            ACCETTA -> status(current.operationId, WirePhase.ACCEPT)
            CANALE_INTERROTTO -> {
                val path = WearPaths.apk(current.operationId)
                channel(phone, path, { it.writeBytes(byteArrayOf(1)) }, {})
                inputClosed(phone, path, false)
                status(current.operationId, WirePhase.FAILED)
            }
            INVIO -> transfer { source.copyTo(current.partial(), overwrite = true) }
            INVIO_205_SECONDI -> transfer {
                val bytes = source.readBytes()
                val start = now
                repeat(41) { step ->
                    FileOutputStream(current.partial(), true).use {
                        val from = bytes.size * step / 41
                        it.write(bytes, from, bytes.size * (step + 1) / 41 - from)
                    }
                    sleep(5)
                    this@WatchEncounterTest.now = start + (step + 1) * 5_000
                    refresh()
                    assertEquals(WirePhase.RECEIVING, state.value.transfer?.status?.phase)
                }
            }
            INSTALLAZIONE -> status(current.operationId, WirePhase.INSTALLING)
            ANNULLATA -> status(wish.operationId, WirePhase.CANCELLED)
            INSTALLATA -> {
                shadowOf(app.packageManager).installPackage(watchPackageInfo(current.packageName, 2, signature))
                result(checkNotNull(installer.sessions[current.packageName]), 0)
                status(current.operationId, WirePhase.INSTALLED)
                arrived += current.packageName
            }
        }

        flush()
        val last = if (OFFERTA_A2 in script.eventi) current.operationId else wish.operationId
        assertEquals(script.polso, statuses().last { it.operationId == last }.phase)
        assertNull(state.value.request)
        assertNull(state.value.transfer)
        assertEquals(arrived + app.packageName, state.value.installed.map { it.packageName }.toSet() + app.packageName)
        // Se l'app non arriva e non l'ha deciso l'utente, il polso lo dice.
        val explained = shown.packageName in arrived || POLSO_ANNULLA_A in script.eventi
        assertEquals(!explained, shown.packageName in state.value.notices)
    }
}
