package com.pampa.store.account

import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.account.crypto.PampaCryptoException
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyKind
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyLostException
import dev.antigravity.fluidengine.account.host.custody.CustodyVault
import dev.antigravity.fluidengine.account.host.custody.KeyClassPolicy
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Il codice con cui si è appena entrati, cifrato sul telefono finché non ha aperto i dati. Sul server non vale più, quindi
 * perderlo qui (Store chiuso, rete caduta, un'eliminazione da annullare domani) lascerebbe i dati chiusi per sempre.
 * Sta con la chiave della sessione, non con quella dei dati: la risposta può arrivare a telefono bloccato, e il salvataggio
 * atomico precede la pubblicazione della sessione.
 */
internal class UsedRecoveryCode(
    private val file: File,
    private val vault: CustodyVault,
    private val accountId: () -> String?,
    private val deviceId: () -> String? = { null },
) {
    private data class Held(val accountId: String, val deviceId: String?, val code: RecoveryCode)

    private val keyClass get() = KeyClassPolicy.classOf(CustodyKeyKind.SESSION)
    /** Se il disco o il Keystore hanno un errore transitorio, tiene comunque in memoria e ritenta al prossimo giro. */
    private var memory: Held? = null
    private var pendingFlush = false

    @Synchronized
    fun keep(code: RecoveryCode): Boolean {
        val account = accountId() ?: return false
        return keepFor(account, deviceId(), code)
    }

    /**
     * Prepara e salva atomicamente il codice cifrato PRIMA di pubblicare `session.adopt()`, associandolo ad account e
     * dispositivo restituiti dal server. Ritorna `true` se persistito su disco; in caso di errore transitorio resta
     * in memoria con `pendingFlush = true` così viene riscritto appena il Keystore/disco risponde.
     */
    @Synchronized
    fun keepFor(account: String, device: String?, code: RecoveryCode): Boolean {
        val held = Held(account, device, code)
        memory = held
        pendingFlush = true
        return flushLocked(held)
    }

    @Synchronized
    fun flushIfPending(): Boolean {
        val held = memory ?: return false
        if (!pendingFlush) return true
        return flushLocked(held)
    }

    private fun flushLocked(held: Held): Boolean = try {
        val payload = if (held.deviceId != null) "${held.deviceId}|${held.code.display}" else held.code.display
        val sealed = vault.seal(keyClass, payload.encodeToByteArray(), aad(held.accountId))
        writeAtomically(file, sealed)
        pendingFlush = false
        true
    } catch (_: Exception) {
        false
    }

    /** Nullo se non c'è, se è di un altro account/dispositivo o se il file non si legge più. Col telefono bloccato l'errore esce, e il codice resta. */
    @Synchronized
    fun read(account: String? = accountId()): RecoveryCode? {
        if (account == null) return null
        val currentDevice = deviceId()
        memory?.takeIf { it.accountId == account && (it.deviceId == null || currentDevice == null || it.deviceId == currentDevice) }?.let {
            if (pendingFlush) flushLocked(it)
            return it.code
        }
        if (!file.exists()) return null
        val text = try {
            vault.open(keyClass, file.readBytes(), aad(account)).decodeToString()
        } catch (_: CustodyKeyLostException) {
            return null
        } catch (_: PampaCryptoException) {
            return null
        }
        val sep = text.indexOf('|')
        val codeText = if (sep > 0) {
            val savedDevice = text.substring(0, sep)
            if (currentDevice != null && savedDevice != currentDevice) return null
            text.substring(sep + 1)
        } else {
            text
        }
        return RecoveryCode.parse(codeText)?.also { memory = Held(account, currentDevice, it); pendingFlush = false }
    }

    val waiting: Boolean @Synchronized get() = waitingFor(accountId())

    @Synchronized
    fun waitingFor(account: String?): Boolean {
        if (account == null) return false
        val held = memory
        if (held != null && held.accountId == account) return true
        return file.exists()
    }

    @Synchronized
    fun forget() {
        memory = null
        pendingFlush = false
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    private fun aad(account: String) = "pampa/store/codice-usato|v1|$account".encodeToByteArray()
}

/**
 * Segno cifrato valido 24 ore per un tentativo di `/v1/recovery/redeem` rimasto senza risposta (es. rete caduta dopo l'invio).
 * Non salva mai il codice né `auth` in chiaro: conserva solo l'impronta SHA-256 legata alla chiave del dispositivo e l'istante,
 * così anche dopo un riavvio dello Store un 401 su ripetizione si distingue da un primo tentativo sbagliato.
 */
internal class RedeemAttemptMark(private val file: File, private val vault: CustodyVault) {
    private data class Entry(val digest: String, val at: Long)

    private val keyClass get() = KeyClassPolicy.classOf(CustodyKeyKind.SESSION)
    private var memory: Entry? = null

    @Synchronized
    fun markUncertain(auth: String, deviceKeyId: String, now: Long) {
        val entry = Entry(digestOf(auth, deviceKeyId), now)
        memory = entry
        runCatching {
            val sealed = vault.seal(keyClass, "${entry.at}|${entry.digest}".encodeToByteArray(), AAD)
            writeAtomically(file, sealed)
        }
    }

    @Synchronized
    fun isUncertain(auth: String, deviceKeyId: String, now: Long): Boolean {
        val entry = loadLocked() ?: return false
        val age = now - entry.at
        if (age < 0L || age > WINDOW_MILLIS) {
            clear()
            return false
        }
        return entry.digest == digestOf(auth, deviceKeyId)
    }

    @Synchronized
    fun clear() {
        memory = null
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    private fun loadLocked(): Entry? {
        memory?.let { return it }
        if (!file.exists()) return null
        val text = try {
            vault.open(keyClass, file.readBytes(), AAD).decodeToString()
        } catch (_: Exception) {
            return null
        }
        val sep = text.indexOf('|')
        if (sep <= 0) return null
        val at = text.substring(0, sep).toLongOrNull() ?: return null
        val digest = text.substring(sep + 1).takeIf(String::isNotBlank) ?: return null
        return Entry(digest, at).also { memory = it }
    }

    private fun digestOf(auth: String, deviceKeyId: String): String =
        PampaBase64.encode(PampaCrypto.sha256("pampa/store/redeem-attempt|v1|$deviceKeyId|$auth".encodeToByteArray()))

    private companion object {
        const val WINDOW_MILLIS = 86_400_000L
        val AAD = "pampa/store/redeem-attempt|v1".encodeToByteArray()
    }
}

private fun writeAtomically(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    tmp.writeBytes(bytes)
    try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: Exception) {
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }
}
