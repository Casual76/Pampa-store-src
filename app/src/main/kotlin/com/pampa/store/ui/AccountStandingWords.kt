package com.pampa.store.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.pampa.store.R
import com.pampa.store.account.AccountStanding
import com.pampa.store.account.SecurityWait
import com.pampa.store.account.StoreAccountState
import dev.antigravity.fluidengine.ui.theme.FluidTone

/** Come si dice uno stato dell'account: la pillola accanto al nome, e la scheda con l'azione che lo sistema. */
internal class StandingWords(
    val glyph: AccountGlyph,
    val hue: AccountHue,
    val tone: FluidTone,
    @param:StringRes val badge: Int,
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    @param:StringRes val action: Int,
    val route: String,
)

/** Nullo quando non si sa: senza il profilo del server non si dice né «protetto» né «incompleto». */
internal fun standingWords(standing: AccountStanding): StandingWords? = when (standing) {
    AccountStanding.Unknown -> null
    AccountStanding.Protected -> StandingWords(
        AccountGlyph.ShieldOk, AccountHue.Green, FluidTone.Success, R.string.acct_badge_protected,
        R.string.acct_protected_title, R.string.acct_protected_text, R.string.acct_open_security, Routes.AccountSecurity,
    )
    AccountStanding.Deleted -> StandingWords(
        AccountGlyph.Delete, AccountHue.Red, FluidTone.Danger, R.string.acct_badge_deleted,
        R.string.acct_gone_title, R.string.acct_gone_text, R.string.hub_signout, Routes.AccountProfile,
    )
    AccountStanding.SignInAgain -> StandingWords(
        AccountGlyph.Passkey, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_check,
        R.string.acct_again_title, R.string.acct_again_text, R.string.acct_again_action, Routes.AccountSignIn,
    )
    AccountStanding.Tampered -> StandingWords(
        AccountGlyph.ShieldWarning, AccountHue.Red, FluidTone.Danger, R.string.acct_badge_check,
        R.string.acct_tampered_title, R.string.hub_custody_tampered, R.string.acct_open_security, Routes.AccountSecurity,
    )
    AccountStanding.Deleting -> StandingWords(
        AccountGlyph.Delete, AccountHue.Red, FluidTone.Danger, R.string.acct_badge_deleting,
        R.string.acct_deleting_title, R.string.acct_deleting_text, R.string.acct_wait_see, Routes.AccountProfile,
    )
    AccountStanding.Recovering -> StandingWords(
        AccountGlyph.Passkey, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_incomplete,
        R.string.acct_recovering_title, R.string.hub_recovery_session, R.string.acct_add_way, Routes.AccountMethods,
    )
    AccountStanding.Locked -> StandingWords(
        AccountGlyph.Lock, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_locked,
        R.string.acct_locked_title, R.string.acct_locked_text, R.string.hub_open_encryption, Routes.AccountSecurity,
    )
    AccountStanding.Confirm -> StandingWords(
        AccountGlyph.Lock, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_check,
        R.string.acct_confirm_title, R.string.acct_confirm_text, R.string.acct_confirm_action, Routes.AccountSecurity,
    )
    AccountStanding.CodeToSave -> StandingWords(
        AccountGlyph.Recovery, AccountHue.Orange, FluidTone.Warning, R.string.acct_badge_incomplete,
        R.string.acct_code_waiting_title, R.string.acct_code_waiting_text, R.string.hub_show_pending_code, Routes.AccountRecoveryCode,
    )
    AccountStanding.KeyToChange -> StandingWords(
        AccountGlyph.Keys, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_check,
        R.string.acct_key_next_title, R.string.acct_key_next_text, R.string.acct_key_next_first, Routes.AccountLost,
    )
    AccountStanding.NotEncrypted -> StandingWords(
        AccountGlyph.Lock, AccountHue.Amber, FluidTone.Warning, R.string.acct_badge_incomplete,
        R.string.acct_encrypt_title, R.string.acct_encrypt_text, R.string.hub_start_encryption, Routes.AccountRecoveryCode,
    )
    AccountStanding.NoRecovery -> StandingWords(
        AccountGlyph.Recovery, AccountHue.Orange, FluidTone.Warning, R.string.acct_badge_incomplete,
        R.string.acct_no_code_title, R.string.acct_no_code_text, R.string.acct_code_create, Routes.AccountRecoveryCode,
    )
    AccountStanding.Waiting -> StandingWords(
        AccountGlyph.Waiting, AccountHue.Amber, FluidTone.Warning, R.string.status_waiting,
        R.string.acct_waiting_title, R.string.hub_waiting_generic, R.string.acct_open_security, Routes.AccountSecurity,
    )
}

/** Il testo della scheda, che a volte dipende da più dello stato: la data, i dati chiusi, un dispositivo rubato. */
@Composable
internal fun standingText(standing: AccountStanding, words: StandingWords, hub: StoreAccountState): String = when {
    standing == AccountStanding.Deleting -> deletingText(hub)
    standing == AccountStanding.Tampered && hub.needsDoor -> stringResource(R.string.acct_tampered_closed)
    standing == AccountStanding.KeyToChange -> keyChangeText(hub)
    else -> stringResource(words.text)
}

/** Dopo un furto si dice che cosa resta aperto: il dispositivo è fuori, ma conosce ancora la chiave dei dati nuovi. */
@Composable
internal fun keyChangeText(hub: StoreAccountState): String = stringResource(if (hub.keyChangeLost) R.string.acct_key_lost_text else R.string.acct_key_next_text)

/** Con la data quando si sa. La dà solo il server, quando si conferma: la fine delle 24 ore di attesa è un'altra cosa. */
@Composable
internal fun deletingText(hub: StoreAccountState): String {
    if (hub.deletionStarted) return stringResource(R.string.acct_delete_started)
    val at = hub.deleteAfter
    return if (at == null) stringResource(R.string.acct_deleting_text) else stringResource(R.string.acct_deleting_on, hubDate(at))
}

/** Le richieste che aspettano. L'account in eliminazione ha già la sua scheda, con la data e «Ripristina»: qui non si ripete. */
internal val StoreAccountState.waits: List<SecurityWait>
    get() = pending.filterNot { deleting && it.action?.startsWith("account.") == true }.sortedBy(SecurityWait::executeAt)

/**
 * Una richiesta che aspetta: che cosa succederà, quando, e il modo di fermarla. Il server lascia annullare solo a chi è entrato
 * del tutto: col codice di recupero ([canCancel] falso) prima serve una passkey. [mine] è per chi l'ha appena chiesta: a lui
 * «se non l'hai chiesto tu» farebbe solo paura.
 */
@Composable
internal fun WaitCard(wait: SecurityWait, canCancel: Boolean, action: AccountAction?, mine: Boolean = false) = AccountStatusCard(
    AccountGlyph.Waiting, stringResource(waitTitle(wait.action)),
    stringResource(
        when {
            !canCancel -> R.string.acct_wait_recovering
            wait.isNewCode -> if (mine) R.string.acct_wait_new_code_mine else R.string.acct_wait_new_code_text
            wait.action?.startsWith("device") == true -> R.string.acct_wait_devices_text
            // Da un dispositivo entrato da poco l'eliminazione aspetta prima un giorno, e i sette giorni partono dopo.
            wait.action?.startsWith("account.") == true -> R.string.acct_wait_deletion_text
            else -> R.string.hub_waiting
        },
        hubDate(wait.executeAt),
    ),
    modifier = Modifier.testTag("account-wait"),
    actions = listOfNotNull(action),
)

@StringRes
internal fun waitTitle(action: String?): Int = when {
    action == null -> R.string.acct_waiting_title
    action.startsWith("recovery.remove") || action.startsWith("recovery.delete") -> R.string.acct_wait_code_out
    action.startsWith("recovery") -> R.string.acct_wait_new_code
    action.startsWith("passkey") -> R.string.acct_wait_passkey_out
    action.startsWith("account") -> R.string.acct_wait_deletion
    action.startsWith("devices") -> R.string.acct_wait_devices_out
    action.startsWith("device") -> R.string.acct_wait_device_out
    action.startsWith("keys.reset") -> R.string.hub_reset
    else -> R.string.acct_waiting_title
}
