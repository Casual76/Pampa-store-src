# O7 · L'orologio senza telefono

Lo Store sul polso scarica da solo in due casi: quando l'utente chiede un'app e il telefono non è vicino, e quando il
telefono manca da 7 giorni. Le decisioni sono la 1, la 2 e la 4 di [piano.md](piano.md).

| | Gesto | Giro |
|---|---|---|
| Parte | «Installa» o «Aggiorna» senza telefono vicino | 7 giorni senza telefono, poi al massimo una volta al giorno |
| Consenso | il tocco | «Aggiorna anche senza telefono», spento di serie. Non è «Aggiornamenti automatici», che vale col telefono vicino ed è acceso |
| Rete | Wi-Fi, anche a consumo | Wi-Fi non a consumo |
| Carica | come per un'offerta del telefono | obbligatoria |
| App | qualunque app del catalogo | solo quelle installate e già gestite dallo Store, lo Store per primo |
| Se arriva un'offerta del telefono | risponde `busy` | si ferma e le lascia il posto |

Con il telefono vicino non cambia niente: consegna lui.

## Che cosa legge

`PublishedSource` legge l'indice e i manifest pubblicati, gli stessi del telefono, con le regole di `PublishedCatalog` e
`ApkDownload` in `:wear-protocol`. Il catalogo ricevuto dal telefono serve solo a mostrare le app: non contiene indirizzi
né impronte. Dell'indice si leggono solo i manifest dei repository che `WatchTrust` registra per le app chieste. I testi
non seguono redirect, si fermano a 1 MiB e in tutto hanno 2 minuti. Gli APK seguono solo le origini di `ApkOrigins`, controllate a ogni salto.

Il telefono legge tutto l'indice e rifiuta un pacchetto dichiarato in due repository. Il polso vede un doppione solo fra i
manifest che legge. Non è un rischio: repository, firma e impronta restano fissati.

Un guasto riguarda solo la sua app. `Trouble` distingue indice irraggiungibile, manifest rotto, app non pubblicata e
versione ritirata. Questi motivi restano sull'orologio: un valore nuovo nel protocollo richiederebbe una capacità negoziata.

I byte scaricati prendono la strada di quelli ricevuti: `<operationId>-part.apk`, copia privata, `VerifiedApk`, lo stesso
`InstallJob` e lo stesso installer. La build di prova legge `watch-catalog.json` e gli APK dalla propria cartella esterna
(vedi [contratto.md](contratto.md)) e non scarica niente. La release non contiene quella fonte.

## I lavori

- **`DownloadJob`**, per il gesto. Da Android 14 è un trasferimento avviato dall'utente (`setUserInitiated`). Con
  Android 13, o se il sistema lo rifiuta perché l'app non è più visibile, è un lavoro urgente e poi uno ordinario. Finisce
  quando i byte ci sono tutti. Vuole una rete qualunque, non il Wi-Fi: JobScheduler guarda solo la rete di serie, che col
  telefono vicino è il suo Bluetooth. Il Wi-Fi lo chiede il lavoro. Anche la dimensione non si dichiara, perché il sistema la
  confronterebbe con la velocità del Bluetooth.
- **`CountJob`**, ogni 6 ore e solo col consenso. Aggiorna il conto dei 7 giorni e prepara il giro.
- **`RoundJob`**, in carica. Non ha un vincolo di rete, perché JobScheduler aspetterebbe un Wi-Fi che nessuno accende. La
  rete la chiede il giro quando parte.

`AndroidWifi` chiede una rete Wi-Fi vera, aspetta al massimo 30 secondi e la rilascia sempre. Il download passa da quella
rete e non da quella di serie, che di solito è il Bluetooth del telefono.

## I 7 giorni

Conta solo il tempo trascorso dall'accensione (`elapsedRealtime`). Uno spostamento dell'ora non cambia niente e un riavvio
fa solo perdere il tempo non osservato: il conto può restare indietro, mai andare avanti. Lo azzera un **messaggio valido
del telefono associato**. Non bastano la vicinanza, un messaggio illeggibile o il catalogo, che il Data Layer può rileggere
dalla sua copia.

Se il telefono torna durante un giro, l'app in corso finisce e il resto tocca a lui. Un'offerta che il polso accetterebbe
ferma subito il download automatico, senza avvisi.

## Quando qualcosa si interrompe

- **Download a metà:** il parziale si butta. Il gesto torna in attesa con lo stesso limite di 30 minuti. Il giro riprende
  dalle altre, con quell'app in fondo.
- **Byte completi:** non si riscarica niente. L'app esce dal giro e `InstallJob` finisce anche dopo un riavvio. Così il
  giro continua anche quando aggiornare lo Store chiude il processo.
- **Wi-Fi caduto:** il gesto lo dice. Il giro tace e riprova alla prossima occasione. Se l'errore di rete arriva prima
  dell'avviso di Android, quell'app aspetta il giorno dopo.
- **App che non finisce mai:** dopo un giorno il giro ricomincia da tutte le app, con le rimaste in fondo.
- **Server guasto o connessione interrotta durante i byte:** «Il download è stato interrotto». «Ritirata» si dice solo se il
  server risponde 404 o 410.
- **Richiesta scaduta con l'orologio addormentato:** quando il lavoro parte si ricontrolla l'ora, e non si scarica niente.
- **App che aspetta già una conferma:** il giro la salta.
- **App troppo lenta per il tempo che Android concede al giro:** si lascia al giorno dopo.
- **«Annulla»:** ferma il gesto, oppure tutto il giro fino al giorno dopo.
- **Stop dal sistema o arresto forzato:** Android toglie il lavoro, quindi il gesto non riparte da solo e l'app lo dice.

Di notte si tace sui guasti che il giro seguente può risolvere. Si avvisa se impronta, dimensione o firma non tornano, o
se manca lo spazio. Un'app installata da altri non si tocca: compare come aggiornamento e aspetta un gesto, perché la presa
in carico chiede una conferma.

## Che cosa vede il telefono

Solo l'inventario. Le operazioni del polso non hanno un nodo, quindi non compaiono nel saluto, negli stati o nelle ricevute.
Le regole sono in [protocollo.md](protocollo.md), «Identità e consegna».

Se il telefono arriva con una versione che il polso ha già, il polso risponde `already-installed` e manda subito
l'inventario: il telefono la segna come installata, e nessuno dei due mostra un errore.

## O8

Niente di tutto questo è stato provato su un orologio. Per non aspettare 7 giorni, nella build di prova si può scrivere
`quiet.spent` nel registro `no_backup/watch-store.json` con `run-as`, ad app ferma.

1. Gesto col telefono spento: quanto impiega il Wi-Fi ad accendersi, bastano 30 secondi? Il trasferimento dell'utente parte
   anche se lo schermo si spegne subito dopo il tocco?
2. Wi-Fi spento a metà download, rete senza Internet, rete con pagina di accesso.
3. «Interrompi» dall'elenco delle app attive, poi riaprire lo Store.
4. Orologio in carica senza telefono: il giro accende il Wi-Fi a schermo spento? Aggiorna tutte le app senza conferme?
5. Aggiornamento dello Store come prima app del giro: le altre proseguono?
6. Telefono che torna a metà giro, con un suo aggiornamento in coda per la stessa app.
7. Togliere l'orologio dalla carica durante un download e durante un'installazione.
8. Consumo in una settimana con il consenso acceso, anche in Doze, e quante volte parte `CountJob`.
9. **D1, chiuso nel codice il 17/12.** «Installa» col telefono lontano, poi riaccendere il Bluetooth entro 5 secondi. Il lavoro
   aveva un vincolo sul Wi-Fi e poteva restare «In attesa del Wi-Fi» fino a 15 minuti. Ora il vincolo è una rete qualunque e il
   Wi-Fi si chiede nel lavoro, come fa il giro. Con `adb` il Wi-Fi dell'orologio è già acceso, quindi la forma peggiore non si
   riproduce: in O8 si controlla la strada intera e che il lavoro 2 non resti fermo in `dumpsys jobscheduler`.
10. **D2.** Tocco senza Wi-Fi raggiungibile e schermo spento subito: per quanto resta la richiesta in `dumpsys connectivity`?
    I 30 secondi li conta l'app, quindi a CPU sospesa possono allungarsi. Rimedio: il limite di `requestNetwork`.
11. Router spento a metà download: il messaggio è quello giusto?
12. TalkBack su progresso, «Annulla» e interruttore.

## Revisione

17/12/2026, Claude Opus 5.5 indipendente: **APPROVATO CON NOTE**. Nessuna strada verso un'installazione senza gesto o consenso,
né verso un APK non ammesso. N1–N7 sono chiusi con le loro prove, N8 è la nota sui doppioni qui sopra. D1 è chiuso con il rimedio proposto dal revisore, D2 aspetta
una prova senza `adb`.

Ricontrollo dell'unione con l'incontro telefono ↔ polso, stesso giorno (Claude Opus 5.5, un altro revisore): **APPROVATO CON
NOTE**. Chiusi R1 (un'app che non finisce mai fermava le altre), R2 («Già installata» mostrata come errore) e R3 (quattro
regole giuste senza una prova).
