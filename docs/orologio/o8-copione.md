# O8 · Copione della consegna sui dispositivi veri

**Eseguito il 17/12/2026. Esiti in [piano.md](piano.md), sezione «O8, esiti».** La riprova delle correzioni è
in [o6-copione.md](o6-copione.md): lo script ora vuole anche gli APK `qa`, come scritto lì.

Prova del 17/12/2026 su Galaxy Watch 7 e Galaxy S25, nella finestra data dal thread dell'engine. Dura 90 minuti più 15 di
ripristino. I minuti sono relativi al VIA (T). Il ripristino comincia **in ogni caso a T+90**.

Fa tutto l'operatore, tocchi compresi. Ad Alessio si chiedono al massimo due cose, vedi sotto.

## Regole

- Si installano, aggiornano e tolgono **solo** questi pacchetti:

| Nome nel copione | Pacchetto | Dove | Come appare nello Store |
|---|---|---|---|
| Store di prova | `com.pampa.store.debug` | telefono e orologio | Pampa Store |
| A | `dev.pampa.fluidweather.dev` | orologio | FluidWeather (nel menu dell'orologio: Prova Store A) |
| B | `dev.antigravity.classevivaexpressive.dev` | orologio | Classeviva Expressive sul telefono, ClasseViva Expressive sull'orologio (nel menu: Prova Store B) |

- Le app vere e lo Store vero dell'S25 (`com.pampa.store`) non si toccano e non si aprono.
- Niente `adb reboot`, `logcat -c`, `adb mdns services`, `adb kill-server`. Debug senza fili, accoppiamento e Wi-Fi dell'orologio
  restano accesi: spegnere il Wi-Fi toglie il collegamento.
- Niente accesso a Pampa Account nello Store di prova.
- **Lo schermo si legge e si tocca solo con le funzioni dello script.** Prima di ogni lettura, scorrimento e tocco controllano
  sul dispositivo che davanti ci sia una nostra app, o sull'orologio il programma di installazione di Android, e si fermano se
  c'è altro, la tendina o il blocco schermo. Niente `uiautomator`, `screencap`, `screenrecord`, `agent-device`, `logcat` o
  `dumpsys` lanciati a mano. Se il controllo rifiuta con la nostra app davanti, **non si aggira**: si scrive e si chiede.
- **Un telefono bloccato lo sblocca solo Alessio.** Ci si ferma e glielo si chiede. Lo stesso per il PIN dell'orologio.
- Nel verbale, nei messaggi e nel repository non vanno notifiche, nomi o indirizzi Bluetooth, nomi di reti, seriali. La cartella
  `verbale` resta sul PC.
- **Lo Store del telefono non installa mai da solo app del telefono.** Cerca aggiornamenti e mostra una notifica; per installare
  serve un tocco. Le app vere compaiono però nelle sue schede Catalogo e Aggiornamenti: **non si tocca niente lì**. Gli automatici
  di questa prova sono solo quelli dell'orologio, limitati ai tre nomi di prova. `Push-O8Tocco` sul telefono tocca «Installa» e
  «Aggiorna» solo nella pagina Orologio.
- Se un passo fallisce si fotografa lo stato (`Get-O8Riga`, schermo, log), si scrive nel verbale e si passa al successivo. Si
  ripete una volta sola. **Ci si ferma e si va al ripristino** se un'app vera cambia versione, se compare una richiesta per
  un'app vera, se lo Store di prova si blocca due volte, o se l'orologio non torna collegato al telefono in 5 minuti.
- Il verbale dice che cosa è successo, non che cosa ci si aspettava. «Non provato» è un esito valido.

## Prima della finestra, senza dispositivi

Sul PC, in un worktree separato del ramo `t3/pampa-store-orologio`, con la coda `gradle-slots`:

1. `:app:assembleDebug :wear:assembleDebug :wear-probe:assembleDebug`, poi `Copy-O8Apk <worktree> 2`;
2. `:wear:assembleDebug -Ppampa.wear.debugVersionCode=3`, poi `Copy-O8Apk <worktree> 3`;
3. `Test-O8Apk`: 13 righe, tutte con la chiave debug del PC `d7a409a3…12497e`. Scrive `SHA256SUMS`.
4. `New-O8Catalogo a-1.apk, b-1.apk`: scrive `verbale\watch-catalog.json`. Deve essere una lista con due voci, non un oggetto con
   `value` e `Count`.

Cartella di consegna `D:\pampa-store-o8\<commit>\`, con `o8.ps1` e questo copione. In ogni processo:
`. .\o8.ps1 -Telefono <seriale> -Orologio <ip:porta>`.

`store-2` e `store-3` sono lo stesso Store per orologio con due numeri di versione. `a-2` e `b-3` pesano 25 MB, per avere il
tempo di interrompere l'invio. Le altre versioni di A e B pesano 10 KB.

## Che cosa si chiede ad Alessio

1. **A T:** telefono e orologio sbloccati. L'orologio al polso o comunque senza richiesta del PIN.
2. **Al passo 2, solo se serve:** un tocco su «Installa» sull'orologio, se Android rifiuta quello simulato.

Prima del passo 7 si avvisa che il Bluetooth del telefono si spegne tre volte, per circa 10 minuti in tutto, che le cuffie si
scollegano e che il telefono potrebbe bloccarsi: in quel caso gli si chiede di sbloccarlo.

**Non si scrive nessuna impostazione**, né sul telefono né sull'orologio: del telefono si cambia solo il Bluetooth, al passo 7. Il
telefono tiene già lo schermo acceso quando è al cavo. Se si spegne lo stesso ci si ferma e si chiede ad Alessio. L'orologio lo
svegliano le funzioni prima di leggere.

## Come si tocca

`Push-O8Tocco telefono 'Aggiorna, FluidWeather'`: il testo è l'inizio di quello visibile o letto da TalkBack, maiuscole comprese.
Sul telefono i pulsanti sono «Installa, FluidWeather, …», «Aggiorna, …», «Annulla, …». Sull'orologio «Installa FluidWeather …»,
«Annulla FluidWeather». Durante un invio lo schermo si muove a ogni punto percentuale e può non essere leggibile: allora si usa
la posizione dell'ultima lettura. Per questo, dopo «Aggiorna», si legge subito una volta con `Get-O8Schermo`, e **tutto il
passaggio sta in un solo processo PowerShell**.

**«Cerca di nuovo» in questo copione è `Open-O8 telefono orologio`.** Riapre dall'alto la pagina Orologio completa e ricontrolla
l'orologio. Si usa anche prima di ogni tocco sul telefono, perché lì si scorre solo verso il basso. Non fa partire gli automatici:
quelli partono quando il processo dello Store nasce, o tirando giù una delle schede principali per aggiornarla. Quindi dopo un
`Hide-O8` o uno `Stop-O8` si riapre lo Store e si aspettano 20 secondi **prima** di cambiare il catalogo, tranne al passo 5.

Se l'orologio è tornato al quadrante, `Open-O8 orologio` riapre lo Store.

**A schermo spento il Wi-Fi dell'orologio si addormenta e `adb` cade.** Non è un guasto e non ferma la prova: le funzioni si
ricollegano da sole per un minuto. `Trace-O8` tiene acceso lo schermo mentre segue un invio, e per ogni attesa del copione si usa
`Wait-O8 <secondi>`. Va scritto nel verbale che lo schermo era acceso. Se dopo un minuto non si ricollega si chiede ad Alessio di
accendere lo schermo dell'orologio.

## Passi

### 1 · Preparazione (T+0, 12 minuti)

`$inizio = Get-Date`, `Save-O8Foto prima`, `Install-O8`, `Set-O8Catalogo -A 1 -B 1`, poi `Open-O8 telefono orologio`.

Alla prima apertura lo Store di prova può mostrare la sua notifica «aggiornamenti disponibili» per le app del telefono. Non si
tocca: sparisce con il ripristino.

- [ ] Sul telefono: nome dell'orologio, «Collegato · Store 0.2-debug» e **«Aggiornamenti automatici attivi» senza aver toccato
  niente**. È la scelta di Alessio del 17/12.
- [ ] Sull'orologio, Impostazioni: «Aggiornamenti automatici» attivi, «Aggiorna anche senza telefono» **disattivato**.

### 2 · Prima installazione (T+12, 12 minuti)

1. Telefono: «Installa» su A. Sull'orologio arriva la richiesta: «Annulla».
   - [ ] A non c'è, il telefono lo dice, e dopo un minuto e un «Cerca di nuovo» non riparte da sola.
2. «Installa» di nuovo. Sull'orologio: conferma, «Continua su Android», «Installa». `Trace-O8 a 1`.
   - [ ] `Trace-O8` dice `installata=1`. `Save-O8Foto passo2`: nella riga di A installer e proprietario degli aggiornamenti sono
     `com.pampa.store.debug`.
   - [ ] `Open-O8Prova a` due volte: «Aperture: 2».
   - [ ] Notifiche, riferimento: lo Store di prova del telefono mostra la sua notifica di consegna. `Get-O8Notifiche telefono` e
     `Get-O8Notifiche orologio`: si annota se e come arriva anche al polso.

### 3 · Dal polso, con lo Store del telefono chiuso (T+24, 8 minuti)

`Hide-O8`: deve dire «chiuso». Orologio: Catalogo, ClasseViva Expressive, «Installa», conferma.
`Trace-O8 b 1`.

- [ ] Lo Store del telefono si sveglia da solo e B arriva.

### 4 · Aggiornamento pesante, annullato e poi finito (T+32, 14 minuti)

Al passo 3 lo Store era chiuso: prima `Open-O8 telefono orologio`, 20 secondi, poi `Set-O8Catalogo -A 2 -B 1` e «Cerca di nuovo».

1. «Aggiorna» su A, `Get-O8Schermo telefono`, `Trace-O8 a 2 300 -Percento 30`, «Annulla» dal telefono.
2. Lo stesso, con `Get-O8Schermo orologio` e «Annulla» dall'orologio.
   - [ ] In tutti e due i casi: A resta alla 1, entrambi dicono annullata e niente riparte da solo in un minuto.
   - Se l'invio è così veloce che non si fa in tempo ad annullare: «non provato», con la velocità misurata.
3. «Aggiorna» e si aspetta. `Trace-O8 a 2 600`.
   - [ ] Arriva **senza conferma**. «Aperture» riparte da dove era: i dati sono rimasti.
   - [ ] Secondi dall'inizio dell'invio alla fine, quindi KB/s. Il limite di un lavoro sul telefono è 570 secondi: dire quanti MB
     ci stanno. Il contratto ammette 100 MB.

### 5 · Automatici accesi di serie (T+46, 10 minuti)

`Set-O8Catalogo -A 3 -B 2`, `Stop-O8`, `Open-O8 telefono`. **Nessun altro tocco.**
`Trace-O8 a 3`, `Trace-O8 b 2`.

- [ ] Arrivano tutte e due, una dopo l'altra, con `automatico` nel registro e senza conferme.
- [ ] Niente verso le app vere: `Save-O8Foto durante`, poi `Compare-O8Foto prima durante -VereSole` non trova differenze, e
  `Test-O8SoloProva` dice che nei registri di telefono e orologio ci sono solo i pacchetti di prova. Il codice lo impedisce: la
  build di prova ammette solo quei nomi, e questo è il controllo sul vero.

### 6 · Lo Store aggiorna sé stesso (T+56, 6 minuti)

`Set-O8Catalogo -A 3 -B 2 -Store 3`, «Cerca di nuovo», «Aggiorna» su Pampa Store. `Trace-O8 store 3 600`: pesa 36 MB.

- [ ] Lo Store dell'orologio passa alla 3 e il telefono lo vede ancora collegato, con la versione nuova e senza «Aggiorna».
  Android chiude l'app che si aggiorna: lo schermo torna al quadrante e lo Store si riapre a mano (`Open-O8 orologio`).
- [ ] Si annota se Android ha chiesto una conferma.

### 7 · Bluetooth (T+62, 24 minuti)

È una **simulazione** del telefono lontano: telefono e orologio restano sullo stesso Wi-Fi e `adb` tiene acceso quello
dell'orologio. Va scritto nel verbale. Per questo non si può riprodurre il dubbio D1 nella sua forma peggiore, col Wi-Fi ancora
spento: il rimedio è già nel codice e qui si controlla la strada intera.

**Dopo ogni `Set-O8Bluetooth` si guarda se dice «TELEFONO BLOCCATO».** Se lo dice ci si ferma, si riaccende il Bluetooth e si
chiede ad Alessio di sbloccare. Non si prova a sbloccarlo. Quello che nel frattempo non si è potuto vedere è «non provato».

1. **Aggiornare senza telefono.** `Set-O8Catalogo -A 4 -B 2 -Store 3 -Polso`, «Cerca di nuovo». Sull'orologio si apre la scheda di
   FluidWeather. `Set-O8Bluetooth $false`, 20 secondi. Orologio: «Aggiorna». `Trace-O8 a 4`.
   - [ ] Arriva `da solo`. Sul telefono la pagina dice che l'orologio è lontano.
2. **Il telefono torna subito (D1).** `Set-O8Bluetooth $true`, si aspetta «Collegato». `Set-O8Catalogo -A 5 -B 2 -Store 3 -Polso`,
   «Cerca di nuovo», scheda di FluidWeather aperta sull'orologio. `Set-O8Bluetooth $false`, 20 secondi, «Aggiorna», e **entro 5
   secondi** `Set-O8Bluetooth $true`. `Trace-O8 a 5 180`.
   - [ ] Arriva entro un minuto. Il lavoro 2 non resta con `CONNECTIVITY` fra i vincoli mancanti.
   - [ ] `Get-O8Rete orologio`, prima e dopo: qual è la rete di serie con il Bluetooth collegato.
3. **Invio interrotto.** `Set-O8Catalogo -A 5 -B 3 -Store 3`, «Cerca di nuovo», «Aggiorna» su Classeviva Expressive. A circa il 30%
   `Set-O8Bluetooth $false`, 60 secondi, `Set-O8Bluetooth $true`. `Trace-O8 b 3 600`.
   - [ ] Che cosa dicono i due schermi durante l'interruzione. B resta alla 2 finché l'invio non ricomincia da zero.
   - [ ] Se riparte da solo o serve un tocco.
4. **Come prima.** Si aspettano 2 minuti.
   - [ ] `Get-O8Bluetooth telefono` come in `prima-telefono-altro.txt`: orologio collegato, e cuffie se lo erano. Le cuffie possono
     aspettare un gesto: si chiede ad Alessio, non si prova a ricollegarle.
   - [ ] `Set-O8Catalogo -A 5 -B 4 -Store 3`, «Cerca di nuovo», «Aggiorna» su Classeviva Expressive. `Trace-O8 b 4`. Arriva, e la
     notifica di consegna si comporta come quella del passo 2, anche al polso.

### 8 · Se avanza tempo (entro T+90)

«Aggiorna tutto» con due app: `Set-O8Catalogo -A 5 -B 5 -Store 3` se A non è ancora alla 5. Si annota l'ordine di arrivo.

## Ripristino (da T+90, 15 minuti)

`Save-O8Log fine $inizio`, poi `Remove-O8`. Riaccende il Bluetooth se era acceso, toglie lo Store di prova dai due
dispositivi, A e B, e confronta le foto `prima` e `dopo`.

- [ ] Nessuna differenza. Nessun «RESTA SUL DISPOSITIVO».
- [ ] Bluetooth acceso, orologio collegato, debug senza fili acceso, accoppiamento intatto.

## Non si prova stasera

- La prima installazione dello Store dal telefono (O6): alla fine spegne il debug senza fili. Finestra a parte.
- Telefono lontano davvero, per scelta di Alessio.
- D2, il tocco con il Wi-Fi irraggiungibile e lo schermo spento: richiede l'orologio senza Wi-Fi, quindi senza `adb`.
- TalkBack: si accende da impostazioni che non sono nostre.
- Riavvii e 7 giorni senza telefono.
