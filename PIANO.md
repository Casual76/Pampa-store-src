# Pampa Store Android — Piano di Migrazione a Fluid Engine 4.0 (R35) e Hub Pampa Account

> **Perimetro rigido:** esclusivamente `:app` Android e relativi moduli Android del repository (`Pampa-store-src`). `desktopApp` e il server `Pampa-account` non vanno mai toccati.
> **Ramo base:** `origin/master` (branch di lavoro: `t3/pampa-store-engine-r35-hub`).
> **Target Fluid Engine:** `4.0.0-dev` — aggiornato a **R36 `9ef28de445ab9ddf9c867226cbbfad3e2a9e6981`** (partendo da R35 `5616b73c2`, `origin/t3/liquid-glass-engine`).
> **Stato documento:** Approvato da Alessio il 2026-12-07 (decisioni D1–D7 registrate al § 4). Fasi 0–6 + adozione Fluid Engine 4.0 R36 (`ST-01..09`, `FT-02a`) completate e verificate.

---

## 1. Audit approfondito di `:app` (baseline v1.9.1 / Engine 3.0.4)

L'analisi completa di tutti i 26 file Kotlin di `app/src/main`, dei 7 test unitari, del test strumentato, del manifest e della configurazione Gradle evidenzia una codebase pulita e leggibile, ma ferma all'engine `3.0.4` e priva dell'intero strato Pampa Account / Persone / Chat.

### 1.1 Infrastruttura, build e ambiente VM Linux
| Area | Stato attuale | Gap / Debito tecnico |
|---|---|---|
| Submodule `engine/` | Aggiornato in worktree a R35 `5616b73c` (da `2acfb656` / `3.0.4`), `engine.properties` ancora su `3.0.4` | Aggiornare `engine.properties` (`4.0.0-dev` + `engine.commit=5616b73`), `settings.gradle.kts` e `app/build.gradle.kts` con i nuovi moduli opt-in. |
| `gradle.properties` | Riga 5: `org.gradle.java.home=C:/Program Files/Microsoft/jdk-17.0.18.8-hotspot` | **Bloccante su Linux/CI:** path Windows hardcoded; va rimosso (sulla VM sono presenti JDK 17 e 21). |
| `gradlew` / `.gitattributes` | Nessun `.gitattributes` nel repo (`gradlew` ha attualmente LF) | Creare `.gitattributes` con `gradlew text eol=lf` e normalizzare `gradlew` nel primo commit tecnico. |
| Dipendenze | `work = 2.10.0`, `coroutines = 1.9.0`, `serialization = 1.7.3` | Allineare `work` a `2.11.2` (richiesto da `engine-sync` / `engine-transfer`); aggiungere `robolectric` e `engine-account-testing` in `testImplementation`. |
| `Application` | Assente in `AndroidManifest.xml` (`StoreEngine` è un singleton lazy) | Creare `PampaStoreApplication` che implementa `AccountHostOwner`, `PeopleWorkHost`, `PampaPushHost`, `FluidTransferHost`, `FluidSyncHost` e `Configuration.Provider` (WorkManager). |
| `MainActivity` | `enableEdgeToEdge()` senza `isNavigationBarContrastEnforced = false`; gestisce solo `ExtraRoute` | Applicare regola 4.0 `window.isNavigationBarContrastEnforced = false` (API 29+); gestire `dev.pampa.account.OPEN` (`account`, `signin`, `devices`, `appearance`, `places`, `places.request`, `chat.request`, `app`). |

### 1.2 Store Core (Catalogo, Download, Installatore, Versioning, Bridge Aria)
| Area | File principali | Audit e gap rilevati |
|---|---|---|
| Modelli & Integrità APK | `data/Models.kt`, `engine/StoreEngine.kt`, `platform/AndroidServices.kt` | **Gap sicurezza P0:** il publisher (`b5a6bc6`) scrive `sha256` e `sizeBytes` nei manifest, ma `VersionInfo` non ha il campo `sha256` e `StoreEngine` non verifica né SHA-256 né `sizeBytes` del manifest né `versionName` dell'APK prima del commit. |
| Download & Coda | `data/CatalogClient.kt`, `data/UpdateQueue.kt`, `pampai/StoreInstallService.kt` | Download lineare Ktor in memoria (coda persa se il processo muore), nessuna pausa/ripresa HTTP `Range`/`If-Range`, nessun rispetto di rete a consumo/batteria/calore. Engine 4.0 fornisce **`engine-transfer`** (`FluidTransfers` con SQLite, WorkManager `dataSync`, `Range`/`If-Range`, `sha256`, `expectedBytes`) + **`engine-notify`** (`LiveTransferNotifications`, Live Update su Android 16). |
| Installatore | `platform/AndroidServices.kt`, `platform/PackageInstallResultReceiver.kt` | Implementazione custom separata da `engine-update`: manca `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` (Android 12+), manca `PACKAGE_SOURCE_LOCAL_FILE` (Android 13+), messaggio `ABORTED` non cita Play Protect, e lo self-update dello Store in `StoreEngine.kt:401` usa `"com.pampa.store"` hardcoded invece di `BuildConfig.APPLICATION_ID` (o gestione esplicita debug/release). |
| Versioning & Canali | `util/Versioning.kt`, `data/CatalogResolver.kt` | **Bug su beta consecutive:** `isVersionNewer("1.4.0-beta.2", "1.4.0-beta.1")` restituisce `false`! Inoltre in `CatalogResolver.kt:40` una beta installata non identica a `entry.beta?.version` viene riclassificata su `Channel.STABLE` invece di restare sul canale `BETA` (o controllare il suffisso pre-release). |
| Notifiche | `platform/StoreNotifications.kt`, `work/UpdateCheckWorker.kt` | Canale notifiche gestito a mano. Migrando a **`engine-notify`** otteniamo canali uniformi, notifiche raggruppate, Live Update per download su Android 16 e diagnostica «Le notifiche non arrivano?». |
| Bridge PampAI / Aria | `pampai/StoreTools.kt`, `pampai/StoreToolHostProvider.kt` | 8 tool funzionanti, già senza permesso `AI_TOOLS`. **Gap R35 (`F8.124`):** `AppTool` e `InstallaTool` non allegato ancora la scheda strutturata `ToolCard("store", "app", 1, ...)` in `ToolResultDetails.card`. Manca il supporto all'intent `installIntent()` (`dev.pampa.account.OPEN`, sezione `app`, extra `app = <packageName>`) usato dalle app per installare PampAI dallo Store. |

### 1.3 Store UI & Conformità Fluid Engine 4.0 (Salto Estetico R35)
| Componente / Area | Stato attuale (3.0.4) | Target 4.0 R35 |
|---|---|---|
| Icone | `Icons.Rounded.*` (Material legacy) ovunque | **`FluidIcons`** peso 500 al tratto nelle barre/righe e **`FluidIcons.Filled.*`** nella tab bar. |
| Barra in alto | `actions = { FluidBarAction(...) }` legacy | **Toolbar dichiarata 4.0 (`toolbar { ... }`)** con azioni 0-lag, `FluidGlassButtonGroup` e avatar Account Pampa (menu con `rememberPampaAccountMenuAction()`). |
| Navigazione & Host | `LocalStoreMorphMenu` custom; `FluidTabRail` su `>=600dp`; `tabBarScroll.settle()/expand()` manuale; nessun `FluidSelectHost` né `FluidSweepHost` | Usare `LocalFluidMorphMenuState` dell'engine; montare alla radice `FluidSelectHost`, `FluidSweepHost` (`FluidFullScreenConfirmation`), `FluidActivityHostState` (pillola trasferimenti) e `ProvideFluidQr`; mantenere vive/precomposte le schede (`FluidTabPages` o stato tab coerente). |
| Ricerca Catalogo | `FluidTextField` semplice + `FluidSegmentedControl` + `LazyRow` chip | **`FluidExpandableSearch`** (o `FluidTextField(glass = true)` con goccia `×` su `GlassBody8`) + **`FluidGlassTabs`** per filtri/canali + **`FluidSelect`** GOOEY per categoria/ordinamento. |
| Azioni app & Dettaglio | `FluidHero` CTA testuale + `FluidButton` statico; popover downgrade che apre subito `ACTION_DELETE` | **`FluidDropletActionButton`** (Installa / Aggiorna / Apri: goccia che si fonde in download e si stacca all'errore), **`FluidGlassBadge`**, **`FluidGlassTabs`** Stable/Beta, **`FluidAlert`/`FluidConfirmationDialog`** concentrici per downgrade/disinstallazione, **`FluidSweep`/`FluidFullScreenConfirmation`** per conferme di rilievo. |
| Coda Aggiornamenti | Lista statica + `FluidMorphMenuButton` | **`FluidCheckbox`** per selezione selettiva aggiornamenti, **`FluidGlassButtonGroup`** 0-lag, integrazione con **`FluidTransfersPage`** + pillola **`FluidTransferActivity`**. |
| Aspetto & Licenze | `fluidAppearanceSection` locale (senza cursore vetro né sincronizzazione comune); `fluidLicensesSection()` base | Esporre cursore vetro (`F8.134`), `glassMotionLight`, **Aspetto Comune (`AppearanceStore`)** condiviso con tutte le app Pampa (tema, accento `#rrggbb`/`app`/`system`, vetro, contrasto, movimento, famiglia icone) e gestione eccezioni per app; `fluidLicensesSection` completa (`FluidEngineLicenses + FluidQrLicenses` + nota permessi Google GPL-3.0 § 7 se abilitati). |
| Pulizia & Copy | `appTagline` hardcoded con `"keyvoice"` (in pensione) e `"codex"`; stringhe inline italiane | Rimuovere legacy hardcoded; esternalizzare stringhe in `values-it/strings.xml` + `values/strings.xml` (EN fallback, coerenza con `F8.117`/`F8.119`). |

### 1.4 Hub Pampa Account, Rubrica, Chat e Sicurezza (0% implementato in `:app`)
Attualmente `:app` non include alcun modulo dell'ecosistema Account. In Fluid Engine 4.0 R35 **tutto il motore crittografico, di protocollo e di persistenza è già costruito e testato** dentro `engine/`:

1. **Account Host (`engine-account-host`, `engine-account`, `engine-account-ui`, `engine-auth`, `engine-auth-google`, `engine-vault`, `engine-sync`, `engine-qr`):**
   - `AccountHostProvider` + `AccountProtocolHandler` (`${applicationId}.account`, meta-data `dev.pampa.account.HOST = 1`, zero `android:permission`, verifica firma + UID unico + `AppPolicy` a ogni chiamata).
   - `AccountSession` + `SessionStore` (in `noBackupFilesDir`) + `AndroidDeviceKey` (ES256 Keystore) + `TokenCache` + `AccountServerClient` verso `https://account.pampa-apps.com`.
   - `CustodyService` + `CustodyKeyring` + `AndroidKeystoreVault` (StrongBox solo madre, TEE consegna; epoche, K8/K9, `ensureDeviceDoor`, `catchUp`, `rotate(EpochKind.LOST)`, `reset`, `pendingRecoveryCode`, trasferimento QR `beginTransfer`/`pollTransfer`/`transferInfo`/`confirmTransfer`/`refuseTransfer`).
   - `AppearanceStore` + `AppearanceSync` + `AccountChangedBroadcaster` (con `setShareIdentityEnabled(true)` su Android 14+ come raccomandato in `moduli/account.md`!).
   - `PlacesStore` + `PlacesSync` + `PlacesConsent` (Activity/sheet per `places.request` con `startActivityForResult` + pagina «I miei luoghi» e «Chi usa i tuoi luoghi»).
   - `StoreBackupJob` + `BackupScheduler` + `ServerBackupDirectory` + UI backup/ripristino app Pampa.
   - **Pezzi lato `:app` da scrivere sopra `AccountServerClient`:** client sottile per le rotte di onboarding/gestione presenti in `contract/routes.json` (`/v1/passkeys/register/*`, `/v1/passkeys/login/*`, `/v1/passkeys/add/*`, `/v1/google/nonce`, `/v1/google/login`, `/v1/google/link`, `/v1/recovery/redeem`, `/v1/reauth/*`, `/v1/account`, `/v1/security-events`, `/v1/methods`, `/v1/devices*`, `/v1/apps*`, `/v1/devices/{id}/push`), più tutte le schermate UI Liquid Glass 4.0.

2. **Persone, Rubrica, Condivisione & Chat (`engine-people`, `engine-push-fcm`):**
   - `PersonaStore` (radice madre + lavoro consegna, export/import sotto `K_com(persona)` e `K_com(rubrica)`).
   - `PeopleClient` + `PeopleStateStore` + `PeopleApi` + `PeopleSocket` + `PeopleWork` (`PeopleOutboxWorker`) + `PeopleDispatcher` + `PeopleBell` + `PeopleProviderMethods` (`people.*`, `share.*`, `devices.send`).
   - **Gestore reale Chat (`F8.126c` / M-20):** `PeopleChatMethods` + `StorePeopleChatHost` (lettura atomica `session()` di account + ingresso + `PeopleClient`), `PeopleChatGrants` cifrato con `ChatGrantsSeal` dedicato nel Keystore dello Store (`noBackupFilesDir`, indipendente dalla persona), `PeopleChatArchive`, `attach(people)` + `sink(people)`, pagina di consenso `chat.request` (M-45) e gestione/revoca dalla pagina Account.
   - **Motore vero gruppi Chat (`F8.132e` / M-26 / S16):** `PeopleGroups(people, GroupArchive(file, vault))` collegato con `attachGroups(people, groups)`, `PeopleWorkHost.peopleGroups()`, `groupsDue()` → `sync()` → `groupsChanged()`, `leaveAllGroups()` prima di «Ricomincia»/eliminazione account. **Vincolo contrattuale tassativo:** `PeopleChatOptions(groups = false)` di serie (spenti in produzione finché sul server non sono pronti S16/S3/S12/S13/S15 e l'informativa).
   - **Campanello (`engine-push-fcm`):** spento fino all'accesso (zero rete / zero `FirebaseInitProvider`), acceso dopo login con `PampaPush.enable(...)`, invio token su `PUT /v1/devices/{id}/push`, gestione `k = posta` e `k = account`, fallback polling periodico ogni 15 min in assenza di Play Services, disattivato all'uscita con `PampaPush.disable`.
   - **Rilievo critico su `F8.115e` (Sigilli Chat M-41) in R35:** dai sorgenti reali di `engine-people` (`PeopleChatMethods.kt:111,134` e `M18ChatKeysTest.kt:185`), `PeopleChatSeals` è completo e testato come motore autonomo, **ma in R35 `PeopleChatMethods` non integra ancora `PeopleChatSeals` al proprio interno** (non annuncia `chat.seal` né aggancia `chat.seal.*` / `sendCheck` / `sealOutgoing` / `unsealed` / `waiting` dentro il punto d'uscita di M-20). Questo punto richiede una decisione di coordinamento con `Fluid engine v4` e `Pampa Mail` (vedi § 4, Domanda 2).

3. **Test e QA (Debito tecnico critico):**
   - Solo 7 test JVM (677 righe) e 1 `androidTest` (202 righe); **zero test Robolectric**, zero test su `StoreEngine`, `CatalogClient`, `StoreTools`, IPC firmati, Account/Custody, Persone/Chat, 200% font scale, RTL, chiaro/scuro.

---

## 2. Moduli Fluid Engine 4.0 R35 da includere in `:app`

| Modulo | Già presente | Ruolo in Pampa Store 2.0 |
|---|:---:|---|
| `engine-foundation` | Sì | Modelli, versioni, `EngineSettings`, `FluidTransferItem`, `FluidLiveUpdate` |
| `engine-ui` | Sì | Design system Liquid Glass 4.0 R35 (Salto Estetico, `FluidIcons`, `FluidToolbar`, `FluidTransfersPage`, `FluidActivity`) |
| `engine-storage` | Sì | DataStore engine, `EngineInstallId`, cache manifest |
| `engine-net` | Sì | `EngineHttp`, `EngineNetwork`, `EngineConditions` |
| `engine-config` | Sì | `EngineRemoteConfig` (flag remoti, avvisi, versione minima) |
| `engine-update` | Sì | Verifica e installazione APK (`PackageInstaller`, checksum, rejection rules) |
| `engine-ai` / `engine-ai-bridge` | Sì | 8 tool dello Store per PampAI/Aria + schede strutturate `store/app` (`F8.124`) |
| **`engine-vault`** | **Nuovo** | Cassaforte Keystore/StrongBox per custodia, persona, luoghi, `ChatGrantsSeal` |
| **`engine-auth`** | **Nuovo** | Passkey (Credential Manager + PRF `PampaV1`) e Gestore Password |
| **`engine-auth-google`** | **Nuovo*** | «Continua con Google» (`FluidGoogleSignIn`; `FluidGoogleAccess` resta spento) + Play Services Credential Manager per Android 9–13 (*soggetto a conferma licenza GPL-3.0 § 7) |
| **`engine-sync`** | **Nuovo** | Motore sync offline-first per luoghi (`PlacesSync`) e spazi condivisi (`SharedSpaces`) |
| **`engine-account`** | **Nuovo** | Protocollo condiviso, `PampaCrypto`, `PampaBackupFormat`, `SealRite`, tipi Chat |
| **`engine-account-host`** | **Nuovo** | Provider firmato, sessione, custodia chiavi, luoghi, aspetto comune, backup Store |
| **`engine-account-ui`** | **Nuovo** | Avatar, riga Account Pampa, componenti persone (`FluidWordsChangedNotice`, ecc.) |
| **`engine-people`** | **Nuovo** | Persona, rubrica, casella, QR/runa/4 parole, `PeopleChatMethods` (M-20), `PeopleChatSeals` (M-41), `PeopleGroups` (M-26, `groups = false`) |
| **`engine-push-fcm`** | **Nuovo*** | Campanello Firebase data-only spento fino all'accesso (*soggetto a conferma config Firebase + GPL-3.0 § 7) |
| **`engine-qr`** | **Nuovo** | Generazione QR (ZXing core) per trasferimento chiavi, QR personale e inviti |
| **`engine-transfer`** | **Nuovo** | Coda download APK persistita su SQLite + WorkManager `dataSync` + `Range`/`If-Range` + `sha256` |
| **`engine-notify`** | **Nuovo** | Notifiche aggiornamenti, Live Update Android 16 per download (`LiveTransferNotifications`), notifiche persone/generiche Chat |
| **`engine-security`** | *Opzionale* | Blocco biometrico / schermo protetto per schermate sensibili (codice recupero, chiavi, passaggi) — da confermare con Alessio |
| **`engine-account-testing`** | **Nuovo (`testImplementation`)** | Corredo contratto Chat e `PampaChats` per test di integrazione IPC nello Store |

---

## 3. Piano dettagliato a fasi

Ogni fase termina con: **TDD (rosso → verde)**, build + test via `gradle-slots`, **verifica `SECRET_HITS=0`**, **review indipendente cross-model** (modello diverso dall'autore su codice, sicurezza IPC/account, accessibilità 200%, RTL, chiaro/scuro) e aggiornamento di `STATO.md`.

### Fase 0 — Fondamenta Build, Engine 4.0 R35 & Baseline Verde
**Obiettivo:** portare `:app` a compilare pulitamente su Fluid Engine 4.0 R35 (`5616b73c`) sulla VM Linux, fissare le basi Gradle/manifest e introdurre i nuovi moduli opt-in.
- Normalizzare `gradlew` (LF + `chmod +x`) e aggiungere `.gitattributes` (`gradlew text eol=lf`).
- Rimuovere `org.gradle.java.home` hardcoded Windows da `gradle.properties`.
- Aggiornare `engine.properties` (`engine.version=4.0.0-dev`, `engine.commit=5616b73`, lista moduli completa), `settings.gradle.kts`, `gradle/libs.versions.toml` (`work = 2.11.2`, `robolectric`, `androidx-test-core`) e `app/build.gradle.kts`.
- Introdurre `PampaStoreApplication` (scheletro pulito con `Configuration.Provider`) e registrarla nel manifest.
- Applicare fix Engine 4.0 obbligatori in `MainActivity` (`isNavigationBarContrastEnforced = false` su API 29+) e rimuovere toppe legacy (`LocalStoreMorphMenu` → `LocalFluidMorphMenuState`, `tabBarScroll.settle()/expand()`).
- Configurare lettura sicura e non-bloccante da `local.properties` / `BuildConfig` per eventuali coordinate opzionali (es. `pampa.account.baseUrl`, `pampa.google.webClientId`, `pampa.fcm.*`) con fallback sicuro a disabilitato/default senza mai committare segreti.
- **Gate Fase 0:** `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` verdi via `gradle-slots`.

### Fase 1 — Store Core 2.0: Download `engine-transfer`, Sicurezza APK, Versioning, Notifiche & Bridge Aria R35
**Obiettivo:** rendere il cuore dello Store velocissimo, sicuro, persistente e allineato a Engine 4.0 R35.
- **Integrità APK (`VersionInfo.sha256`):** parsare `sha256` e `sizeBytes` dal manifest; verificare SHA-256 (se presente), `sizeBytes`, leggibilità archivio, `packageName` e `versionName` prima di ogni sessione `PackageInstaller`.
- **Download con `engine-transfer` (`FluidTransfers`):** sostituire il download lineare Ktor di `StoreEngine` con `FluidTransfers.open(...)` + `LiveTransferNotifications` (`engine-notify`), ottenendo coda persistita su SQLite, pausa/ripresa vera (`Range`/`If-Range`), rispetto condizioni rete/batteria/calore con «Fallo comunque», velocità/ETA e Live Update su Android 16; rimuovere il vecchio `StoreInstallService` ridondante.
- **Installatore robusto:** allineare `AppInstaller` / `AndroidAppUpdateInstaller` (`USER_ACTION_NOT_REQUIRED` su Android 12+, `PACKAGE_SOURCE_LOCAL_FILE` su Android 13+, messaggio Play Protect su `ABORTED`, fix self-update su `BuildConfig.APPLICATION_ID` / package reale).
- **Versioning & Canali:** correggere `isVersionNewer` (confronto corretto fra pre-release consecutive `beta.1 < beta.2 < beta.10`) e `CatalogResolver` (mantenimento canale `BETA` per pre-release installate); estendere `CatalogResolverTest` e `VersioningTest`.
- **Notifiche con `engine-notify`:** migrare `StoreNotifications` su `FluidNotify` (canali: Aggiornamenti, Trasferimenti/Live, Persone, Account/Sicurezza, Avviso generico Chat) con supporto «Le notifiche non arrivano?» in Impostazioni.
- **Bridge PampAI / Aria (`F8.124`):** emettere `ToolCard("store", "app", 1, ...)` in `AppTool` e `InstallaTool` con stato, versione, canale e progresso; gestire il deep link `dev.pampa.account.OPEN` con `section = "app"` + extra `app = <packageName>` (es. «Installa PampAI» dalle app sorelle).
- **Test (TDD):** test unitari + Robolectric su `StoreEngine`, integrità SHA-256, pausa/ripresa coda, bug beta versioning, `StoreTools` con validazione `ToolCard.validated()`, e deep link `section=app`.

### Fase 2 — Rinnovamento UI dello Store su Liquid Glass 4.0 R35 (Salto Estetico)
**Obiettivo:** ridisegnare completamente l'esperienza Store sfruttando il vocabolario completo di Fluid Engine 4.0 R35.
- **Root Shell 4.0:** montare `FluidSelectHost`, `FluidSweepHost` (+ `FluidFullScreenConfirmation`), `FluidActivityHostState` (pillola `FluidTransferActivity`), `ProvideFluidQr`, `LocalFluidMorphMenuState`, e `FluidTabPages` / mantenimento tab vive per transizioni senza scatti della pillola.
- **Iconografia:** sostituzione integrale di `Icons.Rounded.*` con **`FluidIcons`** (peso 500 al tratto nelle barre/righe, `FluidIcons.Filled.*` nella tab bar).
- **Toolbar dichiarata 4.0 (`toolbar { ... }`):** su Home, Catalogo, Aggiornamenti, Dettaglio e Altro/Account, con gruppi `FluidGlassButtonGroup` 0-lag e voce avatar Account Pampa in barra.
- **HomeScreen:** Hero rinnovato, accesso rapido stato Account Pampa / backup / aggiornamenti, card app con `FluidGlassBadge`, rimozione tagline obsolete (`keyvoice`, `codex`).
- **CatalogScreen:** **`FluidExpandableSearch`** (o ricerca integrata con goccia `×` su `GlassBody8` e risultati rapidi), **`FluidGlassTabs`** per filtro possesso (Tutte / Installate / Aggiornabili), **`FluidSelect`** GOOEY per filtro categoria e ordinamento, badge `FluidGlassBadge`.
- **DetailScreen:** **`FluidDropletActionButton`** (Installa / Aggiorna / Apri con stato dinamico download → verifica → installato / errore), **`FluidGlassTabs`** Stable/Beta, anteprima screenshot cliccabile a tutto schermo, cronologia con popover `MORPH` pulito (`F8.140`), **`FluidAlert`/`FluidConfirmationDialog`** concentrici per conferma downgrade/disinstallazione, **`FluidSweep`** al completamento installazione/aggiornamento.
- **UpdatesScreen:** **`FluidCheckbox`** per selezione multipla/selettiva degli aggiornamenti da accodare, **`FluidGlassButtonGroup`** 0-lag (Aggiorna tutto / Pausa / Riprova), accesso integrato alla pagina **`FluidTransfersPage`** (pausa, riprendi, «Fallo comunque», velocità, ETA).
- **MoreScreen / Impostazioni:** `fluidAppearanceSection` completa con cursore trasparenza vetro (`F8.134`) e `glassMotionLight`, collegata ad `AppearanceStore` (condiviso con le app Pampa!), sezione notifiche (`FluidNotificationSettingsPage` / salute notifiche), e `fluidLicensesSection` aggiornata.
- **Localizzazione & Accessibilità:** esternalizzare le stringhe in `values-it/strings.xml` + `values/strings.xml`; test Robolectric UI per 100%/200%, RTL, chiaro/scuro e `reducedMotion`.

### Fase 3 — Hub Pampa Account: Motore Host, Provider Firmato, Custodia, Aspetto Comune, Luoghi e Backup
**Obiettivo:** trasformare Pampa Store nel vero custode centrale dell'Account Pampa per tutte le app Android dell'ecosistema.
- **Provider IPC firmato (`StoreAccountHostProvider`):** estende `AccountHostProvider`, autorità `${applicationId}.account`, meta-data `dev.pampa.account.HOST = 1`, `exported="true"` senza `android:permission`, controllato da `AppPolicy(devBuild = BuildConfig.DEBUG)`.
- **Sessione & Autenticazione:** wiring completo di `AccountServerClient` (`https://account.pampa-apps.com`), `AccountSession`, `SessionStore` (`noBackupFilesDir`), `AndroidDeviceKey`, `TokenCache`, `CustodyService`, `CustodyKeyring`, `AndroidKeystoreVault`.
  - Onboarding & Login: **Passkey** (`FluidPasskeys` + `StorePrf` + `DoorSecret.fromPasskey`), **Continua con Google** (`FluidGoogleSignIn`), **Codice di recupero** (`/v1/recovery/redeem` + gestione `SessionKind.RECOVERY` → promozione `promote()` + `ensureDeviceDoor()`).
  - Re-autenticazione (`reauth_required` → passkey/biometria) e attesa di sicurezza (`202 waiting`).
- **Custodia E2E:** prima cifratura (`startEncryption`), visualizzazione obbligatoria una tantum del codice di recupero (`pendingRecoveryCode` → `recoveryCodeSeen`, salvabile nel Gestore Password con `FluidPasswords`), aggiunta passkey PRF (`addPrfDoor`), `catchUp()` silenzioso al risveglio, rotazione `EpochKind.LOST` («perso o rubato»), «Ricomincia» (`reset`), **passaggio QR tra telefoni** (`beginTransfer`/`pollTransfer` con `FluidQrCode` sul nuovo; scanner QR / codice manuale + `transferInfo` + `confirmTransfer` / «Non sono io» `refuseTransfer` sul vecchio).
- **Aspetto Comune (`AppearanceStore` + `AppearanceSync`):** il tema scelto nello Store viene pubblicato via provider (`appearance`), notificato con `AccountChangedBroadcaster` (più `setShareIdentityEnabled(true)` su Android 14+) e sincronizzato con `/v1/prefs`. Gestione eccezioni per app.
- **Luoghi Comuni (`PlacesStore` + `PlacesSync` + `PlacesConsent`):** Activity dedicata (o trasparenza controllata in `MainActivity` con `startActivityForResult`) per `dev.pampa.account.OPEN` sezione `places.request`; UI «I miei luoghi» (Casa, Scuola, Lavoro, Altro) e «Chi usa i tuoi luoghi» (consenti / revoca / chiedi di nuovo).
- **Backup & Ripristino (`StoreBackupJob`, `BackupScheduler`, `ServerBackupDirectory`):** backup giornaliero automatico cifrato dell'elenco app Pampa e preferenze; flusso di ripristino su dispositivo nuovo («Avevi N app Pampa: installarle?») con `FluidCheckbox` e accodamento diretto in `FluidTransfers`.
- **Gestione Dispositivi, Sicurezza & Account:** elenco dispositivi, rinomina, rimozione / «Perso o rubato» (revoca + `rotate(LOST)` + `rotateWork()`), «Esci dagli altri dispositivi», registro eventi di sicurezza (`/v1/security-events`), esportazione ed eliminazione account (con `leaveAllGroups` prima dell'eliminazione!).
- **Test (TDD):** test Robolectric end-to-end del `StoreAccountHostProvider` con app finta firmata e non firmata, UID condiviso, `PlacesConsent`, `AppearanceSync`, `CustodyService` (perdita Keystore, `catchUp`, `LOST`, QR transfer), `wiped` broadcast con `FLAG_INCLUDE_STOPPED_PACKAGES`.

### Fase 4 — Hub Persone, Rubrica, Condivisione, Campanello FCM & Chat (M-20 / M-26 / M-41)
**Obiettivo:** abilitare l'intero stack `engine-people` + `engine-push-fcm` nello Store e servire Pampa Mail e tutte le app sorelle in sicurezza.
- **Motore Persone (`PersonaStore` + `PeopleClient` + `PeopleWork`):**
  - Creazione lazy della persona (`PersonaStore.create`, mai prima dell'uso esplicito — regola R3); esportazione/ripristino sotto `K_com(persona)` e `K_com(rubrica)`.
  - `PeopleClient` + `PeopleStateStore` + `PeopleApi` + `PeopleSocket` (aperto solo ad app in primo piano) + `PeopleWork.scheduler` (`PeopleOutboxWorker` via `PeopleWorkHost`).
  - `PeopleDispatcher` + `AndroidAppNotifier` + `PeopleProviderMethods` (`people.row`, `share.*`, `devices.send`) agganciato ad `AccountProtocolHandler`.
- **Campanello (`engine-push-fcm`):**
  - Zero rete prima dell'accesso; `PampaPush.enable` solo dopo login; registrazione token su `PUT /v1/devices/{id}/push`; `PampaPushHost.onBell` (`k = posta` → `PeopleBell.ring`, `k = account` → sync sessione/custodia/revoca); fallback WorkManager polling ogni 15 min senza Play Services; `PampaPush.disable` all'uscita.
- **Gestore reale Chat per Pampa Mail (`F8.126c` / M-20):**
  - `StorePeopleChatHost` (lettura atomica `session()` di account + segno ingresso 16 byte salvato con la sessione + `PeopleClient`; `installedAt` da `PackageManager`; `locked()` da `UserManager.isUserUnlocked`; `push()` stato reale FCM/polling; `appName` da `AppPolicy`).
  - `PeopleChatGrants` in `noBackupFilesDir` cifrato con `ChatGrantsSeal` su chiave Keystore dedicata dello Store (separata dalla persona).
  - `PeopleChatArchive`, `chat.attach(people)` ad ogni creazione del client (anche nel processo WorkManager!), `chat.sink(people)` in `PeopleDispatcher` con notifica generica di riserva (`PeopleDispatcher.genericNotice`).
  - **Pagina di consenso Chat (`chat.request`, M-45):** schermata chiara con `FluidFullScreenConfirmation` / `FluidAlert` per autorizzare o negare Pampa Mail, più revoca immediata dalla pagina Account («App con accesso alla Chat»).
- **Motore vero Gruppi Chat (`F8.132e` / M-26 / S16):**
  - Istanziazione `PeopleGroups(people, GroupArchive(file, vault))` collegata via `chat.attachGroups(people, groups)` e `PeopleWorkHost.peopleGroups()`, hook `groupsDue()` → `sync()` → `groupsChanged()`, e `chat.leaveAllGroups(people)` prima di «Ricomincia» o eliminazione account.
  - **Vincolo contrattuale:** **`PeopleChatOptions(groups = false)` hardcoded di serie in produzione** (nessun flag remoto!).
- **Sigilli crittografici Chat (`F8.115e` / M-41):**
  - In coordinamento con `Fluid engine v4` e `Pampa Mail` (vedi § 4, Domanda 2): collegare `PeopleChatSeals` (file `persona-sigilli.bin`, `SealDerivations.shared`, selezione profilo `STRONG`/`LIGHT` in base alla RAM del dispositivo, `pump()` e `flush()` nel ciclo di sincronizzazione) al gestore Chat non appena l'aggancio ufficiale in `PeopleChatMethods` è definito/confermato.
- **UI Hub Persone & Rubrica nello Store:**
  - La mia scheda & codice `PMP-XXXX-XXXX`, mostra QR personale (`FluidQrCode`), aggiungi persona (per codice con lookup verificato, per QR, o di persona con runa `NearbyPairing`), richieste in arrivo (accetta/ignora/blocca), lista contatti con stato verifica (di persona / 4 parole `WordsView` / avviso `FluidWordsChangedNotice` dopo rinnovo chiavi), rotazione chiavi di lavoro, bloccati, gestione consenso Chat di Mail e stato coda.
- **Test (TDD + Sicurezza IPC):**
  - Suite Robolectric basata su `engine-account-testing` (`PampaChats` vero contro `StoreAccountHostProvider` vero) + replica della **prova delle porte generiche** stile `M18ChatKeysTest` (nessuna chiave madre/rubrica/chat/sigillo o `g` trapela ad altre app), verifica `groups = false` di serie, verifica zero traffico FCM prima del login.

### Fase 5 — Coordinamento Cross-App (`Fluid engine v4` & `Pampa Mail`) e Hardening Sicurezza/Accessibilità
**Obiettivo:** chiudere eventuali contratti aperti e verificare ogni requisito non funzionale.
- Coordinamento con `[Pampa Mail](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/mcp:7ad2781d-1c3d-435f-a14c-c3c3022f4572)` su: deep link `chat.request` (M-45), payload `chat.hello`/`chat.contacts`, stato `chat.groups = false`, e attivazione `chat.seal.*` (M-41).
- Coordinamento con `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)` per eventuali fix/API mancanti (in particolare `PeopleChatMethods.attachSeals` se confermato, o broadcast `setShareIdentityEnabled`).
- Audit sicurezza completo: `SECRET_HITS=0`, ProGuard/R8 release (verifica Bouncy Castle slim F8.55, nessun crash serializzazione), `allowBackup` / `dataExtractionRules` (escludere dati sensibili/sessione), `noBackupFilesDir`, zero segreti nei log (`Log.*`), controllo permessi manifest (`QUERY_ALL_PACKAGES`, niente `RECORD_AUDIO`, nessuna `android:permission` sui provider firmati).
- Audit accessibilità completo: TalkBack (singolo nodo per riga, regioni live, bersagli ≥ 48 dp), font scale 200%, RTL, chiaro/scuro, `reducedMotion`, contrasto ≥ 4,5:1 su tutti gli accenti.

### Fase 6 — Verifica Finale su Dispositivo Reale (Tab S9 `R52X0DKRBW`) & Video/Documentazione README
**Obiettivo:** collaudare l'app reale sul tablet fisico di Alessio e aggiornare README e documentazione.
- Prenotare la finestra del Tab S9 dal thread `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)`.
- Delegare un agente sul PC locale (`environmentId: "0c1f503b-15df-4bc4-b7b1-2a6da10718fe"`) con **GPT-6.2 Sol `xhigh`** (pre/post-check sola lettura, mai toccare `OctarineActivity`) per:
  - installazione e collaudo sul Tab S9 (chiaro/scuro, 200%, animazioni Salto Estetico, download pausa/ripresa + Live Update, flussi Account/Persone/IPC con app sorelle installate);
  - registrazione video dimostrativi per il README e ispezione fotogramma per fotogramma tramite `google/gemini-4-neon` su OpenRouter.
- Aggiornare `README.md`, `design-qa.md` e `engine/ADOZIONE.md` (se richiesto).

---

## 4. Decisioni approvate da Alessio (2026-12-07)

| ID | Tema | Decisione approvata |
|---|---|---|
| **D1** | Navigazione top-level | **4 schede** sostituendo `Altro` con **`Account`** (`Home`, `Catalogo`, `Aggiornamenti`, `Account`); Impostazioni e Persone vivono dentro `Account` (+ avatar rapido in toolbar). |
| **D2** | Navigazione tablet (`>= 600 dp`) | **Pillola flottante unica in basso** (come ClasseViva Fase 12), rimozione `FluidTabRail`, spazio guadagnato dentro le pagine tablet. |
| **D3** | Sigilli Chat (`F8.115e` / M-41) | **Coordinare subito con `[Fluid engine v4]`** per esporre `PeopleChatMethods.attachSeals(...)` (e coordinarsi con `[Pampa Mail]`) + predisporre subito lo strato `PeopleChatSeals` in `:app`. |
| **D4** | Server, Google Sign-In e FCM | Base URL `https://account.pampa-apps.com` (con override `local.properties`) + inclusione `engine-auth-google` e `engine-push-fcm` con coordinate da `local.properties`/env (spenti/fallback polling se assenti) + nota permesso **GPL-3.0 § 7** in Licenze e README. |
| **D5** | Lettura QR da fotocamera | **Scanner QR leggero in `:app`** (CameraX + ZXing core già presente via `engine-qr`, zero blob proprietari) + fallback manuale «Incolla codice» per passaggio chiavi QR e contatti QR. |
| **D6** | Sicurezza & Backup Android | **`FLAG_SECURE`** su schermate sensibili (Codice di Recupero, QR trasferimento) + blocco biometrico opzionale (**`engine-security`**) + **`android:allowBackup="false"`**. |
| **D7** | Ordine di esecuzione | **0 → 1 (Store Core) → 2 (UI 4.0) → 3 (Account Host) → 4 (Persone/Chat/FCM) → 5 (Hardening) → 6 (Tab S9)**. |

---

## 5. Piano di qualità e review indipendenti

| Fase | Autore previsto | Reviewer indipendente (modello diverso) | Focus review |
|---|---|---|---|
| Fase 0 (Build & Engine R35) | Antigravity (`gemini-4-neon`) | Codex (`gpt-6.2-sol` `xhigh`) o Claude (`claude-opus-5-5`) | Gradle/VM hygiene, moduli, manifest, zero regressioni |
| Fase 1 (Store Core + Transfer + SHA256 + Aria Card) | Codex (`gpt-6.2-sol` `xhigh`) | Claude (`claude-opus-5-5`) | Sicurezza APK/SHA-256, versioning beta, coda persistita, `ToolCard` |
| Fase 2 (UI Liquid Glass 4.0 R35) | Claude (`claude-opus-5-5`) | Codex (`gpt-6.2-sol` `xhigh`) | Conformità 5 regole engine, Salto Estetico, 200%, RTL, chiaro/scuro, TalkBack |
| Fase 3 (Account Host, Custodia, Aspetto, Luoghi, Backup) | Codex (`gpt-6.2-sol` `xhigh`) | Claude (`claude-opus-5-5`) | Sicurezza IPC/firma/UID, crittografia/classi chiavi, `PlacesConsent`, `wiped` |
| Fase 4 (Persone, Rubrica, Chat M-20/M-26/M-41, FCM) | Claude (`claude-opus-5-5`) | Codex (`gpt-6.2-sol` `xhigh`) | Contratto Chat, `groups = false`, zero leak chiavi, zero rete FCM pre-login |
| Fase 5 (Hardening, R8, Accessibilità) | Antigravity (`gemini-4-neon`) | Claude (`claude-opus-5-5`) + Codex (`gpt-6.2-sol` `xhigh`) | `SECRET_HITS=0`, ProGuard/R8, matrice accessibilità completa |
| Fase 6 (Tab S9 + Video README) | PC Locale Codex (`gpt-6.2-sol` `xhigh`) | Ispezione video `google/gemini-4-neon` (OpenRouter) | Qualità reale sul vetro, animazioni, flussi end-to-end |
