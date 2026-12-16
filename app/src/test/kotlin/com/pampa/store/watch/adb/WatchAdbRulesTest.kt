package com.pampa.store.watch.adb

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchAdbRulesTest {

  @Test
  fun `un indirizzo IP con porta si legge, anche con spazi e IPv6`() {
    assertEquals(WatchAddress("192.168.1.40", 37145), WatchAdbRules.parseAddress(" 192.168.1.40:37145 "))
    assertEquals(WatchAddress("fe80::1", 5555), WatchAdbRules.parseAddress("[fe80::1]:5555"))
    assertNull(WatchAdbRules.parseAddress("192.168.1.40"))
    assertNull(WatchAdbRules.parseAddress("192.168.1.40:abc"))
    assertNull(WatchAdbRules.parseAddress(":5555"))
    assertNull(WatchAdbRules.parseAddress("host:70000"))
    assertNull(WatchAdbRules.parseAddress(""))
  }

  @Test
  fun `il codice di abbinamento e' di sei cifre`() {
    assertEquals(true, WatchAdbRules.isPairingCode("123456"))
    assertEquals(true, WatchAdbRules.isPairingCode(" 123456 "))
    assertEquals(false, WatchAdbRules.isPairingCode("12345"))
    assertEquals(false, WatchAdbRules.isPairingCode("12345a"))
  }

  @Test
  fun `un abbinamento non riuscito per la rete non e' un codice sbagliato`() {
    assertEquals(WatchAdbFailure.Timeout, WatchAdbRules.pairingFailure(IOException("x", SocketTimeoutException())))
    assertEquals(WatchAdbFailure.Network, WatchAdbRules.pairingFailure(ConnectException()))
    assertEquals(WatchAdbFailure.Network, WatchAdbRules.pairingFailure(RuntimeException(NoRouteToHostException())))
  }

  @Test
  fun `solo il rifiuto vero del codice e' un codice sbagliato`() {
    // Il codice errato è segnalato da pairWatch con null, mai dal testo dell'eccezione.
    assertEquals(WatchAdbFailure.PairingFailed, WatchAdbRules.pairingFailure(IOException("Could not exchange peer info.")))
    // La libreria nativa che non si carica, il TLS che manca, un errore che non si conosce: non e' colpa del codice.
    assertEquals(WatchAdbFailure.PairingFailed, WatchAdbRules.pairingFailure(UnsatisfiedLinkError("libspake2.so")))
    assertEquals(WatchAdbFailure.PairingFailed, WatchAdbRules.pairingFailure(javax.net.ssl.SSLException("TLSv1.3 isn't supported")))
    assertEquals(WatchAdbFailure.PairingFailed, WatchAdbRules.pairingFailure(IllegalStateException("bad")))
  }

  @Test
  fun `la porta di connessione vale solo per l'host scelto`() {
    val found = WatchAdbFound(pairingHost = "192.168.1.40", pairingPort = 37145, connectHost = "192.168.1.40", connectPort = 41633)
    assertEquals(41633, WatchAdbRules.connectPortFor(found, "192.168.1.40"))
    assertEquals(null, WatchAdbRules.connectPortFor(found, "192.168.1.77"))
    assertEquals(null, WatchAdbRules.connectPortFor(found.copy(connectHost = "10.0.0.2"), "192.168.1.40"))
  }

  @Test
  fun `la risposta di pm install`() {
    assertEquals(null, WatchAdbRules.installFailure("Success"))
    assertEquals(WatchAdbFailure.SignatureConflict, WatchAdbRules.installFailure("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package x signatures do not match]"))
    assertEquals(WatchAdbFailure.Downgrade, WatchAdbRules.installFailure("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"))
    assertEquals(WatchAdbFailure.UnknownInstaller, WatchAdbRules.installFailure("Exception occurred: java.lang.IllegalArgumentException: Unknown installer package: x"))
    assertEquals(WatchAdbFailure.InstallFailed, WatchAdbRules.installFailure("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"))
    assertEquals(WatchAdbFailure.InstallFailed, WatchAdbRules.installFailure(""))
  }

  @Test
  fun `i comandi della shell non danno un codice d'uscita, si legge il testo`() {
    assertEquals(true, WatchAdbRules.shellOk(""))
    assertEquals(true, WatchAdbRules.shellOk("Starting: Intent { cmp=x/.MainActivity }"))
    assertEquals(false, WatchAdbRules.shellOk("Error: Activity class does not exist"))
    assertEquals(false, WatchAdbRules.shellOk("Security exception: permission denied"))
  }

  @Test
  fun `solo indirizzi IP e porte decimali senza segno`() {
    listOf("localhost:1234", "1.2.3.4:+123", "300.0.0.1:2345", "1.2.3.4:0",
        "127.0.0.1:123", "1.2.3.4;echo:123", "[abc]:123", "fe80::1:3746").forEach {
      assertNull(it, WatchAdbRules.parseAddress(it))
    }
    assertEquals(false, WatchAdbRules.isPairingCode("١٢٣٤٥٦"))
  }

  @Test
  fun `IPv6 equivalente per esteso ma non con una zona diversa`() {
    val service = WatchAdbFound(connectHost = "fe80:0:0:0:0:0:0:1%wlan0", connectPort = 4444)
    assertEquals(4444, WatchAdbRules.connectPortFor(service, "fe80::1%wlan0"))
    assertNull(WatchAdbRules.connectPortFor(service, "fe80::1%wlan1"))
    assertNull(WatchAdbRules.connectPortFor(service.copy(connectPort = -1), "fe80::1%wlan0"))
  }

  @Test
  fun `SDK, permesso e APK hanno errori distinti`() {
    assertEquals(WatchAdbFailure.Sdk, WatchAdbRules.installFailure("Failure [INSTALL_FAILED_OLDER_SDK]"))
    assertEquals(WatchAdbFailure.Permission, WatchAdbRules.installFailure("SecurityException: Permission Denial"))
    assertEquals(WatchAdbFailure.InvalidApk, WatchAdbRules.installFailure("Failure [INSTALL_FAILED_INVALID_APK]"))
    assertEquals(WatchAdbFailure.InstallFailed, WatchAdbRules.installFailure("Success?"))
  }

  @Test
  fun `il primo certificato passa dalla factory di sistema e la chiave cambia`() {
    val first = WatchAdbHost()
    val second = WatchAdbHost()
    val cert = first.certificate
    val system = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(cert.encoded.inputStream())
    assertEquals(system.javaClass, cert.javaClass)
    assertEquals(first.publicKey, cert.publicKey)
    cert.verify(first.publicKey)
    org.junit.Assert.assertNotEquals(second.publicKey, first.publicKey)
    first.close()
    assertNull(first.privateKey)
    second.close()
  }

  @Test
  fun `fra annunci concorrenti conta il GUID sullo stesso host`() {
    val watch = WatchAddress("192.168.1.40", 37145)
    val right = WatchAdbFound(connectHost = watch.host, connectPort = 41633, serviceName = "adb-42")
    val other = right.copy(connectPort = 41800, serviceName = "adb-41")
    val services = listOf(other, right.copy(connectHost = "192.168.1.41", connectPort = 41900),
        right.copy(connectPort = watch.port), right)
    assertEquals(41633, WatchAdbRules.discoveredPort(services, watch, "adb-42"))
    assertNull(WatchAdbRules.discoveredPort(services, watch, "adb-44"))
    assertNull(WatchAdbRules.discoveredPort(services + right.copy(connectPort = 41999), watch, "adb-42"))
  }
}
