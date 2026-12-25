package com.pampa.store.account

import androidx.annotation.StringRes
import com.pampa.store.R

/**
 * Dove vive una passkey, dal suo AAGUID (elenco pubblico passkey-authenticator-aaguids). Il nome del telefono ingannerebbe: una
 * passkey sincronizzata è la stessa anche sul telefono nuovo, e chi perde quello vecchio toglierebbe quella che sta usando.
 */
internal sealed interface PasskeyManager {
    class Named(val name: String) : PasskeyManager
    class Worded(@param:StringRes val name: Int) : PasskeyManager

    companion object {
        fun of(aaguid: String?): PasskeyManager? = known[aaguid?.lowercase()]

        /** I due che il server riconosce da solo (`provider` di `GET /v1/methods`), quando la persona non ha dato un nome. */
        fun ofProvider(provider: String?): PasskeyManager? = when (provider) {
            "google" -> Worded(R.string.acct_manager_google)
            "samsung" -> Named("Samsung Pass")
            else -> null
        }

        private val known: Map<String, PasskeyManager> = mapOf(
            "ea9b8d66-4d01-1d21-3ce4-b6b48cb575d4" to Worded(R.string.acct_manager_google),
            "53414d53-554e-4700-0000-000000000000" to Named("Samsung Pass"),
            "bada5566-a7aa-401f-bd96-45619a55120d" to Named("1Password"),
            "d548826e-79b4-db40-a3d8-11116f7e8349" to Named("Bitwarden"),
            "50726f74-6f6e-5061-7373-50726f746f6e" to Named("Proton Pass"),
            "531126d6-e717-415c-9320-3d9aa6981239" to Named("Dashlane"),
            "0ea242b4-43c4-4a1b-8b17-dd6d0b6baec6" to Named("Keeper"),
            "b84e4048-15dc-4dd0-8640-f4f60813c8af" to Named("NordPass"),
            "f3809540-7f14-49c1-a8b3-8f813b225541" to Named("Enpass"),
            "eaecdef2-1c31-5634-8639-f1cbd9c00a08" to Named("KeePassDX"),
            "d3452668-01fd-4c12-926c-83a4204853aa" to Named("Microsoft Password Manager"),
            "fbfc3007-154e-4ecc-8c0b-6e020557d7bd" to Named("Apple Passwords"),
        )
    }
}
