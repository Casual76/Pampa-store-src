package com.pampa.store.account

import android.app.ActivityManager
import android.content.Context
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.account.crypto.PampaSeals.SealKdf
import dev.antigravity.fluidengine.account.host.custody.CustodyKeyKind
import dev.antigravity.fluidengine.account.host.custody.CustodyLockedException
import dev.antigravity.fluidengine.account.host.custody.CustodyVault
import dev.antigravity.fluidengine.account.host.custody.KeyClass
import dev.antigravity.fluidengine.account.host.custody.KeyClassPolicy
import dev.antigravity.fluidengine.people.PersonKeyRole
import dev.antigravity.fluidengine.people.PersonLockedException
import dev.antigravity.fluidengine.people.PersonVault
import dev.antigravity.fluidengine.people.chat.ChatGrantsSeal
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * La cassaforte della persona sopra la custodia dello Store (`PersonVault` di `engine-people`).
 *
 * La classe di ogni ruolo viene da [KeyClassPolicy], l'unico posto che la decide: la radice nella classe di
 * [CustodyKeyKind.PERSON_ROOT] (madre, solo a telefono sbloccato), le chiavi di lavoro, la rubrica e la posta nella classe
 * di [CustodyKeyKind.WORK_KEYS] (consegna, dal primo sblocco). Una classe chiusa ([CustodyLockedException]) diventa
 * [PersonLockedException]: il ritiro e la Chat la leggono come «riprova dopo», mai come dati persi. Gli altri errori
 * restano quelli del contratto di [PersonVault]: chiave persa (`UnrecoverableKeyException`), cifrato corrotto
 * (`PampaCryptoException`), guasto passeggero (`IOException`).
 */
internal class StorePersonVault(private val custody: CustodyVault) : PersonVault {
    override fun seal(role: PersonKeyRole, plaintext: ByteArray, aad: ByteArray): ByteArray = guarded {
        custody.seal(classOf(role), plaintext, aad)
    }

    override fun open(role: PersonKeyRole, sealed: ByteArray, aad: ByteArray): ByteArray = guarded {
        custody.open(classOf(role), sealed, aad)
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: CustodyLockedException) {
        throw PersonLockedException(e.message ?: "la custodia della persona è chiusa")
    }

    companion object {
        fun classOf(role: PersonKeyRole): KeyClass = when (role) {
            PersonKeyRole.ROOT -> KeyClassPolicy.classOf(CustodyKeyKind.PERSON_ROOT)
            PersonKeyRole.WORK -> KeyClassPolicy.classOf(CustodyKeyKind.WORK_KEYS)
        }
    }
}

/**
 * Cassaforte delle persone vincolata alla generazione di sessione (B2): impedisce a un client precedente (anche in un
 * worker `NonCancellable` o in una chiamata rimasta sospesa in rete) di rileggere o sovrascrivere i file della sessione
 * successiva dopo un'uscita o un cambio account.
 */
internal class FencedPersonVault(
    private val delegate: PersonVault,
    private val expectedGeneration: Long,
    private val currentGeneration: () -> Long,
) : PersonVault {
    override fun seal(role: PersonKeyRole, plaintext: ByteArray, aad: ByteArray): ByteArray {
        checkGeneration()
        return delegate.seal(role, plaintext, aad)
    }

    override fun open(role: PersonKeyRole, sealed: ByteArray, aad: ByteArray): ByteArray {
        checkGeneration()
        return delegate.open(role, sealed, aad)
    }

    private fun checkGeneration() {
        if (currentGeneration() != expectedGeneration) {
            throw PersonLockedException("sessione cambiata")
        }
    }
}

/**
 * Connettore TLS verificato per `PeopleSocket` (B3 / ST-08): imposta la verifica dell'identità HTTPS sull'handshake TLS
 * e controlla il nome host sul certificato **prima** che `PeopleSocket` invii `Authorization: Bearer`.
 */
internal fun verifiedTlsSocket(
    host: String,
    port: Int,
    tls: Boolean,
    socketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    connectHost: String = host,
): Socket {
    if (!tls) return Socket(connectHost, port)
    val socket = socketFactory.createSocket() as SSLSocket
    try {
        socket.connect(InetSocketAddress(connectHost, port), TLS_CONNECT_TIMEOUT_MS)
        socket.sslParameters = socket.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
        }
        socket.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)) {
            throw SSLPeerUnverifiedException("certificato TLS non valido per $host")
        }
        return socket
    } catch (e: Exception) {
        runCatching { socket.close() }
        throw e
    }
}

private const val TLS_CONNECT_TIMEOUT_MS = 15_000

/**
 * Il sigillo del file dei permessi della Chat (`chat-grants/chat-permessi.json`), sopra una cassaforte **sua**: un alias
 * del Keystore diverso dalla custodia (`dev.pampa.account.custody`) e dai luoghi (`dev.pampa.account.places`). L'uscita
 * dall'account distrugge le chiavi della custodia, «Ricomincia» cambia la persona: il sì dell'utente e le scelte della
 * Chat devono restare a tutti e due (F8.126b).
 *
 * Contratto di [ChatGrantsSeal] (F8.126c): la chiave persa o invalidata è una `GeneralSecurityException` e il cifrato
 * toccato una `PampaCryptoException`, e solo queste fanno valere il file come vuoto. La classe ancora chiusa
 * ([CustodyLockedException]) e un guasto del disco o del Keystore (`IOException`) salgono come sono: il gestore li tratta
 * come errori di adesso e il file resta com'è.
 */
internal class StoreChatGrantsSeal(private val vault: CustodyVault) : ChatGrantsSeal {
    override fun seal(plain: ByteArray): ByteArray = vault.seal(KEY_CLASS, plain, AAD)

    override fun open(sealed: ByteArray): ByteArray = vault.open(KEY_CLASS, sealed, AAD)

    companion object {
        /** Il sì vale anche col telefono in tasca (il campanello ritira e scrive la coda di Mail): classe consegna. */
        val KEY_CLASS: KeyClass = KeyClassPolicy.classOf(CustodyKeyKind.WORK_KEYS)
        const val ALIAS_PREFIX = "dev.pampa.account.chatgrants"
        private val AAD = "pampa/store/chat-permessi|v1".toByteArray()
    }
}

/**
 * Il profilo di Argon2id per una proposta di sigillo (M-41, § 3.9): il forte di serie, il leggero sui telefoni con poca
 * memoria (`isLowRamDevice` o meno di 4 GiB). Il rito vero arriva con `PeopleChatMethods.attachSeals` (R36): qui c'è solo
 * la scelta, pronta per [dev.antigravity.fluidengine.people.store.PeopleChatSeals].
 */
internal object StoreSealProfile {
    const val LOW_MEMORY_BYTES: Long = 4L * 1024 * 1024 * 1024

    fun choose(lowRamDevice: Boolean, totalMemoryBytes: Long): SealKdf =
        if (lowRamDevice || (totalMemoryBytes in 1 until LOW_MEMORY_BYTES)) SealKdf.LIGHT else SealKdf.STRONG

    fun of(context: Context): SealKdf {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return SealKdf.LIGHT
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return choose(manager.isLowRamDevice, info.totalMem)
    }
}

/**
 * Il segno dell'ingresso per la Chat (F8.126b, `ChatSignIn.signIn`): 16 byte a caso in base64, nuovi a ogni ingresso
 * riuscito (anche rientrando con lo stesso account), legati ad account **e** dispositivo, salvati in
 * `noBackupFilesDir/pampa-account/chat-signin` così restano uguali quando lo Store riparte. Mai un contatore, mai l'ora.
 * All'uscita il file se ne va.
 */
internal class ChatSignInStore(private val file: File) {
    data class Entry(val accountId: String, val deviceId: String, val tag: String) {
        override fun toString(): String = "Entry(account=…, device=…, tag=…)"
    }

    @Synchronized
    fun load(): Entry? = runCatching {
        if (!file.exists()) return null
        val parts = file.readText().trim().split('|')
        if (parts.size != 3 || parts.any(String::isBlank)) null else Entry(parts[0], parts[1], parts[2])
    }.getOrNull()

    /** Un ingresso nuovo: un segno nuovo, salvato su disco prima di essere usato (mai un segno non persistito). */
    @Synchronized
    fun renew(accountId: String, deviceId: String): Entry {
        val entry = Entry(accountId, deviceId, PampaBase64.encode(PampaCrypto.random(TAG_BYTES)))
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".nuovo")
        tmp.writeText("${entry.accountId}|${entry.deviceId}|${entry.tag}")
        if (!tmp.renameTo(file)) {
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IOException("impossibile salvare il segno d'ingresso Chat")
            }
        }
        return entry
    }

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
        runCatching { File(file.parentFile, file.name + ".nuovo").delete() }
    }

    companion object {
        const val TAG_BYTES = 16
    }
}
