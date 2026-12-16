# Prima installazione di Pampa Store per Wear OS

Dipendenze di `:app`. Il percorso di abbinamento non aggiunge Play services Wearable.
Vale l'ambito del [permesso per le librerie Google](../Permesso-librerie-Google.md).
Il permesso degli autori dello Store non si estende automaticamente a componenti di terzi.
Per libadb e i suoi adattatori lo Store sceglie **Apache-2.0**.

| Componente e provenienza | Testi e sorgenti |
|---|---|
| [libadb-android 3.0.0](https://github.com/MuntashirAkon/libadb-android/tree/3.0.0), Muntashir Al-Islam | [Apache-2.0](libadb-Apache-2.0.txt) fra le alternative di [COPYING](libadb-COPYING.txt). [AdbProtocol di Cameron Gutman](libadb-BSD-3-Clause.txt). [Sorgenti del modulo](libadb-android-3.0.0-src.tar.gz). AAR invariata. L'adattatore nel pacchetto della libreria usa direttamente protocollo, chiave pubblica e scambio SPAKE2 per mantenere il controllo dei socket e del contesto TLS. |
| [SPAKE2 Android 2.2.1](https://github.com/MuntashirAkon/spake2-java/tree/2.2.1), Muntashir Al-Islam | [LGPL versione 3](LGPL-3.0.txt) e [GPL versione 3](../../LICENSE). [Sorgenti](spake2-android-2.2.1-src.tar.gz) con il [sottomodulo C](https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31) nella directory Android. Il nucleo [spake2.c è ISC](spake2-ISC.txt), © Google e Muntashir Al-Islam. Le altre attribuzioni, fra cui fiat-crypto e Free Software Foundation, sono nei sorgenti. |
| [Bouncy Castle bcprov-jdk18on 1.85.2](https://www.bouncycastle.org/), The Legion of the Bouncy Castle Inc. | [MIT](BouncyCastle.txt) dal JAR in uso, condiviso con engine-account. |

Il codice della sessione e le prove adattano le regole del modulo `wear-delivery-phone` di ClasseViva
(`ffcc844`) e il flusso di ricerca e di segnalazione degli errori di Fluidify (`d3610e81`).
Gli archivi includono i file di compilazione dei moduli, senza binari del wrapper o app di esempio.

## Adattamento di libadb 3.0.0

Nessuna patch all’AAR e nessun codice scaricato a parte. Il modulo originale è nell’archivio qui sopra.
Il costruttore di `PairingConnectionCtx` imposta direttamente il contesto statico di `SslUtils`.
Il metodo privato `exportKeyingMaterial` usa riflessione e non offre un punto di estensione.
Lo Store compila invece due adattatori nel pacchetto della libreria, come già in O6, per accedere
alle primitive con visibilità di pacchetto.

- [AdbChannel.kt](../../app/src/main/kotlin/io/github/muntashirakon/adb/AdbChannel.kt) usa
  `AdbProtocol` e impone STLS prima di inviare comandi.
- [AdbPairing.kt](../../app/src/main/kotlin/io/github/muntashirakon/adb/AdbPairing.kt) adatta lo
  scambio di `PairingConnectionCtx`. Usa il socket della sessione e l’[API pubblica di Android](https://developer.android.com/reference/android/net/ssl/SSLSockets#exportKeyingMaterial(javax.net.ssl.SSLSocket,java.lang.String,byte%5B%5D,int)).
  Conserva etichetta ADB con NUL finale, contesto nullo e 64 byte esportati. `PairingAuthCtx.createAlice`
  crea un `Spake2Context` nativo per autenticare il codice legato alla sessione TLS. Per questo serve
  ancora SPAKE2. `AndroidPubkey` codifica la chiave RSA. Il GUID ricevuto è di
  [tipo 1 secondo AOSP](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/pairing_connection/include/adb/pairing/pairing_connection.h).
- [LibAdbSession.kt](../../app/src/main/kotlin/com/pampa/store/watch/adb/LibAdbSession.kt) crea contesti
  TLS 1.3 della piattaforma con la chiave temporanea. La prima installazione richiede API 31.
  Non si registra alcun provider globale né si distribuisce Conscrypt.

## Ricostruzione e sostituzione

Per modificare SPAKE2, estrarre l'archivio e lavorare in `spake2-java-2.2.1` con SDK Android 35,
NDK e CMake. Il progetto indica la distribuzione Gradle in `gradle/wrapper/gradle-wrapper.properties`.
Compilare `:android:assembleRelease`. Copiare l'AAR risultante da `android/build/outputs/aar` in
`app/libs/spake2-modificata.aar` nello Store e sostituire la dipendenza JitPack di SPAKE2 in
`app/build.gradle.kts` con `implementation(files("libs/spake2-modificata.aar"))`, lasciando
l'esclusione della versione transitiva. Per libadb il modulo è `:libadb`. Compilare di nuovo
lo Store con `:app:assembleDebug` e la propria chiave di prova. Il catalogo di prova richiede la
stessa firma per le due app e la sua impronta nella fonte di prova `localWatch`. Restano consentiti modifica e
reverse engineering per il debug delle modifiche alla libreria secondo la LGPL §4.

## Impronte SHA-256 dei binari di origine

I due artefatti JitPack restano quelli originali. [Gradle](../../gradle/verification-metadata.xml)
controlla AAR, POM e metadati dei moduli dei gruppi MuntashirAkon. Il filtro dei repository
in [settings.gradle.kts](../../settings.gradle.kts) consente a JitPack soltanto quei due moduli.
Gradle verifica anche l’impronta di bcprov, condiviso con l’engine e risolto da Maven Central.

```text
39a204d38355dd8883af24c08443630ac8e13cea9e3a16248fa3f16b9f316031  libadb-android-3.0.0.aar
8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb  spake2-android-2.2.1.aar
986b0fb92ec10e0c66b43e036ce0077e6150cfaecd1db9fb92b56672e157afe5  bcprov-jdk18on-1.85.2.jar
```
