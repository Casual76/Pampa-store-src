package com.pampa.store.watch.adb

import io.github.muntashirakon.adb.AdbChannel
import io.github.muntashirakon.adb.pairWatch
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/** SslUtils in libadb 3.0.0 conserva un SSLContext statico con la prima chiave. Qui dura una sola sessione. */
internal class LibAdbSession : WatchAdbSession {
    private val stopped = AtomicBoolean()
    private val raw = AtomicReference<Socket?>()
    private val host = WatchAdbHost()
    private var tls: SSLSocket? = null
    private var channel: AdbChannel? = null
    private var paired: WatchAddress? = null
    private var guid: String? = null

    private fun open(address: WatchAddress): Socket {
        require(WatchAdbRules.parseAddress(address.toString()) == address)
        val socket = Socket()
        raw.set(socket)
        if (stopped.get()) {
            socket.close()
            throw IOException()
        }
        socket.tcpNoDelay = true
        socket.soTimeout = 15_000
        socket.connect(InetSocketAddress(address.host, address.port), 10_000)
        return socket
    }

    private fun upgrade(socket: Socket, address: WatchAddress): SSLSocket {
        val context = SSLContext.getInstance("TLSv1.3", Conscrypt.newProvider())
        context.init(arrayOf(Identity(host)), arrayOf(WatchPeer), null)
        val factory = context.socketFactory
        Conscrypt.setUseEngineSocket(factory, true)
        val secure = factory.createSocket(socket, address.host, address.port, true) as SSLSocket
        tls = secure
        secure.enabledProtocols = arrayOf("TLSv1.3")
        secure.startHandshake()
        return secure
    }

    override fun pair(address: WatchAddress, code: String): Boolean {
        require(WatchAdbRules.isPairingCode(code))
        val socket = open(address)
        try {
            guid = pairWatch(upgrade(socket, address), code, host.certificate.publicKey as RSAPublicKey)
                ?: return false
            paired = address
            return true
        } finally {
            try {
                tls?.close()
            } finally {
                socket.close()
                raw.compareAndSet(socket, null)
                tls = null
            }
        }
    }

    override fun connect(address: WatchAddress) {
        require(paired?.host == address.host && address.port != paired?.port)
        val socket = open(address)
        val connection = AdbChannel.connect(socket) { upgrade(socket, address) }
        if (connection.exec("getprop persist.adb.wifi.guid") != guid) throw WatchFailure(WatchAdbFailure.Identity)
        channel = connection
    }

    override fun shell(command: String) = checkNotNull(channel).exec(command)
    override fun install(command: String, input: InputStream) = checkNotNull(channel).exec(command, input)

    /** Chiude il TCP sottostante anche se il livello TLS è bloccato in handshake, scrittura o close. */
    override fun abort() {
        stopped.set(true)
        raw.get()?.let { socket ->
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }
    }

    override fun close() {
        host.close()
        channel = null
        try {
            tls?.close()
        } finally {
            abort()
            tls = null
            raw.set(null)
        }
    }

    private class Identity(val host: WatchAdbHost) : X509ExtendedKeyManager() {
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) =
            if (type == "RSA") arrayOf("watch") else null
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            "watch".takeIf { types?.contains("RSA") == true }
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseClientAlias(types, issuers, null)
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = null
        override fun getCertificateChain(alias: String?) = arrayOf(host.certificate).takeIf { alias == "watch" }
        override fun getPrivateKey(alias: String?) = host.privateKey.takeIf { alias == "watch" }
    }

    // adbd usa certificati autofirmati distinti. L'abbinamento autentica il codice con SPAKE2
    // e materiale esportato da TLS. Prima dei comandi si confronta anche il GUID sullo stesso host.
    private object WatchPeer : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException()
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.singleOrNull() ?: throw CertificateException()
            try {
                leaf.verify(leaf.publicKey)
            } catch (e: java.security.GeneralSecurityException) {
                throw CertificateException(e)
            }
        }
    }
}
