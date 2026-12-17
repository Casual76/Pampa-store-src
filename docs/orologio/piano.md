# Pampa Store · Orologio (Wear OS) — piano a fasi

_2026-12-15, approvato da Alessio con le quattro decisioni in fondo. Analisi di base: [analisi-fluidify-classeviva.md](analisi-fluidify-classeviva.md)
(GPT-6.3 Astra, Fluidify `d3610e81` e ClasseViva `ffcc844` a confronto). Base del codice: `t3/pampa-store-f109`
(engine R38 `2f13ea06`), su un ramo nuovo `t3/pampa-store-orologio`._

## La decisione (Alessio, 15/12)

Lo Store gestisce **da solo** le app Pampa per orologio: prima installazione (ADB senza fili compreso),
aggiornamenti, versioni e catalogo. L'orologio funziona soltanto con lo Store. Le app smettono di consegnare da sé
la loro parte per orologio, **ma solo quando la versione dello Store funziona**.

- **Le app per orologio sono quattro:** ClasseViva Expressive, Fluidify, FluidWeather e PampAI. FluidWeather e
  PampAI sono nuove, decise il 15/12.
- **L'orologio di Alessio è un Galaxy Watch 7.** Per Samsung il modello è su Wear OS 6 (Android 16) da luglio 2026,
  ma la versione del suo esemplare va letta prima della prova.

## Il disegno

```
 TELEFONO                                          OROLOGIO
 ┌───────────────────────────────┐                 ┌──────────────────────────────────┐
 │ Pampa Store (:app)            │   Data Layer    │ Pampa Store per Wear OS (:wear)  │
 │  · catalogo con sezione wear  │◀──────────────▶│  stesso pacchetto, stessa firma  │
 │  · sezione «Orologio»         │  messaggi +     │  · installer di tutte le app     │
 │  · coda per (orologio, app)   │  canale APK     │    Pampa per orologio            │
 │  · prima installazione ADB ───┼── Wi-Fi ──────▶│  · riverifica + PackageInstaller │
 └───────────────────────────────┘   (una volta)   └──────────────────────────────────┘
```

**1. Un'app «Pampa Store» per Wear OS.** È il modulo `:wear`: stesso `applicationId` dello Store (`com.pampa.store`,
e `.debug` per la variante di prova), stessa firma, `minSdk 33`, cioè Wear OS 4 e successivi.
- Il Data Layer collega solo app con lo stesso pacchetto e la stessa firma. Lo Store del telefono non può parlare
  con l'app orologio di ClasseViva o di Fluidify: serve un pezzo nostro sull'orologio.
- È l'installer delle app Pampa sull'orologio: `PackageInstaller`, `PACKAGE_SOURCE_STORE`,
  `UPDATE_PACKAGES_WITHOUT_USER_ACTION` e, da Android 14, la proprietà degli aggiornamenti per le app nuove.
- Dopo la prima volta ADB non serve più.

**2. La prima installazione via ADB senza fili**, una volta per orologio, dalla sezione «Orologio» del telefono.
Richiede Android 12 o successivo sul telefono. Lo Store mantiene `minSdk 26`.
- La sequenza: scoperta mDNS, abbinamento col codice a 6 cifre, installazione del solo `:wear` dello Store
  (APK verificato prima dell'abbinamento), `appops REQUEST_INSTALL_PACKAGES allow`, controllo dal polso che
  l'autorizzazione sia davvero attiva, apertura.
- Lo Store tenta lo spegnimento del debug senza fili solo con il consenso e cancella sempre la chiave privata ADB.
- Via ADB passa solo lo Store per orologio. Le app si installano poi dallo Store sul polso, con le sue verifiche.

**3. La fiducia.** I certificati ammessi per ogni pacchetto sono **scritti nello Store** (`WatchTrust`), non presi
dal catalogo.
- Il campo `signers` del manifest deve coincidere con quelli scritti nello Store, altrimenti la release si rifiuta.
- L'orologio riverifica sui byte della sessione: pacchetto, firma, `versionCode`, SHA-256, dimensione, SDK minimo,
  ABI, `android.hardware.type.watch` e il segno `com.pampa.store.WEAR_APK`.
- Un'app per orologio in più richiede una release dello Store.

**4. Il catalogo.** L'app per orologio è la sezione `app.wear` del `manifest.json` dell'app del telefono, con lo
stesso `app.id`. Non è mai una voce a sé.
- La coda e lo stato sono per `(destinazione, orologio, app)`: lo stato del telefono non finisce sulla scheda
  dell'orologio.
- Lo Store non installa mai un APK per orologio sul telefono, né il contrario.
- Lo Store per orologio ha la sua voce in `storeReleases.wear` dell'indice.

**5. Gli aggiornamenti.** Il telefono confronta l'inventario dell'orologio col catalogo quando aggiorna il catalogo,
lavoro che esiste già. Poi scarica con `engine-transfer`, verifica, offre all'orologio e manda l'APK sul canale
Data Layer verso quel solo orologio. L'orologio riverifica e installa.
- Una sessione attiva per orologio.
- «Annulla» vale nei due versi.
- I nuovi tentativi si fanno solo per rete e stalli.

**6. Le app.** Nell'app del telefono il tasto «Installa/Aggiorna sull'orologio» apre lo Store sulla voce giusta. Le
app per orologio non contengono codice di consegna né di aggiornamento.

## Basi del codice (dall'analisi)

| Pezzo | Base | Cosa cambia |
|---|---|---|
| ADB e abbinamento | ClasseViva (`WatchAdbInstaller`, `WatchAdbRules`) | Corretti i difetti B1–B5 trovati da ClasseViva:<br>• certificato riletto con la factory di sistema e prova R8 a dati puliti;<br>• limiti veri su ogni I/O di libadb e «Annulla» a ogni passo;<br>• errori distinti;<br>• al «Riprova» si chiede solo la porta;<br>• guida Galaxy e Pixel.<br>Inoltre: chiave effimera, niente `-g`, TLS 1.3 ed esportazione del materiale di chiave della piattaforma da API 31. |
| Manifest e versioni | ClasseViva (`WatchManifest`, `WatchVersions`) | Esiti distinti (pubblicata, non pubblicata, rotta, irraggiungibile), «più nuovo» per `versionCode`, beta per codice massimo, solo HTTPS verso origini ammesse. |
| Verifica APK | ClasseViva + controlli di Fluidify | Verificatore puro con rifiuti tipizzati. In più: nome del pacchetto, feature, SDK minimo, ABI, firmatari per app. |
| Installer sull'orologio | ClasseViva per stati ed esiti, Fluidify per la conferma | Diventa un installer per molte app. Il registro delle sessioni è persistente e si recupera dal sistema dopo un riavvio. |
| Trasporto e protocollo | ClasseViva per porte, stati, scadenze e coda; Fluidify per vicinanza del nodo e chiusura del canale | Coordinatore riscritto per più app e più orologi. Ogni operazione ha `operationId`, con inventario, ricevute e annullamento confermato. |
| Aggiornamento senza telefono | ClasseViva corretto (B8) + rete di Fluidify | Un controllo solo per tutte le app, dal primo avvio o dall'ultimo contatto. |
| Test | Entrambe, dalle prove integrate di ClasseViva | Più release minificata e due orologi simulati. |

Da scartare:
- il server musicale e l'RPC di Fluidify;
- il download Wi-Fi doppio;
- la scelta di un APK arbitrario in release;
- l'adozione forzata via ADB delle app già installate (decisione 4).

## Il contratto per le app (mandato all'engine il 15/12, che lo gira alle quattro app)

Il testo di riferimento, con le risposte alle domande delle app, è [contratto.md](contratto.md). Qui sotto il riassunto.

Il contratto ha quattro parti: la sezione `app.wear` del manifest, i requisiti dell'APK per orologio, il link
diretto e il passaggio dalla consegna fatta da sé allo Store.

### La sezione `app.wear` del manifest

Va nel `manifest.json` dell'app del telefono. **La scrive il publisher dall'APK firmato**, non si compila a mano. Le
versioni vecchie dello Store la ignorano.

```json
"wear": {
  "packageName": "<uguale ad app.packageName>",
  "signers": ["<SHA-256 del certificato di firma>"],
  "stable": {
    "version": "8.0.1", "versionCode": 2026121051,
    "minSdk": 33, "targetSdk": 36, "abis": [],
    "releaseTag": "stable-v8.0.1", "apkAsset": "classeviva-expressive-wear-8.0.1.apk",
    "sizeBytes": 9512345, "sha256": "<64 cifre esadecimali>",
    "changelog": "…", "releaseDate": "2026-12-10"
  },
  "beta": { "…": "stessi campi" },
  "history": []
}
```

### L'APK per orologio

Deve:
- avere lo stesso `applicationId` e la stessa chiave dell'app del telefono, con le varianti di prova
  `.debug` abbinate fra loro;
- essere un APK unico, senza split;
- dichiarare `<uses-feature android:name="android.hardware.type.watch"/>`;
- avere il meta-data `com.pampa.store.WEAR_APK = true` nell'`<application>`;
- avere `targetSdk` ≥ 35, perché gli aggiornamenti senza conferma lo richiedono;
- avere un `versionCode` sempre crescente fra le build per orologio. Il «+50» di ClasseViva va bene, ma non è
  obbligatorio.

Non deve:
- contenere codice di consegna o di aggiornamento da sé;
- dichiarare `REQUEST_INSTALL_PACKAGES`. Va tolto anche se arriva da `engine-update`, con
  `tools:node="remove"`;
- chiedere o rinunciare alla proprietà degli aggiornamenti.

### Il link diretto

`pampastore://watch/<packageName>`, aperto con `Intent.ACTION_VIEW` e `setPackage("com.pampa.store")`.
- Se lo Store non c'è, si apre la pagina di download dello Store.
- Uno Store vecchio, che non conosce il link, apre la Home.

### Il passaggio

Una app toglie la sua consegna solo dopo la prova della migrazione sul Galaxy Watch 7, con una release di passaggio
coordinata. Fino ad allora:
- Fluidify tiene la sua consegna;
- ClasseViva tiene fermi i suoi moduli;
- FluidWeather e PampAI non pubblicano build per orologio.

## Le fasi

| Fase | Cosa | Stima | Scrive · rivede |
|---|---|---|---|
| **O0** Contratto | schema, link, requisiti dell'APK, protocollo (`hello`, `inventory`, `offer`, `status`, `cancel`, `apk/<operationId>`) | S | io · Astra |
| **O1** Prova di fattibilità sul Galaxy Watch 7 ⚠️ | uno Store per orologio minimo, installato via ADB dal PC, prova su un'app di prova distinta: prima installazione con conferma, aggiornamento senza conferma, rifiuto, conferma ritrovata dopo un riavvio, proprietà letta dal sistema. **Fa da cancello:** se non funziona, si corregge la strada prima di costruire il resto | M | Astra · Claude, runner sul PC |
| **O2** Catalogo | `app.wear` e `storeReleases.wear`, `WatchTrust`, versioni per `versionCode`, coda per destinazione, blocco telefono↔orologio, dati di prova locali per le quattro app | M | Astra · Claude |
| **O3** Protocollo | modulo `:wear-protocol` in Kotlin puro, versionato, con capacità negoziate | M | Astra · Claude |
| **O4** Store per orologio | `:wear` completo: ricezione, verifica, installer per molte app con registro persistente, conferma, inventario, notifiche, «Novità», interfaccia `engine-wear` **con catalogo sfogliabile e installazione dal polso** (decisione 1) | L+ | Astra · Claude |
| **O5** Consegna dal telefono | coordinatore per orologio e per app, `FluidTransfers`, costruzione URL degli asset Wear dal repository ammesso e controllo di HTTPS e delle origini GitHub a ogni redirect (anche per le icone), invio sul canale con controllo della vicinanza, annulla e riprova, più orologi; sezione «Orologio» e link diretto | L | Astra · Claude |
| **O6** Prima installazione ADB | come nella tabella delle basi, guida Galaxy e Pixel al 200% e con TalkBack, debug spento e chiave cancellata alla fine | L | Astra · Claude |
| **O7** Autonomia e pubblicazione | aggiornamento senza telefono (decisione 2) e download dal polso per le installazioni chieste senza telefono (decisione 1); `pampa-store-publisher` che estrae i metadati dall'APK firmato e scrive `app.wear` | M | Astra · Sonnet |
| **O8** Prova sul vero | Galaxy Watch 7 + S25, finestra chiesta all'engine, elenco sotto | M | runner sul PC · io |
| **O9** Passaggio delle app | ClasseViva e Fluidify tolgono la consegna, FluidWeather e PampAI nascono senza, tutte mettono il link | — | thread delle app |

O2 e O3 partono subito, in parallelo con O1, perché servono in ogni caso. O4–O6 aspettano l'esito di O1.

### Esito di O1 (16/12/2026): superata

Build `1f47ec8` sul Galaxy Watch 7 di Alessio: SM-L310, Android 16, SDK 36, One UI Watch 8.0. Controllo finale
dell'engine: PASS. Il verbale è sul PC, `D:\pampa-store-o1\1f47ec8\verbale-O1.md`.

| Caso | Esito | Cosa dice |
|---|---|---|
| 1 · rifiuto | superato | −1, poi 3 `ABORTED`; l'app non viene installata |
| 2 · prima installazione | superata | −1, poi 0: la conferma di sistema per un'app diversa dallo Store si usa dal polso |
| 3 · aggiornamento v1 → v2 | **riuscito senza conferma** | esito 0 in 2 secondi, nessun −1 |
| 4 · riavvio con la conferma in attesa | conferma ritrovata | stessa sessione, `RESUMABLE`, «Riprendi», nuovo −1, poi 0 |

Dopo i casi 2, 3 e 4 `initiatingPackageName`, `installingPackageName` e `updateOwnerPackageName` sono lo Store,
con `packageSource` 2 (`STORE`). `BOOT_COUNT` si legge ed è passato da 28 a 29. Il disegno resta quello del piano.

**Limiti della prova:**
- i casi sono girati nell'ordine 2, 3, 1, 4, perché al primo tentativo la richiesta è stata accettata per sbaglio;
- l'accoppiamento l'ha fatto l'engine e lo stato iniziale dello script è stato scritto a mano;
- la finestra di sistema del caso 2 non è stata annotata;
- un solo modello di orologio e APK di debug.

**Per l'app vera:**
- con l'orologio in carica «Spegni» è disattivato e «Riavvia» non c'è: un testo che chiede un riavvio deve dire
  di toglierlo prima dalla carica;
- al primo tentativo Alessio ha accettato la richiesta che doveva rifiutare: prima della finestra di Android lo
  Store deve dire con chiarezza che cosa si sta per installare.

**Per le prossime prove** (decisione di Alessio): l'orologio resta accoppiato al PC. L'indirizzo si legge con
`adb mdns services`. Gli script non spengono più il debug senza fili e non fanno dimenticare il PC.

Ogni fase chiude con:
- verifica completa via `gradle-slots`: `:app` e `:wear` debug e release, test, lint e `lintVitalRelease`;
- `SECRET_HITS=0` prima di ogni commit;
- revisione indipendente da un modello diverso dall'autore: TDD rosso→verde, 200%, TalkBack, RTL, chiaro e scuro,
  sicurezza (ADB, IPC, verifica dell'APK).

Niente pubblicazioni. Modelli (direttiva del 15/12): implementazione a GPT-6.3 Astra xhigh, lavori meccanici a
Sonnet o Haiku, revisioni a un modello diverso dall'autore.

### Prova sul vero (O8)

- [ ] Prima installazione su un Galaxy Watch 7 pulito: scoperta, abbinamento, installazione, `appops`, apertura,
      debug spento e chiave cancellata alla fine.
- [ ] App nuova dallo Store: conferma sul polso, provenienza e proprietà lette dal sistema.
- [ ] Fluidify già installata da sé: dati intatti, presa in carico al primo aggiornamento (decisione 4), poi un secondo
      aggiornamento senza conferma.
- [ ] Errori: codice sbagliato, altra rete o access point che isola, porta non annunciata, «Annulla» a metà di ogni
      passo.
- [ ] Invio interrotto (Bluetooth via, riavvio dell'orologio): stato corretto, parziale buttato, nuovo invio da zero (decisione 3).
- [ ] Catalogo sul polso: sfogliare, installare un'app nuova dal polso col telefono vicino e senza telefono sul Wi-Fi.
- [ ] Rifiuti con il motivo giusto: firma non ammessa, SHA-256 sbagliato, `versionCode` più basso, SDK troppo basso,
      APK da telefono.
- [ ] Release minificata a dati puliti (rischio R8 sulla prima chiave).
- [ ] Senza telefono per sette giorni (simulati).
- [ ] Consumi a schermo spento e in Doze.
- [ ] TalkBack e testo grande sui due lati.

## Rischi

- **La prima conferma per un'app nuova sul polso.** Superato da O1 sul Galaxy Watch 7. Resta da provare sugli
  altri modelli.
- **R8 e Bouncy Castle sulla prima chiave ADB** in release. Rischio strutturale anche in Fluidify, non ancora
  riprodotto.
- **Timeout di libadb.** Gli adattatori O6 conservano il controllo del socket per interrompere le attese.
- **Reti che isolano i dispositivi** (Wi-Fi ospiti, access point con isolamento): l'ADB senza fili non passa.
  Lo diciamo chiaro.
- **Android 15 e 16.** I servizi `dataSync` in background hanno un limite di 6 ore al giorno, il `PendingIntent`
  dell'esito deve essere mutabile e la protezione della rete locale va provata con mDNS.
- **Peso.** Rimosso Conscrypt, resta SPAKE2 per l’abbinamento. Si misurano APK e allineamento a 16 KB sulle quattro ABI.
- **Licenze.**
  - Per libadb si sceglie Apache-2.0 con AdbProtocol BSD-3-Clause. SPAKE2 è LGPL-3.0 con nucleo C ISC.
  - Bouncy Castle è sotto MIT. Vedi [testi e sorgenti](../../LICENSES/adb/README.md).
  - `play-services-wearable` rientra nell'eccezione § 7 dello Store, da aggiornare nell'inventario.
  - Resta il limite LibrePods in `engine-ui`, nota A1, che decidi tu.
- **Varianti di prova.** Lo Store `.debug` parla solo col suo `:wear` `.debug` e installa solo le varianti di
  prova delle app.
- **Verifica degli sviluppatori Android** (FAQ Google del 03/12/2026). L'ADB per prove è esentato, la distribuzione
  dai negozi no. Oggi non risulta un obbligo in Italia. Riguarda tutto lo Store.

## Decisioni prese nel piano (si possono cambiare)

- **Supporto:** si parte dal Galaxy Watch 7; altri modelli e Wear OS 4–6 entrano quando superano la prova.
- **Proprietà degli aggiornamenti:** sì, per le app nuove installate dallo Store, da Android 14.
- **Canale:** l'orologio eredita il canale stabile o beta dell'app del telefono, con una scelta separata per app.
- **Modello che non permette la prima conferma:** lo si dichiara non ancora supportato e si tiene la strada di prima
  finché serve.

## Decisioni di Alessio (15/12)

1. **Sull'orologio: gestione + catalogo.** Lo Store sul polso mostra le app Pampa installate, gli aggiornamenti, le
   novità e le impostazioni, e in più permette di **sfogliare il catalogo e installare app nuove dal polso**.
   - Il catalogo arriva dal telefono come elemento del Data Layer, tenuto sull'orologio anche quando il telefono è
     lontano.
   - Un'installazione chiesta dal polso la consegna il telefono. Se il telefono non c'è e l'orologio è sul Wi-Fi, la
     scarica l'orologio con lo stesso codice dell'autonomia.
   - La conferma di Android resta sempre sul polso.
2. **Senza telefono si aggiorna da solo.** Dopo 7 giorni senza telefono, solo se l'utente l'ha attivato,
   l'orologio aggiorna le app già installate, in carica e su Wi-Fi che non costa.
   - Il conteggio parte dal primo avvio o dall'ultimo contatto.
   - Le app nuove non si installano mai da sole.
3. **Un invio interrotto riparte da zero.** Il pezzo parziale si butta, mentre gli APK completi e verificati restano
   sui due lati. Niente ripresa a metà nella prima versione.
4. **Le app già installate si prendono in carico al primo aggiornamento**, con una conferma sul polso e i dati
   intatti. Niente reinstallazioni forzate via ADB.
5. **Col telefono vicino gli aggiornamenti automatici sono accesi di serie** (17/12). Si spengono dall'orologio. Quelli
   senza telefono (decisione 2) restano spenti finché non li attiva l'utente.

## Note aperte dalle revisioni (da chiudere nelle fasi indicate)

Ricontrollo O2+O3 del 2026-12-15 (Claude Opus 5.5): **APPROVATO CON NOTE**, con M1–M7 e B1–B12 chiusi.

- **Chiuse il 16/12, prima di O4 e O5:** N1 (conflitti con lo storico), N3 (origini degli APK in `ApkOrigins`
  e nel contratto), N4 (icona non ammessa → vuota) e N5 (corpo v1 sulla radice v1, intervallo in `HelloRequest`).
- **In O4:**
  - **Rinviati dalla revisione O1** («Cosa può aspettare O4»):
    - registro per pacchetto con `operationId`;
    - SHA-256 calcolato durante la scrittura;
    - sessioni orfane;
    - `<queries>` in release;
    - autoaggiornamento dello Store;
    - ritmo dei tentativi silenziosi;
    - notifiche.
- **In O4/O5:** collegare davvero M2 (catalogo locale di prova) e M4 (fiducia condivisa) a `:wear`.
- **In O8:** eseguire sull'S25 `WatchArchiveTest` (androidTest di M6, oggi solo compilato) e coprire il ramo
  API ≥ 28 della verifica locale (N2).
- **N6:** chiusa il 16/12, `STATO.md` ora descrive il lotto rosso com'è andato.

Ricontrollo O1 del 2026-12-15 (Claude Opus 5.5): **PRONTO CON NOTE**, con C1–C7 e W1–W4 chiusi. Lo script e il
copione hanno avuto le correzioni N1, N2, N3, N4, N6 e N8, fatte dall'orchestratore e coperte dai test simulati
in `o1-test.ps1`. Restano per **O4**, nel codice di `WearPackageInstaller`:
- **N5:** usare `bootEpoch` solo quando un contatore è `< 0`. Oggi un salto d'orologio di oltre 60 s conta come
  riavvio anche con `BOOT_COUNT` valido.
- **N7:** `runCatching` sull'`abandonSession` di `cancel()`, poi `ABORTED` col messaggio, oppure `reconcile()`.

Ricontrollo O7 del 2026-12-15 (Claude Sonnet 5.5): confronto indipendente con il publisher di `1296869` su
590 scenari, 0 differenze impreviste per il solo telefono. N1 (alta) chiuso dall'orchestratore: il controllo
del codice di consegna cerca solo `PackageInstaller$Session;` e `$SessionParams;`, perché
`play-services-wearable` cita `PackageInstaller` senza installare. Test di regressione aggiunto. Restano note
minori da chiudere **prima della prima pubblicazione reale di un APK per orologio**:
- **N2:** vincoli dei Build Tools via MCP e messaggio senza Java su Windows, da provare sul PC;
- **N3:** chiavi MCP sbagliate non `wear*` danno solo un avviso;
- **N4:** nessun comando di pulizia dopo un errore fra upload e PUT;
- **N5:** due nit.

Ricontrollo O6 del 2026-12-16 (Claude Opus 5.5): **APPROVATO CON NOTE**.
- **Stato:** R1–R15 chiusi. Prima installazione solo da Android 12+ (decisione di Alessio, 15/12), senza
  Conscrypt. L'APK release passa da 20,1 a 9,46 MB.
- **Note basse da chiudere in O4/O5:**
  - **N1:** se la chiusura non parte entro 3 s, il riferimento alla chiave privata resta in memoria fino al GC;
  - **N2:** mancano test sui socket separati per tentativo e sui controlli `PhoneSdk` interni;
  - **N3:** le impronte Gradle non coprono sources/javadoc né bcprov;
  - **N4:** `StoreAccessibilityMatrixTest` è instabile.
- **Ordine obbligatorio in O8:**
  1. il test strumentale TLS/SPAKE2 sulla release QA minificata nell'S25: l'abbinamento con il TLS della
     piattaforma non è mai stato eseguito;
  2. l'abbinamento con un `adbd` vero;
  3. la verifica dell'identità: il nome mDNS coincide col GUID? `persist.adb.wifi.guid` si legge dalla
     shell? Se nessuno dei due funziona, l'installazione si ferma su «identità»;
  4. «Annulla» con il socket TLS della piattaforma.

Ricontrolli di O5 e dell'incontro telefono ↔ polso del 16 e 17/12/2026 (Claude Opus 5.5, cinque revisori): i primi due
**APPROVATO CON NOTE**, il terzo **DA CORREGGERE** per due regressioni medie nate dalle correzioni del secondo, il quarto
**APPROVATO CON NOTE** sulla loro chiusura, il quinto **DA CORREGGERE** per una riga. Nessun rilievo alto, nessuna strada verso
un APK non ammesso.
- **Chiusi dall'orchestratore:** R1–R5, R7–R13, R16 e R17 del primo; V1–V11 del secondo e la richiesta del polso arrivata
  durante una ricerca; W1–W6 del terzo; X1–X6 del quarto e Y1–Y3 del quinto, con le prove per i buchi che avevano trovato. Le
  regole nuove sono in [protocollo.md](protocollo.md), sezione «Identità e consegna».
- **Aperti di proposito, da misurare o decidere in O8:** R6, R14, R15, R18, R19, N10 (vedi [o5-consegna.md](o5-consegna.md)) e
  V12, due finestre rare nei rinvii di WorkManager; Y4, l'attesa su «occupato» che si somma al limite di tempo del lavoro.
- **Da aggiungere alla prova sul vero:**
  1. annullare dal telefono con l'orologio fuori portata durante la conferma, poi «Installa» appena torna;
  2. spegnere il Bluetooth per un istante subito dopo il tocco su «Installa»;
  3. perdere il Wi-Fi durante un automatico con un gesto in attesa, e misurare quanto passa;
  4. riavviare il telefono durante un automatico e restare senza Wi-Fi: la riga deve tornare «in coda»;
  5. rifiutare sul polso con il telefono lontano, poi aprire la pagina sul telefono;
  6. «Installa» sul polso mentre la pagina del telefono sta cercando;
  7. barra al 100 %, togliere lo Store dai recenti, poi confermare o rifiutare sul polso: la conferma non deve sparire e un
     rifiuto non deve far tornare l'app;
  8. «Installa» sul polso, Bluetooth spento e Store chiuso, riaccendere dopo un minuto, poi «Annulla» sul polso: l'app non
     deve arrivare;
  9. «Aggiorna tutto» con due app, Store chiuso dai recenti quando la prima è al 100 %: devono arrivare tutte e due;
  10. durante un invio Store chiuso e Bluetooth spento, «Annulla» sul polso, riaccendere: l'app non deve tornare;
  11. automatici accesi, «Aggiorna» sul polso e subito lontano dal telefono: tornando dopo 20 minuti l'aggiornamento deve
     arrivare da solo;
  12. durante l'attesa della seconda app il polso non deve dire «Riprova più tardi», e «Annulla» resta se l'ha chiesta lui.

Revisione di O7 autonomia del 17/12/2026 (Claude Opus 5.5, indipendente): **APPROVATO CON NOTE**. Le note N1–N8 sono chiuse
dall'orchestratore dopo l'unione; i dubbi su Android D1 e D2 e le prove sul vero sono in [o7-autonomia.md](o7-autonomia.md),
sezione «O8». D1 (col telefono che torna subito dopo il tocco il download poteva restare in attesa) è chiuso nel codice.

**O8, prima parte (17/12/2026):** consegna telefono → orologio, copione in [o8-copione.md](o8-copione.md) e script in
[o8.ps1](o8.ps1). La prima installazione dal telefono si prova a parte, perché alla fine spegne il debug senza fili.

### O8, esiti (17/12/2026, 17:41–18:24)

Galaxy Watch 7 e Galaxy S25 veri, build di prova di `1db7a25`. Nessun arresto, dispositivi ripristinati senza differenze, app
vere mai toccate. `adb` teneva acceso il Wi-Fi dell'orologio: i tempi valgono a schermo acceso.

| Prova | Esito |
|---|---|
| Collegamento e automatici accesi di serie | riuscita |
| Annullo dal telefono e dall'orologio | riuscita, niente riparte da solo |
| Prima installazione chiesta dal telefono | riuscita, installer e proprietario `com.pampa.store.debug` |
| Installazione chiesta dal polso con lo Store del telefono chiuso | il telefono si sveglia e consegna; il primo tentativo è fallito alla conferma (C1) |
| Aggiornamento da 25 MB senza conferma, dati intatti | riuscita in 135 s, circa 186 KB/s |
| Automatici senza tocchi | riuscita; A ha chiesto conferma perché l'aggiornamento precedente era di 42 s prima |
| Lo Store dell'orologio aggiorna sé stesso (36,4 MB) | riuscita in circa 197 s, senza conferma |
| Senza telefono, dal Wi-Fi | riuscita in 4,4 s |
| D1, il telefono torna subito | riuscita in 3,4 s |
| Invio interrotto dal Bluetooth | riparte da zero, ma con un tocco: non da solo nei primi 50 s |
| «Aggiorna tutto», notifiche al polso | non provato; la notifica del telefono non risulta inoltrata, l'orologio ha le proprie |

Corretto dopo la prova, da riprovare sui dispositivi:

- **C1, la conferma si perdeva.** L'intent di Android stava solo in un `PendingIntent` che nessuno tratteneva: con la morte del
  processo o la pulizia della memoria il sistema lo scarta, e il tocco falliva. Ora sta nel registro della sessione. Dopo un
  riavvio dell'orologio non si riusa: si rifà il commit e Android chiede di nuovo.
- **C2.** Una conferma in attesa si vedeva solo dalla prima pagina e dalla scheda dell'app. Ora si vede da ogni pagina.
- **C3.** Dopo l'aggiornamento di sé stesso l'orologio non si ripresentava e il telefono mostrava insieme «Installata» e
  «Aggiorna». Ora manda subito saluto e inventario.
- **C4.** Sul telefono un dito partito da un pulsante della pagina Orologio non la faceva scorrere, e tornare sulla pagina già
  aperta non ricontrollava l'orologio.
- **C5.** Sul polso la stessa app aveva due nomi. Il refuso «Classeviva» viene dal catalogo pubblicato, che non si tocca da qui.

Revisione indipendente di `1db7a25` e delle correzioni, stesso giorno (Claude Opus 5.5): **APPROVATO CON NOTE**. Nessuna strada
verso un'installazione senza il gesto dovuto né verso un'attività che non sia quella di Android. Chiusi dall'orchestratore:

- **N1.** Un rifiuto dato con il processo dello Store morto si chiama rifiuto, non «non riuscita».
- **N2.** Tornare sulla pagina Orologio non accoda controlli: non ricontrolla se ce n'è uno in corso, né sotto i 15 secondi.
- **N3.** Prove per il dito su «Continua su Android», la finestra che non si apre, la conferma scaduta, quella senza intent, il
  ricevitore dell'autoaggiornamento e la conferma in tutte le pagine.
- **N4.** Anche il saluto spontaneo porta gli stati aperti e i rifiuti, come dice [protocollo.md](protocollo.md).
- **N7.** Un registro illeggibile non riaccende gli automatici. **N8** in parte: fuori dalle pagine delle operazioni la conferma in
  attesa occupa una riga sola, senza «Annulla» sotto il dito. **N9, N10.** Via nomi utente e seriali dai file (restano nella
  storia di git), via un parametro inutile.

Ricontrollo delle correzioni, stesso revisore: **APPROVATO CON NOTE**. Chiusi R1 (a processo nuovo la pagina Orologio poteva
aprirsi senza cercare l'orologio), R3 (con un'identità nuova resta la scelta sugli automatici), R4 e le prove mancanti di R5.

Limiti, lasciati così:

- **N5.** Dopo il «Sì» nella finestra di Android lo Store dice ancora «Serve la conferma» finché l'installazione non è finita.
  Riaprirla e annullare può interromperla. Da osservare sull'orologio.
- **N6.** Se il processo muore nei pochi millisecondi fra la richiesta di Android e la sua scrittura, resta «Installazione in corso»
  fino alla scadenza. Si annulla dalla prima pagina, e Android non ripete la richiesta.
- **R2.** Se il processo muore con la finestra di Android davanti, l'utente dice «Sì» e poi l'installazione fallisce, il telefono
  dice «rifiutata» anche se mancava spazio: tiene il primo motivo. Sul polso resta quello vero. Cambia solo il testo.

- Un lavoro in background sul telefono dura al massimo 570 s. A 186 KB/s ci stanno circa 106 MB: i 100 MB ammessi dal contratto
  passano con pochissimo margine. Le app di oggi pesano da 4 a 37 MB.
- Due aggiornamenti della stessa app a meno di un minuto chiedono la conferma: Android ne ammette uno silenzioso ogni 30 s e noi
  teniamo il doppio. Nell'uso normale non capita.
