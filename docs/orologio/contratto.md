# Contratto orologio v1 · Pampa Store ↔ app Pampa per Wear OS

_2026-12-15. Mandato al thread dell'engine, che lo ha girato a ClasseViva Expressive, Fluidify, FluidWeather e
PampAI. Stabile salvo l'esito della prova di fattibilità O1 sul Galaxy Watch 7 ([piano.md](piano.md))._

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
- Lo Store di prova:
  - riconduce `<pacchetto><suffisso>` alla voce del catalogo `<pacchetto>`;
  - accetta i certificati di prova solo se elencati nei suoi dati di prova locali. Ogni app manda l'impronta
    SHA-256 del certificato delle sue build di prova.
- Lo Store release non accetta mai pacchetti con suffisso.
- La pagina di download apre l'ultima release stabile dello Store. Le beta restano escluse.
- Uno Store vecchio, che non conosce il link, apre la Home.

## 2. L'APK per orologio

**Deve:**
- avere lo stesso `applicationId` e la stessa chiave di firma dell'app del telefono (le varianti `.debug` fra loro);
- essere un APK unico, senza split. Le librerie native, se ci sono, anche a 64 bit e allineate a 16 KB;
- dichiarare `<uses-feature android:name="android.hardware.type.watch"/>`;
- avere `<meta-data android:name="com.pampa.store.WEAR_APK" android:value="true"/>` dentro `<application>`;
- avere `targetSdk` ≥ 35 (serve per gli aggiornamenti senza conferma) e `minSdk` ≥ 33;
- avere un `versionCode` sempre più alto della build per orologio precedente.

Lo schema del `versionCode` è libero. Va bene lo stesso numero del telefono (Fluidify) e va bene «telefono + 50»
(ClasseViva, FluidWeather). Lo Store confronta i numeri delle build per orologio solo fra loro. Distingue un APK per
orologio da uno per telefono con la feature e il meta-data, non col numero.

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
- **`abis`:** vuoto significa nessuna libreria nativa. `minSdk` e `targetSdk` sono livelli API Android.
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
