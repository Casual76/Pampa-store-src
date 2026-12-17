# O8 · Copione della consegna sui dispositivi veri

Prova del 17/12/2026 su Galaxy Watch 7 e Galaxy S25, nella finestra data dal thread dell'engine. Dura 90 minuti più 15 di
ripristino. I minuti sono relativi al VIA (T). Il ripristino comincia **in ogni caso a T+90**.

Fa tutto l'operatore, tocchi compresi. Ad Alessio si chiedono al massimo due cose, vedi sotto.

## Regole

- Si installano, aggiornano e tolgono **solo** questi pacchetti:

| Nome nel copione | Pacchetto | Dove | Come appare nello Store |
|---|---|---|---|
| Store di prova | `com.pampa.store.debug` | telefono e orologio | Pampa Store |
| A | `dev.pampa.fluidweather.dev` | orologio | FluidWeather (nel menu dell'orologio: Prova Store A) |
| B | `dev.antigravity.classevivaexpressive.dev` | orologio | ClasseViva Expressive (nel menu: Prova Store B) |

- Le app vere e lo Store vero dell'S25 (`com.pampa.store`) non si toccano e non si aprono.
- Niente `adb reboot`, `logcat -c`, `adb mdns services`, `adb kill-server`. Debug senza fili, accoppiamento e Wi-Fi dell'orologio
  restano accesi: spegnere il Wi-Fi toglie il collegamento.
- Niente accesso a Pampa Account nello Store di prova.
- Se un passo fallisce si fotografa lo stato (`Get-O8Riga`, schermo, log), si scrive nel verbale e si passa al successivo. Si
  ripete una volta sola. **Ci si ferma e si va al ripristino** se un'app vera cambia versione, se compare una richiesta per
  un'app vera, se lo Store di prova si blocca due volte, o se l'orologio non torna collegato al telefono in 5 minuti.
- Il verbale dice che cosa è successo, non che cosa ci si aspettava. «Non provato» è un esito valido.

## Prima della finestra, senza dispositivi

Sul PC, in un worktree separato del ramo `t3/pampa-store-orologio`, con la coda `gradle-slots`:

1. `:app:assembleDebug :wear:assembleDebug :wear-probe:assembleDebug`, poi `Copy-O8Apk <worktree> 2`;
2. `:wear:assembleDebug -Ppampa.wear.debugVersionCode=3`, poi `Copy-O8Apk <worktree> 3`;
3. `Test-O8Apk`: 13 righe, tutte con la chiave debug del PC `d7a409a3…12497e`. Scrive `SHA256SUMS`.

Cartella di consegna `D:\pampa-store-o8\<commit>\`, con `o8.ps1` e questo copione. In ogni processo:
`. .\o8.ps1 -Telefono <seriale> -Orologio <ip:porta>`.

`store-2` e `store-3` sono lo stesso Store per orologio con due numeri di versione. `a-2` e `b-3` pesano 25 MB, per avere il
tempo di interrompere l'invio. Le altre versioni di A e B pesano 10 KB.

## Che cosa si chiede ad Alessio

1. **A T:** telefono e orologio sbloccati. L'orologio al polso o comunque senza richiesta del PIN.
2. **Al passo 2, solo se serve:** un tocco su «Installa» sull'orologio, se Android rifiuta quello simulato.

Prima del passo 7 si avvisa che il Bluetooth del telefono si spegne tre volte, per circa 10 minuti in tutto, e che le cuffie si
scollegano.

## Passi

### 1 · Preparazione (T+0, 12 minuti)

`$inizio = Get-Date`, `Save-O8Foto prima`, `Install-O8`, `Set-O8Catalogo -A 1 -B 1`, poi `Open-O8 telefono a`.

Alla prima apertura lo Store di prova può mostrare la sua notifica «aggiornamenti disponibili» per le app del telefono. Non si
tocca: sparisce con il ripristino.

- [ ] Sul telefono: nome dell'orologio, «Collegato · Store 0.2-debug» e **«Aggiornamenti automatici attivi» senza aver toccato
  niente**. È la scelta di Alessio del 17/12.
- [ ] Sull'orologio, Impostazioni: «Aggiornamenti automatici» attivi, «Aggiorna anche senza telefono» **disattivato**.
- [ ] Notifiche, riferimento: `cmd notification post -t 'Prova O8' o8 'prima'` sul telefono. Si annota se arriva sull'orologio.

### 2 · Prima installazione (T+12, 12 minuti)

1. Telefono: «Installa» su A. Sull'orologio arriva la richiesta: «Annulla».
   - [ ] A non c'è, il telefono lo dice, e dopo un minuto e un «Cerca di nuovo» non riparte da sola.
2. «Installa» di nuovo. Sull'orologio: conferma, «Continua su Android», «Installa». `Trace-O8 a 1`.
   - [ ] `Get-O8Riga` dice `installata=1`. In `dumpsys package` installer e proprietario degli aggiornamenti sono
     `com.pampa.store.debug`.
   - [ ] Si apre «Prova Store A» due volte: «Aperture: 2».

### 3 · Dal polso, con lo Store del telefono chiuso (T+24, 8 minuti)

Telefono: tornare alla Home, poi `am kill com.pampa.store.debug`. Orologio: Catalogo, ClasseViva Expressive, «Installa», conferma.
`Trace-O8 b 1`.

- [ ] Lo Store del telefono si sveglia da solo e B arriva.

### 4 · Aggiornamento pesante, annullato e poi finito (T+32, 14 minuti)

`Set-O8Catalogo -A 2 -B 1`. Con la pagina già aperta si usa «Cerca di nuovo», **non** si riapre lo Store: riaprirlo fa partire
gli automatici.

1. «Aggiorna» su A, a circa il 30% «Annulla» dal telefono.
2. «Aggiorna», a circa il 30% «Annulla» dall'orologio.
   - [ ] In tutti e due i casi: A resta alla 1, entrambi dicono annullata e niente riparte da solo in un minuto.
3. «Aggiorna» e si aspetta. `Trace-O8 a 2 600`.
   - [ ] Arriva **senza conferma**. «Aperture» riparte da dove era: i dati sono rimasti.
   - [ ] Secondi dall'inizio dell'invio alla fine, quindi KB/s. Il limite di un lavoro sul telefono è 570 secondi: dire quanti MB
     ci stanno. Il contratto ammette 100 MB.

### 5 · Automatici accesi di serie (T+46, 10 minuti)

`Set-O8Catalogo -A 3 -B 2`, `am force-stop com.pampa.store.debug` sul telefono, `Open-O8 telefono`. **Nessun altro tocco.**
`Trace-O8 a 3`, `Trace-O8 b 2`.

- [ ] Arrivano tutte e due, una dopo l'altra, con `automatico` nel registro e senza conferme.
- [ ] Niente verso le app vere: `Save-O8Foto durante`, poi `Compare-O8Foto prima durante -VereSole` non trova differenze, e
  nessuna notifica dello Store di prova nomina un'installazione di Fluidify o ClasseViva sull'orologio. Il codice lo impedisce:
  la build di prova ammette solo i nomi con suffisso di prova, e questo è il controllo sul vero.

### 6 · Lo Store aggiorna sé stesso (T+56, 6 minuti)

`Set-O8Catalogo -A 3 -B 2 -Store 3`, «Cerca di nuovo», «Aggiorna» su Pampa Store. `Trace-O8 store 3`.

- [ ] Lo Store dell'orologio passa alla 3, si riapre, e il telefono lo vede ancora collegato con gli automatici attivi.
- [ ] Si annota se Android ha chiesto una conferma.

### 7 · Bluetooth (T+62, 24 minuti)

È una **simulazione** del telefono lontano: telefono e orologio restano sullo stesso Wi-Fi e `adb` tiene acceso quello
dell'orologio. Va scritto nel verbale. Per questo non si può riprodurre il dubbio D1 nella sua forma peggiore, col Wi-Fi ancora
spento: il rimedio è già nel codice e qui si controlla la strada intera.

1. **Aggiornare senza telefono.** `Set-O8Catalogo -A 4 -B 2 -Store 3 -Polso`, «Cerca di nuovo». Sull'orologio si apre la scheda di
   FluidWeather. `Set-O8Bluetooth $false`, 20 secondi. Orologio: «Aggiorna». `Trace-O8 a 4`.
   - [ ] Arriva `da solo`. Sul telefono la pagina dice che l'orologio è lontano.
2. **Il telefono torna subito (D1).** `Set-O8Bluetooth $true`, si aspetta «Collegato». `Set-O8Catalogo -A 5 -B 2 -Store 3 -Polso`,
   «Cerca di nuovo», scheda di FluidWeather aperta sull'orologio. `Set-O8Bluetooth $false`, 20 secondi, «Aggiorna», e **entro 5
   secondi** `Set-O8Bluetooth $true`. `Trace-O8 a 5 180`.
   - [ ] Arriva entro un minuto. Il lavoro 2 non resta con `CONNECTIVITY` fra i vincoli mancanti.
   - [ ] `dumpsys connectivity` sull'orologio, prima e dopo: qual è la rete di serie con il Bluetooth collegato.
3. **Invio interrotto.** `Set-O8Catalogo -A 5 -B 3 -Store 3`, «Cerca di nuovo», «Aggiorna» su ClasseViva Expressive. A circa il 30%
   `Set-O8Bluetooth $false`, 60 secondi, `Set-O8Bluetooth $true`. `Trace-O8 b 3 600`.
   - [ ] Che cosa dicono i due schermi durante l'interruzione. B resta alla 2 finché l'invio non ricomincia da zero.
   - [ ] Se riparte da solo o serve un tocco.
4. **Come prima.** Si aspettano 2 minuti.
   - [ ] Orologio collegato, e cuffie collegate se lo erano: confronto con `prima-telefono-bluetooth.txt`.
   - [ ] La stessa notifica del passo 1, col testo «dopo», si comporta come prima.

### 8 · Se avanza tempo (entro T+90)

- TalkBack sull'orologio: progresso, «Annulla», interruttori. Poi si rimette com'era.
- «Aggiorna tutto» con due app e lo Store chiuso dai recenti quando la prima è al 100%.

## Ripristino (da T+90, 15 minuti)

`Save-O8Log fine $inizio`, poi `Remove-O8`. Toglie lo Store di prova dai due dispositivi, A e B, e confronta le foto `prima` e `dopo`.

- [ ] Nessuna differenza. Non resta installato niente di nostro.
- [ ] Bluetooth acceso, orologio collegato, debug senza fili acceso, accoppiamento intatto.
- [ ] Via la notifica di prova: `cmd notification` non la toglie, quindi la si scorre via.

## Non si prova stasera

- La prima installazione dello Store dal telefono (O6): alla fine spegne il debug senza fili. Finestra a parte.
- Telefono lontano davvero, per scelta di Alessio.
- D2, il tocco con il Wi-Fi irraggiungibile e lo schermo spento: richiede l'orologio senza Wi-Fi, quindi senza `adb`.
- Riavvii e 7 giorni senza telefono.
