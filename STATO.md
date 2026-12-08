# Pampa Store Android — Stato Operativo Migrazione R35 & Hub Account

- **Ultimo aggiornamento:** 2026-12-08
- **Branch corrente:** `t3/pampa-store-engine-r35-hub` (base `origin/master` @ `b5a6bc6`)
- **Submodule `engine/`:** aggiornato al commit R35 **`5616b73c29e1872aaee6a30436ce9ab4d1bf52db`** (`origin/t3/liquid-glass-engine`, `4.0.0-dev`)
- **Stato corrente:** **Tutte le Fasi (0–6) completate e verificate su branch `t3/pampa-store-engine-r35-hub`**

---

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
| Fase 6 | Verifica su dispositivo reale Tab S9 (`R52X50DKRBW`) via PC locale (Giro 1 debug + Giro 2b release R8) + video README | **Completata** | **Giro 1 (`b88d269`, debug):** 0 crash/ANR, cold start 1.754 ms, GPU 120 Hz `p50=5/p95=8 ms`, 14 screenshot + video 22,73 s (`D:\pampa-store-qa\run1\`), guardia firma IPC verificata dal vivo, 3 rifiniture UI applicate (`2f9f5b0`). **Giro 2b (`1.9.1-r8qa`, vera variante `release` R8 + `isShrinkResources`, Claude Opus 5.5 xhigh):** 0 crash/ANR/errori R8 (`84.689` righe), true `COLD` start **`424 ms`**, jank **`3,27%`** (5.137 frame 120 Hz senza `screenrecord`), GPU `6/7/8/12 ms`, 8 screenshot (`D:\pampa-store-qa\run2b\`), ispezione visiva offline **Codex `gpt-6.2-sol xhigh`** (**APPROVATO CON NOTE**: 5/5 rifiniture Light OK, Account Dark nitido, rilevato clipping 200% su `FluidFloatingTabBar` confermato come `FT-02a` già in chiusura in `R36-G`). Post-check indipendente Tab S9 100% pulito + riepilogo `engine/ADOZIONE.md` consegnato a `Fluid engine v4`. |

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

## Coordinamenti esterni previsti

- **Fluid Engine:** `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)` — **CONFERMATI per R36 (2026-12-07 / 2026-12-08):**
  - **`ST-01`:** `PeopleChatMethods.attachSeals(people, seals)` + `PeopleChatOptions.seals = false` di serie, instradamento `chat.seal.*` sotto serratura `g`/punto d'uscita, `sendCheck`/`sealOutgoing`, `unsealed`/`waiting` (niente wrapper temporanei lato Store).
  - **`ST-02`:** `AccountChangedBroadcaster` con `BroadcastOptions.setShareIdentityEnabled(true)` su API ≥ 34 (`F8.72`).
  - **`ST-03`:** `CustodyService.reset(...)` con `savePending` + `Idempotency-Key` (+ nota gap server `recoveryAuth` in `POST /v1/keys/reset`). Verificato che oggi `POST /v1/keys/reset` accetta solo `{ confirm: "ricomincia", epoch, doors }` e `assertDoorOwners` richiede `recovery_codes` esistente per `"recovery"`.
  - **`ST-04`:** `AccountSession.updateDisplayName(...)` sotto `lock` con broadcast `"state"`.
  - **`ST-05`:** `KeyCustody.verifyTags` con porte `prf:*`/`recovery` rimosse legittimamente. Verificato che `DELETE /v1/passkeys/{id}` e `DELETE /v1/recovery` rimuovono già le rispettive porte nello stesso batch atomico lato server.
  - **`ST-06`:** `Idempotency-Key` su `CustodyService.ensureDeviceDoor`, `addPrfDoor`, `rotate`.
  - **`ST-07a/b`:** instradamento `"wipe.done"` in `AccountChatCapabilities.forMethod` (`PampaChats.wipeDone()`) + `AccountSections.CHAT_REQUEST` / `chatRequestIntent` senza `FLAG_ACTIVITY_NEW_TASK`.
  - **`ST-08`:** verifica hostname TLS (`endpointIdentificationAlgorithm = "HTTPS"` + `HostnameVerifier`) in `PeopleSocket.defaultSocket` prima di inviare `Authorization: Bearer` (già mitigato lato Store con `verifiedTlsSocket`).
  - **`ST-09`:** `WeakHashMap<PeopleClient, PeopleGroups>` in `PeopleChatMethods.groupEngines` (lato Store `attachGroups` viene chiamato solo con `groups = true`).
  - **`FT-02a` (`R36-G`):** clipping orizzontale («Aggiornamenti» → «giorname») e verticale inferiore delle etichette in `FluidFloatingTabBar.kt` a `font_scale=2.0`, confermato da `Fluid engine v4` come già in chiusura dentro `R36-G` (condiviso anche il dettaglio del chevron `FluidListRow` Dark `~2,9:1`).
  - **`engine/ADOZIONE.md`:** riepilogo completo di adozione Pampa Store (21 moduli `engine-*` + 1 test, scelte Hub/Persone/Chat/FCM/Licenze/R8) già consegnato e in integrazione in R36.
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
