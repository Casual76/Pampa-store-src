# Permesso aggiuntivo per le librerie di Google (GPL-3.0, sezione 7)

**La versione pubblicata non contiene nessuna di queste librerie:** entrano solo in una build fatta con
`-Ppampa.googleLibraries=true`. Il resto di questo testo vale per quella.

Pampa Store può includere i moduli opzionali `engine-auth-google` (accesso con Google tramite Google Play services, Google
Identity e Credential Manager per Play services) ed `engine-push-fcm` (campanello push via Firebase Cloud Messaging),
attivi solo quando configurati esternamente tramite proprietà non tracciate in git (`local.properties` o variabili
d'ambiente) e mai avviati prima dell'azione dell'utente o dell'accesso all'account.

Per comunicare tra telefono e orologio lo Store usa anche
`com.google.android.gms:play-services-wearable:20.0.1` (Google LLC, Android Software Development Kit License).
Il Data Layer è indipendente dall’accesso all’account e rientra nelle librerie Google Play services del permesso § 7.

Poiché queste librerie di Google non sono software libero e viaggiano dentro l'APK, la GNU GPL-3.0 da sola non ne
permetterebbe la combinazione e distribuzione. Come previsto dalla sezione 7 della GNU GPL-3.0 e coerentemente con il
permesso di Fluid Engine ([`engine/LICENSES/Permesso-librerie-Google.md`](../engine/LICENSES/Permesso-librerie-Google.md)),
l'autore di Pampa Store concede il seguente permesso aggiuntivo sul proprio codice.

## Il testo

Il modello è quello della Free Software Foundation
(<https://www.gnu.org/licenses/gpl-faq.html#GPLIncompatibleLibs>); fa fede il testo in inglese.

> Copyright (C) 2026 Alessio Pampaloni
>
> This program is free software; you can redistribute it and/or modify it under the terms of the GNU General Public
> License as published by the Free Software Foundation; either version 3 of the License, or (at your option) any later
> version.
>
> This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
> warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
> details.
>
> You should have received a copy of the GNU General Public License along with this program; if not, see
> <https://www.gnu.org/licenses>.
>
> Additional permission under GNU GPL version 3 section 7
>
> If you modify this Program, or any covered work, by linking or combining it with Google Play services (the
> com.google.android.gms libraries, such as play-services-auth), the Google Identity library
> (com.google.android.libraries.identity.googleid), the Credential Manager support for Google Play services
> (androidx.credentials:credentials-play-services-auth, together with the Google Play services libraries it depends
> on) or Firebase Cloud Messaging (com.google.firebase:firebase-messaging, together with the Firebase and Google Play
> services libraries it depends on) (or a modified version of those libraries), containing parts covered by the terms of
> the Android Software Development Kit License or of the other license terms under which Google distributes those
> libraries, the licensors of this Program grant you additional permission to convey the resulting work.

## Ambito e avvertenza sul codice di terzi

- **Dove vale:** questo permesso vale per il codice di **Pampa Store** (`com.pampa.store`) e del **Fluid Engine**
  scritto da Alessio Pampaloni.
- **Resto della GPL-3.0:** tutte le altre condizioni della GNU GPL-3.0 restano invariate, incluso il diritto di chi
  riceve l'APK di ottenere il codice sorgente corrispondente.
- **Codice GPL-3.0 di terzi (`LibrePods` in `engine-ui`):** solo il titolare del copyright può concedere un'eccezione
  ai sensi della sezione 7. Come documentato in [`engine/LICENSES/Permesso-librerie-Google.md`](../engine/LICENSES/Permesso-librerie-Google.md),
  il modulo `engine-ui` include codice GPL-3.0 derivato da LibrePods non coperto da questa eccezione finché non venga
  ottenuto analogo permesso dagli autori di LibrePods, rimosso/riscritto quel codice oppure pubblicata una variante
  priva dei moduli Google/Firebase.
- Questo file non costituisce parere legale.
