# O6 · Copione della prima installazione dal telefono, e riprova delle correzioni di O8

Da fare su Galaxy Watch 7 e Galaxy S25, nella finestra data dal thread dell'engine. Dura 80 minuti più 10 di ripristino, che
comincia **in ogni caso a T+80**. È l'ultima prova della giornata sull'orologio: alla fine lo Store spegne il debug senza fili.

Valgono **tutte le regole di [o8-copione.md](o8-copione.md)**: pacchetti ammessi, schermo solo con le funzioni dello script, niente
impostazioni, niente riavvii, telefono bloccato = si chiede ad Alessio, un passo fallito si ripete una volta sola. In più:

- **Mentre Alessio abbina, l'operatore non legge lo schermo del telefono né dell'orologio:** ci sono il codice, l'indirizzo e le
  Impostazioni dell'orologio. Riprende quando lui dice «fatto», e lui lo dice **solo** quando il telefono mostra «Store installato,
  autorizzato e aperto sul polso.» oppure un errore con «Riprova». Le pagine del codice, della porta e della conferma mostrano
  l'indirizzo: se si ferma lì, Alessio riferisce il messaggio e l'operatore non legge.
- Il codice di abbinamento lo scrive Alessio sul telefono. Non va in chat né nel verbale. Nemmeno indirizzo e porta.
- L'orologio resta accoppiato al PC. Fra i dispositivi abbinati compariranno anche una o due voci «PampaStore»: le toglie Alessio
  alla fine, per lasciare tutto com'era. **Quella del PC non si tocca.**
- Al passo 2 lo Store del telefono è la release minificata, che non è debuggable: `run-as` non funziona e `Trace-O8`, `Get-O8Riga` e
  `Test-O8SoloProva` non leggono niente. Lì si usano solo lo schermo e `Get-O6Polso`. Dal passo 3 tornano a funzionare.
- **I log si salvano subito:** sull'orologio durano pochi minuti. `Save-O8Log <nome> $inizio` dove è scritto qui sotto, ogni volta con
  un nome diverso, e subito dopo qualunque cosa che non va.
- `Install-O6` e il `Set-O8Catalogo` che lo segue vanno **nello stesso processo** di PowerShell: in uno nuovo lo script ricontrolla
  prima tutti gli APK e il catalogo arriva tardi.

## Che cosa si chiede ad Alessio

| Quando | Che cosa | Quanto |
|---|---|---|
| T | telefono e orologio sbloccati, sulla stessa rete Wi-Fi | — |
| T+12 | primo abbinamento, seguendo la pagina dello Store sul telefono. Alla fine la pagina consiglia di spegnere il debug e togliere PampaStore: **questa volta no**, serve ancora | 3 minuti |
| T+65 | secondo abbinamento, con un codice sbagliato apposta la prima volta | 4 minuti |
| T+75 | riaccendere «Debug wireless» sull'orologio, togliere **solo** le voci «PampaStore» dai dispositivi abbinati, **non quella del PC**, e dare la porta nuova come le altre volte | 2 minuti |

## Prima della finestra, senza dispositivi

Sul PC, nel worktree separato e con la coda `gradle-slots`, tre build:

1. `:app:assembleDebug :app:assembleDebugAndroidTest :wear:assembleDebug :wear-probe:assembleDebug`, poi `Copy-O8Apk <worktree> 2`;
2. `:wear:assembleDebug -Ppampa.wear.debugVersionCode=3`, poi `Copy-O8Apk <worktree> 3`;
3. `:app:assembleRelease :app:assembleReleaseAndroidTest :wear:assembleRelease -Ppampa.qaReleaseAsDebugId=true`, poi
   `Copy-O8Apk <worktree> qa`.

`Test-O8Apk`: 15 righe, tutte con la chiave debug del PC. `qa` è la release minificata col nome di prova.

## Passi

### 1 · Crittografia sul vero, senza orologio (T+0, 10 minuti)

`$inizio = Get-Date`, `Save-O8Foto prima`, `Install-O6 qa`, **subito** `Set-O8Catalogo -Store qa`, poi `Test-O6Strumentale qa`.

Nel frattempo lo Store di prova legge il catalogo vero delle app per telefono, ma lo mostra soltanto: ogni download sul telefono
nasce da un tocco. Verso l'orologio non può offrire niente, perché lì lo Store di prova non c'è ancora.

- [ ] `WatchAdbTlsTest` **PASSA** sulla release minificata: prima chiave, TLS 1.3 della piattaforma, SPAKE2 nativo.
  **Se fallisce il passo 2 si salta**: si salva il testo e si va al 3.

### 2 · Prima installazione, senza spegnere il debug (T+10, 15 minuti)

`Open-O8 telefono orologio`, poi `Push-O8Tocco telefono 'Prima installazione'`.

Alessio apre **prima** sull'orologio Impostazioni, Opzioni sviluppatore, Debug wireless: lo Store aspetta 5 minuti per ogni
inserimento, poi scade. Sul telefono «Prepara»; sull'orologio «Accoppia nuovo dispositivo»; sul telefono indirizzo e codice,
«Abbina», **interruttore «Spegni il debug» lasciato spento**, «Installa». Poi dice «fatto».

- [ ] Quello che ha detto Alessio: testi poco chiari, quanti tocchi, se l'indirizzo è apparso da solo, se è servita la porta.
- [ ] Telefono: «Store installato, autorizzato e aperto sul polso.»
- [ ] `Get-O6Polso`: versione `…-r8qa`, installer `com.pampa.store.debug`, permesso `allow`, debug senza fili ancora 1, e se
  l'identificativo di adb si legge.
- [ ] `Open-O8 telefono orologio`: «Collegato» con la versione `…-r8qa`. È il primo saluto fra due Store minificati.

Se si ferma su «identità», si scrive quale messaggio e se `Get-O6Polso` legge l'identificativo: è il dubbio principale della fase.

`Save-O8Log passo2 $inizio`, in ogni caso.

### 3 · Riprova delle correzioni di O8 (T+25, 40 minuti)

`Reset-O6`, `Install-O8`, `Set-O8Catalogo -A 1 -B 1`, `Open-O8 telefono orologio`.

1. **La conferma sopravvive (C1, C2).** Telefono: «Installa» su A. Quando sull'orologio appare la richiesta **non si tocca**:
   `Hide-O8 orologio`, che deve dire «chiuso». Se dice «ANCORA VIVO», `Close-O8Processo orologio`; se resta vivo anche così si
   continua, e nel verbale si scrive «processo mai chiuso». `Wait-O8 60`, `Open-O8 orologio`.
   - [ ] «Serve la conferma» si vede nella prima pagina, e anche in Impostazioni e nel Catalogo.
   - [ ] «Serve la conferma», «Continua su Android», «Installa»: A arriva. Prima della correzione qui falliva.
   - [ ] Appena toccato «Installa» nella finestra di Android, `Get-O8Schermo orologio`: si annota se lo Store dice ancora «Serve la
     conferma» (N5 nel piano). Non si tocca «Annulla». Quando A è arrivata, `Save-O8Log passo31a $inizio`.
   - [ ] Lo stesso con un rifiuto, per la app B: telefono, «Installa» su B; sull'orologio conferma e «Continua su Android». Con la
     finestra di Android davanti `Close-O8Processo orologio`, poi «Annulla» nella finestra di Android. Anche le nostre pagine hanno
     un «Annulla»: prima `Get-O8Schermo orologio`, e si tocca solo se ci sono «Installa» e «Annulla» e **non** «Continua su
     Android». Telefono e orologio dicono **rifiutata**, non «non riuscita», e niente riparte da solo. Se `Close-O8Processo` dice
     «ANCORA VIVO o ripartito»: «non provato», perché il rifiuto passa dalla strada normale. `Save-O8Log passo31b $inizio`.
2. **Dal polso, con lo Store del telefono chiuso.** `Hide-O8 telefono`. Orologio: Catalogo, ClasseViva Expressive, «Installa»,
   conferma. `Trace-O8 b 1`. In O8 il primo tentativo era fallito.
   - [ ] Arriva al primo tentativo. `Save-O8Log passo32 $inizio`.
3. **Lo Store aggiorna sé stesso (C3).** `Open-O8 telefono orologio`, 20 secondi, `Set-O8Catalogo -A 1 -B 1 -Store 3`,
   `Open-O8 telefono orologio`, «Aggiorna» su Pampa Store, `Trace-O8 store 3 600`.
   - [ ] La prima `Open-O8`, a processo nuovo, trova l'orologio da sola: non resta «Nessun orologio collegato».
   - [ ] Senza toccare niente, entro un minuto il telefono mostra la versione nuova e nessun «Aggiorna» per Pampa Store.
     `Save-O8Log passo33 $inizio`.
4. **La pagina scorre e si ricontrolla (C4).** `Get-O8Schermo telefono`, si sceglie un pulsante e si trascina da lì:
   `Invoke-O8Davanti telefono 'input swipe X Y X Y-600 300'`.
   - [ ] La pagina scorre e non parte nessuna operazione.
   - [ ] `Invoke-O8Davanti telefono 'input keyevent KEYCODE_HOME'`, `Wait-O8 20`, `Set-O8Catalogo -A 2 -B 2 -Store 3`, poi
     `Open-O8 telefono`: gli «Aggiorna» nuovi appaiono senza «Cerca di nuovo». Sotto i 15 secondi la pagina non ricontrolla, è
     voluto. Se si apre un'altra pagina: «non provato».
   - Se A e B partono da sole, con `automatico` nel registro, Android aveva chiuso lo Store del telefono e gli automatici sono accesi:
     è giusto così. Si annota, si aspetta che arrivino, poi `Set-O8Catalogo -A 3 -B 3 -Store 3`, `Open-O8 telefono orologio`, e il
     punto 5 si fa con la versione 3 al posto della 2. La prova col Bluetooth diventa «non provato»: non restano app pesanti.
5. **«Aggiorna tutto».** `Push-O8Tocco telefono 'Aggiorna tutto'`, `Trace-O8 a 2 600`, e appena finisce `Hide-O8 telefono`,
   poi `Trace-O8 b 2 300`.
   - [ ] Arrivano tutte e due, senza conferme, anche con lo Store chiuso a metà. Si annota l'ordine. `Save-O8Log passo35 $inizio`.

### 4 · Se avanza tempo (entro T+65)

- [ ] **Annullare mentre il telefono è lontano.** Alessio è d'accordo sul Bluetooth: si spegne solo sul telefono e si riaccende
  subito. A e B sono alla 2; si manda B 3, che pesa 25 MB. Lo Store del telefono è stato chiuso al punto 5 del passo 3, e aprendolo
  a catalogo già cambiato B partirebbe da sola: **prima si apre, poi si cambia**. `Open-O8 telefono orologio`, `Wait-O8 20`,
  `Set-O8Catalogo -A 2 -B 3 -Store 3`, `Open-O8 telefono orologio`, «Aggiorna» su Classeviva Expressive,
  `Trace-O8 b 3 120 -Percento 30`, `Open-O8 orologio`, `Set-O8Bluetooth $false`, «Annulla» sull'orologio, `Set-O8Bluetooth $true`,
  `Trace-O8 b 3 90`. L'ultima traccia **deve scadere** con `installata=2`: l'app non torna. Se B arriva prima, o se «Annulla» non
  c'è più: «non provato». Il Bluetooth si riaccende in ogni caso.
- [ ] `Test-O6Strumentale debug`: passano tutte e due le prove.

### 5 · Prima installazione con errore, e debug spento alla fine (T+65, 12 minuti)

`Save-O8Log passo4 $inizio`: dopo, l'orologio non sarà raggiungibile. Poi si tolgono A, B e lo Store di prova dall'orologio:
`Remove-O8` **senza** guardarne il confronto (la foto `dopo` che salva qui la riscrive il ripristino, e vale quella),
`Install-O6 debug`, **subito** `Set-O8Catalogo -Store 2`, e la pagina come al passo 2.

Alessio, come al passo 2, ma: prima un codice con una cifra sbagliata. Dopo il rifiuto riapre «Accoppia nuovo dispositivo»
sull'orologio e usa il **codice e l'indirizzo nuovi**, perché quelli di prima non valgono più. Poi **interruttore «Spegni il debug»
acceso**.

- [ ] Codice sbagliato: il telefono dice «Codice rifiutato» e spiega come riprovare. **Lo riferisce Alessio**: su quella pagina c'è
  l'indirizzo, quindi l'operatore non la legge.
- [ ] Alla fine il telefono dice che l'orologio ha accettato lo spegnimento, e sull'orologio «Debug wireless» è spento.
- [ ] `Open-O8 telefono orologio`: «Collegato». La consegna funziona senza debug.

## Ripristino (da T+80)

Alessio riaccende «Debug wireless» e toglie le voci «PampaStore». L'indirizzo nuovo si passa allo script ricaricandolo con `-Orologio`.
`Save-O8Log fine $inizio`, `Remove-O8`.

- [ ] Nessuna differenza con `prima`, nessun «RESTA SUL DISPOSITIVO», debug senza fili acceso, orologio ancora accoppiato al PC,
  nessuna voce «PampaStore» (lo dice Alessio).

## Non si prova in questa finestra

Pixel Watch, reti ospiti, telefono lontano davvero, D2 (tocco senza Wi-Fi a schermo spento), TalkBack, 7 giorni, riavvii.
