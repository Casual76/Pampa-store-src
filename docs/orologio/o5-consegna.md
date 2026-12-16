# O5 · Consegna dal telefono

La sezione **Orologio** si apre da Account, dalla scheda di un’app o da
`pampastore://watch`. Il link con pacchetto aspetta il catalogo e mostra la stessa app sui diversi polsi.
In debug la ricerca riconosce i suffissi del contratto. Nessun parametro del link sceglie una release
o mette un lavoro in coda. La prima installazione è una pagina distinta, descritta in
[O6](o6-prima-installazione.md).

## Identità e catalogo

Il listener riceve messaggi sotto `/pampa-store/`. La scoperta confronta i nodi collegati con
la capability `pampa_store_wear`, poi chiede il saluto e l’inventario. Il nome è solo una didascalia.
La chiave è `watchInstallId`. Un ID rigenerato o diverso sullo stesso nodo richiede un gesto esplicito.
Anche la richiesta di conferma si conserva dopo la morte del processo. Nessun lavoro cambia identità.

Il Data Layer replica un DataItem con lo stesso percorso su tutti i nodi. Quando i due Store
negoziano `catalog` e `catalog-per-watch`, il percorso è `/pampa-store/v1/catalog/<watchInstallId>`.
Il destinatario deve selezionare **solo il proprio percorso** con `WatchCatalogPath.forWatch` e
decodificare il corpo con `WearCodec.decode(Endpoint.CATALOG.path, bytes)`. La capacità aggiunge
il percorso, senza cambiare il corpo v1. Non è un confine di riservatezza. L’inventario e le firme
rimangono fuori dal DataItem. Con la sola capacità `catalog` resta il percorso comune e si invia
l’intersezione delle build compatibili con gli orologi v1 presenti.

Il telefono filtra per variante, repository, firmatari, SDK, ABI e canale. L’icona è un URL verificato
dal codec. Il telefono non scarica le icone del DataItem. Chi le scarica deve controllare anche ogni
redirect con l’elenco delle icone. La revisione è lo SHA-256 dei byte codificati con 64 zeri al posto
della revisione stessa. Si riducono le descrizioni, poi si tolgono le icone. Se i dati restano
incodificabili, la pagina segnala l’errore e il telefono rifiuta richieste riferite al catalogo vecchio.

## Coda e trasferimento

Il registro privato in `noBackupFilesDir` si sostituisce atomicamente. Conserva le associazioni,
i canali, le revisioni pubblicate, gli ultimi 256 ID per il controllo dei duplicati e l’operazione
per coppia orologio/app. WorkManager esegue lavori ordinari in serie per orologio. I diversi orologi
possono procedere in parallelo. L’invio ha un limite complessivo di otto minuti. Il listener e il
riavvio non avviano un servizio in primo piano. Senza permesso di notifica l’operazione resta
consultabile nella pagina.

La preparazione precede l’offerta. Si controllano prima vicinanza, inventario, permesso, release e
preferenze, così da evitare download inutili. Il download non consuma il tempo dell’offerta e il polso
non deve tenere aperta una ricezione durante l’accesso a Internet. Un eventuale rifiuto per batteria
o spazio può arrivare dopo il download. I byte completi rimangono nella cache privata, indicizzati per
pacchetto e SHA-256. A ogni uso si riverificano dimensione, hash, archivio e firma. In debug si legge
solo una copia locale. La release QA conserva l’eccezione di O6 solo per la prima installazione.

Dopo `accept` si ricontrollano scadenza e vicinanza e si apre il canale verso il solo nodo scelto.
Un blocco della scrittura per 30 secondi chiude il canale. L’esito viene dal messaggio `status`.
Anche `cancel` dopo l’offerta è una richiesta. In assenza di risposta si mostra l’incertezza.
Il tentativo automatico aggiuntivo è uno solo, per rete o stallo, mai dopo il commit o una richiesta
di annullamento. L’invio ricomincia dal primo byte con un altro ID. Una conferma già richiesta sul polso
conserva invece l’ID per l’esito di Android.

Al rinnovo periodico o manuale del catalogo si chiedono inventari freschi. Le app nuove richiedono
un gesto. Solo con il consenso nel saluto si accodano aggiornamenti automatici per codici superiori,
a partire dallo Store. Il canale iniziale deriva da quello installato sul telefono o dalle preferenze.
Si può cambiarlo separatamente per orologio e app.

## Richiesta a engine-transfer

R38 esegue i redirect in `TransferHttp.open`. Il suo autorizzatore può scegliere gli header, ma
non può rifiutare un’origine intermedia. Serve una policy per richiesta applicata all’URL iniziale
e a ogni destinazione risolta prima di aprire la connessione, anche alla ripresa di un lavoro.
Nel frattempo `downloadWatchApk` usa richiesta e configurazione dell’engine con un GET locale senza
redirect automatici. Lo stesso codice serve per gli APK del polso e per il primo Store via ADB.
Risolvere i redirect con una richiesta preliminare e poi avviare un nuovo GET non darebbe la garanzia
richiesta. La coda dei download per telefono resta invariata.

## O8

Seguire prima l’ordine di O6. Poi verificare insieme le build O4 e O5, la ricezione del saluto al
primo avvio, due identità e due cataloghi, richiesta dal polso anche a processo spento, perdita del
Bluetooth, Doze, notifiche negate, conferma rinviata, aggiornamento dello Store e riconciliazione
dopo il riavvio. Verificare su hardware la lettura delle firme degli APK reali, i tempi di trasferimento,
TalkBack, ordine di lettura e testo grande. Nessuna prova JVM dimostra la consegna di Play services.
