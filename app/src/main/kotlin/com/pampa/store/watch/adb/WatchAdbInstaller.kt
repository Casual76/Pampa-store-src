package com.pampa.store.watch.adb

import com.pampa.store.BuildConfig
import com.pampa.store.data.WearRelease
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal data class WatchAdbFound(
    val pairingHost: String? = null,
    val pairingPort: Int? = null,
    val connectHost: String? = null,
    val connectPort: Int? = null,
    val serviceName: String? = null,
)

internal interface WatchAdbIo {
    fun abort()
}

internal interface WatchAdbSession : Closeable, WatchAdbIo {
    fun pair(address: WatchAddress, code: String): String?
    fun newConnection(): WatchAdbConnection
}

internal interface WatchAdbConnection : WatchAdbIo {
    fun connect(address: WatchAddress)
    fun shell(command: String): String
    fun install(command: String, input: InputStream): String
}

internal enum class Step {
    Idle, Preparing, Ready, Pairing, Searching, Port, Connecting, Confirm, Installing,
    Checking, Authorizing, Opening, Disabling, Done, Failed, Cancelled
}

internal data class AdbState(
    val step: Step = Step.Idle,
    val error: WatchAdbFailure? = null,
    val host: String? = null,
    val model: String? = null,
    val closeWarning: Boolean = false,
    val debugDisabled: Boolean? = null,
    val pairingPort: Int? = null,
)

internal class WatchFailure(val failure: WatchAdbFailure) : Exception()
internal data class StoreApk(val file: File, val release: WearRelease)

/**
 * Una sola installazione nell'Application. I tre gesti sono monouso. Le attese di input
 * sono limitate anche se si esce dalla pagina senza annullare.
 */
internal class WatchAdbInstaller(
    private val scope: CoroutineScope,
    val found: StateFlow<List<WatchAdbFound>>,
    private val factory: () -> WatchAdbSession,
    private val timeout: Long = 20_000,
    private val discoveryTimeout: Long = 30_000,
    private val inputTimeout: Long = 5 * 60_000L,
) {
    private val mutable = MutableStateFlow(AdbState())
    val state = mutable.asStateFlow()
    private var active: Job? = null
    private var pairing: CompletableDeferred<Pair<WatchAddress, String>>? = null
    private var portInput: CompletableDeferred<Int>? = null
    private var confirmation: CompletableDeferred<Boolean>? = null

    @Synchronized fun begin(prepare: suspend () -> StoreApk) {
        if (active != null) return
        mutable.value = AdbState(Step.Preparing)
        var result = AdbState(Step.Cancelled)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var apk: StoreApk? = null
            var session: WatchAdbSession? = null
            var listener: Job? = null
            try {
                withTimeout(5 * 60_000L) { apk = prepare() }
                val ready = checkNotNull(apk)
                listener = launch { found.collect {} }
                var error: WatchAdbFailure? = null
                val address: WatchAddress
                val guid: String
                while (true) {
                    val request = CompletableDeferred<Pair<WatchAddress, String>>()
                    synchronized(this@WatchAdbInstaller) {
                        pairing = request
                        mutable.value = AdbState(Step.Ready, error)
                    }
                    val input = withTimeout(inputTimeout) { request.await() }
                    mutable.value = AdbState(Step.Pairing)
                    val adb = factory()
                    session = adb
                    val paired = try {
                        adb.io(timeout) { pair(input.first, input.second) }
                            ?: throw WatchFailure(WatchAdbFailure.WrongCode)
                    } catch (problem: Exception) {
                        currentCoroutineContext().ensureActive()
                        error = failure(problem)
                        if (error !in PairingRetry) throw problem
                        // Anche dopo un timeout si scarta la chiave del tentativo non riuscito.
                        withContext(NonCancellable) { runCatching { adb.finish() } }
                        session = null
                        continue
                    }
                    address = input.first
                    guid = paired
                    break
                }
                val (adb, model) = checkNotNull(session).connectWatch(address, guid, ready.release)
                listener.cancel()
                val choice = CompletableDeferred<Boolean>()
                synchronized(this@WatchAdbInstaller) {
                    confirmation = choice
                    mutable.value = AdbState(Step.Confirm, host = address.host, model = model)
                }
                val disable = withTimeout(inputTimeout) { choice.await() }
                result = try {
                    adb.installStore(ready)
                    AdbState(Step.Done)
                } catch (problem: Exception) {
                    currentCoroutineContext().ensureActive()
                    AdbState(Step.Failed, failure(problem))
                }
                if (disable) {
                    mutable.value = AdbState(Step.Disabling)
                    val off = try {
                        adb.io(minOf(timeout, 3000)) { shell("settings put global adb_wifi_enabled 0").isBlank() }
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        false
                    }
                    result = result.copy(debugDisabled = off)
                }
            } catch (expired: TimeoutCancellationException) {
                result = AdbState(Step.Failed, failure(expired))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                result = AdbState(Step.Failed, failure(problem))
            } catch (_: LinkageError) {
                result = AdbState(Step.Failed, WatchAdbFailure.PairingFailed)
            } finally {
                listener?.cancel()
                runCatching { apk?.file?.delete() }
                withContext(NonCancellable) {
                    runCatching { session?.finish() }.onFailure {
                        if (result.step == Step.Done) result = result.copy(closeWarning = true)
                    }
                }
            }
        }
        active = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                pairing = null
                portInput = null
                confirmation = null
                active = null
                mutable.value = if (cause == null) result else AdbState(Step.Cancelled)
            }
        }
        job.start()
    }

    @Synchronized fun pair(address: WatchAddress, code: String) {
        if (WatchAdbRules.parseAddress(address.toString()) != address || !WatchAdbRules.isPairingCode(code)) return
        pairing?.complete(address to code.trim())
        pairing = null
    }

    @Synchronized fun retryPort(port: Int) {
        if (port !in 1..65535) return
        portInput?.complete(port)
        portInput = null
    }

    @Synchronized fun confirm(disableDebug: Boolean) {
        confirmation?.complete(disableDebug)
        confirmation = null
    }

    @Synchronized fun cancel() { active?.cancel() }

    private suspend fun WatchAdbSession.connectWatch(
        address: WatchAddress, guid: String, release: WearRelease,
    ): Pair<WatchAdbConnection, String> {
        mutable.value = AdbState(Step.Searching, host = address.host)
        var port = withTimeoutOrNull(discoveryTimeout) {
            found.mapNotNull { WatchAdbRules.discoveredPort(it, address, guid) }.first()
        } ?: askPort(address, WatchAdbFailure.NotFound)

        // Solo controlli in lettura. Dopo la conferma non si ritenta mai l'invio.
        var attempt = 0
        while (true) {
            attempt++
            mutable.value = AdbState(Step.Connecting, host = address.host)
            val target = address.copy(port = port)
            val service = found.value.firstOrNull {
                it.serviceName == guid && WatchAdbRules.connectPortFor(it, address.host) == port
            }
            val connection = newConnection()
            try {
                connection.io(timeout) { connect(target) }
                val property = connection.io(timeout) { shell("getprop persist.adb.wifi.guid") }
                checkWatchIdentity(guid, property, service?.serviceName)
                return connection to connection.checkWatch(release)
            } catch (problem: Exception) {
                currentCoroutineContext().ensureActive()
                val reason = failure(problem)
                if (attempt == MaxConnections || reason !in ConnectionRetry) throw problem
                connection.abort()
                port = askPort(address, reason)
            }
        }
    }

    private suspend fun askPort(address: WatchAddress, reason: WatchAdbFailure): Int {
        return withTimeout(inputTimeout) {
            var port: Int
            do {
                val request = CompletableDeferred<Int>()
                synchronized(this@WatchAdbInstaller) {
                    portInput = request
                    mutable.value = AdbState(Step.Port, reason, address.host, pairingPort = address.port)
                }
                port = request.await()
            } while (port == address.port)
            port
        }
    }

    private suspend fun WatchAdbConnection.read(command: String): String {
        val text = io(timeout) { shell(command).trim() }
        if (WatchAdbRules.denied(text)) throw WatchFailure(WatchAdbFailure.Permission)
        return text
    }

    private suspend fun WatchAdbConnection.checkWatch(release: WearRelease): String {
        if ("feature:android.hardware.type.watch" !in read("pm list features").lines().map(String::trim)) {
            throw WatchFailure(WatchAdbFailure.NotWatch)
        }
        val sdk = read("getprop ro.build.version.sdk").toIntOrNull() ?: throw WatchFailure(WatchAdbFailure.Identity)
        if (sdk < release.minSdk) throw WatchFailure(WatchAdbFailure.Sdk)
        if (release.abis.isNotEmpty() && read("getprop ro.product.cpu.abilist").split(',').none { it in release.abis }) {
            throw WatchFailure(WatchAdbFailure.Abi)
        }
        return read("getprop ro.product.model")
            .takeIf { model ->
                model.isNotBlank() && model.length <= 100 && WatchAdbRules.shellOk(model) &&
                    model.none { it.isISOControl() || it.category == CharCategory.FORMAT }
            }
            ?: throw WatchFailure(WatchAdbFailure.Identity)
    }

    /** Il filtro di pm è una sottostringa, quindi confrontare la riga intera e la variante esatta. */
    private suspend fun WatchAdbConnection.installed(): Pair<Long, String>? {
        val text = read("pm list packages --user 0 -i --show-versioncode $Store")
        if (!WatchAdbRules.shellOk(text)) throw WatchFailure(WatchAdbFailure.InstallFailed)
        val rows = text.lineSequence().map { it.trim().split(Regex("\\s+")) }.filter { it.first() == "package:$Store" }.toList()
        if (rows.isEmpty()) return null
        val row = rows.singleOrNull() ?: throw WatchFailure(WatchAdbFailure.InstallFailed)
        val version = row.singleOrNull { it.startsWith("versionCode:") }?.substringAfter(':')?.toLongOrNull()
            ?: throw WatchFailure(WatchAdbFailure.InstallFailed)
        return version to row.singleOrNull { it.startsWith("installer=") }?.substringAfter('=').orEmpty()
    }

    private suspend fun WatchAdbConnection.installStore(apk: StoreApk) {
        val version = apk.release.versionCode
        mutable.value = AdbState(Step.Installing)
        if ((installed()?.first ?: 0L) > version) throw WatchFailure(WatchAdbFailure.Downgrade)
        val answer = io(timeout * 9) {
            val stream = try {
                apk.file.inputStream()
            } catch (_: IOException) {
                throw WatchFailure(WatchAdbFailure.InvalidApk)
            }
            stream.use { input ->
                // Il file è privato ed esclusivo. Dopo l'attesa, ricontrollare lo stesso descrittore da inviare.
                apk.verify(input)
                install("pm install -r -i $Store -S ${apk.release.sizeBytes}", input)
            }
        }
        WatchAdbRules.installFailure(answer)?.let { throw WatchFailure(it) }
        mutable.value = AdbState(Step.Checking)
        val record = installed()
        if (record?.first != version) throw WatchFailure(WatchAdbFailure.InstallFailed)
        if (record.second != Store) throw WatchFailure(WatchAdbFailure.UnknownInstaller)
        mutable.value = AdbState(Step.Authorizing)
        if (read("appops set $Store REQUEST_INSTALL_PACKAGES allow").isNotEmpty()) throw WatchFailure(WatchAdbFailure.AppOps)
        val permission = read("appops get $Store REQUEST_INSTALL_PACKAGES")
        if (!WatchAdbRules.shellOk(permission) || permission.lines().none {
            it.trim().substringBefore(';').trim() == "REQUEST_INSTALL_PACKAGES: allow"
        }) throw WatchFailure(WatchAdbFailure.AppOps)
        mutable.value = AdbState(Step.Opening)
        val launch = read("am start -W -n $Store/com.pampa.store.wear.MainActivity")
        if (!WatchAdbRules.shellOk(launch) || launch.lines().none { it.trim() == "Status: ok" }) {
            throw WatchFailure(WatchAdbFailure.Launch)
        }
    }

    private fun failure(error: Throwable): WatchAdbFailure {
        if (error is WatchFailure) return error.failure
        if (error is TimeoutCancellationException) return when (mutable.value.step) {
            Step.Preparing -> WatchAdbFailure.Download
            Step.Ready, Step.Port, Step.Confirm -> WatchAdbFailure.InputTimeout
            else -> WatchAdbFailure.Timeout
        }
        val specific = WatchAdbRules.pairingFailure(error)
        if (specific != WatchAdbFailure.PairingFailed) return specific
        return when (mutable.value.step) {
            Step.Preparing -> WatchAdbFailure.Download
            Step.Pairing -> WatchAdbFailure.PairingFailed
            Step.Opening -> WatchAdbFailure.Launch
            Step.Authorizing -> WatchAdbFailure.AppOps
            else -> if (error is IOException) WatchAdbFailure.Network else WatchAdbFailure.InstallFailed
        }
    }

    private suspend fun WatchAdbSession.finish() = io(minOf(timeout, 3000)) { close() }

    // Il timeout cancella la continuazione anche con il worker dentro una chiamata Java bloccante.
    // abort chiude il TCP sottostante, indipendentemente da handshake, stream o chiusura TLS.
    private suspend fun <S : WatchAdbIo, T> S.io(limit: Long, block: S.() -> T): T = withTimeout(limit) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { abort() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                if (continuation.isActive) continuation.resumeWith(runCatching { block() })
            }
        }
    }

    private companion object {
        const val MaxConnections = 3
        val ConnectionRetry = setOf(WatchAdbFailure.Network, WatchAdbFailure.Timeout)
        val PairingRetry = ConnectionRetry + setOf(WatchAdbFailure.PairingFailed, WatchAdbFailure.WrongCode)
        val Store = BuildConfig.APPLICATION_ID.also { check(it == "com.pampa.store" || it == "com.pampa.store.debug") }
    }
}
