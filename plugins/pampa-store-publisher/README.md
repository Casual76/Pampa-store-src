# Pampa Store Publisher

Il comando `publish` e lo strumento MCP `publish_pampa_store_android_release` scelgono la
modalità in base alla presenza dell'APK per orologio.

| APK forniti | Senza flag | Per simulare | Per pubblicare |
|---|---|---|---|
| Solo telefono | **Pubblica** | `--dry-run` o `"dryRun": true` | Ometti i flag di modalità |
| Telefono e orologio | **Simula** | Ometti i flag di modalità | `--publish` o `"publish": true` |

**Un percorso `--wear-apk` o `wearApk` vuoto, anche di soli spazi, equivale a ometterlo.**
Si applica la riga del solo telefono. Per controllare una configurazione usa sempre la
simulazione esplicita. In simulazione il publisher legge GitHub e stampa il piano JSON
senza creare release, caricare asset o modificare i manifest.

La CLI accetta un solo flag di modalità. In MCP i due flag devono essere coerenti
(`"dryRun": true` e `"publish": false`, o viceversa). I client precedenti possono continuare
a inviare numeri o stringhe come `1`, `"true"`, `0` e `"false"`. Con `wearApk` il solo
`"dryRun": false` viene rifiutato. Un nome errato come `wearAPK` blocca la chiamata.

## Solo telefono

Per un APK già compilato bastano Python 3.10+ e Git. Come prima, il publisher controlla
l'integrità ZIP e la presenza di `META-INF/MANIFEST.MF` e di un certificato RSA, EC o DSA,
poi calcola dimensione e SHA-256. Questo controllo richiede i file della firma v1 e
non ne verifica la validità crittografica. Non servono Java, Build Tools o variabili SDK.
Senza `--apk-path` la CLI può compilare il modulo Android, con i requisiti del progetto,
oppure cercare un APK già compilato con `--skip-build`. Anche senza credenziali la
simulazione tenta la lettura dei manifest pubblici. La nota storica del JSON sulla
mancata lettura è conservata per compatibilità.

Il publisher conserva `app.wear` e, per lo Store, `storeReleases.wear`. Se la sezione è
presente, rifiuta modifiche a `repoOwner` o `repoName` del repository di distribuzione,
anche se richieste tramite variabili d'ambiente. I vecchi asset restano così raggiungibili.

## Telefono e orologio nella stessa release

Parti dai due APK release già firmati e dal repository sorgente dell'app. Il suo
`manifest.json` deve contenere almeno l'identità dell'app e il repository di distribuzione.
Dalla radice di Pampa Store puoi simulare una stabile con questo comando, sostituendo i percorsi
con quelli dell'app da pubblicare.

```sh
python3 plugins/pampa-store-publisher/mcp/publisher.py publish \
  --repo-root /percorso/Fluidify \
  --channel stable \
  --apk-path /percorso/Fluidify/app/build/outputs/apk/release/app-release.apk \
  --wear-apk /percorso/Fluidify/wear/build/outputs/apk/release/wear-release.apk \
  --changelog "Novità per telefono e orologio" \
  --dry-run
```

Per una beta usa `--channel beta`. Con `--wear-apk` il percorso del telefono è obbligatorio
e il publisher non avvia Gradle. I due APK possono avere codici e nomi di versione diversi.
Il `versionName` del telefono determina il tag della release. Quello dell'orologio determina
il campo `version` e il nome `<app.id>-wear-<version>.apk`. Data, note e `releaseTag` sono comuni.

Gli stessi parametri si possono passare allo strumento MCP `publish_pampa_store_android_release`.

```json
{
  "repoRoot": "/percorso/Fluidify",
  "channel": "stable",
  "apkPath": "/percorso/Fluidify/app/build/outputs/apk/release/app-release.apk",
  "wearApk": "/percorso/Fluidify/wear/build/outputs/apk/release/wear-release.apk",
  "changelog": "Novità per telefono e orologio",
  "dryRun": true
}
```

Nel JSON di risposta controlla `mode`, `sourcePreflight`, `checks`, `apk`, `wearApk` e le anteprime.

- Per le app, `appManifestPreview.app.wear` mostra la sezione che verrà scritta nel
  `manifest.json` sorgente. L'indice conserva la stessa voce dell'app telefono.
- Per Pampa Store, `storeManifestPreview.storeReleases.wear` mostra la sezione destinata
  all'indice di `Casual76/Pampa-store`.
- Il publisher aggiorna solo il canale Wear scelto e conserva l'offerta precedente in
  `history`. La stabile deve superare la stabile precedente. La beta deve superare il
  maggiore dei due codici offerti. Ogni codice deve avere lo stesso SHA-256 ovunque,
  storico compreso. `--force` può saltare solo il confronto delle versioni del telefono.

Il publisher genera la sezione dai byte firmati secondo il [contratto orologio](../../docs/orologio/contratto.md).
Non compilare `wear` a mano e non creare un manifest separato per l'orologio.

### Impronta attesa e secondo lancio

`--expected-sha256` (`expectedSha256` nell'MCP) ricalcola lo SHA-256 dell'APK del telefono e si ferma, prima di ogni scrittura, se è un altro file.

Se una pubblicazione del solo telefono si interrompe, basta rilanciare **lo stesso comando con lo stesso APK**: il publisher riconosce release,
APK, manifest e indice già a posto e completa il resto. Si ferma se la release punta a un altro commit o contiene un altro file. Con l'orologio
restano le istruzioni di recupero scritte nell'errore.

### Un'uscita con lo Store per primo

Nell'indice, un `ref` che è un commit di 40 cifre invece del ramo ferma quell'app, ma solo per gli Store prima della 2.0.0. Dalla 2.0.0 lo
Store legge sempre il ramo del repository. Chi ha uno Store vecchio vede quindi un solo aggiornamento, quello dello Store, e dopo averlo
fatto trova le app. Il publisher non scongela una voce quando pubblica l'app: per riaprirla a tutti si rimette il ramo in `ref`.

### Controlli obbligatori

- `apksigner verify --print-certs` verifica le firme. Per la coppia di APK, pacchetto,
  insieme dei firmatari e repository di distribuzione devono corrispondere a
  [WatchTrust.published](../../wear-protocol/src/main/kotlin/com/pampa/store/wear/protocol/WatchTrust.kt).
  Un test confronta le costanti Python con quelle Kotlin. Il manifest non può autorizzare
  altre chiavi o varianti di prova. Dopo una rotazione v3.1 conta il certificato **attuale**,
  cioè quello dell'intervallo con `maxSdkVersion` più alto, anche se compare per secondo.
  L'impronta precedente e il timbro di origine non autorizzano la release. Più firmatari
  simultanei non corrispondono al singolo certificato previsto da `WatchTrust`.
- `aapt2 dump badging`, `xmlstrings` e `xmltree` leggono il manifest compilato. Il publisher
  rifiuta valori su più righe per evitare che diventino dichiarazioni XML spurie.
  Sul telefono sono vietate la feature `android.hardware.type.watch` e le chiavi
  `com.pampa.store.WEAR_APK` e `com.google.android.wearable.standalone`, anche se facoltative
  o impostate a `false`.
- L'APK per orologio deve essere unico, senza split, da 1 byte a 100 MiB inclusi, con la
  feature watch obbligatoria (`required` omesso o `true`), `com.pampa.store.WEAR_APK=true`
  direttamente in `application`, `minSdk` ≥ 33,
  `targetSdk` ≥ 35 e `versionCode` positivo. I permessi di installazione e di proprietà degli
  aggiornamenti sono riservati allo Store, incluso `UPDATE_PACKAGES_WITHOUT_USER_ACTION`.
- Per le altre app, il publisher cerca nei file DEX riferimenti a `PackageInstaller`, ai metodi
  di gestione della proprietà degli aggiornamenti, a libadb e ai componenti di consegna
  noti di Fluidify e ClasseViva. Il controllo è indicativo. Può intercettare riferimenti
  inutilizzati e non individua tutte le implementazioni possibili, in particolare quelle
  offuscate. La verifica del sorgente di worker e ricevitori resta a cura di chi pubblica.
- Il publisher legge i manifest delle altre app ai riferimenti indicati nell'indice
  e rifiuta il pacchetto se compare già in un'altra voce, anche del solo telefono.
- Le librerie in `lib/` possono usare `armeabi-v7a`, `arm64-v8a`, `x86` e `x86_64`.
  Se presenti, devono includere almeno una ABI a 64 bit. Il publisher verifica l'allineamento
  a 16 KB dei segmenti ELF e dell'APK con `zipalign`. In assenza di librerie scrive `abis: []`.
- Il publisher calcola dimensione e SHA-256 di ciascun APK, li ricontrolla prima dell'invio
  e si ferma se la release esiste già. Entrambi gli asset usano la stessa nuova release.
  Nessun asset viene eliminato o sostituito.

### Requisiti e pubblicazione

Per la coppia di APK servono anche Java e gli Android SDK Build Tools. Per impostazione
predefinita il publisher cerca l'ultima versione stabile in `build-tools` sotto `ANDROID_HOME`
o `ANDROID_SDK_ROOT`. In assenza di entrambi usa `%LOCALAPPDATA%\Android\Sdk` su Windows
e `/opt/android-sdk` su Linux.

Usa `--build-tools` o `buildTools` per indicare una versione installata, per esempio
`/opt/android-sdk/build-tools/37.0.0`. MCP accetta solo cartelle dell'SDK configurato
sul server. Il publisher controlla la revisione in `source.properties` e i file di
`aapt2`, `apksigner` e `zipalign`. Su Windows esegue `java.exe -jar lib\apksigner.jar`
direttamente, con Java da `JAVA_HOME` o dal `PATH`.

Anche la simulazione richiede accesso in lettura a GitHub per manifest, rami e release.
Per repository privati e per la pubblicazione, configura una delle variabili d'ambiente
`PAMPA_GH_TOKEN`, `GITHUB_TOKEN` o `GH_TOKEN`. Il publisher richiede un albero di lavoro
pulito e un commit HEAD già incluso nel ramo remoto prima di scrivere.

Solo dopo la verifica del piano e il via libera alla pubblicazione, sostituisci
`--dry-run` con **`--publish`**. In MCP rimuovi `dryRun` e imposta **`"publish": true`**.

### Recuperare una release interrotta

Se la release è stata creata e un upload o una scrittura fallisce, l'errore indica la fase,
il tag e il repository. Un nuovo tentativo con un tag già pubblicato viene bloccato.

1. Controlla la release con il comando `gh release view` indicato nel piano o nell'errore.
2. Confronta gli asset presenti con nomi, dimensioni e SHA-256 del piano. Se ne manca
   uno, completa la release solo con il file originale. Se un hash differisce, fermati.
3. Rileggi il manifest dell'app e l'indice. Dopo la verifica di entrambi gli APK, applica
   solo le modifiche mancanti, conservando eventuali aggiornamenti concorrenti.

## Altri flussi e configurazione

- Il comando `probe` ispeziona il progetto. Il server MCP espone anche
  `get_pampa_store_context`, `get_pampa_store_catalog`, `list_pampa_store_apps` e
  `get_pampa_store_app`. Nel plugin locale `repoRoot` punta per impostazione predefinita
  alla radice del progetto. Per altre app specificalo esplicitamente.
- L'indice punta al manifest sorgente. `repository` nel manifest identifica il repository
  degli APK. `--release-owner` e `--release-repo` (MCP `releaseOwner` e `releaseRepo`)
  permettono di distinguerlo dai sorgenti, nel rispetto di `WatchTrust` per Wear.
  La release documenta repository e SHA del sorgente. Il tag punta a quel commit o al ramo
  predefinito del repository di distribuzione se separato.
- Claude Code può usare [la configurazione del progetto](../../.mcp.json).
  Per Claude Desktop è disponibile [un esempio locale](claude-desktop-config.example.json).
  Su Windows il server si avvia con `run-pampa-store-publisher.cmd`.

## Test dalla radice del repository

```sh
python3 -m unittest discover -s plugins/pampa-store-publisher/tests -v
python3 validate_schema.py
```

Tutte le chiamate GitHub sono simulate. I test non richiedono credenziali, Gradle
o pubblicazioni. Se trova Java, `keytool`, un `android.jar` e i Build Tools sotto
`/opt/android-sdk`, il test di integrazione costruisce e firma un APK temporaneo e lo
verifica con le versioni installate. Per aggiungere gli APK originali della revisione O7
imposta `PAMPA_TEST_APKS` sulla cartella che li contiene. Le prove dei formati di
`apksigner` 35, 36 e 37 funzionano anche senza SDK o file esterni.

`validate_schema.py` controlla gli schemi degli strumenti MCP.
La validazione delle sezioni Wear dei manifest è condivisa fra il publisher e `store_tools.py`.
