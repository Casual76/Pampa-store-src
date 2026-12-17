package com.pampa.store.wear.protocol

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

// Lo scaricamento di un APK per orologio, uguale per telefono e polso.

/** [http] c'è solo quando il server ha risposto con un errore. */
class DeliveryFailure(val reason: Reason, val http: Int? = null) : Exception()

fun apkUrl(pkg: String, repo: RepositoryRef, release: WearRelease): String {
    if (!WatchTrust.published.matchesRepository(pkg, repo.repoOwner, repo.repoName) || release.problem() != null) {
        throw DeliveryFailure(Reason.POLICY)
    }
    return "https://github.com/${repo.repoOwner}/${repo.repoName}/releases/download/${release.releaseTag}/${release.apkAsset}"
}

inline fun followApk(initial: String, visit: (String) -> String?) {
    var url = initial
    repeat(6) {
        if (!ApkOrigins.isAllowed(url)) throw DeliveryFailure(Reason.POLICY)
        val location = visit(url) ?: return
        url = try {
            URI(url).resolve(location).toString()
        } catch (_: IllegalArgumentException) {
            throw DeliveryFailure(Reason.POLICY)
        }
    }
    throw DeliveryFailure(Reason.POLICY)
}

/** [check] si chiama a ogni blocco e interrompe la copia lanciando. Il file è completo solo se la funzione ritorna. */
fun InputStream.writeApk(target: File, expected: Long, check: () -> Unit, progress: (Float) -> Unit) {
    val buffer = ByteArray(64 * 1024)
    target.outputStream().use { output ->
        var count = 0L
        while (true) {
            check()
            val n = read(buffer)
            if (n == -1) break
            count += n
            if (count > expected) throw DeliveryFailure(Reason.SIZE)
            try {
                output.write(buffer, 0, n)
            } catch (_: IOException) {
                throw DeliveryFailure(Reason.SPACE)
            }
            progress(count.toFloat() / expected)
        }
        if (count != expected) throw DeliveryFailure(Reason.SIZE)
        output.fd.sync()
    }
}

/**
 * Un GET per salto, ognuno controllato prima di aprirlo. Blocca il thread di I/O di chi chiama, che dà anche la
 * connessione ([open]) con la sua rete e la sua identità. L'impronta la verifica chi riceve il file.
 */
fun downloadApk(
    url: String,
    target: File,
    expected: Long,
    open: (String) -> HttpURLConnection,
    readTimeout: Int = 30_000,
    check: () -> Unit = {},
    progress: (Float) -> Unit = {},
) {
    try {
        followApk(url) { step ->
            check()
            val connection = open(step).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 10_000
                this.readTimeout = readTimeout
                setRequestProperty("Accept-Encoding", "identity")
            }
            try {
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> connection.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                        ?: throw DeliveryFailure(Reason.POLICY)
                    200 -> {
                        val length = connection.contentLengthLong
                        if (length >= 0 && length != expected) throw DeliveryFailure(Reason.SIZE)
                        connection.inputStream.use { it.writeApk(target, expected, check, progress) }
                        null
                    }
                    else -> throw DeliveryFailure(Reason.UNAVAILABLE, connection.responseCode)
                }
            } finally {
                connection.disconnect()
            }
        }
    } catch (_: SocketTimeoutException) {
        throw DeliveryFailure(Reason.STALLED)
    } catch (_: IOException) {
        throw DeliveryFailure(Reason.NETWORK)
    }
}
