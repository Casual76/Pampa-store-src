package com.pampa.store.watch.adb

import com.pampa.store.BuildConfig
import com.pampa.store.wear.protocol.WearRelease
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class WatchAdbInstallerTest {
    private val address = WatchAddress("192.168.1.40", 37145)
    private val pkg = BuildConfig.APPLICATION_ID
    private val calls = CopyOnWriteArrayList<String>()
    private val apk = File.createTempFile("watch", ".apk").apply { writeBytes(ByteArray(10)); deleteOnExit() }
    private val release = WearRelease(versionCode = 7, minSdk = 33, sizeBytes = 10,
        sha256 = "01d448afd928065458cf670b60f5a594d735af0172c8d67f22a81680132681ca")
    private val found = MutableStateFlow(listOf(WatchAdbFound(connectHost = address.host, connectPort = 41633, serviceName = "adb-42")))
    private var answer = "Success"
    private var installed = false
    private var installedVersion = 7L
    private var features = "feature:android.hardware.type.watch"
    private var sdk = "36"
    private var owner = pkg
    private var ops = "REQUEST_INSTALL_PACKAGES: allow"
    private var start = "Starting: Intent {}\nStatus: ok"
    private var pairingError: Exception? = null
    private var wrongPort = 0
    private var model = "Galaxy Watch7"
    private var guid = "adb-42"
    private var closeError = false
    private var debugReply = ""
    private var blocked = ""
    private val entered = CountDownLatch(1)
    private val aborted = CountDownLatch(1)
    private fun record(action: String) {
        calls += action
        if (action == blocked) {
            entered.countDown()
            check(aborted.await(4, TimeUnit.SECONDS))
        }
    }
    private inner class FakeSession : WatchAdbSession, WatchAdbConnection {
        override fun newConnection() = this
        override fun pair(address: WatchAddress, code: String): String? {
            record("pair")
            pairingError?.let { pairingError = null; throw it }
            return "adb-42".takeIf { code == "123456" }
        }
        override fun connect(address: WatchAddress) {
            if (address.port == wrongPort) throw java.net.ConnectException()
            record("connect ${address.host}:${address.port}")
        }
        override fun shell(command: String): String {
            record(command)
            return when {
                command == "getprop persist.adb.wifi.guid" -> guid
                command == "getprop ro.build.version.sdk" -> sdk
                command == "getprop ro.product.model" -> model
                command == "getprop ro.product.cpu.abilist" -> "arm64-v8a"
                command == "pm list features" -> features
                command.startsWith("pm list packages") -> if (installed)
                    "package:$pkg versionCode:$installedVersion  installer=$owner" else "package:$pkg.other versionCode:7 installer=$pkg"
                command.startsWith("appops get") -> ops
                command.startsWith("am start") -> start
                command.startsWith("settings put") -> debugReply
                else -> ""
            }
        }
        override fun install(command: String, input: java.io.InputStream): String {
            record(command)
            check(input.readBytes().contentEquals(ByteArray(10)))
            installed = true
            return answer
        }
        override fun abort() { aborted.countDown() }
        override fun close() {
            record("close")
            if (closeError) throw java.io.IOException()
        }
    }

    private fun CoroutineScope.installer(
        factory: () -> WatchAdbSession = { FakeSession() },
        timeout: Long = 1_000,
        // Solo i tre scenari senza un annuncio valido aspettano la scadenza della ricerca.
        discoveryTimeout: Long = 30_000,
        prepare: suspend () -> StoreApk = { record("apk"); StoreApk(apk, release) },
    ) = WatchAdbInstaller(this, found, factory, timeout, discoveryTimeout).apply { begin(prepare) }

    private suspend fun WatchAdbInstaller.waitFor(step: Step) =
        withTimeoutOrNull(2000) { state.first { it.step == step || it.step == Step.Failed } }
            ?.also { assertEquals(it.toString(), step, it.step) }
            ?: error("Atteso $step, stato ${state.value.step}, errore ${state.value.error}, comandi ${calls.size}")

    private suspend fun WatchAdbInstaller.submit() {
        waitFor(Step.Ready)
        pair(address, "123456")
    }

    @Test fun `nessun APK non pubblicato arriva al pairing`() = runBlocking {
        val flow = installer(prepare = { throw WatchFailure(WatchAdbFailure.NoRelease) })
        assertEquals(WatchAdbFailure.NoRelease, flow.waitFor(Step.Failed).error)
        assertTrue(calls.isEmpty())
    }

    @Test fun `prima i byte poi abbinamento conferma installer permesso apertura e spegnimento`() = runBlocking {
        val flow = installer()
        flow.submit()
        assertEquals("Galaxy Watch7", flow.waitFor(Step.Confirm).model)
        assertFalse(installed)
        flow.confirm(disableDebug = true)
        flow.waitFor(Step.Done)
        assertEquals(listOf("apk", "pair", "connect 192.168.1.40:41633"), calls.take(3))
        val install = "pm install -r -i $pkg -S 10"
        assertTrue(calls.contains(install))
        assertTrue(calls.indexOfLast { it.startsWith("pm list packages") } > calls.indexOf(install))
        assertEquals(listOf("appops set $pkg REQUEST_INSTALL_PACKAGES allow", "appops get $pkg REQUEST_INSTALL_PACKAGES",
            "am start -W -n $pkg/com.pampa.store.wear.MainActivity", "settings put global adb_wifi_enabled 0", "close"), calls.takeLast(5))
        assertFalse(apk.exists())
    }

    @Test fun `porta di un altro host ignorata e riprova con sola porta`() = runBlocking {
        found.value = listOf(WatchAdbFound(connectHost = "192.168.1.41", connectPort = 5000))
        val flow = installer(discoveryTimeout = 30)
        flow.submit()
        assertEquals(WatchAdbFailure.NotFound, flow.waitFor(Step.Port).error)
        flow.retryPort(4444)
        flow.waitFor(Step.Confirm)
        flow.confirm(false)
        flow.waitFor(Step.Done)
        assertEquals(listOf("apk", "pair", "connect 192.168.1.40:4444"), calls.take(3))
        assertFalse(calls.any { it.startsWith("settings") })
    }

    @Test fun `fallimento del costruttore libera lo stato per un altro tentativo`() = runBlocking {
        val flow = installer(factory = { throw UnsatisfiedLinkError() })
        flow.submit()
        assertEquals(WatchAdbFailure.PairingFailed, flow.waitFor(Step.Failed).error)
        assertFalse(apk.exists())
        flow.begin { throw WatchFailure(WatchAdbFailure.NoRelease) }
        assertEquals(WatchAdbFailure.NoRelease, flow.waitFor(Step.Failed).error)
    }

    @Test fun `annulla durante pairing chiude il socket e pulisce`() = runBlocking {
        blocked = "pair"
        val flow = installer()
        flow.submit()
        withContext(Dispatchers.IO) { assertTrue(entered.await(1, TimeUnit.SECONDS)) }
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(0L, aborted.count)
        assertEquals("close", calls.last())
        assertFalse(apk.exists())
    }

    @Test fun `timeout interrompe anche shell bloccata`() = runBlocking {
        blocked = "pm list features"
        val flow = installer(timeout = 100)
        flow.submit()
        assertEquals(WatchAdbFailure.Timeout, flow.waitFor(Step.Port).error)
        assertEquals(0L, aborted.count)
        assertFalse(installed)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        Unit
    }

    @Test fun `SDK troppo basso impedisce lo stream`() = runBlocking {
        sdk = "32"
        val flow = installer()
        flow.submit()
        assertEquals(WatchAdbFailure.Sdk, flow.waitFor(Step.Failed).error)
        assertFalse(installed)
    }

    private suspend fun CoroutineScope.afterConfirm(): WatchAdbFailure? {
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(false)
        return flow.waitFor(Step.Failed).error
    }

    @Test fun `firma diversa non consente appops`() = runBlocking {
        answer = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"
        assertEquals(WatchAdbFailure.SignatureConflict, afterConfirm())
        assertFalse(calls.any { it.startsWith("appops") })
    }

    @Test fun `installer differente non consente appops`() = runBlocking {
        owner = "com.android.shell"
        assertEquals(WatchAdbFailure.UnknownInstaller, afterConfirm())
        assertFalse(calls.any { it.startsWith("appops") })
    }

    @Test fun `appops richiede conferma esplicita da get`() = runBlocking {
        ops = "No operations."
        assertEquals(WatchAdbFailure.AppOps, afterConfirm())
        assertFalse(calls.any { it.startsWith("am start") })
    }

    @Test fun `apertura fallita distinta da installazione`() = runBlocking {
        start = "Error: Activity not found"
        assertEquals(WatchAdbFailure.Launch, afterConfirm())
        assertFalse(calls.any { it.startsWith("settings") })
        assertTrue(installed)
    }
    @Test fun `annulla durante il download non genera chiavi e consente di ripartire`() = runBlocking {
        val flow = installer(prepare = { awaitCancellation() })
        flow.waitFor(Step.Preparing)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        flow.begin { throw WatchFailure(WatchAdbFailure.InvalidApk) }
        assertEquals(WatchAdbFailure.InvalidApk, flow.waitFor(Step.Failed).error)
        assertTrue(calls.isEmpty())
    }

    @Test fun `codice rifiutato si richiede con una nuova chiave e senza riscaricare`() = runBlocking {
        val flow = installer()
        flow.waitFor(Step.Ready)
        flow.pair(address, "123455")
        withTimeout(2000) { flow.state.first { it.error == WatchAdbFailure.WrongCode } }
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(1, calls.count { it == "apk" })
        assertEquals(2, calls.count { it == "close" })
        assertFalse(installed)
    }

    @Test fun `annulla mentre si attende la porta dimentica abbinamento e file`() = runBlocking {
        found.value = emptyList()
        val flow = installer(discoveryTimeout = 30)
        flow.submit()
        flow.waitFor(Step.Port)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        flow.retryPort(4444)
        assertEquals(listOf("apk", "pair", "close"), calls)
        assertFalse(apk.exists())
    }

    @Test fun `annulla durante la scrittura non avvia appops`() = runBlocking {
        blocked = "pm install -r -i $pkg -S 10"
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        withContext(Dispatchers.IO) { assertTrue(entered.await(1, TimeUnit.SECONDS)) }
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(0L, aborted.count)
        assertFalse(calls.any { it.startsWith("appops") || it.startsWith("settings") })
    }

    @Test fun `chiusura bloccata ha un limite e libera il coordinatore`() = runBlocking {
        blocked = "close"
        val flow = installer(timeout = 150)
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        val done = flow.waitFor(Step.Done)
        assertNull(done.error)
        assertTrue(done.closeWarning)
        assertEquals(true, done.debugDisabled)
        assertEquals(0L, aborted.count)
    }

    @Test fun `la nuova verifica rifiuta una sostituzione a parità di lunghezza`() = runBlocking {
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        apk.writeBytes(ByteArray(10) { 1 })
        flow.confirm(false)
        assertEquals(WatchAdbFailure.InvalidApk, flow.waitFor(Step.Failed).error)
        assertFalse(installed)
    }

    @Test fun `nessuna scrittura su un telefono che annuncia ADB`() = runBlocking {
        features = "feature:android.hardware.telephony"
        val flow = installer()
        flow.submit()
        assertEquals(WatchAdbFailure.NotWatch, flow.waitFor(Step.Failed).error)
        assertFalse(installed)
    }

    @Test fun `versione più recente sul polso ferma prima della scrittura`() = runBlocking {
        installed = true
        installedVersion = 8
        assertEquals(WatchAdbFailure.Downgrade, afterConfirm())
        assertFalse(calls.any { it.startsWith("pm install") })
    }

    @Test fun `non basta Success se la versione riletta non coincide`() = runBlocking {
        installedVersion = 6
        assertEquals(WatchAdbFailure.InstallFailed, afterConfirm())
        assertFalse(calls.any { it.startsWith("appops") })
    }

    @Test fun `permesso negato è distinto da AppOps senza conferma`() = runBlocking {
        ops = "SecurityException: Permission Denial"
        assertEquals(WatchAdbFailure.Permission, afterConfirm())
        assertFalse(calls.any { it.startsWith("am start") })
    }

    @Test fun `errore di chiusura dopo spegnimento conserva il successo`() = runBlocking {
        closeError = true
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        val done = flow.waitFor(Step.Done)
        assertNull(done.error)
        assertTrue(done.closeWarning)
        assertEquals(true, done.debugDisabled)
        assertEquals("settings put global adb_wifi_enabled 0", calls.dropLast(1).last())
    }

    @Test fun `errore di rete prima del codice accettato conserva APK e rinnova la sessione`() = runBlocking {
        pairingError = java.net.ConnectException()
        val flow = installer()
        flow.submit()
        val retry = withTimeout(2000) { flow.state.first { it.error != null } }
        assertEquals(Step.Ready, retry.step)
        assertEquals(WatchAdbFailure.Network, retry.error)
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(listOf("apk", "pair", "close", "pair"), calls.take(4))
    }

    @Test fun `porta stantia poi corretta senza secondo codice o download`() = runBlocking {
        wrongPort = 41633
        val flow = installer()
        flow.submit()
        assertEquals(WatchAdbFailure.Network, flow.waitFor(Step.Port).error)
        flow.retryPort(4444)
        flow.waitFor(Step.Confirm)
        flow.confirm(false)
        flow.waitFor(Step.Done)
        assertEquals(listOf("apk", "pair", "connect 192.168.1.40:4444"), calls.take(3))
    }

    @Test fun `timeout di connessione si recupera con la sola porta`() = runBlocking {
        blocked = "connect 192.168.1.40:41633"
        val flow = installer(timeout = 150)
        flow.submit()
        assertEquals(WatchAdbFailure.Timeout, flow.waitFor(Step.Port).error)
        assertEquals(0, aborted.count.toInt())
        flow.retryPort(4444)
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(listOf("apk", "pair", blocked, "connect 192.168.1.40:4444"), calls.take(4))
    }

    @Test fun `dopo tre porte errate si chiude la sessione`() = runBlocking {
        wrongPort = 41633
        val flow = installer()
        flow.submit()
        repeat(2) {
            flow.waitFor(Step.Port)
            flow.retryPort(wrongPort)
            yield()
        }
        assertEquals(WatchAdbFailure.Network, flow.waitFor(Step.Failed).error)
        assertEquals(listOf("apk", "pair", "close"), calls)
    }

    @Test fun `con il consenso tenta lo spegnimento anche se apertura fallisce`() = runBlocking {
        start = "Error: Activity not found"
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        val failed = flow.waitFor(Step.Failed)
        assertEquals(WatchAdbFailure.Launch, failed.error)
        assertEquals(true, failed.debugDisabled)
        assertEquals(listOf("settings put global adb_wifi_enabled 0", "close"), calls.takeLast(2))
    }

    @Test fun `il modello non può invertire il testo di conferma`() = runBlocking {
        model = "Galaxy\u202E7"
        val flow = installer()
        flow.submit()
        assertEquals(WatchAdbFailure.Identity, flow.waitFor(Step.Failed).error)
        assertFalse(installed)
    }

    @Test fun `la scadenza in preparazione riguarda il download`() = runBlocking {
        val flow = installer(prepare = { withTimeout(10) { awaitCancellation() } })
        assertEquals(WatchAdbFailure.Download, flow.waitFor(Step.Failed).error)
    }

    @Test fun `la scadenza del codice è distinta dalla rete`() = runBlocking {
        val flow = WatchAdbInstaller(this, found, { FakeSession() }, inputTimeout = 100)
        flow.begin { StoreApk(apk, release) }
        flow.waitFor(Step.Ready)
        assertEquals(WatchAdbFailure.InputTimeout, flow.waitFor(Step.Failed).error)
        assertTrue(calls.isEmpty())
        assertFalse(apk.exists())
    }

    @Test fun `spegnimento fallito conserva il problema di AppOps`() = runBlocking {
        ops = "No operations."
        debugReply = "Permission denied"
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        val failed = flow.waitFor(Step.Failed)
        assertEquals(WatchAdbFailure.AppOps, failed.error)
        assertEquals(false, failed.debugDisabled)
        assertEquals(1, calls.count { it.startsWith("settings") })
    }

    @Test fun `spegnimento bloccato non annulla lo Store avviato`() = runBlocking {
        blocked = "settings put global adb_wifi_enabled 0"
        val flow = installer(timeout = 150)
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.confirm(true)
        val result = flow.waitFor(Step.Done)
        assertEquals(false, result.debugDisabled)
        assertEquals(0L, aborted.count)
    }

    @Test fun `abbinamento bloccato riparte con nuova chiave senza download`() = runBlocking {
        blocked = "pair"
        val flow = installer(timeout = 150)
        flow.submit()
        val retry = withTimeout(2000) { flow.state.first { it.error != null } }
        assertEquals(Step.Ready, retry.step)
        assertEquals(WatchAdbFailure.Timeout, retry.error)
        assertEquals(0L, aborted.count)
        blocked = ""
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(listOf("apk", "pair", "close", "pair"), calls.take(4))
    }

    @Test fun `mDNS assente e prima porta manuale errata`() = runBlocking {
        found.value = emptyList()
        wrongPort = 5001
        val flow = installer(discoveryTimeout = 30)
        flow.submit()
        assertEquals(WatchAdbFailure.NotFound, flow.waitFor(Step.Port).error)
        flow.retryPort(wrongPort)
        val retry = withTimeout(2000) { flow.state.first { it.error == WatchAdbFailure.Network } }
        assertEquals(Step.Port, retry.step)
        assertTrue(apk.exists())
        flow.retryPort(4444)
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals(listOf("apk", "pair", "connect 192.168.1.40:4444"), calls.take(3))
    }

    @Test fun `GUID diverso termina prima di qualsiasi comando di installazione`() = runBlocking {
        guid = "adb-24"
        val flow = installer()
        flow.submit()
        assertEquals(WatchAdbFailure.Identity, flow.waitFor(Step.Failed).error)
        assertFalse(calls.any { it.startsWith("pm ") })
    }

    @Test fun `mDNS può supplire solo sulla porta e host abbinati`() = runBlocking {
        guid = ""
        found.value += WatchAdbFound(connectHost = address.host, connectPort = 41634, serviceName = "adb-41")
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Confirm)
        flow.cancel()
        flow.waitFor(Step.Cancelled)
        assertEquals("connect 192.168.1.40:41633", calls[2])
    }

    @Test fun `cambiando porta non si riusa la precedente corrispondenza mDNS`() = runBlocking {
        guid = ""
        wrongPort = 41633
        val flow = installer()
        flow.submit()
        flow.waitFor(Step.Port)
        flow.retryPort(4444)
        assertEquals(WatchAdbFailure.Identity, flow.waitFor(Step.Failed).error)
        assertFalse(installed)
    }
}
