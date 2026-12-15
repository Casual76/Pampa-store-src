# Pampa Store Publisher

Il publisher prepara le release Android di Pampa Store da riga di comando o tramite MCP.
**Con l'APK dell'orologio (`--wear-apk` / `wearApk`) la modalità predefinita è la simulazione**:
per scrivere serve `--publish` o `"publish": true`. **Le release del solo telefono si comportano come
prima**: senza flag pubblicano, e `--dry-run` / `dryRun: true` simula.
Il comando legge i dati correnti da GitHub e stampa un piano JSON senza creare release,
caricare asset o modificare i manifest.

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

### Controlli obbligatori

- `apksigner verify --print-certs` verifica le firme. Per la coppia di APK, pacchetto,
  insieme dei firmatari e repository di distribuzione devono corrispondere a
  [WatchTrust.published](../../wear-protocol/src/main/kotlin/com/pampa/store/wear/protocol/WatchTrust.kt).
  Un test confronta le costanti Python con quelle Kotlin. Il manifest non può autorizzare
  altre chiavi o varianti di prova.
- `aapt2 dump badging` e `aapt2 dump xmltree` leggono il manifest compilato.
  Sul telefono sono vietate la feature `android.hardware.type.watch` e le chiavi
  `com.pampa.store.WEAR_APK` e `com.google.android.wearable.standalone`, anche se facoltative
  o impostate a `false`.
- L'APK per orologio deve essere unico, senza split, da 1 byte a 100 MiB inclusi, con la
  feature watch, `com.pampa.store.WEAR_APK=true` direttamente in `application`, `minSdk` ≥ 33,
  `targetSdk` ≥ 35 e `versionCode` positivo. I permessi di installazione e di proprietà degli
  aggiornamenti sono riservati allo Store.
- Le librerie in `lib/` possono usare `armeabi-v7a`, `arm64-v8a`, `x86` e `x86_64`.
  Se presenti, devono includere almeno una ABI a 64 bit. Il publisher verifica l'allineamento
  a 16 KB dei segmenti ELF e dell'APK con `zipalign`. In assenza di librerie scrive `abis: []`.
- Il publisher calcola dimensione e SHA-256 di ciascun APK, li ricontrolla prima dell'invio
  e si ferma se la release esiste già. Entrambi gli asset usano la stessa nuova release.
  Nessun asset viene eliminato o sostituito.

### Requisiti e pubblicazione

Servono Python 3.10+, Git, Java e gli Android SDK Build Tools. Usa `--build-tools` o
`buildTools` per indicare la cartella che contiene `aapt2`, `apksigner` e `zipalign`,
per esempio `/opt/android-sdk/build-tools/37.0.0`. La scelta automatica usa l'ultima
versione stabile in `build-tools` sotto `ANDROID_HOME`, `ANDROID_SDK_ROOT` o, in loro
assenza, `/opt/android-sdk`.

Anche la simulazione richiede accesso in lettura a GitHub per manifest, rami e release.
Per repository privati e per la pubblicazione, configura una delle variabili d'ambiente
`PAMPA_GH_TOKEN`, `GITHUB_TOKEN` o `GH_TOKEN`. Il publisher richiede un albero di lavoro
pulito e un commit HEAD già incluso nel ramo remoto prima di scrivere.

Solo dopo la verifica del piano e il via libera alla pubblicazione, sostituisci
`--dry-run` con **`--publish`**. In MCP rimuovi `dryRun` e imposta **`"publish": true`**.
Con `wearApk` il solo `dryRun: false` viene rifiutato. Se il caricamento si interrompe, verifica lo stato
della release prima di procedere. Un nuovo tentativo con lo stesso tag viene bloccato.

## Altri flussi e configurazione

- Per pubblicare il solo telefono ometti `--wear-apk`. La sezione Wear esistente rimane
  invariata. Senza `--apk-path` la CLI può compilare il modulo Android o cercare un APK
  già compilato con `--skip-build`. I vecchi asset EXE e MSI restano solo negli archivi.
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

I test simulano gli strumenti Android e le letture da GitHub. Non richiedono credenziali,
build Gradle o pubblicazioni. `validate_schema.py` controlla gli schemi degli strumenti MCP.
La validazione delle sezioni Wear dei manifest è condivisa fra il publisher e `store_tools.py`.
