# Pampa Store · Protocollo per orologio v1

Il modulo JVM `:wear-protocol` definisce i messaggi per le due app Store. La capability del Data Layer
è `pampa_store_wear`. La v1 usa la radice `/pampa-store/v1/`.

| Percorso | Verso | Limite | Contenuto |
|---|---|---:|---|
| `hello-request` | telefono → polso | 1 KiB | Chiede un saluto e dichiara le capacità del telefono |
| `hello` | polso → telefono | 4 KiB | ID installazione, intervallo di versioni del protocollo, versione dello Store, SDK, ABI, permesso di installazione, aggiornamenti automatici e capacità |
| `inventory` | polso → telefono | 32 KiB | Solo app Pampa, con pacchetto, codice e nome versione, impronte, installer e proprietario degli aggiornamenti se noti |
| `catalog/<watchInstallId>` | telefono → polso | 64 KiB | DataItem persistente con revisione, ID, pacchetto, nome, descrizione breve, versione, dimensione, URL HTTPS dell’icona e canale mostrato |
| `install-request` | polso → telefono | 2 KiB | Richiesta manuale per ID app, canale e revisione del catalogo |
| `offer` | telefono → polso | 8 KiB | Pacchetto, versione, SHA-256, byte, canale, scadenza Unix in ms, richiesta manuale, note entro 600 caratteri e revisione |
| `status` | polso → telefono | 2 KiB | Fase, avanzamento da 0 a 1 ed eventuale motivo tipizzato |
| `cancel` | entrambi | 1 KiB | Chiede l’annullamento dell’operazione |
| `apk/<operationId>` | telefono → polso | 100 MiB | Canale binario aperto solo dopo `accept` |

## Lettura e compatibilità

La radice **`/pampa-store/v1/` resta valida per sempre** per `hello-request` e `hello` e almeno per
`offer`, `status`, `cancel` e `apk/<operationId>` quando si aggiorna lo Store stesso. Il telefono conserva
gli encoder v1 per poter aggiornare uno Store vecchio senza passare di nuovo da ADB. Il listener usa
il prefisso `/pampa-store/` per poter riconoscere anche le versioni future.

Il primo scambio avviene in v1. Il saluto `Hello` dichiara `minProtocolVersion` e `maxProtocolVersion`
inclusi. Se assenti valgono entrambi 1. L'intervallo deve comprendere la versione del messaggio.
Anche `hello-request` porta l'intervallo del telefono, con le stesse regole, così il polso conosce la
versione comune per i messaggi che inizia lui. Per le altre operazioni si usa la versione comune più alta. Una radice `/pampa-store/vN/` con N > 1
dà `FutureVersion(N)` in questo decoder prima di leggere il corpo. Sui percorsi v1 vale il controllo
di `protocolVersion` nel corpo. Il tipo deve coincidere con il percorso.

**Sulla radice v1 il corpo porta sempre `protocolVersion: 1`**, anche quando lo scrive uno Store più nuovo.
Il campo dipende dalla versione del messaggio e non dalla versione più alta che lo Store conosce. Con un 2
nel corpo, uno Store v1 sul polso leggerebbe come futura anche l'offerta che lo aggiorna e servirebbe di
nuovo ADB.

`WearCodec.encode` genera JSON UTF-8 o restituisce `null` per dati incoerenti o troppi byte. Il limite
del catalogo è **64 KiB dopo la codifica**, anche con meno di 64 voci. Un URL icona non valido si invia
vuoto e l'app resta nel catalogo. Sono ammessi un URL vuoto o HTTPS sulla porta standard verso `github.com`
e `raw.githubusercontent.com` senza credenziali. Il ricevente ricontrolla questi vincoli e deve
applicarli anche ai redirect. Il catalogo serve solo alla consultazione.

Ogni orologio ha il **proprio** catalogo (`WearPaths.catalog`), perché due DataItem sullo stesso percorso si
sovrascrivono. Il polso legge solo il suo e lo decodifica come `catalog`. Il telefono lo pubblica **urgente** e a ogni
giro: con gli stessi byte il Data Layer non trasmette niente. `channel` è il canale della versione mostrata. Il polso lo
usa in `install-request` se l'utente non ne ha scelto un altro, così si installa ciò che si è visto.

Il saluto si richiede con `{"type":"hello-request","protocolVersion":1,"capabilities":[]}`.
`WearCodec.decode(path, bytes)` controlla il limite prima della lettura e restituisce `Valid`, `Unreadable`
oppure `FutureVersion`. I campi aggiuntivi si ignorano. Le estensioni si usano solo se presenti
nell'intersezione calcolata da `Capabilities.negotiate` sui due saluti. Le capacità v1 sono `inventory`,
`catalog` e `install-request`. Anche **ogni nuovo valore di enum** (`phase`, `reason`, `channel`)
richiede una capacità specifica negoziata prima dell'invio. Senza di essa si invia un valore v1
compatibile oppure si rinuncia all'estensione. Un enum sconosciuto resta illeggibile.

Gli APK si scaricano solo dalle origini di `ApkOrigins`, l'unico elenco per telefono e polso. Il controllo
vale per l'URL iniziale e per **ogni** redirect. Le origini delle icone sono un elenco diverso.

## Identità e consegna

Gli ID sono UUID v4 minuscoli. Sul polso `WearIds.watchInstallId(noBackupFilesDir)` restituisce
`id` e `regenerated`. La scrittura sincronizza il file prima della sostituzione atomica. Se il file era
corrotto, si segnala la rigenerazione nel saluto (`identityRegenerated`). Il telefono chiede conferma
prima di associare il nuovo ID al nodo, anche quando il nodo già noto presenta un ID diverso senza
questo segnale. Non si trasferiscono automaticamente operazioni tra identità.

Ogni operazione porta questo ID e un nuovo `operationId` generato dal lato che la inizia.
La risposta a `install-request` riusa entrambi. Il destinatario verifica nodo, identità, scadenza e
release prima di accettare. Il canale si collega solo all’offerta accettata, sullo stesso nodo.

**La scadenza dell'offerta vale fino all'apertura del canale.** Da lì in poi nessuno dei due lati chiude un trasferimento
che avanza: conta lo stallo, 30 secondi senza un byte nuovo, più un limite ampio che serve solo a liberare il posto.

**L'ID resta lo stesso finché il polso non ha accettato**, anche se il telefono riprova. Vale però solo entro la scadenza
della prima offerta e finché il polso non ha chiuso quell'ID: dopo, il telefono ne usa uno nuovo. Lo cambia subito anche se il
suo lavoro si ferma con un'offerta senza risposta, perché il polso può averla accettata. Prima cambia ID, poi manda `cancel`
per il vecchio, così la risposta non tocca il tentativo nuovo.

**Una richiesta nata sul polso aspetta con il suo ID** finché non accetta un'offerta. Se il telefono cambia ID, per quella
richiesta non manda `cancel`: la chiuderebbe. La sostituisce la nuova offerta. Il telefono ricorda però l'ID di partenza: se
rinuncia, o se l'utente annulla dal telefono, manda il `cancel` anche per quello. Un `cancel` del polso per un ID precedente
annulla l'operazione in corso, ma non un «Installa» toccato dopo.

**Ogni messaggio può perdersi.** Se non arriva risposta, il telefono ripete la stessa offerta una volta dopo 8 secondi. A
un ID che conosce già, il polso risponde con il suo ultimo stato. A ogni saluto il polso rimanda, **prima dell'inventario**,
lo stato delle installazioni aperte e gli ultimi 16 rifiuti, errori o annullamenti dell'ultimo giorno. Se ha annullato l'utente,
ripete anche il `cancel`: lo stato da solo non lo dice. Una richiesta scaduta invece no: non è una scelta, e fermerebbe
l'aggiornamento automatico che arriva dopo. Un rifiuto `busy` non lascia traccia sul polso, perché il telefono può riprovare:
niente ricevuta, niente avviso, e la richiesta dell'utente resta aperta. Non ripete un
`installed` già consegnato: lo dice l'inventario, e un esito vecchio chiuderebbe l'invio di un'app tolta e chiesta di nuovo.
Il telefono ricorda ogni `cancel` e lo ripete a ogni saluto, e prima di una nuova offerta, finché non arriva `cancelled`,
`failed`, `decline` o `installed` per quell'ID. Un `installed` che risponde a un `cancel` di un ID già cambiato non chiude
l'invio nuovo, nemmeno se arriva due volte. Il polso **risponde
sempre** a un `cancel` del proprio telefono: se non ha mai visto l'ID lo ricorda come `cancelled` e non accetterà più
quell'offerta.

La revisione del catalogo serve a controllare la richiesta quando arriva. Una volta in coda, un catalogo nuovo non la fa
cadere: si ricontrollano app, canale e versione disponibile.

Una richiesta del polso in attesa non occupa l'orologio. Un'offerta manuale con un altro ID, ma con lo stesso pacchetto, canale e revisione, la sostituisce.

Una sola operazione alla volta per orologio. Le fasi sono `accept`, `decline`, `receiving`, `verifying`,
`installing`, `awaiting-confirmation`, `installed`, `failed` e `cancelled`. Un rifiuto o errore indica il motivo
(`Reason`). Solo `network` e `stalled` ammettono un nuovo tentativo automatico, con due eccezioni: `expired` risposto dal polso
a un'offerta mai accettata si riprova una volta con un ID nuovo, e `busy` si riprova ogni 10 secondi, per tre minuti al massimo,
se il polso sta ancora finendo un'app di cui manca la ricevuta. Un trasferimento interrotto
riparte da zero. Si conserva solo l’APK completo e verificato. `cancel` è una richiesta, l’esito arriva con
`status`. Dopo il commit prevale lo stato osservato su Android: `installed` per un ID noto vince sempre, anche dopo
`cancelled` o un errore. `cancel` del telefono su una richiesta nata sul polso vuol dire «non ci sono riuscito»: il
polso libera la richiesta e lo dice all'utente.

**Ciò che il polso scarica da solo non riguarda il telefono.** Non compare nel saluto né negli stati. Il telefono vede il
risultato nell'inventario. Durante un download chiesto con un gesto un'offerta riceve `busy`. Durante uno automatico
l'offerta ha la precedenza: il polso lo lascia cadere, senza stati, e risponde `accept`. Vedi [o7-autonomia.md](o7-autonomia.md).

## Fiducia condivisa

`WatchTrust` vive in `:wear-protocol` perché sia il telefono sia il polso dipendono da questo modulo
Kotlin puro. La tabella pubblicata rimane unica e non introduce dipendenze Android. Il telefono controlla
il repository con `WatchTrust.published.matchesRepository`. Sul polso si usa `matches(packageName, signers)`
sui firmatari **letti dai byte della sessione**. In release si usa `WatchTrust.published`. Per una build
di prova ciascuna app inietta soltanto dal proprio `src/debug` i suffissi e le impronte locali con
`WatchTrust.testing`. La verifica usa il pacchetto completo. `catalogPackageName` serve alla ricerca
della scheda. Nessuna chiave ricevuta dal catalogo o dal telefono può ampliare la tabella.
