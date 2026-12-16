# O6 · Prima installazione dal telefono

La pagina si apre da Account, Installazione e canali oppure con `pampastore://watch`.
Un link non avvia né ricerca né installazione. Il link con pacchetto conserva la destinazione O2.
Per la prima installazione serve un telefono con Android 12 o successivo (API 31).
Il resto dello Store mantiene `minSdk 26`.

Il coordinatore è unico per processo e inizia solo con «Prepara». Uscendo si può rientrare
nella stessa sessione. Le attese di input durano cinque minuti. Dopo la morte del processo
servono un nuovo codice e una nuova chiave. Alla preparazione successiva si eliminano le copie
`watch-store-*.apk` rimaste nella cache.

## Origine dello Store per il polso

- La release pubblica risolve `storeReleases.wear` sul canale dello Store. La fonte locale
  è esclusa dalla compilazione.
- Debug e release QA con suffisso `.debug` usano per ADB solo il [catalogo locale](contratto.md)
  e il pacchetto esatto `com.pampa.store.debug` firmato VM. La QA richiede il file esterno.
  Il catalogo pubblico resta consultabile. Nessun ripiego su un download se il file manca.
- La preparazione precede la richiesta del codice. Il telefono controlla una copia privata.
  Dopo la connessione confronta il minimo dell'APK con l'SDK letto sul polso e verifica modello,
  feature e ABI. Prima dell'invio ricalcola l'impronta sullo stesso descrittore da cui legge lo stream.

## Abbinamento e connessione

Gli [adattatori di libadb 3.0.0](../../LICENSES/adb/README.md) usano il TLS 1.3 della
piattaforma. Il codice e il materiale esportato da TLS alimentano SPAKE2, che protegge lo
scambio del GUID e della chiave pubblica. La chiave privata vive solo in memoria.
Dopo un codice rifiutato, un timeout o un errore di rete durante l'abbinamento si riparte
con una nuova chiave e la stessa copia verificata.

La connessione successiva richiede STLS e lo stesso host. La ricerca mDNS dura fino a
30 secondi e preferisce il servizio `_adb-tls-connect` col nome uguale al GUID.
Se manca un annuncio univoco si chiede la porta. Dopo un errore di connessione si corregge
la sola porta, con un limite complessivo di tre tentativi per abbinamento. Il GUID letto da
`persist.adb.wifi.guid` ha la precedenza. Se la proprietà è vuota o la lettura è negata,
serve l'esatta corrispondenza del nome mDNS per lo stesso indirizzo e la stessa porta.
Un GUID diverso blocca l'operazione anche in presenza di un annuncio coincidente.

Il GUID è pubblico e il certificato del server è autofirmato. Il confronto riduce lo scambio
accidentale fra dispositivi. Sulla porta di connessione un altro host della rete potrebbe
simulare le risposte di adbd. Usare una rete fidata. Solo il primo saluto Data Layer dello
Store sul polso in O4/O5 potrà confermare il collegamento. IP e modello non entrano nella shell.

La connessione TCP scade dopo 10 secondi e le letture ferme dopo 15. Il limite complessivo
per abbinamento, connessione o singolo comando è di 20 secondi, per l'invio con installazione
di 180 secondi, per lo spegnimento del debug e per la chiusura di 3 secondi ciascuno.

La conferma autorizza installazione e AppOps per il solo Store. Si legge il pacchetto prima e
dopo l'installazione e si controllano la versione e l'installer. Dopo un'interruzione
l'installazione potrebbe essere già stata confermata dal sistema. Nessun secondo invio automatico,
disinstallazione o ripiego senza installer.

Con il consenso si tenta di spegnere il debug anche se l'installazione, AppOps o l'avvio
falliscono. «Annulla» interrompe i comandi. Se il collegamento si interrompe, controllare
lo stato del debug sul polso. Un errore di chiusura dopo l'avvio riuscito lascia l'esito
positivo con una nota. L'eliminazione della chiave non toglie la voce pubblica PampaStore
dall'elenco sul polso.

## Verifiche senza dispositivo

1. Compilare la release di collaudo con `-Ppampa.qaReleaseAsDebugId=true` e i task
   `:app:assembleRelease :app:assembleReleaseAndroidTest :app:testReleaseUnitTest`.
   `WatchQaArchiveTest` usa il vero APK `:wear:assembleRelease` firmato VM, prepara il
   catalogo locale, ispeziona la copia e prova anche pacchetto, versione, firma e hash errati.
   Robolectric legge il manifest, ma restituisce solo i firmatari forniti a `ShadowSigningInfo`.
   Solo in questo test, `apksig` verifica sui byte di ogni file la firma e fornisce i certificati.
   Il test JVM di `AdbChannel` negozia STLS e TLS 1.3 con certificato client su loopback.
2. Eseguire `python3 qa/watch-adb-release.py --qa --apk app/build/outputs/apk/release/app-release.apk`.
3. Ricompilare `:app:assembleRelease` senza proprietà QA. Ripetere il controllo senza `--qa`
   indicando il nuovo APK. Per misurare la differenza di peso aggiungere come argomento il
   percorso dell'APK precedente con lo stesso tipo di firma. Usare sempre il mapping della
   stessa build, selezionabile con `--mapping`.

Servono `readelf`, `zipalign` e `apkanalyzer`. Gli ultimi due possono venire dai build tools
36 e dai command-line tools in ANDROID_HOME. Lo script controlla variante e catalogo locale,
mapping e classi eliminate, generazione, rilettura e verifica della chiave nel DEX, TLS,
esportazione della piattaforma, SPAKE2, assenza di Conscrypt, allineamento ZIP e segmenti LOAD
di tutte le librerie sulle quattro ABI. `--senza-dex` è solo diagnostico e non convalida B1.
Il controllo segue anche il metodo sintetico in cui R8 può spostare l’API 31. Le regole
in `app/watch-qa.pro` tengono accessibili solo nella QA gli ingressi che il test strumentale
chiama dall’altro APK. I corpi restano ottimizzabili. La verifica statica non sostituisce
la prova a dati puliti su Android.

## Prove O8 su Galaxy Watch 7, S25 e Pixel Watch

1. Controllare subito nome e porta con `adb mdns services` e leggibilità di
   `persist.adb.wifi.guid`. Provare il caso di due annunci sullo stesso host.
2. Sul telefono eseguire il test strumentale `io.github.muntashirakon.adb.WatchAdbTlsTest`
   con la variante QA. È una prova locale di chiave, certificato client, TLS della piattaforma,
   esportazione e SPAKE2 Alice/Bob tramite JNI. Ripetere a dati puliti con l'orologio vero,
   sia in debug sia nella release minificata QA, usando manifest e APK locali della variante giusta.
3. Provare codice errato e relativo messaggio, Wi-Fi ospiti isolato, IP manuale, annuncio perso,
   porta errata, timeout, rientro e annullamento. Verificare su Galaxy e Pixel in italiano e
   inglese i nomi dei menu, il numero di tocchi, la conferma della rete e la permanenza del Wi-Fi
   sul polso con Bluetooth attivo.
4. Su un orologio pulito provare `pm install -r -i` con lo Store come installer, rileggere
   versione e origine, controllare AppOps e confermare dall'app sul polso
   `canRequestPackageInstalls()`. Se il sistema rifiuta l'installer, fermarsi. Provare anche
   firma diversa, versione più bassa e APK incompatibile. Verificare l'avvio e il successivo
   saluto Data Layer in O4/O5.
5. Con consenso e senza consenso, anche dopo errori di avvio e AppOps, controllare lo stato
   del debug. Verificare che una seconda sessione necessiti di nuovo abbinamento.
   Dimenticare solo PampaStore.
6. Provare i campi con TalkBack reale, tastiera, testo al 200%, entrambe le direzioni e i due
   temi. Verificare che il codice non sia annunciato automaticamente né ripristinato dopo la chiusura.

Il controllo dell'host di ciascun redirect resta nel lavoro di trasporto O5. La coda R38
impedisce il passaggio da HTTPS a HTTP, ma non espone un filtro per l'host intermedio.
L'origine iniziale è fissa e il file ricevuto deve superare tutti i controlli locali.
