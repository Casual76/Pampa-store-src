# Pampa Store

Il catalogo Android nativo e **Hub centrale dell'ecosistema Pampa**: scopre, installa, apre e aggiorna gli APK
pubblicati nei repository GitHub indicizzati da [`Casual76/Pampa-store`](https://github.com/Casual76/Pampa-store), e
ospita in un unico posto **Pampa Account**, la **custodia E2E delle chiavi**, **Aspetto condiviso**, **Luoghi comuni**,
**Backup cifrato**, **Persone & rubrica** e il gestore **Chat & campanello** per le app sorelle.

È scritto in Kotlin e Jetpack Compose sopra il [Fluid Engine](https://github.com/Casual76/fluid-engine) **4.0**
(design system Fluid Glass 4.0, submodule `engine/`, versione in [`engine.properties`](engine.properties)).

## Funzionalità principali

- **Quattro schede su una sola pillola flottante in basso (telefono e tablet):** **Home**, **Catalogo**,
  **Aggiornamenti** e **Account** (su tablet `>= 600 dp` la pillola resta centrata in basso e lo spazio guadagnato va
  alle liste a due colonne).
- **Store Core 2.0:** scaricamenti resilienti e riprendibili con pausa/ripresa su `engine-transfer`, verifica
  crittografica **SHA-256**, dimensione e `versionName` prima del commit `PackageInstaller`, gestione semantica dei
  canali Stable/Beta e della cronologia versioni (con conferma esplicita prima di eventuali downgrade), controllo
  periodico ogni 6 ore e notifiche / Live Update su `engine-notify`.
- **Hub Pampa Account (`com.pampa.store.account`):** accesso con passkey PRF, codice di recupero o Google opzionale;
  custodia E2E in `noBackupFilesDir` con Android Keystore; trasferimento chiavi via QR (scanner integrato CameraX +
  ZXing core con fallback manuale); Aspetto condiviso, Luoghi comuni con consenso esplicito per app (`places.request`)
  e backup cifrato dell'elenco app Pampa.
- **Hub Persone, Chat & Campanello:** attivazione esplicita della propria persona (`PMP-XXXX-XXXX`), scambio contatti
  via QR / codice e verifica a quattro parole, gestione consenso Chat (`chat.request`) per Pampa Mail e campanello
  push FCM opzionale con fallback automatico a polling ogni 15 minuti (zero traffico verso Firebase prima dell'accesso).
- **Sicurezza & Privacy:** `android:allowBackup="false"` con regole esplicite per cloud, D2D e trasferimento
  cross-platform (`data_extraction_rules.xml` / `backup_rules.xml`), `FLAG_SECURE` sulle schermate con segreti, blocco
  biometrico opzionale (`FluidAppLock`), provider IPC esportati protetti da verifica crittografica della firma del
  chiamante (`PackageManager.checkSignatures`) e `PeopleChatOptions.groups = false` fisso in produzione.
- **Strumenti PampAI / Aria:** ponte `engine-ai-bridge` con card nativa `store/app`.

## Costruirlo

```bash
git clone --recurse-submodules https://github.com/Casual76/Pampa-store-src
./gradlew :app:assembleDebug        # build di debug (com.pampa.store.debug, accanto allo Store release)
./gradlew :app:testDebugUnitTest    # suite unitaria + Robolectric (sicurezza IPC/D2D e matrice accessibilità)
./gradlew :app:lintDebug            # lint Android
./gradlew :app:assembleRelease      # release minificata R8 + resource shrinking (serve la firma, vedi sotto)
```

La firma di release si legge da `local.properties` (non tracciato in git) o dalle variabili d'ambiente
`PAMPA_RELEASE_*`; `./gradlew :app:verifyReleaseSigning` indica eventuali valori mancanti. Anche le coordinate
opzionali non segrete per l'endpoint Account (`pampa.account.baseUrl`, predefinito `https://account.pampa-apps.com`,
validato HTTPS a build-time), Google Sign-In (`pampa.google.webClientId`) e FCM (`pampa.fcm.*`) si leggono solo da
`local.properties` o variabili d'ambiente: se assenti, l'accesso Google resta spento e il campanello usa il polling
periodico senza inizializzare Firebase. Le librerie di Google non libere **non entrano in nessuna build** finché non le si chiede con
`-Ppampa.googleLibraries=true` (codice in `app/src/google`): serve per l'accesso Google, per il campanello FCM, per l'orologio e per le
passkey su Android 9–13. `checkFreeLibraries` ferma la release se ne rientra una. Il publisher CLI Android-only è in `plugins/pampa-store-publisher`.

> **Nota Windows:** la vecchia versione Windows è obsoleta e non più supportata; Pampa Store distribuisce ed evolve
> esclusivamente l'app Android (`:app`).

## Qualità e collaudo

I dettagli della verifica estetica, di accessibilità (IT 200%, RTL, `reducedMotion`, contrasto WCAG ≥ 4,5:1 su tutti
gli accenti Chiaro/Scuro/AMOLED) e del collaudo reale su **Samsung Galaxy Tab S9** (1600×2560 @ 120 Hz, GPU
Fluid Glass `p50=5 ms / p95=8 ms`, 0 crash / 0 ANR, video walkthrough e screenshot verificati) sono documentati in
[`design-qa.md`](design-qa.md).

## Licenza

Pampa Store è software libero: si distribuisce sotto la **GNU General Public License, versione 3**
(testo completo in [`LICENSE`](LICENSE)). Chi riceve l'APK ha diritto ai sorgenti, che sono questo
repository, con il submodule `engine` alla versione indicata in `engine.properties`. Si possono leggere,
modificare e ridistribuire alle condizioni della GPL-3.0, con la stessa licenza.

**Permesso aggiuntivo GPL-3.0 § 7 per le librerie Google opzionali.** La versione pubblicata non le contiene. Per consentire di combinare e distribuire il
codice di Pampa Store e del Fluid Engine scritto da Alessio Pampaloni con i moduli opzionali `engine-auth-google`
(Google Play services, Google Identity, Credential Manager per Play services) ed `engine-push-fcm` (Firebase Cloud
Messaging), si applica il permesso aggiuntivo ai sensi della sezione 7 della GPL-3.0 riportato in
[`LICENSES/Permesso-librerie-Google.md`](LICENSES/Permesso-librerie-Google.md) (e in
[`engine/LICENSES/Permesso-librerie-Google.md`](engine/LICENSES/Permesso-librerie-Google.md)). Come indicato nei due
file, il permesso riguarda solo il codice di Alessio Pampaloni e non copre il codice GPL-3.0 di LibrePods presente in
`engine-ui`.

**Perché GPL-3.0.** Dalla 3.0 il Fluid Engine contiene codice di
[LibrePods](https://github.com/librepods-org/librepods) (GPL-3.0): il comportamento dei pulsanti e delle
pagine non è più riscritto, è portato. Un'app che distribuisce l'engine è un'opera derivata, e va distribuita
con la stessa licenza. È la regola di tutte le app Pampa che usano l'engine. Fino alla 1.8.3 (engine 2.13) il
repository non dichiarava nessuna licenza; da questa versione vale la GPL-3.0.

Le opere di altri che l'APK porta con sé (il vetro di Kyant, Apache-2.0; i caratteri Inter, SIL OFL 1.1;
LibrePods; CameraX; ZXing; Bouncy Castle; OkHttp/Okio; SLF4J; Ktor; Coil) sono elencate
nella scheda **Account** dell'app, in fondo, con gli avvisi che le loro licenze chiedono; i testi sono in
[`LICENSES/`](LICENSES) ed [`engine/LICENSES/`](engine/LICENSES).

Questo programma è distribuito nella speranza che sia utile, ma **senza alcuna garanzia**; vedi la
GNU General Public License per i dettagli.
