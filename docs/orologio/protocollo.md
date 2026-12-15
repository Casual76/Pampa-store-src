# Pampa Store · Protocollo per orologio v1

Il modulo JVM `:wear-protocol` definisce i messaggi per le due app Store. La capability del Data Layer
è `pampa_store_wear`. Tutti i percorsi partono da `/pampa-store/v1/`.

| Percorso | Verso | Limite | Contenuto |
|---|---|---:|---|
| `hello-request` | telefono → polso | 1 KiB | Chiede un saluto e dichiara le capacità del telefono |
| `hello` | polso → telefono | 4 KiB | ID installazione, versione dello Store, SDK, ABI, permesso di installazione, aggiornamenti automatici e capacità |
| `inventory` | polso → telefono | 32 KiB | Solo app Pampa, con pacchetto, codice e nome versione, impronte, installer e proprietario degli aggiornamenti se noti |
| `catalog` | telefono → polso | 64 KiB | DataItem persistente con revisione, ID, pacchetto, nome, descrizione breve, versione, dimensione e URL HTTPS dell’icona |
| `install-request` | polso → telefono | 2 KiB | Richiesta manuale per ID app, canale e revisione del catalogo |
| `offer` | telefono → polso | 8 KiB | Pacchetto, versione, SHA-256, byte, canale, scadenza Unix in ms, richiesta manuale, note entro 600 caratteri e revisione |
| `status` | polso → telefono | 2 KiB | Fase, avanzamento da 0 a 1 ed eventuale motivo tipizzato |
| `cancel` | entrambi | 1 KiB | Chiede l’annullamento dell’operazione |
| `apk/<operationId>` | telefono → polso | 100 MiB | Canale binario aperto solo dopo `accept` |

## Lettura e compatibilità

`WearCodec.encode` genera JSON UTF-8. Ad esempio il saluto si richiede con
`{"type":"hello-request","protocolVersion":1,"capabilities":[]}`. Il tipo deve coincidere con il percorso.
`WearCodec.decode(path, bytes)` controlla il limite prima della lettura e restituisce `Valid`, `Unreadable`
oppure `FutureVersion`. I campi aggiuntivi si ignorano. Le estensioni facoltative si usano solo se presenti
nelle capacità di entrambi i saluti. Il catalogo serve alla consultazione. Non autorizza un APK.

## Identità e consegna

Gli ID sono UUID v4 minuscoli. Sul polso si ottiene `watchInstallId` con `WearIds.watchInstallId(noBackupFilesDir)`
e si associa al nodo corrente. Ogni operazione porta questo ID e un nuovo `operationId` generato dal lato che
la inizia. La risposta a `install-request` riusa entrambi. Il destinatario verifica nodo, identità, scadenza e
release prima di accettare. Il canale si collega solo all’offerta accettata, sullo stesso nodo.

Una sola operazione alla volta per orologio. Le fasi sono `accept`, `decline`, `receiving`, `verifying`,
`installing`, `awaiting-confirmation`, `installed`, `failed` e `cancelled`. Un rifiuto o errore indica il motivo
(`Reason`). Solo `network` e `stalled` ammettono un nuovo tentativo automatico. Un trasferimento interrotto
riparte da zero. Si conserva solo l’APK completo e verificato. `cancel` è una richiesta, l’esito arriva con
`status`. Dopo il commit prevale lo stato osservato su Android.
