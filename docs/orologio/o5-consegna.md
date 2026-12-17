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

Il Data Layer replica un DataItem con lo stesso percorso su tutti i nodi, quindi ogni orologio ha il suo:
`WearPaths.catalog(watchInstallId)`. Il destinatario legge **solo il proprio** e decodifica il corpo con
`WearCodec.decode(Endpoint.CATALOG.path, bytes)`. Non è un confine di riservatezza. L’inventario e le firme
rimangono fuori dal DataItem.

Il telefono filtra per variante, repository, firmatari, SDK, ABI e canale. L’icona è un URL verificato
dal codec. Il telefono non scarica le icone del DataItem. Chi le scarica deve controllare anche ogni
redirect con l’elenco delle icone. La revisione è lo SHA-256 dei byte codificati con 64 zeri al posto
della revisione stessa. Si riducono le descrizioni, poi si tolgono le icone. Se i dati restano
incodificabili, la pagina segnala l’errore e il telefono rifiuta richieste riferite al catalogo vecchio.

## Coda e trasferimento

Il registro privato in `noBackupFilesDir` si sostituisce atomicamente. Conserva le associazioni,
i canali, le revisioni pubblicate, gli ultimi 256 ID per il controllo dei duplicati e l’operazione
per coppia orologio/app. WorkManager esegue lavori ordinari in serie per orologio. I diversi orologi
possono procedere in parallelo. Un lavoro ha 570 secondi in tutto, perché WorkManager ne concede dieci
minuti. Se scattano, il motivo mostrato lo dice. Il listener e il
riavvio non avviano un servizio in primo piano. Senza permesso di notifica l’operazione resta
consultabile nella pagina.

Ogni lavoro consegna una sola app. I gesti passano prima degli automatici: un automatico lascia il posto se c'è un gesto
in coda, e lo sveglia. Alla fine, anche se Android lo ferma, il lavoro controlla che il resto della coda abbia chi lo porta avanti. Un errore
imprevisto si riprova tre volte, perché un fallimento farebbe cadere anche i lavori in fila. Se Android ferma un lavoro a metà,
l'operazione torna in coda. Se tutti i byte erano già partiti resta in attesa della ricevuta del polso. Un processo nuovo
applica la stessa regola agli invii rimasti a metà appena legge il registro, senza aspettare il Wi-Fi. Un nuovo «Installa» su
un invio dall'esito incerto libera prima il polso dal vecchio. L'app successiva in coda può trovare il polso ancora occupato a
verificare quella interrotta: se risponde `busy`, il telefono aspetta e riprova.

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
di annullamento. L’invio ricomincia dal primo byte. L’ID resta lo stesso finché il polso non ha accettato;
dopo, il telefono annulla il vecchio e ne usa uno nuovo. Trascorsi 180 secondi di attesa della conferma il
lavoro si chiude, ma lo stato resta annullabile fino all’esito o alle 24 ore. Una richiesta di conferma arrivata tardi
riapre lo stato. Sul telefono suona solo quella notifica, le altre fasi aggiornano in silenzio.

Al rinnovo periodico o manuale del catalogo si chiedono inventari freschi. Le app nuove richiedono
un gesto. Solo con il consenso nel saluto si accodano aggiornamenti automatici per codici superiori,
a partire dallo Store. Il consenso è **acceso di serie** (Alessio, 17/12) e si spegne dall'orologio. Un'app
non ancora gestita chiede comunque la conferma sul polso, e un rifiuto vale per quella versione. Il canale iniziale deriva da quello installato sul telefono o dalle preferenze.
Si può cambiarlo separatamente per orologio e app. Installare dal polso fissa il canale solo se è diverso da quello mostrato.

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
TalkBack, ordine di lettura e testo grande.

Restano aperti dal ricontrollo dell'incontro, da misurare o decidere sul vero: due orologi che aspettano lo stesso download
(R6), doppia richiesta della stessa app da telefono e polso (R14), orologi sfasati di oltre 30 secondi (R15), alcuni testi della
pagina (R18) e la chiusura del canale all'ultimo byte (R19). Nessuna prova JVM dimostra la consegna di Play services.
