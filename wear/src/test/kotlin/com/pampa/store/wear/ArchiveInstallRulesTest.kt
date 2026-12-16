package com.pampa.store.wear

import com.pampa.store.wear.protocol.Offer
import com.pampa.store.wear.protocol.Reason
import com.pampa.store.wear.protocol.WatchTrust
import com.pampa.store.wear.protocol.WearIds
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ArchiveInstallRulesTest {
    private val name = "dev.pampa.fluidify.e4"
    private val pin = "f".repeat(64)
    private val trust = WatchTrust.testing(setOf(".e4"), mapOf(name to setOf(pin)))
    private val bytes = byteArrayOf(1, 2, 3)
    private val offer = Offer(WearIds.newOperationId(), WearIds.newOperationId(), name, 5,
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, 3, 500)
    private val valid = Archive(name, listOf(pin), 5, 33, 36, emptySet(), true, true, false)
    private fun Archive.check() = problem(offer, trust, 35, setOf("arm64-v8a"))

    @Test fun ilPacchettoDeveCoinciderePerIntero() {
        assertNull(valid.check())
        assertEquals(Reason.PACKAGE, valid.copy(packageName = "dev.pampa.fluidify").check())
    }
    @Test fun nessunFirmatarioEstraneo() {
        assertEquals(Reason.SIGNERS, valid.copy(signers = listOf("a".repeat(64))).check())
        assertEquals(Reason.SIGNERS, valid.copy(signers = listOf(pin, pin)).check())
    }
    @Test fun codiceOfferto() = assertEquals(Reason.VERSION, valid.copy(version = 6).check())
    @Test fun riservatoAlPolso() {
        assertEquals(Reason.NOT_WEAR, valid.copy(watch = false).check())
        assertEquals(Reason.NOT_WEAR, valid.copy(marked = false).check())
        assertEquals(Reason.PACKAGE, valid.copy(split = true).check())
    }
    @Test fun compatibilita() {
        assertEquals(Reason.SDK, valid.copy(minSdk = 36).check())
        assertEquals(Reason.SDK, valid.copy(minSdk = 32).check())
        assertEquals(Reason.SDK, valid.copy(targetSdk = 34).check())
        assertEquals(Reason.ABI, valid.copy(abis = setOf("x86_64")).check())
        assertEquals(Reason.ABI, valid.copy(abis = setOf("armeabi-v7a")).check())
        assertEquals(Reason.ABI, valid.copy(abis = setOf("arm64-v8a", "mips")).check())
        assertNull(valid.copy(abis = setOf("arm64-v8a")).check())
    }
    @Test fun sostituzioneDopoLaVerificaAncheAParitaDiLunghezza() {
        val session = ByteArrayOutputStream()
        val changed = bytes.reversedArray()
        val error = assertThrows(Rejected::class.java) {
            writeChecked(changed.inputStream(), session, offer) { true }
        }
        assertEquals(Reason.SHA256, error.reason)
        assertArrayEquals(changed, session.toByteArray())
    }
    @Test fun laSessioneNonRiceveByteInEccesso() {
        val session = ByteArrayOutputStream()
        for (size in listOf(2, 4)) {
            session.reset()
            assertEquals(Reason.SIZE, assertThrows(Rejected::class.java) {
                writeChecked(ByteArray(size).inputStream(), session, offer) { true }
            }.reason)
            assertTrue(session.size() <= 3)
        }
        session.reset()
        writeChecked(bytes.inputStream(), session, offer) { true }
        assertArrayEquals(bytes, session.toByteArray())
    }
}
