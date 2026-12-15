# Prima installazione di Pampa Store per Wear OS

Dipendenze di `:app`. Il percorso di abbinamento non aggiunge Play services Wearable.
Vale l'ambito del [permesso per le librerie Google](../Permesso-librerie-Google.md).
Il permesso degli autori dello Store non si estende automaticamente a componenti di terzi.
Prima della distribuzione va verificata anche la combinazione con libadb sotto GPL.

| Componente e provenienza | Testi e sorgenti |
|---|---|
| [libadb-android 3.0.0](https://github.com/MuntashirAkon/libadb-android/tree/3.0.0), Muntashir Al-Islam | [Scelta GPL versione 3](../../LICENSE) fra le alternative di [COPYING](libadb-COPYING.txt). [AdbProtocol di Cameron Gutman](libadb-BSD-3-Clause.txt). [Sorgenti del modulo](libadb-android-3.0.0-src.tar.gz). AAR invariata. L'adattatore nel pacchetto della libreria usa direttamente protocollo, chiave pubblica e scambio SPAKE2 per mantenere il controllo dei socket e del contesto TLS. |
| [SPAKE2 Android 2.2.1](https://github.com/MuntashirAkon/spake2-java/tree/2.2.1), Muntashir Al-Islam | [LGPL versione 3](LGPL-3.0.txt) e [GPL versione 3](../../LICENSE). [Sorgenti](spake2-android-2.2.1-src.tar.gz) con il [sottomodulo C](https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31) nella directory Android. Comprendono le attribuzioni di Google, fiat-crypto e Free Software Foundation nei rispettivi file. |
| [Conscrypt Android 2.9.0](https://github.com/google/conscrypt/tree/2.9.0), Android Open Source Project | [Apache 2.0 e avvisi](Conscrypt-LICENSE.txt), [NOTICE](Conscrypt-NOTICE.txt), [Netty](Conscrypt-netty.txt), [Harmony](Conscrypt-harmony.txt). La proprietà `org.conscrypt.boringssl.version` nella AAR identifica [BoringSSL 427ec40c](https://github.com/google/boringssl/tree/427ec40cc8edc545253289232e885708c409e5ea), [testo completo](BoringSSL.txt). |
| [Bouncy Castle bcprov-jdk18on 1.85.2](https://www.bouncycastle.org/), The Legion of the Bouncy Castle Inc. | [MIT](BouncyCastle.txt) dal JAR in uso, condiviso con engine-account. |

Il codice della sessione e le prove adattano le regole del modulo `wear-delivery-phone` di ClasseViva
(`ffcc844`) e il flusso di ricerca e di segnalazione degli errori di Fluidify (`d3610e81`).
Gli archivi includono i file di compilazione dei moduli, senza binari del wrapper o app di esempio.

## Ricostruzione e sostituzione

Per modificare SPAKE2, estrarre l'archivio e lavorare in `spake2-java-2.2.1` con SDK Android 35,
NDK e CMake. Il progetto indica la distribuzione Gradle in `gradle/wrapper/gradle-wrapper.properties`.
Compilare `:android:assembleRelease`. Copiare l'AAR risultante da `android/build/outputs/aar` in
`app/libs/spake2-modificata.aar` nello Store e sostituire la dipendenza JitPack di SPAKE2 in
`app/build.gradle.kts` con `implementation(files("libs/spake2-modificata.aar"))`, lasciando
l'esclusione della versione transitiva. Per libadb il modulo è `:libadb`. Compilare di nuovo
lo Store con `:app:assembleDebug` e la propria chiave di prova. Il catalogo di prova richiede la
stessa firma per le due app e la sua impronta in `WatchVariant.kt`. Restano consentiti modifica e
reverse engineering per il debug delle modifiche alla libreria secondo la LGPL §4.

## Impronte SHA-256 dei binari di origine

```text
39a204d38355dd8883af24c08443630ac8e13cea9e3a16248fa3f16b9f316031  libadb-android-3.0.0.aar
8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb  spake2-android-2.2.1.aar
53ee06fc093b6f085c7f81da77f622823e65489cf1bdc64a87230a23603d7773  conscrypt-android-2.9.0.aar
986b0fb92ec10e0c66b43e036ce0077e6150cfaecd1db9fb92b56672e157afe5  bcprov-jdk18on-1.85.2.jar
```
