# Contratto orologio v1 · Pampa Store ↔ app Pampa per Wear OS

_2026-12-15. Mandato al thread dell'engine, che lo ha girato a ClasseViva Expressive, Fluidify, FluidWeather e
PampAI. Confermato il 2026-12-16 dalla prova di fattibilità O1 sul Galaxy Watch 7 ([piano.md](piano.md))._

## 1. Il link diretto «Installa/Aggiorna sull'orologio»

```kotlin
val store = if (BuildConfig.DEBUG) "com.pampa.store.debug" else "com.pampa.store"
val open = Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://watch/${BuildConfig.APPLICATION_ID}"))
    .setPackage(store)
try {
    context.startActivity(open)
} catch (_: ActivityNotFoundException) {
    context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Casual76/Pampa-store/releases/latest")),
    )
}
```

- Il pacchetto dell'app va nel link così com'è, suffisso di prova compreso. Le build release aprono
  `com.pampa.store`; **tutte** le build di prova aprono `com.pampa.store.debug`.
- Lo Store di prova riconosce un elenco chiuso di suffissi di prova, scritto nel suo codice e non nel catalogo:
  **`.debug`, `.dev`, `.e4`**. Un suffisso nuovo si chiede allo Store.
- Il link `pampastore://watch/dev.pampa.fluidify.e4` apre la scheda di `dev.pampa.fluidify`. La ricerca
  usa il nome senza suffisso. Per verificare la firma e scegliere l'APK vale sempre il nome completo.
- Lo Store di prova **mostra** le voci pubblicate delle app e dello Store senza suffisso. Verifica le
  impronte pubblicate. Una voce autentica è solo consultabile (`VARIANT`), una firma errata dà `SIGNERS`.
- Sul polso lo Store di prova **installa o aggiorna solo** APK da una fonte locale di prova, con suffisso
  ammesso e certificato di prova già autorizzato nel codice per quel pacchetto completo. Non deve mai
  diventare installer o proprietario degli aggiornamenti di un pacchetto release. Lo stesso vale per
  l'aggiornamento dello Store. Nella release QA minificata con ID di prova l'unica eccezione alla
  sola consultazione è la prima installazione ADB di `:wear` con nome esatto `com.pampa.store.debug`,
  firma debug del PC e catalogo locale di prova. Restano esclusi tutti i pacchetti release e le altre app.
- Le build dello Store per i dispositivi si compilano sul PC, con la sua chiave debug. `dev.pampa.fluidweather.dev` e
  `dev.antigravity.classevivaexpressive.dev` sono riservati alle due app di prova di `:wear-probe`.
- Lo Store release accetta solo nomi e firme pubblicati. Nessun manifest può autorizzare una chiave nuova.
  Ogni app comunica allo Store l'impronta SHA-256 del certificato delle proprie build di prova.
- La pagina di download apre l'ultima release stabile dello Store. Le beta restano escluse.
- Uno Store vecchio, che non conosce il link, apre la Home.

### Dati di prova locali sul telefono

La build debug contiene `app/src/debug/assets/watch-catalog.json`, un array di sezioni `wear` (§3)
con i nomi completi di prova. Una voce senza canali è in attesa di un APK. Le impronte assenti
restano disabilitate finché l'app non le conferma. Un file omonimo in `getExternalFilesDir(null)`
sostituisce **tutto** l'array. Se il file è illeggibile o il pacchetto è duplicato, non si offre l'APK.
Per provare una build si inseriscono nel manifest i dati dell'APK firmato e si copiano entrambi i file
sul telefono. Il nome del file deve coincidere con `apkAsset`.

```sh
dir=/sdcard/Android/data/com.pampa.store.debug/files
adb push fluidify-wear.apk "$dir/fluidify-wear.apk"
adb push watch-catalog.json "$dir/watch-catalog.json"
```

Sull'orologio lo Store di prova fa lo stesso quando scarica senza telefono. Legge `watch-catalog.json` e gli APK dalla
**propria** cartella `/sdcard/Android/data/com.pampa.store.debug/files`, con lo stesso formato. Senza quel file dice che il
catalogo non risponde. Non c'è una copia inclusa nell'APK.

La release QA del telefono (`-Ppampa.qaReleaseAsDebugId=true`) legge solo la copia esterna per
la prima installazione dello Store. Richiede Android 12 o successivo sul telefono, come in debug
e in produzione. Per ripristinare il manifest incluso in debug basta togliere la copia esterna. Il file locale non autorizza
download da URL né sostituisce le verifiche sui byte a destinazione.

## 2. L'APK per orologio

**Deve:**
- avere lo stesso `applicationId` e la stessa chiave di firma dell'app del telefono (le varianti `.debug` fra loro);
- essere un APK unico, senza split, da **1 byte a 100 MiB inclusi** (104.857.600 byte dopo la firma).
  Il limite vale per manifest, offerta e trasferimento. Le librerie native, se ci sono, devono essere
  disponibili anche a 64 bit e allineate a 16 KB.
- dichiarare `<uses-feature android:name="android.hardware.type.watch"/>`;
- avere `<meta-data android:name="com.pampa.store.WEAR_APK" android:value="true"/>` dentro `<application>`;
- avere `targetSdk` ≥ 35 (serve per gli aggiornamenti senza conferma) e `minSdk` ≥ 33;
- avere un `versionCode` sempre più alto della build per orologio precedente.

Lo schema del `versionCode` è libero. Va bene lo stesso numero del telefono (Fluidify) e va bene «telefono + 50»
(ClasseViva, FluidWeather). Lo Store confronta i numeri delle build per orologio solo fra loro. Distingue un APK per
orologio da uno per telefono con la feature e il meta-data, non col numero.

Per precauzione il telefono rifiuta l'APK appena trova **uno solo** dei segni riservati al polso,
anche la feature watch con `required="false"` o una chiave `com.pampa.store.WEAR_APK` o
`com.google.android.wearable.standalone` con valore `false`. Le app Pampa devono quindi distribuire
due APK distinti. Un APK universale con uno di questi segni viene bloccato.

**Non deve:**
- contenere codice di consegna o di aggiornamento da sé: worker, ricevitori, ADB, `PackageInstaller`;
- dichiarare `REQUEST_INSTALL_PACKAGES`. Se arriva da `engine-update`, va tolto:
  `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" tools:node="remove"/>`;
- chiedere o rinunciare alla proprietà degli aggiornamenti.

La capability Data Layer `pampa_store_wear` è riservata allo Store.

## 3. Il manifest: `app.wear` nel `manifest.json` dell'app del telefono

È la stessa voce del catalogo (stesso `app.id`), non una voce a sé. `manifest-wear.json` non serve più. **La sezione
la scrive il publisher leggendo l'APK firmato.** Le versioni vecchie dello Store la ignorano
(`ignoreUnknownKeys`).

```json
"wear": {
  "packageName": "<uguale ad app.packageName>",
  "signers": ["<SHA-256 del certificato di firma, 64 cifre esadecimali>"],
  "stable": {
    "version": "8.0.1",
    "versionCode": 2026121051,
    "minSdk": 33,
    "targetSdk": 36,
    "abis": [],
    "releaseTag": "stable-v8.0.1",
    "apkAsset": "<app>-wear-8.0.1.apk",
    "sizeBytes": 9512345,
    "sha256": "<64 cifre esadecimali dell'APK firmato>",
    "changelog": "…",
    "releaseDate": "2026-12-10"
  },
  "beta": { "…": "stessi campi" },
  "history": []
}
```

- **Dove sta l'APK:** come asset della **stessa release GitHub** dell'app del telefono, scaricato da
  `https://github.com/{repoOwner}/{repoName}/releases/download/{releaseTag}/{apkAsset}`.
- **Le versioni:** «più nuovo» è il `versionCode` più alto. Il canale stabile legge solo `stable`. La beta prende il
  `versionCode` più alto fra `beta` e `stable`. Lo stesso `versionCode` con SHA-256 diversi è un errore.
- **`abis`** vuoto indica che non ci sono librerie native. Altrimenti si ammettono solo `armeabi-v7a`,
  `arm64-v8a`, `x86` e `x86_64`, con almeno una tra `arm64-v8a` e `x86_64`. Gli SDK sono livelli API Android.
- Ogni pacchetto può comparire una volta sola. Il repository di distribuzione deve corrispondere a quello
  registrato in `WatchTrust.published`. Gli APK si scaricano solo in HTTPS, sulla porta standard e senza
  credenziali, da `github.com`, `release-assets.githubusercontent.com` e `objects.githubusercontent.com`.
  L'elenco vale anche dopo ogni redirect e sta in `ApkOrigins` (`:wear-protocol`). Per le icone del catalogo sul polso si ammettono `github.com` e `raw.githubusercontent.com`
  su HTTPS, senza credenziali e sulla porta standard.
- Gli identificatori di installazione e operazione sono UUID v4 minuscoli. Le estensioni richiedono
  una capacità comune ai due Store. Per i limiti dei messaggi e la compatibilità v1 vale il
  [protocollo](protocollo.md).
- **La fiducia:** i certificati ammessi per ogni pacchetto sono scritti anche nello Store (`WatchTrust`). Se
  `signers` non coincide, la release viene rifiutata. Per questo un'app per orologio in più richiede una release
  dello Store.
- **Lo Store per orologio:** la sua voce sta in `storeReleases.wear` dell'indice `Casual76/Pampa-store`, con gli
  stessi campi.

## 4. Il passaggio

Un'app toglie la sua consegna solo dopo che lo Store ha superato la prova della migrazione sul Galaxy Watch 7. Poi si
fa una release di passaggio coordinata. Fino ad allora:
- Fluidify tiene la sua consegna;
- ClasseViva tiene fermi i suoi moduli;
- FluidWeather e PampAI non pubblicano build per orologio.

Lo Store prende in carico le app già installate al primo aggiornamento, con una conferma sul polso e i dati intatti.
Non fa reinstallazioni forzate.
