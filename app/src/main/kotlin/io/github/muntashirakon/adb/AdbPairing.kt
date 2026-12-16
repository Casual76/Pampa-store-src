// SPDX-License-Identifier: Apache-2.0
// Adattato da PairingConnectionCtx, libadb-android 3.0.0, Muntashir Al-Islam.
// Socket di sessione, API Android pubblica, controllo delle cornici e restituzione del GUID.
package io.github.muntashirakon.adb

import android.net.ssl.SSLSockets
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/** Usa il socket della sessione anche durante lo scambio iniziale. Il GUID arriva nel messaggio autenticato. */
@RequiresApi(31)
internal fun pairWatch(socket: SSLSocket, code: String, key: RSAPublicKey): String? {
    val input = DataInputStream(socket.inputStream)
    val output = DataOutputStream(socket.outputStream)
    fun exchange(type: Int, bytes: ByteArray): ByteArray {
        output.writeByte(1)
        output.writeByte(type)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
        return readPairingFrame(input, type, bytes.size)
    }

    if (!SSLSockets.isSupportedSocket(socket)) throw IOException()
    val material = SSLSockets.exportKeyingMaterial(socket, "adb-label\u0000", null, 64) ?: throw IOException()
    val password = ByteArray(6 + material.size)
    for (i in 0..5) password[i] = code[i].code.toByte()
    material.copyInto(password, 6)
    material.fill(0)
    val auth = try {
        PairingAuthCtx.createAlice(password) ?: throw IOException()
    } finally {
        password.fill(0)
    }
    var release = true
    try {
        val reply = exchange(0, auth.msg)
        try {
            if (!auth.initCipher(reply)) throw IOException()
        } catch (error: IllegalStateException) {
            // SPAKE2 2.2.1 libera già il contesto JNI quando processMessage restituisce null.
            release = false
            throw IOException(error)
        }
        val peer = ByteArray(8192)
        AndroidPubkey.encodeWithName(key, "PampaStore").copyInto(peer, 1)
        val message = exchange(1, auth.encrypt(peer) ?: throw IOException())
        val response = auth.decrypt(message) ?: return null
        if (response.size != peer.size || response[0].toInt() != 1) throw IOException()
        return response.decodeToString(1).substringBefore('\u0000').takeIf { it.isNotBlank() } ?: throw IOException()
    } finally {
        if (release) auth.destroy()
    }
}

internal fun readPairingFrame(input: DataInputStream, type: Int, expectedSize: Int): ByteArray {
    if (input.readUnsignedByte() != 1 || input.readUnsignedByte() != type) throw IOException()
    val size = input.readInt()
    if (size !in 1..16384 || size != expectedSize) throw IOException()
    return ByteArray(size).also { input.readFully(it) }
}
