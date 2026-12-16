package com.pampa.store.watch.adb

import androidx.annotation.RequiresApi
import io.github.muntashirakon.adb.AdbChannel
import io.github.muntashirakon.adb.pairWatch
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** SslUtils in libadb 3.0.0 conserva un SSLContext statico con la prima chiave. Qui dura una sola sessione. */
@RequiresApi(31)
internal class LibAdbSession : WatchAdbSession {
    private val host = WatchAdbHost()
    private var paired: WatchAddress? = null
    private var transport = Transport()

    fun upgrade(socket: Socket): SSLSocket {
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(Identity(host)), arrayOf(WatchPeer), null)
        val secure = context.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket
        secure.enabledProtocols = arrayOf("TLSv1.3")
        secure.startHandshake()
        return secure
    }

    fun pairOverTls(socket: Socket, code: String): String? =
        upgrade(socket).use { pairWatch(it, code, host.certificate.publicKey as RSAPublicKey) }

    override fun pair(address: WatchAddress, code: String): String? {
        require(WatchAdbRules.isPairingCode(code))
        val guid = transport.socket.use {
            transport.open(address)
            pairOverTls(it, code)
        } ?: return null
        paired = address
        return guid
    }

    // Ogni tentativo possiede il TCP già prima del dispatch. Un worker in ritardo può
    // terminare solo sul proprio socket chiuso, senza toccare quello della porta successiva.
    override fun newConnection(): WatchAdbConnection = Transport().also { transport = it }

    private inner class Transport : WatchAdbConnection {
        val socket = Socket()
        private var tls: SSLSocket? = null
        private var channel: AdbChannel? = null

        fun open(address: WatchAddress) {
            require(WatchAdbRules.parseAddress(address.toString()) == address)
            socket.tcpNoDelay = true
            socket.soTimeout = 15_000
            socket.connect(InetSocketAddress(address.host, address.port), 10_000)
        }

        override fun connect(address: WatchAddress) {
            require(paired?.host == address.host && address.port != paired?.port)
            open(address)
            channel = AdbChannel.connect(socket) { upgrade(socket).also { tls = it } }
        }

        override fun shell(command: String) = checkNotNull(channel).exec(command)
        override fun install(command: String, input: InputStream) = checkNotNull(channel).exec(command, input)

        override fun abort() {
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }

        fun close() {
            try {
                tls?.close()
            } finally {
                abort()
            }
        }
    }

    override fun abort() {
        host.close()
        transport.abort()
    }

    override fun close() {
        host.close()
        transport.close()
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
    // e materiale esportato da TLS. Sulla porta di connessione né l’autofirma né il GUID
    // pubblico autenticano il server. Il confronto riduce gli scambi accidentali.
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
