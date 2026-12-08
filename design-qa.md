# Pampa Store Android - Design QA

## Evidence

- Source visual truth: `C:\Users\casua\.codex\generated_images\01a03116-f87b-7551-93bb-47be49a6fc3d\exec-82c2d628-7c8a-48ce-a342-13251d28d42c.png`
- Implementation screenshot: `C:\VibeCoded Projects\Pampa-store-src\artifacts\qa\home-release-final-v2.png`
- First-pass implementation: `C:\VibeCoded Projects\Pampa-store-src\artifacts\qa\home-first-pass.png`
- First-pass comparison: `C:\VibeCoded Projects\Pampa-store-src\artifacts\qa\home-comparison-first-pass.png`
- Final comparison: `C:\VibeCoded Projects\Pampa-store-src\artifacts\qa\home-comparison-final.png`
- Additional implementation states: `catalog-in-arrivo.png`, `detail-final-light.png`, `more-final-light-nebula.png`, `more-final-dark-material.png`, `more-material-you.png`, and `home-offline-cache.png` in `artifacts\qa`.
- Adaptive captures: `golden-medium-*-fixed.png` and `golden-tablet-*-fixed.png` in `artifacts\qa`, covering Home, Catalog, Detail, and More in light/dark states with the adaptive navigation rail.

## Normalization and state

- Source pixels: 853 x 1844.
- Implementation pixels: 1080 x 2340 from the physical SM-S931B display.
- Native Android viewport: 1080 x 2340 px at 420 dpi, approximately 411 x 891 dp. Browser CSS size and `deviceScaleFactor` are not applicable.
- The source was center-fit to 1080 x 2340 with Lanczos resampling before comparison. Its aspect ratio differs from the device capture by about 0.2%, so the normalization removes only a negligible edge strip.
- Comparison board: 2160 x 2340, source on the left and implementation on the right.
- Final state: Home, light theme, Nebula 76, live catalog, 10 available apps, 4 installed apps, 7 apps with a beta channel, no available updates, no transient overlays.
- The mock uses illustrative counts and an update-ready state. The implementation intentionally uses current device and catalog data; this is a content-state difference rather than visual drift.

## Findings

- No actionable P0, P1, or P2 issues remain in the final comparison.
- Typography: the Fluid Engine display/body scale, optical weights, wrapping, and hierarchy match the selected mock closely. Large titles and hero labels stay unclipped at the tested font scale.
- Spacing and layout rhythm: page margins, hero proportions, grouped-list density, 28 dp continuous corners, section gaps, and floating navigation align with the reference. Persistent navigation remains visible without covering primary actions.
- Colors and tokens: the Nebula 76 light palette reproduces the lavender/near-white balance of the mock. The separately designed dark palette uses opaque graphite surfaces and controlled contrast; Material You changes the palette without changing hierarchy.
- Image quality and assets: installed rows use the real application icon from Android. Fluid Engine motifs and Material icons remain sharp at device density. Catalog entries whose historical manifests provide neither an icon URL nor an installable release use the explicit unavailable fallback and are labelled `In arrivo` rather than presenting a false install action.
- Copy and content: labels are concise and task-oriented. Dynamic counts, version pills, offline messaging, and install prerequisites describe real state rather than mock data.
- Interaction and accessibility: search, ownership/category filters, detail, theme/accent controls, reduced-motion policy, offline cache, and the unknown-sources settings route were exercised. Tap targets and semantics are exposed to the Compose test tree.
- Adaptive layout: compact uses the floating tab bar; medium and tablet move the same destinations into a floating rail while retaining the content hierarchy and readable line lengths.

## Comparison history

1. First pass - blocked.
   - [P1] The catalog showed only 6 of 10 apps and displayed a prominent partial-catalog warning because historical manifest IDs differed from the central index.
   - [P2] The hero treated catalog size as the collection count, and installed rows used generic state labels/icons instead of real installed app identity and compact version pills.
   - Evidence: `home-comparison-first-pass.png`.
2. Fixes applied.
   - The central index ID is now canonical while old manifest IDs remain readable.
   - Historical hygiene warnings no longer masquerade as connectivity failures; cached/offline state gets contextual messaging.
   - The hero collection value now uses the installed-app count, installed icons come from PackageManager, and installed rows show the actual version.
   - Entries without a release are labelled `In arrivo` and detail suppresses the install CTA.
3. Adaptive pass - blocked.
   - [P1] Medium and tablet titles were horizontally clipped because the navigation rail was added as parent padding while the engine's expanded-title morph calculated its origin in screen-local coordinates.
   - The rail now overlays the navigation suite and each `FluidScreen` receives an adaptive horizontal inset (20 dp compact, 108 dp with rail), keeping engine title geometry and scroll behavior coherent.
   - Evidence after the correction: `golden-medium-home-light-nebula-fixed.png`, `golden-tablet-catalog-light-nebula-fixed.png`, and `golden-tablet-more-dark-nebula-fixed.png`.
4. Final pass - passed.
   - The final side-by-side shows the intended hierarchy, proportions, typography, palette, icon treatment, grouped rows, and floating chrome with real catalog/device data.
   - Evidence: `home-comparison-final.png`, plus the compact, medium, tablet, light, dark, Material You, detail, catalog, and offline captures listed above.

## Home: countdown di Fünkazzenland (1.8.0)

Stato aggiunto dopo il passaggio finale; non e' coperto dalle catture sopra.

- Card `LaunchCountdownCard` (`ui/LaunchCountdown.kt`, tag `home-launch-countdown`) subito sotto l'hero della Home, solo nel ramo con catalogo (non nel caricamento a vuoto). Costruita su `FluidHero` (tono Tertiary, motivo Ticks): nessun colore fuori tema.
- Dati compilati nell'app (`FunkazzenlandLaunch`): uscita `2026-10-10T15:00:00+02:00`, contatto `pampalonialessio2008@gmail.com`. Nessuna rete, nessuna modifica al catalogo remoto.
- Stati: prima ("1g 04:12:09", sotto le 24 h "04:12:09"), dopo l'uscita ("E' uscito" + "Scrivimi per l'invito"), nascosta 14 giorni dopo l'uscita (la riga non viene emessa).
- Accessibilita': descrizione unica al minuto ("Mancano 1 giorno, 4 ore e 12 minuti"), nessuna regione live; con animazioni di sistema spente il valore perde i secondi.
- Pulsante: `ACTION_SENDTO mailto:` con oggetto e corpo precompilati; senza app di posta copia l'indirizzo negli appunti e mostra il banner "Nessuna app di posta".
- Verifica: 12 test JVM in `LaunchCountdownTest` (prima/durante/dopo, a un secondo dalla scadenza, fusi diversi, 14 giorni, tick). **Da fare su dispositivo**: cattura della Home (chiaro/scuro), stato dopo la scadenza (orologio iniettabile via `launchClock` di `HomeScreen`), tocco sul pulsante con e senza app di posta. Nessun dispositivo era collegato quando e' stata scritta questa sezione, quindi non ci sono screenshot.

## Focused-region comparison

A separate crop was not required: the normalized 2160 x 2340 board keeps the hero typography, three metrics, app icons, version pills, and navigation labels readable. The original 1080 x 2340 implementation captures were also inspected at native resolution for wrapping, crop, radii, dividers, and chrome.

## Follow-up polish

- [P3] The source mock uses a slightly brighter bloom in the hero and an ornamental dot beside the title; the implementation keeps the engine's more restrained matte wash and uses the title action for refresh. This is an intentional Fluid Engine/product affordance choice.
- [P3] App manifests should eventually publish `iconUrl` so uninstalled apps can keep their real icon without relying on Android's installed-package icon source.

## Implementation checklist

- [x] Recompare source and final Home at equal pixel dimensions.
- [x] Verify final light, dark, Material You, detail, catalog, and offline states.
- [x] Verify compact, medium, and tablet layouts with floating tab bar/rail.
- [x] Resolve all P0/P1/P2 findings from the first pass.
- [x] Run unit tests, Compose device tests, lint, debug/release builds, and APK signature verification.

final result: passed

---

## Fluid Engine 4.0 R35 & Hub Pampa Account — Collaudo reale Tab S9 (2026-12-08)

Collaudo su dispositivo fisico **Samsung Galaxy Tab S9 (`R52X50DKRBW`, 1600×2560 @ 120 Hz)** su `com.pampa.store.debug` (`1.9.1-debug`, commit `b88d269`), eseguito su `PC_fisso` (`GPT-6.2 Sol xhigh`) con ispezione visiva nativa su tutti i 14 screenshot `.png` e sull'intero walkthrough video `.mp4` (`Antigravity gemini-4-neon xhigh`).

### Evidenze raccolte (`D:\pampa-store-qa\run1\` su `PC_fisso`)

- **Chiaro (6 scatti):** `01_home_light.png`, `02_catalog_light.png`, `03_detail_light.png`, `04_updates_light.png`, `05_account_light.png`, `06_account_licenses_light.png`.
- **Hub Account / Persone / Chat (5 scatti):** `07_hub_signin_light.png`, `08_hub_security_light.png`, `09_hub_places_light.png`, `10_hub_people_light.png`, `11_hub_chat_light.png`.
- **Scuro (3 scatti):** `12_home_dark.png`, `13_catalog_dark.png`, `14_detail_dark.png`.
- **Video walkthrough:** `pampa_store_walkthrough.mp4` (`22,73 s`, H.264 `1600×2560` @ `60 fps`, `16,26 MB`), verificato al 100% privacy-safe (solo Pampa Store, zero launcher o app esterne, account in stato Ospite).
- **Diagnostica:** `gfxinfo.txt`, `logcat_check.txt`.

### Metriche reali Tab S9

| Metrica | Risultato |
|---|---|
| Cold start (`TotalTime` / `WaitTime`) | `1.754 ms` / `1.756 ms` |
| Refresh rate display | `120 Hz` (budget `8,33 ms`) |
| GPU Skia OpenGL (`p50` / `p90` / `p95` / `p99`) | **`5 ms` / `7 ms` / `8 ms` / `11 ms`** (0 frame ≥ `16 ms`, max `15 ms`) |
| Frame totali (build `debug` con `screenrecord` 1600×2560@60fps) | `1.750` (`348` janky / `19,89%`, `p50=14 ms`, `p90=36 ms`, `p95=48 ms`, `p99=109 ms`) |
| Stabilità (`logcat`) | **0 crash, 0 ANR**, 0 `FATAL EXCEPTION`, 0 `NoClassDefFoundError` / `VerifyError` |
| Verifica guardia firma IPC dal vivo | 1 `SecurityException` attesa su `StoreToolHostProvider` contro client firmato release (`PampAI/Aria 1.4.0`), gestita senza crash |

### Verdetto Design QA & Rifiniture applicate post-QA

- **Verdetto:** **APPROVATO CON NOTE** — conformità piena a **D1/D2** (pillola flottante unica in basso a 4 schede `Home`, `Catalogo`, `Aggiornamenti`, `Account` senza rail laterale, layout tablet a 2 colonne pulito, ambient canvas Nebula e vetro rifrattivo 4.0 R35 nitidi in Chiaro e Scuro).
- **Rifiniture applicate subito dopo l'ispezione visiva:**
  1. Rimossi i `titleFacets` (`Sistema` / accento) da `AccountScreen` così la top bar compatta durante lo scroll sulle Licenze resta ancorata su **«Account»**; eliminata la doppia dicitura «Non connesso» nella hero (`Stato: Locale` + contatore app installate).
  2. Uniformate le icone iniziali nei `FluidListGroup` delle sottopagine Hub (`SignInPage` e `PlacesPage`) per eliminare il disallineamento del testo a sinistra.
  3. Eliminata la duplicazione del tasto `Apri` (`↗`) nella toolbar di `DetailScreen` quando l'azione principale centrale è già `Apri`.
- **Note aperte non bloccanti:** la stringa *"codice del telefono"* in `Sicurezza` proviene da `FluidAppLockSettingsGroup` (`engine-security`); `15_account_dark.png` e lo spot-check `font_scale=2.0` su hardware (già coperti su tutte le 26 schermate in `StoreAccessibilityMatrixTest`) insieme a una lettura `gfxinfo` su build `release` senza `screenrecord` restano opzionali per un futuro giro rapido.

