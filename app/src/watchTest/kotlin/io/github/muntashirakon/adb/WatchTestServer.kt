package io.github.muntashirakon.adb

import com.pampa.store.watch.adb.WatchAdbHost
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal fun serverContext(host: WatchAdbHost): SSLContext {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setKeyEntry("watch", host.privateKey, charArrayOf(), arrayOf(host.certificate))
    }
    val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        init(store, charArrayOf())
    }
    val client = object : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            val cert = chain.single()
            cert.verify(cert.publicKey)
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = error("Solo server")
    }
    return SSLContext.getInstance("TLSv1.3").apply { init(keys.keyManagers, arrayOf(client), null) }
}
