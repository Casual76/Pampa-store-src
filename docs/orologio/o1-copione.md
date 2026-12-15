# O1 · Prova dell’installatore sul Galaxy Watch 7

Verificare sul polso se Alessio riesce ad approvare una nuova app distinta installata da Pampa Store,
se può rifiutarla, se l’aggiornamento arriva senza consenso e se si ritrova una conferma dopo un riavvio.
Il risultato vale per la build annotata nel verbale. Tenere separati autorizzazione dell’origine,
dialogo di sistema e proprietà degli aggiornamenti.

## Prima della finestra sul PC di Alessio

**Claude Opus è l’operatore** ed esegue i comandi sul PC con Windows PowerShell 5.1.
Alessio legge i dati dal Watch, esegue i gesti sul polso e riferisce l’esito.
**Solo Alessio riavvia l’orologio dal polso** nel caso 4. Mai riavviarlo da remoto.

L’orchestratore compila sulla VM e prepara la cartella `D:\pampa-store-o1\<commit>\`.
Sostituire `<commit>` negli esempi con il riferimento della consegna e annotarlo nel verbale.
Sul PC non occorre installare né compilare nulla. Tenere insieme i file dello stesso lotto.

| File | Contenuto |
|---|---|
| `wear-debug.apk` | Store di prova, `com.pampa.store.debug` |
| `wear-probe-v1-debug.apk` | Sonda v1, `com.pampa.store.wearprobe` |
| `wear-probe-v2-debug.apk` | Sonda v2, stesso pacchetto |
| `SHA256SUMS` | Impronte SHA-256 dei tre APK preparate sulla VM |
| `o1.ps1`, `o1-test.ps1` | Copia dei due script in UTF-8 con BOM, leggibili da Windows PowerShell 5.1 anche fuori dal repository |

**Prima della finestra, senza dispositivi**, Claude Opus esegue dalla cartella di consegna
il test simulato. Usa soltanto file temporanei e processi PowerShell locali.
L’ultima riga deve essere **`O1 OK`** con codice di uscita 0. Altrimenti fermarsi.

```powershell
Set-Location -LiteralPath 'D:\pampa-store-o1\<commit>'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\o1-test.ps1
```

Il coordinatore verifica firma, pacchetti e hash prima della prova. Claude Opus esegue
un secondo controllo sui file ricevuti. Aprire `powershell.exe -NoProfile -ExecutionPolicy Bypass`
nella stessa cartella, quindi caricare lo script con il punto e uno spazio.
Questi sono i percorsi previsti sul PC. Se `java` non è nel PATH, passare a `-Java` il percorso
completo di `java.exe` già presente.

```powershell
. .\o1.ps1 -ApkDir 'D:\pampa-store-o1\<commit>' `
    -Adb 'C:\Users\casua\AppData\Local\Android\Sdk\platform-tools\adb.exe' `
    -Java 'java' `
    -ApksignerJar 'C:\Users\casua\AppData\Local\Android\Sdk\build-tools\37.0.0\lib\apksigner.jar'
Get-Content -LiteralPath .\SHA256SUMS -Encoding UTF8
Test-O1Apk | Format-List
```

Confrontare per nome **tutti e tre** gli SHA-256 stampati con `SHA256SUMS`. Fermarsi se manca
un file o se un valore differisce. Conservare dimensioni, hash e impronta del certificato.
`Test-O1Apk` esegue `java -jar <percorso-apksigner.jar> verify --print-certs` su ogni APK.
Richiede un unico firmatario valido per APK. L’impronta predefinita di `-Firmatario` è quella
della chiave di debug della VM, `f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`.
La firma viene ricontrollata prima dell’installazione e prima dell’invio delle sonde.

## Usare il copione a processi separati

Eseguire un solo passo alla volta, sempre dalla cartella di consegna. A ogni nuovo processo
ricaricare `o1.ps1` con gli stessi parametri. Se i percorsi sono quelli sopra si possono omettere
`-Adb`, `-Java` e `-ApksignerJar`. Senza `-ApkDir` lo script cerca gli APK accanto a sé.
Esempio per il caso 1, da usare solo al momento indicato più avanti.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command ". .\o1.ps1 -ApkDir 'D:\pampa-store-o1\<commit>'; Invoke-O1Caso1"
```

Lo stato predefinito è `$HOME\Pampa-O1\o1-stato.json`.
Contiene indirizzo di abbinamento e di connessione, seriale, cartella degli esiti, contatore
di avvio e riferimenti per riprendere la prova. I rapporti hanno data e ora nel nome.
`Get-O1State` mostra lo stato. Per una nuova prova usare un file nuovo, passando ad ogni
caricamento ad esempio `. .\o1.ps1 -Stato "$HOME\Pampa-O1\seconda.json"`.
Non cancellare lo stato prima della pulizia. Tenere rapporti, seriale e indirizzi fuori dal repository.

**Come leggere i messaggi d'errore dello script:**

| Inizio del messaggio | Cosa fare |
|---|---|
| `RIPETERE …` | Correggere la causa scritta nel messaggio e rilanciare **solo** il passo indicato. |
| `ANNOTARE …` | Scriverlo nel verbale e passare al caso indicato. Non chiudere la prova. |
| `NON ABBINARE …` / `NON INSTALLARE …` | Non eseguire quel passo. Nulla è ancora cambiato sul Watch: avvisare l'orchestratore. |
| `FERMARSI (Stop-O1) …` | **Solo questo** chiude la prova: eseguire `Stop-O1`. |
| Nessun prefisso (firma, seriale, SDK, «Riavvio non verificato», «Conferma non recuperata») | Annotare e chiedere all'orchestratore **prima** di qualsiasi `Stop-O1`. Resta valida la regola: identità incerta → far spegnere il debug ad Alessio dal polso. |

In caso di errore di rete controllare la porta e il collegamento. `Install-O1Store` manda via Wi-Fi uno Store di prova di circa
70 MB. Dare al comando un timeout di almeno 10 minuti. Lo stato è salvato prima dell'installazione,
quindi la pulizia regge anche se il comando scade.

**Se si interrompe un caso, eseguire subito `Stop-O1`**, anche da una shell nuova. Se c’è uno
stallo, salvare prima `Save-WatchCase stallo`. Per sbloccare la prova Alessio può toccare
«Annulla sessione» nello Store, anche durante «In attesa di Android». Salvare
`Save-WatchCase annullata`. L’annullamento manuale registra `ABORTED` e va distinto dal rifiuto
nel dialogo Android. Se il Watch è offline, riconnetterlo prima della pulizia come indicato sotto.

## Sequenza in breve

Ogni riga è un processo `powershell.exe` separato. Per brevità si omette il prefisso comune
`powershell.exe -NoProfile -ExecutionPolicy Bypass -Command ". D:\pampa-store-o1\1f47ec8\o1.ps1; …"`.
I tempi sono indicativi; le attese dipendono dai gesti di Alessio.

| # | Comando | Chi agisce | Tempo |
|---|---|---|---|
| 0 | `.\o1-test.ps1` (con `-File`, prima della finestra, senza dispositivi) → `O1 OK` | operatore | 1 min |
| 1 | `Test-O1Apk` → tre righe con firma `f95bf6c3…` e hash uguali a `SHA256SUMS` | operatore | 1 min |
| 2 | `Test-O1Pair -Indirizzo <IP:porta abbinamento>` | Alessio apre «Accoppia» | 2 min |
| 3 | codice con `request_secret` (lo chiede l'engine), poi `Pair-O1 -Indirizzo … -File <file>` | Alessio legge il codice | 2 min |
| 4 | `Connect-O1 -Indirizzo <IP:porta connessione>` | — | 1 min |
| 5 | `Install-O1Store` (timeout ≥ 10 min), poi `Send-O1Sonde` | — | 5–10 min |
| 6 | caso 1, `Invoke-O1Caso1` | Alessio rifiuta | 5 min |
| 7 | caso 2, `Invoke-O1Caso2` | Alessio accetta | 5 min |
| 8 | caso 3, `Invoke-O1Caso3 -Passo Inizio`, poi `Invoke-O1Caso3` | Alessio tocca «Aggiorna» | 5 min |
| 9 | caso 4, `Invoke-O1Caso4 -Passo Prepara`, `Prima`, `Dopo -Indirizzo …`, `Esito` | Alessio riavvia dal polso | 15 min |
| 10 | `Stop-O1` (anche dopo un errore; ultimo comando: debug senza fili spento) | Alessio controlla dal polso | 5 min |

## Abbinare e verificare il Watch

Concordare la finestra con Alessio. Lasciare l’S25 com’è, senza installazioni o modifiche.
Usare solo il PC e un Watch carico, sbloccato e sulla stessa rete Wi-Fi fidata. Niente registrazioni.
Annotare le impostazioni iniziali di debug. Da **Impostazioni → Info sull’orologio → Informazioni
software** leggere Wear OS e One UI Watch. Se necessario, attivare le opzioni sviluppatore con
tocchi ripetuti su «Versione software». Attivare debug ADB e debug senza fili, consentire la rete
corrente e aprire «Accoppia dispositivo con codice». Le diciture possono variare.

Chiedere ad Alessio l’IPv4 e la porta di **abbinamento**. Sostituire tutti gli indirizzi di esempio
con quelli letti sul Watch. **Prima di chiedere il codice** lanciare
`Test-O1Pair -Indirizzo 192.0.2.1:37123`: controlla indirizzo, file di stato e server `adb`, così il
codice non si spreca. Solo Alessio vede il codice a sei cifre. Usare `request_secret` con
consegna `file` sul PC. Mai in chat, cronologia, argomenti di processo, screenshot, trascrizioni
o verbale. Nell’esempio sostituire solo il percorso con quello temporaneo restituito.
Lo script invia il codice ad ADB sullo standard input con un solo LF e cancella il file in
`finally`, anche su errore. `adb pair` esce con 0 anche quando fallisce: lo script considera
riuscito l'abbinamento solo se `adb` stampa `Successfully paired to`, e altrimenti non crea lo stato.
Un nuovo `Pair-O1` è quindi permesso finché il Watch non è stato verificato con `Connect-O1`.
Se il codice scade o è sbagliato, chiedere un nuovo file e la nuova porta. Anche `adb connect`
esce con 0 quando fallisce: `Connect-O1` accetta solo `connected to` o `already connected`.

```powershell
Pair-O1 -Indirizzo 192.0.2.1:37123 -File 'C:\percorso\temporaneo'
```

Tornare alla pagina principale del debug senza fili e leggere l’IPv4 e la porta di **connessione**,
di solito diversa. Ripetere questo comando con l’indirizzo aggiornato a ogni riconnessione.

```powershell
Connect-O1 -Indirizzo 192.0.2.1:39621
```

Controllare modello e build con Alessio **prima di scrivere**. Annotare versione Android,
SDK e `boot_count`. Il copione richiede la feature watch e SDK ≥ 33. Fissa `ro.serialno`
(o `ro.boot.serialno`) e ricontrolla il seriale anche prima delle scritture. Se l’identità è
incerta, fermarsi e far spegnere il debug ad Alessio sul polso. Se il contatore non è leggibile
lo script avvisa: i casi 1–3 restano possibili, il caso 4 (riavvio) no e va annotato come
«non dimostrabile».

**Codici utili nel rapporto.** `sessionInfo.requireUserAction`: 0 non specificato, 1 richiesta,
2 non richiesta. `packageSource`: 0 non specificato, 1 altro, 2 Store, 3 file locale, 4 file scaricato.
`status` dell'esito: 0 riuscito, −1 serve il consenso dell'utente, 3 annullato o rifiutato.

## Preparare la prova

1. Eseguire `Install-O1Store`. Il copione si ferma se Store debug o sonda sono già presenti.
   Solo lo Store viene installato via ADB. Il trasferimento può richiedere tempo. Annotare eventuali
   controlli di verifica app senza aggirarli. Conservare il risultato di AppOps.
2. Attendere «Prova installatore» e la prima lettura che crea la cartella. Eseguire `Send-O1Sonde`.
   Le due sonde si trasferiscono con `push`. Mai installarle via ADB, né usare `-i` o `-g`.
3. Toccare «Rileggi» e lanciare `Save-WatchCase preparazione | Select-Object -Last 1`.
   Attesi `v1.apk v1`, `v2.apk v2` e `canRequestPackageInstalls=true`. Se AppOps è negato
   o il valore rimane falso, documentare i due valori e lanciare `Stop-O1`.

## Casi in ordine

Annotare ora, file, versioni prima e dopo, ID, eventuale −1, testo e usabilità dei dialoghi,
gesto di Alessio, codice e messaggio finali, provenienza e verdetto. Attendere la fine di ogni
sessione. Con un dialogo visibile lanciare subito **`Save-O1Dialogo`**. Salva le righe
`mResumedActivity` o `topResumedActivity` di `dumpsys activity activities`. Annotare anche
un dialogo illeggibile, assente, disabilitato o che si chiude subito. Distinguere il consenso
di PackageInstaller dai controlli di Play Protect o della verifica sviluppatore.

### 1 · Rifiuto a pacchetto assente

Toccare «Installa v1», attendere `CONFIRM`, toccare «Conferma» nello Store. Alessio rifiuta
nel dialogo Android. Eseguire **`Invoke-O1Caso1`**. Attesi sonda assente, fine della sessione
e possibilità di riprovare. Un codice 3 da solo non prova un rifiuto umano. Se v1 compare
nonostante il rifiuto, annotarlo ed eseguire `Stop-O1`.

### 2 · Prima installazione approvata

Rileggere e installare v1. Attendere «Conferma» senza apertura automatica. Solo al tocco
deve apparire il dialogo Android per «Prova Pampa». Alessio accetta. Eseguire
**`Invoke-O1Caso2`**. Attesi 0, `INSTALLED`, versione 1. Aprire «Prova Pampa», leggere v1
e controllare la provenienza prima dell’aggiornamento. Se manca v1 eseguire `Stop-O1`.

### 3 · Aggiornamento v1 → v2

Eseguire `Invoke-O1Caso3 -Passo Inizio` con v1 presente. Toccare «Aggiorna a v2» e annotare
l’ora del tocco. Se appare «Conferma», salvare subito `Invoke-O1Caso3 -Passo Consenso`,
poi completare con il tocco se possibile. Rilevare chi mostra eventuali dialoghi.
Aprire la sonda e leggere la versione. Eseguire **`Invoke-O1Caso3`** e controllare la provenienza.
Il comando valuta solo la prima sessione v2 creata **dopo** `Inizio` sopra v1 con
`userActionNotRequired=true`. Stampa `RIUSCITO` (esito 0, versione 2, nessun −1) oppure un avviso
`NON riuscito` con il numero della sessione.

Valutare **solo il primo tentativo**. Il comando mostra tutti gli eventi del primo ID v2.
Servono versione 2, esito positivo, nessun −1 e nessun consenso di sistema. Un −1 resta
significativo anche se segue uno 0. Confrontare i valori richiesti, quelli letti e gli extra
prima di attribuirlo al Watch. Se manca il primo ID o la verifica è incompleta, indicarlo.
Solo per diagnosi, a tentativo finito e con v1 ancora presente, `Invoke-O1Caso3 -Passo Ripeti`
attende 60 secondi prima di autorizzare il nuovo gesto. I limiti di frequenza possono alterare
il risultato. Conservare gli orari in `tentativi-v2.txt` e quelli effettivi degli eventi.

### 4 · Conferma dopo un vero riavvio

1. Con gli esiti precedenti salvati, `Invoke-O1Caso4 -Passo Prepara` rimuove la sola sonda
   se presente e riapre lo Store. «Rileggi», «Installa v1», fermarsi a `CONFIRM`
   **prima** di «Conferma». Eseguire `Invoke-O1Caso4 -Passo Prima` e conservare ID e contatore.
2. **Solo Alessio riavvia dal polso** con il menu di alimentazione. Sblocca il Watch, riapre lo Store e, se serve,
   riattiva il debug senza fili. Attendere la lettura. Eseguire
   `Invoke-O1Caso4 -Passo Dopo -Indirizzo 192.0.2.1:40567` con la nuova porta.
   Il comando controlla seriale e cambio di `boot_count`, rilegge AppOps e salva il rapporto.
   Non reinstallare lo Store. Se il contatore è invariato o illeggibile, fermarsi.
3. Nel ramo atteso `RESUMABLE`, toccare «Riprendi» per chiedere un
   [nuovo commit](https://developer.android.com/reference/android/content/pm/PackageInstaller.Session#commit(android.content.IntentSender)).
   Attendere la nuova «Conferma», eseguire `Invoke-O1Caso4 -Passo Ripresa`, toccare
   «Conferma» e far accettare ad Alessio. Verificare che «Prova Pampa» mostri v1.
4. Eseguire **`Invoke-O1Caso4 -Passo Esito`**. Dichiarare **conferma ritrovata** solo con
   contatore cambiato, stesso `sessionId` prima e dopo, `RESUMABLE`, evento `ripresa`,
   **nuovo −1 e poi 0** su quell’ID nel nuovo avvio, consenso osservato e v1 installata.
   Il comando controlla le evidenze del rapporto, Claude Opus verifica con Alessio gesto e versione sul polso.

«Conferma» subito senza «Riprendi», anche con lo stesso ID, è un’anomalia da annotare.
Per `INTERRUPTED`, stallo o sessione persa registrare **conferma non recuperata**.
Se v1 è già presente documentare qualsiasi installazione senza il consenso previsto.
Salvare l’evidenza prima di tentare un nuovo gesto. Un ID nuovo è una prova separata.

## Leggere il rapporto

Ogni salvataggio conserva `esito.json` con la cronologia cumulativa `events`, il log filtrato
e il dump completo del pacchetto. Filtrare per `sessionId`. In `creazione` distinguere i flag
richiesti `requestUpdateOwnership` e `userActionNotRequired` da `sessionInfo.requireUserAction`,
`sessionInfo.packageSource` e `sessionInfo.isRequestUpdateOwnership` (da API 34).
Una lettura mancante non dimostra che Android abbia ricevuto i flag richiesti.
Gli eventi di risposta includono `extras` in forma testuale, escluso l’intent di conferma.
Anche gli esiti tardivi e di altre sessioni rimangono nel rapporto. `bootEpoch` stima in ms
l’ora dell’avvio. L’app considera anche uno scarto oltre ±60 s per recuperare una sessione,
ma per il verdetto del caso 4 serve comunque un cambio misurato di `boot_count`.

Per ogni successo confrontare i campi con il dump quando `installedVersion` è valorizzato.
Attesi `initiatingPackageName` e `installingPackageName` (o `installerPackageName` nel dump)
uguali a `com.pampa.store.debug`. Controllare `packageSource` della versione installata e,
da API 34, `updateOwnerPackageName`. La proprietà si chiede solo alla prima installazione
ed è distinta dalla provenienza Store. Annotare `sourceError`, valori nulli, campi omessi,
API non disponibili ed eventuali divergenze.

## Pulizia anche se la prova fallisce

Dalla cartella di consegna, con gli stessi parametri della prova (ripetere anche `-Stato`
se era personalizzato).

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command ". .\o1.ps1 -ApkDir 'D:\pampa-store-o1\<commit>'; Stop-O1"
```

Il comando tenta un ultimo salvataggio prima che la disinstallazione cancelli la cartella esterna.
In `finally` richiama `Remove-WatchTestPackages`, che controlla i pacchetti presenti, tenta entrambe
le rimozioni della prova anche se la prima fallisce e segnala i residui. Se il controllo iniziale
aveva trovato pacchetti preesistenti, li lascia intatti. In un secondo `finally` verifica ancora
il seriale e come **ultimo comando ADB** spegne il debug senza fili. Un’uscita diversa da zero
può indicare la caduta del collegamento. Se il seriale manca o è diverso non effettua scritture.

Registrare l’esito e far verificare ad Alessio dal polso lo spegnimento, anche in caso di errore.
Se necessario farlo spegnere a mano. Per residui da rimuovere riconnettere solo lo stesso Watch
con `Connect-O1` e ripetere `Remove-WatchTestPackages`. Far dimenticare l’abbinamento del PC
e ripristinare le altre opzioni di debug iniziali. Consegnare il verbale senza codici di abbinamento.
