# Pampa Store · Protocollo per orologio v1

Il modulo JVM `:wear-protocol` definisce i messaggi per le due app Store. La capability del Data Layer
è `pampa_store_wear`. La v1 usa la radice `/pampa-store/v1/`.

| Percorso | Verso | Limite | Contenuto |
|---|---|---:|---|
| `hello-request` | telefono → polso | 1 KiB | Chiede un saluto e dichiara le capacità del telefono |
| `hello` | polso → telefono | 4 KiB | ID installazione, intervallo di versioni del protocollo, versione dello Store, SDK, ABI, permesso di installazione, aggiornamenti automatici e capacità |
| `inventory` | polso → telefono | 32 KiB | Solo app Pampa, con pacchetto, codice e nome versione, impronte, installer e proprietario degli aggiornamenti se noti |
| `catalog` | telefono → polso | 64 KiB | DataItem persistente con revisione, ID, pacchetto, nome, descrizione breve, versione, dimensione e URL HTTPS dell’icona |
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

Il saluto si richiede con `{"type":"hello-request","protocolVersion":1,"capabilities":[]}`.
`WearCodec.decode(path, bytes)` controlla il limite prima della lettura e restituisce `Valid`, `Unreadable`
oppure `FutureVersion`. I campi aggiuntivi si ignorano. Le estensioni si usano solo se presenti
nell'intersezione calcolata da `Capabilities.negotiate` sui due saluti. Le capacità v1 sono `inventory`,
`catalog` e `install-request`. Si aggiunge `catalog-per-watch`: quando è negoziata il catalogo si pubblica e si
legge in `catalog/<watchInstallId>` (`WatchCatalogPath`), perché due DataItem sullo stesso percorso si
sovrascrivono. Il corpo resta lo stesso e senza la capacità vale il percorso comune. Anche **ogni nuovo valore di enum** (`phase`, `reason`, `channel`)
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

Una sola operazione alla volta per orologio. Le fasi sono `accept`, `decline`, `receiving`, `verifying`,
`installing`, `awaiting-confirmation`, `installed`, `failed` e `cancelled`. Un rifiuto o errore indica il motivo
(`Reason`). Solo `network` e `stalled` ammettono un nuovo tentativo automatico. Un trasferimento interrotto
riparte da zero. Si conserva solo l’APK completo e verificato. `cancel` è una richiesta, l’esito arriva con
`status`. Dopo il commit prevale lo stato osservato su Android.

## Fiducia condivisa

`WatchTrust` vive in `:wear-protocol` perché sia il telefono sia il polso dipendono da questo modulo
Kotlin puro. La tabella pubblicata rimane unica e non introduce dipendenze Android. Il telefono controlla
il repository con `WatchTrust.published.matchesRepository`. Sul polso si usa `matches(packageName, signers)`
sui firmatari **letti dai byte della sessione**. In release si usa `WatchTrust.published`. Per una build
di prova ciascuna app inietta soltanto dal proprio `src/debug` i suffissi e le impronte locali con
`WatchTrust.testing`. La verifica usa il pacchetto completo. `catalogPackageName` serve alla ricerca
della scheda. Nessuna chiave ricevuta dal catalogo o dal telefono può ampliare la tabella.
