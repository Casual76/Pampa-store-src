# O1 · Prova dell’installatore sul Galaxy Watch 7

La domanda è se Alessio riesce ad approvare sul polso una **nuova app distinta** installata
da Pampa Store e se la seconda versione arriva senza un altro consenso. Tenere separati
l’autorizzazione dell’origine, il dialogo di sistema e la proprietà degli aggiornamenti.
Una prova superata vale per la build dell’orologio annotata nel verbale.

## Preparare la prova

- Concordare la finestra con Alessio. L’S25 può restare collegato al Watch come al solito.
  Sul telefono nessuna modifica, installazione o autorizzazione. Usare il PC per ADB.
- Servono PowerShell 7, Android SDK Platform-Tools recenti (`adb` nel PATH), `apksigner`
  dei Build Tools, spazio per gli esiti, orologio carico e sbloccato e una rete Wi-Fi
  fidata che consenta il traffico fra PC e Watch. Nessuna registrazione dello schermo.
- Usare i tre APK debug **dello stesso lotto**. Verificare dimensioni, SHA-256 e impronta
  SHA-256 del certificato contro la consegna. Tutti e tre devono avere lo stesso firmatario.
  Adattare solo i percorsi locali se si sono ricevuti gli artefatti separatamente.

```powershell
$store = 'wear/build/outputs/apk/debug/wear-debug.apk'
$v1 = 'wear-probe/build/outputs/apk/v1/debug/wear-probe-v1-debug.apk'
$v2 = 'wear-probe/build/outputs/apk/v2/debug/wear-probe-v2-debug.apk'
foreach ($apk in @($store, $v1, $v2)) {
    Get-Item $apk | Select-Object Name,Length
    Get-FileHash -Algorithm SHA256 $apk
    apksigner verify --print-certs $apk
    if ($LASTEXITCODE) { throw 'Firma non valida' }
}
adb version
adb devices -l
```

Annotare le impostazioni iniziali di debug del Watch. Alessio apre **Impostazioni →
Info sull’orologio → Informazioni software** e legge la versione **Wear OS** e One UI Watch.
Se necessario attiva le opzioni sviluppatore con tocchi ripetuti su «Versione software».
Nelle opzioni sviluppatore attiva debug ADB e debug senza fili, consente la rete corrente e
apre «Accoppia dispositivo con codice» (le diciture possono variare).

Leggere dal Watch **IP e porta di abbinamento**. Solo Alessio vede il codice a sei cifre.
Richiederlo con `request_secret` e consegna `file` sul PC. Mai in chat, in una riga di comando,
nella cronologia, in uno screenshot o nel verbale. Passare ad ADB solo lo standard input, senza
stampare il contenuto. Disattivare eventuali trascrizioni. Qui `$file` è il percorso temporaneo
restituito dallo strumento. Se il codice scade, riaprire la pagina e ripetere con la nuova porta.

```powershell
$pair = Read-Host 'IP:porta di abbinamento del Watch'
Get-Content -LiteralPath $file -TotalCount 1 | adb pair $pair
```

Dopo l’abbinamento, tornare alla schermata principale del debug senza fili e leggere **IP e
porta di connessione**. La porta è in genere diversa. Se serve, `adb mdns services` distingue
`_adb-tls-pairing` da `_adb-tls-connect`. Associare gli indirizzi solo a ciò che legge Alessio.

```powershell
$watch = Read-Host 'IP:porta di connessione del Watch'
adb connect $watch
adb devices -l
function Invoke-WatchAdb {
    if (-not $watch) { throw 'Destinazione mancante' }
    adb -s $watch @args
    if ($LASTEXITCODE) { throw "ADB Watch ha restituito $LASTEXITCODE" }
}
function Test-WatchIdentity {
    Invoke-WatchAdb shell getprop ro.product.model
    Invoke-WatchAdb shell getprop ro.build.version.release
    Invoke-WatchAdb shell getprop ro.build.fingerprint
    Invoke-WatchAdb shell settings get global boot_count
    $sdk = Invoke-WatchAdb shell getprop ro.build.version.sdk
    "SDK $sdk"
    if ([int]$sdk -lt 33) { throw 'SDK troppo basso' }
    $features = Invoke-WatchAdb shell pm list features
    if (-not ($features -match '^feature:android\.hardware\.type\.watch(=|$)')) { throw 'Non è un Watch' }
}
Test-WatchIdentity
$pkg = 'com.pampa.store.debug'
$probe = 'com.pampa.store.wearprobe'
$dir = "/sdcard/Android/data/$pkg/files/prova"
$present = Invoke-WatchAdb shell pm list packages com.pampa.store
if ("package:$pkg" -in $present -or "package:$probe" -in $present) { throw 'Pacchetto già presente' }
```

Confrontare modello e build con le informazioni del Watch. Annotare anche Wear OS letto
dalle impostazioni, versione Android e `ro.build.version.sdk`. Fermarsi se c’è ambiguità
sul dispositivo o se uno dei due pacchetti di prova esiste già. Non sovrascrivere dati
preesistenti. Dopo ogni riconnessione verificare di nuovo l’identità prima di scrivere.

## Installare lo Store e preparare gli APK

```powershell
function Open-WatchStore {
    Invoke-WatchAdb shell am start -W -n "$pkg/com.pampa.store.wear.MainActivity"
}
Invoke-WatchAdb install $store
Invoke-WatchAdb shell appops set com.pampa.store.debug REQUEST_INSTALL_PACKAGES allow
Invoke-WatchAdb shell appops get com.pampa.store.debug REQUEST_INSTALL_PACKAGES
Open-WatchStore
```

Attendere «Prova installatore» e la prima lettura. L’apertura crea la cartella. Solo lo Store si installa via
ADB. **Mai** `adb install` per v1 o v2, né `-i` o `-g`.

```powershell
Invoke-WatchAdb push $v1 "$dir/v1.apk"
Invoke-WatchAdb push $v2 "$dir/v2.apk"
$out = New-Item -ItemType Directory -Path ("O1-" + (Get-Date -Format yyyyMMdd-HHmmss))
function Save-WatchCase([string]$name) {
    Invoke-WatchAdb pull "$dir/esito.json" "$out/$name.json"
    $events = (Get-Content -Raw "$out/$name.json" | ConvertFrom-Json).events
    $events | Select-Object -Last 5 | Format-List
    Invoke-WatchAdb logcat -d -v threadtime -s PampaStoreWearO1:I | Set-Content "$out/$name.log"
    Invoke-WatchAdb shell dumpsys package $probe | Set-Content "$out/$name-package.txt"
    Select-String -Path "$out/$name-package.txt" -Pattern 'versionCode=|initiatingPackageName|installingPackageName|installerPackageName|updateOwnerPackageName|packageSource'
}
```

Toccare «Rileggi» nello Store. Verificare i due file e `canRequestPackageInstalls=true` nel
JSON con `Save-WatchCase preparazione`. Se AppOps è negato o la lettura dello Store rimane
falsa, documentare i due valori e fermare i casi dipendenti. Nessuna scorciatoia con ADB.

Il file contiene l'elenco cronologico `events` di tutta la prova, anche dopo un riavvio.
In ogni salvataggio filtrare per `sessionId`. In particolare, per il caso v2 controllare
tutti gli eventi di quella sessione. L'ultimo successo da solo può nascondere una conferma.
I campi di provenienza sono significativi quando è stata letta una versione installata
(`installedVersion` valorizzato). Se c'è `sourceError`, annotare il problema di lettura.

## Casi in ordine

Annotare per ogni caso ora, file, versione prima e dopo, `sessionId`, eventuale
`STATUS_PENDING_USER_ACTION` (−1), testo e usabilità del dialogo di sistema, gesto di
Alessio, codice e messaggio finali, tre campi di provenienza e verdetto. Annotare anche
un dialogo illeggibile, assente, disabilitato o che si chiude subito. Attendere l’esito prima
di proseguire. Se resta sospeso, salvare il caso e annotare lo stallo senza dichiarare successo.

1. **Rifiuto a pacchetto assente.** Su `v1.apk` toccare «Installa», attendere la fase
   `CONFIRM`, toccare «Conferma» nello Store e chiedere ad Alessio di rifiutare nel dialogo
   Android. Attesi nessuna v1 installata, fine della sessione e possibilità di riprovare.
   `Save-WatchCase rifiuto`. `STATUS_FAILURE_ABORTED` (3) da solo non prova un rifiuto umano.
   Se l’app risulta installata nonostante il rifiuto, fermarsi e documentarlo.
2. **Prima installazione approvata.** Rileggere e installare v1. Il ricevitore deve offrire
   «Conferma» senza aprire da solo il dialogo. Solo al tocco si deve vedere la conferma di
   Android per «Prova Pampa». Alessio accetta. Attesi `STATUS_SUCCESS` (0), `INSTALLED`,
   versione 1. Aprire «Prova Pampa» e leggere v1. `Save-WatchCase prima`. Verificare la
   provenienza come sotto **prima** dell’aggiornamento. Se manca la v1 interrompere il caso 3.
3. **Aggiornamento v1 → v2.** Con v1 ancora presente, riaprire lo Store e toccare
   «Aggiorna» su `v2.apk`. Attesi versione 2, esito positivo e nessun −1 o consenso di
   sistema per questa sessione. Se appare «Conferma», fare subito `Save-WatchCase v2-consenso`,
   segnare **fallito il requisito senza consenso**, poi completare col tocco se possibile.
   Aprire la prova per leggere v2. `Save-WatchCase aggiornamento`. Rileggere la provenienza.
4. **Conferma dopo un vero riavvio.** Dopo aver salvato gli esiti precedenti, rimuovere
   soltanto la prova installata in questa finestra con `Invoke-WatchAdb uninstall $probe`.
   Riaprire lo Store, «Rileggi», «Installa» su v1. Fermarsi a `CONFIRM`, **prima** di
   toccare «Conferma». `Save-WatchCase prima-riavvio`. Annotare ID e contatore di avvio.
   Alessio riavvia l’orologio dal menu di alimentazione, lo sblocca e riapre lo Store.
   Se necessario riattiva il debug senza fili e legge la porta aggiornata. Aggiornare
   `$watch`, ripetere `adb connect $watch`, `Test-WatchIdentity`, controllo AppOps e
   `Save-WatchCase dopo-riavvio`. Il contatore deve essere cambiato. Non reinstallare lo Store.
   - Se «Conferma» apre il dialogo per **lo stesso ID**, accettare e verificare v1.
   - Se è rimasta una sessione sigillata senza il `PendingIntent`, la fase è `RESUMABLE`.
     Toccare «Riprendi» per richiedere un [nuovo commit dopo il riavvio](https://developer.android.com/reference/android/content/pm/PackageInstaller.Session#commit(android.content.IntentSender)).
     Annotare se torna «Conferma» per **lo stesso ID**, se si apre e se il consenso funziona.
     Salvare anche `Save-WatchCase ripresa`. Segnalare un eventuale stallo o errore.
   - Se il sistema ha perso la sessione, attendersi `INTERRUPTED`
     e un nuovo «Installa». Registrare **conferma non recuperata** e, solo dopo aver salvato
     questa evidenza, provare un nuovo gesto. Segnare a parte il nuovo ID e l’esito.
   - Se v1 c’è già, confrontare versione, esito di riconciliazione e provenienza. Documentare
     esplicitamente qualsiasi installazione senza il consenso previsto.
   - `Save-WatchCase fine-riavvio`. Non confondere un nuovo tentativo con una conferma ritrovata.

**Controllo di provenienza per ogni successo.** Confrontare il JSON con il dump completo di
`adb -s $watch shell dumpsys package com.pampa.store.wearprobe` salvato da `Save-WatchCase`.
Cercare `initiatingPackageName`, `installerPackageName` (o `installingPackageName`) e, da
API 34, `updateOwnerPackageName`. Attesi i primi due uguali a `com.pampa.store.debug`.
La proprietà è richiesta solo alla prima installazione su API 34+ e va misurata separatamente.
Distinguere valore nullo, campo omesso dal dump e API non disponibile. Annotare eventuali
divergenze con `InstallSourceInfo` dello Store. La provenienza «Store» da sola non prova la proprietà.

## Pulizia anche in caso di esito negativo

Salvare gli ultimi esiti **prima** di disinstallare lo Store, che perde anche la cartella
esterna. Eseguire i comandi di disinstallazione solo per i pacchetti creati da questa prova
e ancora presenti. Accertarsi che il Watch sia la destinazione verificata.

```powershell
Invoke-WatchAdb shell pm list packages com.pampa.store
Invoke-WatchAdb uninstall com.pampa.store.wearprobe
Invoke-WatchAdb uninstall com.pampa.store.debug
Invoke-WatchAdb shell pm list packages com.pampa.store
adb -s $watch shell settings put global adb_wifi_enabled 0
```

Lo spegnimento del debug senza fili è **l’ultimo comando**. Può troncare ADB prima della
risposta. Registrare cosa restituisce il PC e far controllare ad Alessio dal polso se il
debug senza fili è spento. Se resta acceso, farlo spegnere a mano e annotare il limite.
Far dimenticare l’abbinamento del PC sul Watch e ripristinare le altre opzioni di debug
attivate per la prova. Consegnare il verbale e gli esiti senza codici di abbinamento.
