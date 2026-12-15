# O6 · Prima installazione dal telefono

La pagina si apre da Account › Installazione e canali oppure con `pampastore://watch`.
Un link non avvia né ricerca né installazione. Il link con pacchetto conserva la destinazione O2.
Il coordinatore è unico per processo e inizia solo con «Prepara». Uscendo si può rientrare
nella stessa sessione. Le attese di input durano cinque minuti. Dopo la morte del processo
servono un nuovo codice e una nuova chiave.

## Cosa passa dal telefono

- La release risolve `storeReleases.wear` sul canale dello Store. La release QA con suffisso
  resta in sola consultazione. In debug si segue il [contratto locale](contratto.md) con
  `com.pampa.store.debug`. La voce inclusa senza canali resta in attesa di una build.
- La preparazione precede la richiesta del codice. Il telefono controlla una copia privata,
  separata per tentativo. Dopo la connessione confronta il minimo dell'APK con l'SDK letto
  sul polso e verifica modello, feature e ABI. Prima dell'invio ricalcola l'impronta sullo
  stesso descrittore da cui legge lo stream.
- L'adattatore usa le primitive di libadb 3.0.0 nel package della libreria. Evita il contesto
  TLS statico e conserva il controllo del socket fin da prima di `connect`. L'abbinamento
  SPAKE2 restituisce il GUID. La connessione richiede lo stesso indirizzo, STLS e la
  corrispondenza con `persist.adb.wifi.guid`. L'indirizzo e il modello non entrano nella shell.
- La ricerca automatica dura fino a 30 secondi dopo il pairing. Se manca l'annuncio si chiede
  la sola porta. Una connessione senza risposta scade dopo 10 secondi, le letture ferme dopo
  15. Il limite complessivo per abbinamento, connessione o singolo comando è di 20 secondi,
  per l'invio con installazione di 180 secondi, per la chiusura di 3 secondi.
- La conferma autorizza installazione e AppOps per il solo Store. Si legge il pacchetto prima e
  dopo l'installazione e si controllano la versione e l'installer. Dopo un'interruzione
  l'installazione potrebbe essere già stata confermata dal sistema. Nessun secondo invio automatico,
  disinstallazione o ripiego senza installer.
- Lo spegnimento del debug è facoltativo e avviene per ultimo. Se interrompe il collegamento
  non si può dedurre dal silenzio che sia riuscito. La chiave privata vive solo in memoria.
  La sua eliminazione non toglie la voce pubblica PampaStore dall'elenco sul polso.

## Verifica su artefatti locali

Dopo `:app:assembleRelease`, eseguire dalla radice
`python3 qa/watch-adb-release.py /percorso/apk-di-partenza.apk`. Usare lo stesso tipo di firma
per le due build. Servono `readelf` e `zipalign` nel PATH o i build tools 36 in ANDROID_HOME.
Lo script controlla i nomi conservati nel mapping, le classi eliminate, l'allineamento ZIP,
i segmenti LOAD di tutte le librerie e la presenza delle quattro ABI. Se trova anche
`apkanalyzer` verifica nel DEX minificato la sequenza di generazione e confronto della chiave,
anche quando R8 ha incorporato il costruttore in un'altra classe.

## Prove da eseguire in O8 su Galaxy Watch 7 e S25

1. Provare sia debug con manifest locale e APK firmato abbinato, sia release minificata a
   dati puliti. Verificare su entrambi i dispositivi la versione del sistema e il canale.
   Ripetere dopo uscita e rientro e con due orologi che annunciano porte diverse.
2. Verificare multicast e accesso alla rete locale, anche su rete ospiti isolata. Provare
   IP manuale, codice errato, porta non annunciata, annuncio perso e «Annulla» a ogni passo.
3. Controllare che il modello riconosciuto sia quello giusto. Provare firma diversa, versione
   più bassa e APK incompatibile. Non concedere permessi a un'installazione non verificata.
4. Su un orologio pulito provare `pm install -r -i` con lo Store come installer, rileggere
   versione e origine, controllare AppOps e confermare dall'app sul polso
   `canRequestPackageInstalls()`. Verificare l'avvio e il successivo saluto Data Layer in O4/O5.
5. Con consenso e senza consenso, controllare sul polso lo stato del debug. Verificare che una
   seconda sessione necessiti di nuovo abbinamento. Dimenticare solo PampaStore.
6. Provare i campi con TalkBack reale, tastiera, testo al 200%, entrambe le direzioni e i due
   temi. Verificare che il codice non sia annunciato automaticamente né ripristinato dopo la chiusura.

Il controllo dell'host di ciascun redirect resta nel lavoro di trasporto O5. La coda R38
impedisce il passaggio da HTTPS a HTTP, ma non espone un filtro per l'host intermedio.
L'origine iniziale è fissa e il file ricevuto deve superare tutti i controlli locali.
