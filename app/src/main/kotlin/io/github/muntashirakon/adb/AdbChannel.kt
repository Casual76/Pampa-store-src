// SPDX-License-Identifier: Apache-2.0 AND BSD-3-Clause
// Adattatore per libadb-android 3.0.0, Muntashir Al-Islam, e AdbProtocol, © 2013 Cameron Gutman.
// Canale sincrono a operazione singola con STLS obbligatorio. Avvisi in LICENSES/adb.
package io.github.muntashirakon.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * AdbProtocol è package-private in libadb 3.0.0. Una sola operazione per volta, senza il thread
 * e le attese non interrompibili di AdbStream. Ogni WRTE aspetta il relativo OKAY.
 */
internal class AdbChannel(private val input: InputStream, private val output: OutputStream, private val maxData: Int) {
    private var nextId = 1

    fun exec(command: String, apk: InputStream? = null): String {
        val local = nextId++
        send(AdbProtocol.generateOpen(local, "exec:$command"))
        val open = read()
        if (open.command != AdbProtocol.A_OKAY || open.arg1 != local || open.arg0 == 0) throw IOException()
        val remote = open.arg0
        val buffer = if (apk != null) ByteArray(minOf(maxData, 64 * 1024)) else null
        val result = ByteArrayOutputStream()
        var writing = apk != null
        var ready = true
        while (true) {
            if (writing && ready && buffer != null && apk != null) {
                val n = apk.read(buffer)
                if (n < 0) writing = false else {
                    send(AdbProtocol.generateWrite(local, remote, buffer, 0, n))
                    ready = false
                }
            }
            val message = read()
            if (message.arg1 != local || message.arg0 != remote) throw IOException()
            when (message.command) {
                AdbProtocol.A_OKAY -> {
                    if (ready) throw IOException()
                    ready = true
                }
                AdbProtocol.A_WRTE -> {
                    if (result.size() + message.dataLength > 256 * 1024) throw IOException()
                    message.payload?.let(result::write)
                    send(AdbProtocol.generateReady(local, remote))
                }
                AdbProtocol.A_CLSE -> {
                    send(AdbProtocol.generateClose(local, remote))
                    return result.toString("UTF-8").trim()
                }
                else -> throw IOException()
            }
        }
    }

    private fun read() = AdbProtocol.Message.parse(input, AdbProtocol.A_VERSION_SKIP_CHECKSUM, AdbProtocol.MAX_PAYLOAD_V3)

    private fun send(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    companion object {
        /** Il servizio wireless deve proporre STLS. Nessun fallback in chiaro o su ADB classico. */
        fun connect(raw: java.net.Socket, upgrade: () -> javax.net.ssl.SSLSocket): AdbChannel {
            val out = raw.getOutputStream()
            out.write(AdbProtocol.generateConnect(33))
            out.flush()
            val stls = AdbProtocol.Message.parse(raw.getInputStream(), AdbProtocol.A_VERSION_MIN, 4096)
            if (stls.command != AdbProtocol.A_STLS) throw IOException()
            out.write(AdbProtocol.generateStls())
            out.flush()
            val tls = upgrade()
            val input = tls.inputStream
            val reply = AdbProtocol.Message.parse(input, AdbProtocol.A_VERSION_SKIP_CHECKSUM, AdbProtocol.MAX_PAYLOAD_V3)
            if (reply.command != AdbProtocol.A_CNXN || reply.arg1 <= 0) throw IOException()
            return AdbChannel(input, tls.outputStream, reply.arg1)
        }
    }
}
