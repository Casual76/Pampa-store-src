# Pampa Store Android — Stato Operativo Migrazione R35 & Hub Account

- **Ultimo aggiornamento:** 2026-12-17
- **Orologio (Wear OS):** piano approvato il 2026-12-15 su `t3/pampa-store-orologio` (base `t3/pampa-store-f109`, engine R38 `2f13ea06`): [docs/orologio/piano.md](docs/orologio/piano.md), contratto per le app in [docs/orologio/contratto.md](docs/orologio/contratto.md)
- **Branch corrente:** `t3/pampa-store-engine-r35-hub` (base `origin/master` @ `b5a6bc6`)
- **Submodule `engine/`:** aggiornato al commit **R36 `9ef28de445ab9ddf9c867226cbbfad3e2a9e6981`** (`origin/t3/liquid-glass-engine`, `4.0.0-dev`)
- **Stato corrente:** **Tutte le Fasi (0–6) + Adozione Fluid Engine 4.0 R36 (`ST-01..09`, `FW-01/11/12`, `FT-02a`) completate e verificate su branch `t3/pampa-store-engine-r35-hub`**

---

## Orologio · regressioni O2 e O3 del 15/12/2026

Il lotto `pampa-o23-fix-rosso` (`t5ak07e4`) ha riprodotto 16 fallimenti su 32 esecuzioni. Il rosso è girato su
un'impalcatura di API aggiunta alla base `a21f2e4`. Dopo il rosso sono arrivati `WatchTrustTest`,
`laLetturaChiedeAdAndroidFeatureEMetadati`, `unNuovoMotivoRichiedeLaCapacitaSuEntrambiILati`, la parte di B5 e la
matrice scura di B9. Le due esecuzioni del controllo degli APK coprono API 32 e 35.

| Suite | Test falliti prima della correzione |
|---|---|
| `WearCodecTest` | `riconosceLaVersioneFuturaAncheDalPercorso`, `ilSalutoDichiaraLeVersioniSupportate`, `scartaSoloLeVociConIconeNonAmmesse`, `catalogoOltre64KiBNonLancia` |
| `WatchDebugTest` | `unaVarianteDiProvaRemotaNonSiInstalla`, `ilLinkE4RaggiungeLaVocePubblicata`, `appEStorePubblicatiSonoVisibiliSoloInAnteprima` |
| `WatchCatalogTest` | `rifiutaUnRepositoryEstraneoAncheConFirmaGiusta`, `isolaOgniElementoDelloStoricoESalvaIConflittiValidi`, `soloAbiNoteConAlmenoUnaA64Bit`, `dueVociPerLoStessoPacchettoInvalidanoEntrambeLeSezioniWear` |
| `WatchQueueTest` | `unaVersionePiuNuovaSostituisceSoloIlLavoroInAttesa` |
| `ApkArchiveValidationTest` | `rifiutaAncheUnSoloMarcatoreWearConHashCorretto` |
| `StorePhase1IntegrationTest` | `ilRifiutoPrimaDellaSessioneConservaIlCodiceWatchApk` |
| `StoreUiPhase2Test` | `dettaglioMostraSoloUnaBuildOrologioValida` |

Il lotto mirato `pampa-o23-fix-verde` (`t5asf5b3`) ha superato 40 test. La prima verifica release
`pampa-o23-fix-release` (`t5aw253f`) ha riprodotto due dipendenze del banco di prova dal manifest debug
in `mergedManifestRequiresTlsAndPreservesOnlyTheIntendedIpcEntrypoints` e
`dettaglioMostraSoloUnaBuildOrologioValida`. I test controllano le attività esportate per variante
e registrano l'activity di Compose solo in Robolectric.

**Verifica finale** con `pampa-o23-fix-finale` (`t5ay6f3a`) superata. Sono passati 13 test del protocollo,
246 debug e 242 release senza esclusioni. Entrambi gli APK compilano. La release è minificata da R8 e
non firmata sulla VM. `lintDebug` riporta 0 errori e 42 avvisi, `lintVitalRelease` è verde.
`compileDebugAndroidTestKotlin` è passato. La prova strumentale sull'APK di test richiede un dispositivo.

- Il [contratto](docs/orologio/contratto.md) specifica anteprima e fonte di prova locale, 100 MiB
  per APK firmato, ABI, marcatori riservati al polso, repository, icone, UUID e capacità. Il controllo
  degli URL e dei redirect al download è pianificato in O5. ClasseViva e PampAI restano senza chiavi
  di prova finché le app non comunicano le impronte.
- **Controllo DEX** con `dexdump` e la mappa R8 del lotto finale. In `WatchTrust` (`md.a`) resta
  soltanto l'impronta pubblicata. L'APK release non contiene il manifest locale, le due impronte
  di prova o `.e4`. Nel DEX complessivo restano `.debug` e `.dev` in `AppPolicy` (`td.v`),
  oltre a `com.pampa.store.debug` in `AccountClientConfig` (`pd.c`). Queste costanti appartengono
  ai moduli Account dell'engine, rimasti invariati.

## Avanzamento Fasi

| Fase | Descrizione | Stato | Note |
|---|---|---:|---|
| Audit | Ispezione `:app`, aggiornamento `engine/` a R35, lettura docs/CHANGELOG/schede, redazione `PIANO.md` e `STATO.md` | **Completata** | Decisioni D1–D7 confermate da Alessio |
| Fase 0 | Fondamenta build Linux/Gradle, `.gitattributes`, `engine.properties`, nuovi moduli R35, `PampaStoreApplication`, fix `MainActivity` | **Completata** | `pampa-store-f0-lint-green` (`assembleDebug`+`testDebugUnitTest`+`lintDebug` 0 errori) + review GPT-6.2 Sol xhigh + `pampa-store-f0-final` (`testDebugUnitTest`+`lintDebug` verde, 0 errori, `SECRET_HITS=0`) |
| Fase 1 | Store Core 2.0: `engine-transfer`, SHA-256 APK, `engine-notify`, fix versioning beta, `ToolCard` Aria `store/app` | **Completata** | Impl GPT-6.2 Sol xhigh + review Claude Primary xhigh (B1, A1–A2, M1–M6, Bassi tutti risolti) + `pampa-store-f1-review-fixes-4` (`assembleDebug` + 86/86 test + `lintDebug` 0 errori, `SECRET_HITS=0`) |
| Fase 2 | Salto Estetico UI 4.0 R35 (`FluidIcons`, toolbar dichiarata, `FluidExpandableSearch`, `FluidDropletActionButton`, `FluidGlassTabs`, `FluidSelect`, `FluidCheckbox`, `FluidSweep`) | **Completata** | Impl Claude Primary xhigh + review GPT-6.2 Sol xhigh (3 Alti, 7 Medi, 1 Basso tutti risolti) + `pampa-store-f2-review-fixes-5` (`assembleDebug` + `compileDebugAndroidTestKotlin` + 117/117 test + `lintDebug` 0 errori, `SECRET_HITS=0`) |
| Fase 3 | Hub Pampa Account (`engine-account-host`, passkey PRF, Google, custodia, QR transfer, `AppearanceStore`, `PlacesStore`/`PlacesConsent`, `StoreBackupJob`) | **Completata** | Impl GPT-6.2 Sol xhigh + review Claude Primary xhigh (1 bloccante, 2 alti, 10 medi e bassi tutti risolti + allineamento contratti server `POST /v1/keys/reset` e `DELETE /v1/passkeys/{id}` verificati con `Fluid engine v4`) + `pampa-store-f3-server-align-1` (`assembleDebug` + `compileDebugAndroidTestKotlin` + 145/145 test + `lintDebug` 0 errori, `SECRET_HITS=0`) |
| Fase 4 | Hub Persone, Rubrica, Chat (`PeopleChatMethods` M-20, `PeopleGroups` M-26 con `groups = false`, `PeopleChatSeals` M-41) e `engine-push-fcm` | **Completata** | Impl Claude Primary xhigh + review GPT-6.2 Sol xhigh (3 bloccanti B1–B3, 7 alti A1–A7, medi/bassi tutti risolti: sync `K_com(persona)`/`K_com(rubrica)`, recinzione generazione, `verifiedTlsSocket`, M-45 nome account+lock+`POST_NOTIFICATIONS`, deep link F7 `people`+`pid`/`people.add`, `PUT /v1/devices/{id}/push` strict) + `pampa-store-f4-review-fixes-4` (`assembleDebug` + `compileDebugAndroidTestKotlin` + 180/180 test + `lintDebug` 0 errori, `SECRET_HITS=0`) |
| Fase 5 | Coordinamento `Fluid engine v4` / `Pampa Mail`, hardening sicurezza IPC/D2D/R8 (`assembleRelease`), accessibilità 200%/RTL/chiaro-scuro | **Completata** | Impl GPT-6.2 Sol xhigh + review Claude Primary xhigh (0 bloccanti; A2, M1–M4, B1–B4 risolti + 2 bug TalkBack `HubField`/`QrScannerScreen` corretti; A1 LibrePods GPL-3.0 § 7 tracciato per decisione titolare) + `pampa-store-f5-final-1` (`assembleRelease` 8,4 MiB + `assembleDebug` + `compileDebugAndroidTestKotlin` + **195/195 test** + `lintDebug` & `lintVitalRelease` 0 errori, `SECRET_HITS=0`) |
| Fase 6 | Verifica su dispositivo reale Tab S9 via PC locale (Giro 1 debug + Giro 2b release R8) + video README | **Completata** | **Giro 1 (`b88d269`, debug):** 0 crash/ANR, cold start 1.754 ms, GPU 120 Hz `p50=5/p95=8 ms`, 14 screenshot + video 22,73 s (`D:\pampa-store-qa\run1\`), guardia firma IPC verificata dal vivo, 3 rifiniture UI applicate (`2f9f5b0`). **Giro 2b (`1.9.1-r8qa`, vera variante `release` R8 + `isShrinkResources`, Claude Opus 5.5 xhigh):** 0 crash/ANR/errori R8 (`84.689` righe), true `COLD` start **`424 ms`**, jank **`3,27%`** (5.137 frame 120 Hz senza `screenrecord`), GPU `6/7/8/12 ms`, 8 screenshot (`D:\pampa-store-qa\run2b\`), ispezione visiva offline **Codex `gpt-6.2-sol xhigh`** (**APPROVATO CON NOTE**: 5/5 rifiniture Light OK, Account Dark nitido, rilevato clipping 200% su `FluidFloatingTabBar` confermato come `FT-02a` e risolto in R36). Post-check indipendente Tab S9 100% pulito + riepilogo `engine/ADOZIONE.md` integrato in R36. |
| R36 | Adozione Fluid Engine 4.0 R36 (`9ef28de44`): sigilli Chat `ST-01`, `CustodyService.reset` `ST-03`, `updateDisplayName` `ST-04`, `ST-07a/b`, `detach` `ST-09`, `FW-01/11/12`, `FT-02a` | **Completata** | Submodule `engine/` → `9ef28de44` + `engine.properties` (`9ef28de`); `PeopleChatOptions(groups = false, seals = true)` + `PeopleConfig(chatSeals = true)` + `attachSeals` + `pumpSeals` + `detach` (`ST-01`/`ST-09`); `CustodyService.reset` con pre-controllo `methods.recovery`, `prfCopy` + `addPrfDoor` su ripresa, `createRecoveryCode()` post-reset e `pending-reset` epoca-gated (`ST-03`); `AccountSession.updateDisplayName` (`ST-04`); `AccountSections.CHAT_REQUEST` (`ST-07b`); verifica `FT-02a` al 200% in `StoreAccessibilityMatrixTest`; review cross-model indipendente **Claude Opus 5.5 Primary `xhigh`** (rilievi `ST-03` risolti + re-check **APPROVATO CON NOTE**); `pampa-store-r36-final-4` (`assembleDebug`, `assembleRelease` R8, **204/204 test verdi**, `lintDebug` 0 errori, `lintVitalRelease` OK), `SECRET_HITS=0`. Orchestrazione ripresa su Claude Opus 5.5 (direttiva modelli 2026-12-08). |
| Orologio | Lo Store gestisce le app Pampa per Wear OS (ClasseViva, Fluidify, FluidWeather, PampAI): `:wear` sul polso, prima installazione ADB, catalogo e aggiornamenti. Fasi O0–O9 | **O0–O7 fatti, rivisti e uniti. O8 provata sui dispositivi veri il 17/12. Prossimi: riprova delle correzioni e finestra O6** | Piano e analisi (GPT-6.3 Astra) in `docs/orologio/`; contratto v1 girato dall'engine alle quattro app il 2026-12-15; decisioni di Alessio 1–4 nel piano. Cinque giri di ricontrollo sull'incontro telefono ↔ polso e revisione indipendente dell'autonomia (Claude Opus 5.5, 16 e 17/12). O8 su Galaxy Watch 7 e S25: consegna, aggiornamenti automatici, autoaggiornamento e Wi-Fi senza telefono riusciti; cinque difetti corretti (C1–C5 nel piano). La prima installazione ADB dal telefono (O6) è ancora da provare sul vero |

---

## Rilievi chiave dall'audit iniziale

1. **Bloccante build Linux:** `gradle.properties:5` contiene `org.gradle.java.home=C:/Program Files/Microsoft/jdk-17.0.18.8-hotspot` (Windows hardcoded). Andrà rimosso nella Fase 0 insieme all'aggiunta di `.gitattributes` (`gradlew text eol=lf`).
2. **Sicurezza APK:** `VersionInfo` non legge ancora `sha256` (introdotto dal publisher in `b5a6bc6`), e `StoreEngine` non verifica né SHA-256 né `sizeBytes` né `versionName` prima del commit `PackageInstaller`.
3. **Bug versioning beta:** `isVersionNewer("1.4.0-beta.2", "1.4.0-beta.1")` ritorna `false`, e `CatalogResolver` riclassifica su `STABLE` una beta non identica a `entry.beta?.version`.
4. **Gap engine su Sigilli Chat (`F8.115e` / M-41):** su R35 (`5616b73c`), `PeopleChatSeals` è pronto e testato, ma `PeopleChatMethods` non espone ancora `attachSeals(...)` né `chat.seal` tra le proprie `capabilities` (`PeopleChatMethods.kt:134`). Da coordinare con `Fluid engine v4` e `Pampa Mail`.
5. **Vincolo gruppi Chat (`F8.132e` / M-26):** `PeopleChatOptions.groups = false` deve restare **rigorosamente spento di serie** in produzione finché S16/S3/S12/S13/S15 e l'informativa non sono pronti sul server.
6. **Scanner QR:** `engine-qr` fornisce solo la generazione (`FluidZxingQr` / `FluidQrCode`), non la lettura da fotocamera. Per il passaggio chiavi QR e i contatti QR servirà uno scanner leggero CameraX + ZXing (più fallback manuale).
7. **Copertura test attuale:** 7 file unitari JVM (677 righe) + 1 `androidTest` (202 righe); nessun test Robolectric né test di sicurezza IPC.

---

## Dopo la 2.0.0

- **Catalogo ridotto a nove app più lo Store (25/12/2026, scelta di Alessio).** Fuori dall'indice: `codex` (entrerà in Pampa Mail), `keyvoice`, `pampa-star-shooter`, `pampa-widgets`, `universal-converter`, `galleria`, `pampa-invaders`, `pampa-skylines`. Repository e release restano. È il commit `26229e4` di `Casual76/Pampa-store`: per tornare indietro si annulla quello. Chi ha già quelle app le tiene e le usa, ma lo Store non gliele mostra più. Provato con la 1.9.1 pubblica su Android 13 e con `ShorterCatalogTest` sulla 2.0.0.
- **Stesso nome di versione, codice diverso (2.0.1, 26/12/2026, da provare su Android).** Il publisher scrive `versionCode` se lo legge dall’APK del telefono. È facoltativo e i lettori precedenti ignorano le chiavi nuove. Da 1.2.0 (7) a 1.2.0 (8) lo Store propone l’aggiornamento anche in sottofondo, nelle notifiche e nel bridge. Il contrario resta fermo. Con nomi diversi o senza codice vale il confronto di prima. Dalla cronologia «Reinstalla la X» rimette la versione in uso senza disinstallare e senza cancellare i dati, anche quando il catalogo la elenca solo sul canale. Prima di passare il file ad Android si verifica anche il codice reale. Resta il divieto di sostituire un APK già pubblicato con un altro sullo stesso tag.
- **Icone piccole nell'elenco del catalogo:** erano circa 20 dp dentro il riquadro grigio da 32. Nella 2.0.1 sono da 38 dp e senza riquadro, come in Aggiornamenti (26/12, da guardare su uno schermo vero).
- **Errore di rete scritto da programmatore (visto su Android 13 il 25/12/2026, 2.0.0; corretto il 26/12, da provare: `OfflineCatalogTest`).** Se la prima lettura scade, il catalogo dice «Connect timeout has expired [url=https://raw.githubusercontent.com/…]»: `refreshCatalogInternal` mostra `error.message` così com'è. Va detto a parole («Il catalogo non risponde. Riprova quando c'è rete.»). Nello stesso momento il controllo di fondo aveva già salvato un catalogo buono sul telefono, ma la schermata non l'ha usato: dopo un errore conviene rileggere la copia salvata.
- **Lista «fuori dal catalogo» nel publisher (chiesta dal coordinatore il 25/12/2026; fatta il 26/12, `RETIRED_APPS`).** `upsert_store_manifest` rimetteva nell'indice la voce di qualunque app si pubblicasse. Ora il publisher si ferma prima di scrivere per `codex`, `pampa-star-shooter`, `pampa-widgets`, `keyvoice`, `universal-converter`, `galleria`, `pampa-invaders`, `pampa-skylines`.
- **Scaricare in roaming o su dati mobili senza dirlo (E-309, 2.0.1, 26/12/2026, da provare su Android).** Con `avoidsConstrained` lo Store aspetta in roaming, con il risparmio dati e con «Usa pochi dati». Spiega perché e offre «Scarica comunque» per il gruppo di «Aggiorna tutto», anche per le app che partono dopo. Sulla normale rete a consumo scarica subito e indica prima i MB della selezione, Store compreso. Se manca un peso, dice che il totale è sconosciuto.
  - Le app dell’orologio chieste a mano passano da un download separato: la stessa regola è scritta sul ramo `prova-2.0.1` (`418f4c3`, `abd06a5`) e **non** è nella 2.0.1, dove l’orologio è spento.
  - **Limite dell’engine `8ba111a` su Android 8 e 8.1.** `FluidConditions.allows` ferma il roaming, ma sotto API 28 `EngineNetwork.capsOf` mette sempre `notRoaming` a vero. Propongo di far leggere all’engine il roaming della rete attiva anche sulle API 26 e 27 e provarlo su quelle due versioni. Nessun controllo parallelo nello Store.
- **Versione più vecchia dalla cronologia (26/12/2026).** La 2.0.0 fa disinstallare l'app prima di sapere se quella scelta si può installare, e con un aggiornamento già in coda installava quello. Nella 2.0.1 tornare indietro è **fermo**: il messaggio dice che app e dati restano, e che chi vuole comunque quella versione deve disinstallare lui l'app da Android, perdendone i dati; con un'operazione in coda la cronologia si ferma e lo dice. Il giro completo (prima il file verificato sul telefono, poi la disinstallazione) è scritto sul ramo `scarico-sicuro`, `4a4da1a`, per la versione dopo.
- **E-318 · «Non si legge» preso per «non c'è» (scritto il 25/12/2026, ramo locale `e318-file-che-non-si-leggono`, NON ancora provato).** `File.exists()` e `listFiles()` rispondono «no» anche a un errore di passaggio. Da noi portava a cancellare persona, rubrica, gruppi e sigilli in tre posti: all'avvio con la cartella `session` che non si elenca (`StoreAccountHost`), con `owner` che non si legge o è rimasto vuoto (`StorePeople.readOwner`), e toccando «Attiva Persone» quando la persona non si era potuta aprire (`activateLocked`). Con un proprietario che non si legge la persona non si cancella e non si collega a nessuno, finché non si legge. Regola in `StoreFiles.kt`: assente solo con `NoSuchFileException`, il resto si riprova. Prove in `StoreUnreadableFilesTest`.
  - Con l'engine R39.5 la nostra `readOrAbsent` va sostituita con la sua. Attenzione all'import: senza `java.nio.file.NoSuchFileException` Kotlin prende la propria, e nessun file risulta mai assente.
  - Restano, senza cancellare niente di importante: `chat-signin` che non si legge dà un segno nuovo (Mail deve ripresentarsi), `forgotten-doors.json` che non si legge si riscrive e dimentica una porta da togliere, `sync-versions.json` riparte da zero e il server risponde con un conflitto che si fonde. Da chiudere prima di aprire l'account.
  - **Una rubrica svuotata poteva arrivare al server (trovato il 26/12/2026, c'è anche nella 2.0.0 pubblicata; corretto qui per la 2.0.1, da provare).** Se lo stato delle persone non si apre più (chiave persa, file a metà) l'engine riparte da vuoto, e `syncCopies()` caricava quel vuoto con la versione giusta: il server perdeva i contatti. Ora `pushRubrica` legge prima la copia del server; se in quello che sta per mandare manca un contatto non tolto da qui, unisce le due; se manca ancora non manda niente. Una risposta a metà o una sessione cambiata fermano l'invio.
  - **Di proposito questa è la versione semplice.** Quella completa (ramo locale `e318-completo`, `0a14f69`) aveva tre giri di correzioni, e la terza rilettura ci ha trovato perdite di dati nuove: condizione del coordinatore per la firma, 26/12/2026. **Restano fuori dalla 2.0.1, da chiudere prima di aprire l'account:** blocchi persi se lo stato riparte da vuoto e non c'è nessun contatto; persona con la chiave persa da riprendere dalla copia; «Ricomincia» con il disco che non risponde, e con un secondo dispositivo; uscita con modifiche non ancora salvate (va detto, e va data la possibilità di riprovare); versioni che salgono a ogni apertura con due dispositivi; un dispositivo rimasto alle chiavi di chat di prima, che le rimette sul server al posto di quelle nuove (fermarlo avrebbe fermato anche i suoi contatti: si chiude con l'unione delle chiavi nella R39.6).
  - **Quarta e ultima rilettura (26/12/2026, solo codice).** Chiusi: la persona che restava scollegata fino al riavvio se `owner` non si leggeva per un attimo (`StorePeople.connected`), e i 3 secondi dell'uscita, ora 6 perché c'è una richiesta in più.
  - **La 2.0.1 non esce su un engine prima della R39.5.** Con la R39.4 `PeopleStateStore.load()` può tenere in memoria un elenco vuoto mentre il file buono è sul disco, e l'unione con la copia del server lo riscriverebbe: si perderebbero richieste, buste in coda e modifiche non ancora caricate. La prova è sul ramo `r395-accesso-illeggibile`, perché con la R39.4 cade.
  - **Casi noti, lasciati fuori:** stessa persona tolta, rimessa e ritolta con l'orologio spostato: torna in elenco, o ferma i caricamenti della rubrica finché non la si riaggiunge (si chiude con `addedAt` dopo la lapide, R39.6). `owner` rimasto vuoto: Persone risponde sempre «riprova» finché non si esce dall'account; con `fd.sync()` non dovrebbe più nascere. `owner` vuoto o illeggibile, persona sparita e `persone.bin` di un altro account insieme: la persona ripresa dal server si troverebbe quell'elenco.
  - **Per l'engine R39.6:** `importState` unisca le chiavi della chat (a parità di `lastActivity` oggi sostituisce tutto il contatto, e può togliere una chiave più nuova), gruppi e spazi per epoca; `addedAt` dopo la lapide; lapidi per gli sblocchi.
- **Testi dell'uscita dall'account (25/12/2026, ramo locale `testi-uscita`, senza build).** Letto nel codice pubblico: uscendo di propria volontà nessuna app cancella niente (lo Store manda solo `state`; cancellano solo con `wiped`, l'uscita da remoto). Ma **FluidWeather e Fluid Transit svuotano i propri dati se poi entra un altro account**, ed è quello che fa chi ha perso il primo: tutti i testi dell'uscita ora lo dicono. Da guardare a 200% e sul telefono stretto: sono più lunghi.
- **Persone senza copia (visto nel codice il 25/12/2026, da correggere prima di aprire l'account).** Chi non ha avviato la cifratura può attivare Persone, ma la copia sul server non esiste (`StorePeopleSync` vuole le chiavi). Uscendo, `wipeLocal` toglie scheda e contatti per sempre, e l'avviso non lo dice: `exposed` guarda solo chi la custodia ce l'ha. O si chiede la cifratura prima di attivare Persone, o l'uscita lo dice e propone di avviarla.

## Coordinamenti esterni previsti

- **Fluid Engine:** `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)` — **RILASCIATI E ADOTTATI IN R36 (`9ef28de44`, 2026-12-08):**
  - **`ST-01` (`ADOTTATO`):** `PeopleChatMethods.attachSeals(people, seals)` + `PeopleChatOptions(groups = false, seals = true)` + `PeopleConfig(chatSeals = true)` + `pumpSeals()` su `ring()` e `foreground()` + test end-to-end sigilli via `StoreAccountHostProvider`.
  - **`ST-02` (`ADOTTATO`):** `AccountChangedBroadcaster` con `BroadcastOptions.setShareIdentityEnabled(true)` su API ≥ 34 (`F8.72`).
  - **`ST-03` (`ADOTTATO`):** `CustodyService.reset(doors)` con `CustodyPending` + `Idempotency-Key` integrato in `StoreAccountController.reset(...)` (con pre-controllo `methods.recovery`, `prfCopy` + `addPrfDoor` su ripresa, `createRecoveryCode()` post-reset, `recoveryCodeSeen()` pre-reset e `pending-reset` epoca-gated). Segnalato per R37 il `clearPending()` su 4xx definitivi e `pendingReset()`.
  - **`ST-04` (`ADOTTATO`):** `AccountSession.updateDisplayName(...)` sotto `lock` con broadcast `"state"`, collegato da `StoreAccountController.updateDisplayName` e `publishProfile`.
  - **`ST-05` & `ST-06` (`ADOTTATI`):** `KeyCustody.verifyTags` (porte `prf:*`/`recovery` rimosse + K2 in lettura) e `Idempotency-Key` su `ensureDeviceDoor`, `addPrfDoor`, `rotate`.
  - **`ST-07a/b` (`ADOTTATI`):** `"wipe.done"` instradato in `AccountChatCapabilities.forMethod` (`PampaChats.wipeDone()`) + `StoreChatConsent.SECTION = AccountSections.CHAT_REQUEST`.
  - **`ST-08` (`ADOTTATO`):** verifica hostname TLS (`endpointIdentificationAlgorithm = "HTTPS"` + `HostnameVerifier`) presente anche in `PeopleSocket.defaultSocket`.
  - **`ST-09` (`ADOTTATO`):** `PeopleChatMethods.detach(client)` chiamato in `leave()` e `personaAfterReset()`. Segnalata per R37 `PeopleChatSeals.close()`.
  - **`FW-01/PS-02/CV-01` & `FW-11/12` (`ADOTTATI`):** `AppPolicy.DEFAULT` con `sync.data` per Fluid Weather, ClasseViva Expressive e Pampa Sounds (verificato in `StoreAccountHostProviderTest`) + `AccountProtocol.What.SYNC_DATA` / `notifySyncData`.
  - **`FT-02a` (`ADOTTATO`):** risolti sia il taglio orizzontale («Aggiornamenti») sia il taglio verticale inferiore delle etichette in `FluidFloatingTabBar.kt` al 200%, verificati nella matrice `StoreAccessibilityMatrixTest` (tablet `840dp` zero ellissi e zero tagli; telefono `360dp` ellissi pulita a destra e zero tagli verticali).
  - **`engine/ADOZIONE.md` (`INTEGRATO`):** sezione Pampa Store integrata in R36.
  - **Contratto `PUT /v1/devices/{id}/push` verificato:** `{"token":"<fcm>"}` (`max 4096`, `[A-Za-z0-9:_.\-]+`) per registrare, `{"token":null}` per rimuovere all'uscita.
  - **Nota «Vicino» (`NearbyPairing`):** motore e UI pronti (`NearbyLink` iniettabile), trasporto Google Play Services Nearby non incluso per mantenere `:app` leggero e privo di binari proprietari GMS (allineato a D5).
  - **Nota legale aperta (A1 — GPL-3.0 § 7 / LibrePods, decisione titolare Alessio):** [`LICENSES/Permesso-librerie-Google.md`](LICENSES/Permesso-librerie-Google.md), [`README.md`](README.md) e la pagina Licenze in app estendono il permesso aggiuntivo GPL-3.0 § 7 al codice di Pampa Store e Fluid Engine scritto da Alessio Pampaloni, ma (come già segnalato in `engine/LICENSES/Permesso-librerie-Google.md:90-97`) tale permesso non copre il codice GPL-3.0 di terzi derivato da LibrePods dentro `engine-ui`. Prima di una pubblicazione pubblica con `engine-auth-google`/`engine-push-fcm`, resta al titolare la scelta tra: (1) ottenere permesso § 7 dagli autori LibrePods, (2) distribuire una variante FOSS senza moduli Google/FCM, oppure (3) sostituire il codice LibrePods in `engine-ui`.
- Tab S9 Fase 6: **completati e rilasciati pulitamente sia Giro 1 sia Giro 2b** (post-check indipendenti `Fluid engine v4` 100% puliti).
- **Pampa Mail:** `[Pampa Mail](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/mcp:7ad2781d-1c3d-435f-a14c-c3c3022f4572)` — **allineamento completato (2026-12-08):** confermati `chat.request` (M-45 con nome account + `POST_NOTIFICATIONS` + nessun extra), deep link F7 (`people`, `people`+`pid`, `people.add`), `groups = false`, e `chat.seal.*` in R36.

---

## Promemoria vincoli VM Cloud Linux & Qualità

- **Mai toccare** `desktopApp` o il server `Pampa-account`.
- **Gradle solo via `gradle-slots` MCP** (`gradle_prepare`), sempre con `--max-workers=2`, `JAVA_TOOL_OPTIONS="-Duser.language=it -Duser.country=IT"`, e `-Pkotlin.daemon.jvmargs=-Xmx4096m` per `engine-ui`/Compose. Max 1–2 lotti concorrenti.
- **Zero segreti in git:** verificare `SECRET_HITS=0` su ogni diff prima di commit/push; coordinate opzionali solo in `local.properties` (non tracciato).
- **Review cross-model obbligatoria** a fine di ogni fase/pacchetto sostanziale.
