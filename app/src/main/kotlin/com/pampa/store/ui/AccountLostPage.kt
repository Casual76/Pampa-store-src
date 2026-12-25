package com.pampa.store.ui

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.pampa.store.R
import com.pampa.store.account.SecurityWait
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.security.startExternal
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle

/** La pagina di Google per i telefoni persi: blocca e cancella da lontano, e con i dati se ne vanno anche le passkey. */
private const val FindMyDevice = "https://www.google.com/android/find"

/** I passi sono numerati: l'ordine conta, e così lo dice anche TalkBack. */
@Composable
private fun step(number: Int, @StringRes title: Int) = stringResource(R.string.acct_step, number, stringResource(title))

/**
 * Dispositivo perso o rubato, un passo alla volta e nell'ordine che serve. Disconnetterlo non basta: chi conosce il PIN può
 * rientrare con le passkey che ha dentro, e la pagina lo dice invece di promettere il contrario. Per questo la chiave dei dati è l'ultimo
 * passo: cambiata prima, la riceverebbe anche chi rientra. Le richieste in attesa stanno nei passi, senza «Annulla»: qui fermerebbe la
 * protezione appena chiesta.
 */
@Composable
internal fun LostDevicePage(page: HubPage) {
    if (page.signedIn == null) return SignedInRequired(page, R.string.hub_rotate_lost)
    if (page.deleting) return ClosedPage(page, R.string.hub_rotate_lost)
    val appLock = LocalFluidAppLock.current
    var rotate by rememberSaveable { mutableStateOf(false) }
    val leaving = page.state.leavingAt
    val better = page.state.keyBetterFrom
    HubScreen(R.string.hub_rotate_lost, page.back, page.message()) {
        item(key = "find") {
            AccountStatusCard(
                AccountGlyph.Lost, stringResource(R.string.acct_lost_find_title), stringResource(R.string.acct_lost_find_text),
                actions = listOf(
                    AccountAction(stringResource(R.string.acct_lost_find)) {
                        runCatching { appLock.startExternal(page.activity, Intent(Intent.ACTION_VIEW, Uri.parse(FindMyDevice))) }
                    },
                ),
            )
        }
        // Col codice di recupero il server lascia poco da fare finché non c'è una passkey: un passo solo, e poi si torna qui.
        if (page.recovering) {
            item(key = "passkey-first") {
                AccountStatusCard(
                    AccountGlyph.Passkey, stringResource(R.string.acct_recovering_title), stringResource(R.string.acct_lost_recovery), hue = AccountHue.Amber,
                    actions = listOf(AccountAction(stringResource(R.string.hub_add_passkey), FluidButtonStyle.Tinted) { page.open(Routes.AccountMethods) }),
                )
            }
            return@HubScreen
        }
        item(key = "steps") {
            AccountSection(stringResource(R.string.acct_lost_then), Modifier.testTag("lost-steps")) {
                // Con i dati chiusi il passo non è spento: porta dove si aprono.
                val closed = page.state.needsDoor
                val openData = { page.open(Routes.AccountSecurity) }
                AccountRows(
                    {
                        AccountRow(
                            AccountGlyph.SignOut, step(1, R.string.acct_lost_out),
                            if (leaving != null) stringResource(R.string.acct_lost_out_later, hubDate(leaving)) else stringResource(R.string.acct_lost_out_text),
                            hue = AccountHue.Red,
                        ) { page.open(Routes.AccountDevices) }
                    },
                    {
                        AccountRow(AccountGlyph.Passkey, step(2, R.string.acct_lost_pin), stringResource(R.string.acct_lost_pin_text)) {
                            page.open(Routes.AccountMethods)
                        }
                    },
                    {
                        AccountRow(
                            AccountGlyph.Recovery, step(3, R.string.acct_lost_code),
                            stringResource(if (closed) R.string.acct_open_first else R.string.acct_lost_code_text),
                        ) { if (closed) openData() else page.open(Routes.AccountRecoveryCode) }
                    },
                    // Con la cifratura mai partita non c'è una chiave da cambiare.
                    if (page.state.encryptionOffer) null else ({
                        AccountRow(
                            AccountGlyph.Keys, step(4, R.string.acct_lost_key),
                            when {
                                closed -> stringResource(R.string.acct_open_first)
                                leaving != null -> stringResource(R.string.acct_lost_key_later, hubDate(leaving))
                                better != null -> stringResource(R.string.acct_lost_key_better, hubDate(better))
                                else -> stringResource(R.string.acct_lost_key_text)
                            },
                            enabled = closed || page.canRotate && !page.state.busy,
                        ) { if (closed) openData() else rotate = true }
                    }),
                )
            }
        }
    }
    if (rotate) HubConfirm(
        R.string.acct_lost_key_title,
        if (page.state.pending.any(SecurityWait::isNewCode)) R.string.acct_lost_key_code else R.string.acct_lost_key_confirm,
        { rotate = false }, confirm = R.string.acct_key_next_yes) { page.changeKey() }
}
