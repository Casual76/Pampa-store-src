package com.pampa.store.ui

import android.text.format.DateFormat as AndroidDateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pampa.store.R
import com.pampa.store.account.AccountWork
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationPlacement
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationResult
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.FluidStepProgressDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidIdentityColor
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Lo stato di una voce, in una parola: «Attiva», «Da creare». */
internal class AccountChip(val label: String, val tone: FluidTone)

/** La riga dell'account: la sua icona, che cos'è, che cosa c'è dentro, e lo stato quando ne ha uno. */
@Composable
internal fun AccountRow(
    glyph: AccountGlyph,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    hue: AccountHue = glyph.hue,
    chip: AccountChip? = null,
    meta: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    disclosure: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val waiting = LocalAccountWaiting.current
    val mark = remember { Any() }
    val working = waiting?.isOn(mark) == true
    val lit = enabled || working
    if (working) waiting?.InSight()
    Column {
        FluidListRow(
            // Spenta, sbiadiscono l'icona e il nome. La frase sotto dice perché, e come uscirne: quella si deve leggere.
            title = AnnotatedString(title, SpanStyle(color = if (lit) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledAlpha))),
            subtitle = subtitle,
            modifier = if (lit) modifier else modifier.semantics { disabled() },
            labels = chip?.let { { Box(Modifier.alpha(if (lit) 1f else DisabledAlpha)) { FluidStatusBadge(it.label, tone = it.tone) } } },
            meta = meta,
            badge = if (working) ({ FluidSpinner() }) else trailing,
            leading = { AccountIcon(glyph, Modifier.alpha(if (lit) 1f else DisabledAlpha), hue = hue) },
            leadingTile = false,
            disclosure = disclosure && enabled,
            onClick = onClick?.takeIf { enabled }?.let { tap -> {
                waiting?.touch(mark)
                tap()
            } },
        )
        // Allineati alle parole della riga, non all'icona.
        WorkSteps(waiting?.work?.takeIf { working }, PaddingValues(start = 72.dp, end = 18.dp, bottom = 16.dp))
    }
}

private const val DisabledAlpha = 0.45f

/** Una voce spenta si vede e si sente spenta: prima restava identica alle altre e non rispondeva al tocco. */
internal fun Modifier.accountEnabled(enabled: Boolean): Modifier =
    if (enabled) this else alpha(DisabledAlpha).semantics { disabled() }

/** Un argomento della pagina: intestazione, il suo gruppo e, se serve, una nota sotto. */
@Composable
internal fun AccountSection(
    title: String?,
    modifier: Modifier = Modifier,
    detail: String? = null,
    footnote: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) = Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (title != null) FluidSectionHeader(title, detail = detail)
    FluidListGroup(glass = true, content = content)
    if (footnote != null) FluidSectionFootnote(footnote)
}

/** Le righe che servono davvero, col filo fra una e l'altra: quelle nulle non ci sono, e il loro filo nemmeno. */
@Composable
internal fun AccountRows(vararg rows: (@Composable () -> Unit)?) = rows.filterNotNull().forEachIndexed { index, row ->
    if (index > 0) FluidListDivider()
    row()
}

internal class AccountAction(
    val label: String,
    val style: FluidButtonStyle = FluidButtonStyle.Filled,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * Dove si è toccato l'ultima volta e che cosa sta succedendo: il segno d'attesa compare sul comando che l'ha fatta partire, e non
 * dall'altra parte dello schermo. Un dito che si appoggia altrove lo dimentica, o girerebbe il tasto di un'azione già lasciata.
 */
internal class AccountWaiting(val work: AccountWork?, private val busy: Boolean, private val touch: AccountTouch) {
    /** Il lavoro è partito da un tasto di questa pagina. */
    val fromButton: Boolean get() = busy && touch.button

    /** Quel tasto è ancora in vista, e ha dei passi da dire: ripeterli nell'avviso in basso sarebbe una frase di troppo. */
    val shownInPlace: Boolean get() = busy && work != null && touch.seen

    fun isOn(mark: Any): Boolean = busy && touch.mark === mark

    fun touch(mark: Any?, button: Boolean = false) {
        if (busy) return
        touch.mark = mark
        touch.button = button
    }

    @Composable
    fun InSight() = DisposableEffect(touch) {
        touch.seen = true
        onDispose { touch.seen = false }
    }
}

internal class AccountTouch {
    var mark by mutableStateOf<Any?>(null)
    var button by mutableStateOf(false)
    var seen by mutableStateOf(false)

    fun forget() {
        mark = null
        button = false
    }
}

internal val LocalAccountWaiting = compositionLocalOf<AccountWaiting?> { null }

/** Si offre di creare l'account o di entrarci. Quando no, lo Store si comporta come se l'account non ci fosse. */
internal val LocalAccountOffered = compositionLocalOf { true }

/**
 * Mentre un tasto lavora la pagina resta quella in cui lo si è toccato: la sessione nasce o cambia a metà strada, e cambiare pagina lì
 * porterebbe via il tasto con i suoi passi. Finito il lavoro, vale quello che c'è.
 */
@Composable
internal fun <T> heldWhileWorking(now: T): T {
    val held = remember { arrayListOf(now) }
    if (LocalAccountWaiting.current?.fromButton != true) held[0] = now
    return held[0]
}

/** Quanto cresce la barra dentro un passo prima che il passo finisca, e in quanto tempo: svelta all'inizio, poi sempre più piano. */
private const val StepReach = 0.92f
private const val StepMillis = 7_000

/**
 * Quanta barra è piena. Il server non dice a che punto è dentro un passo: la barra continua a camminare verso la fine del passo senza
 * mai toccarla, e ci arriva solo quando il passo è finito davvero. Se si aspetta la persona sta ferma: tocca a lei.
 */
@Composable
private fun rememberWorkProgress(work: AccountWork?, reduced: Boolean): () -> Float {
    val bar = remember { Animatable(0f) }
    LaunchedEffect(work, reduced) {
        // Finito, bene o male: svanisce da dov'è. Riempirsi direbbe «fatto» anche dopo un errore.
        if (work == null) return@LaunchedEffect
        val from = work.at / work.steps.size.toFloat()
        val to = (work.at + StepReach) / work.steps.size
        if (work.at == 0 || bar.value > to) bar.snapTo(0f)
        when {
            reduced -> bar.snapTo(if (work.now.person) from else to)
            work.now.person -> bar.animateTo(from, FluidMotion.smooth())
            else -> bar.animateTo(to, tween(StepMillis, easing = FluidMotion.EaseOut))
        }
    }
    return { bar.value }
}

/** I passi del lavoro, sotto il comando che l'ha cominciato: che cosa succede adesso, e una barra che va avanti. */
@Composable
private fun WorkSteps(work: AccountWork?, padding: PaddingValues) {
    val reduced = LocalFluidMotionPolicy.current.reducedMotion
    val progress = rememberWorkProgress(work, reduced)
    val shown = remember { mutableStateOf(work) }
    if (work != null) shown.value = work
    AnimatedVisibility(
        work != null,
        enter = if (reduced) EnterTransition.None else expandVertically(FluidMotion.smooth()) + fadeIn(FluidMotion.fadeIn()),
        exit = if (reduced) ExitTransition.None else shrinkVertically(FluidMotion.smooth()) + fadeOut(FluidMotion.fadeOut()),
    ) {
        shown.value?.let { now ->
            val words = stringResource(now.now.label)
            Column(
                // Una voce sola per TalkBack: la frase, e a che passo si è.
                Modifier.padding(padding).clearAndSetSemantics {
                    testTag = "account-work"
                    contentDescription = words
                    stateDescription = FluidStepProgressDefaults.label(now.at + 1, now.steps.size)
                    liveRegion = LiveRegionMode.Polite
                },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AnimatedContent(
                    words, label = "account-step",
                    transitionSpec = { if (reduced) EnterTransition.None togetherWith ExitTransition.None else fadeIn(FluidMotion.fadeIn()) togetherWith fadeOut(FluidMotion.fadeOut()) },
                ) { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                FluidProgressBar(progress, height = 6.dp)
            }
        }
    }
}

/** Il testo grande mette l'icona sopra: accanto lascerebbe a ogni parola metà riga. */
@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale > 1.3f

/**
 * La scheda che apre una pagina: come stanno le cose in un titolo e una frase, con l'azione che serve adesso se ce n'è una.
 * [content] è per quello che la pagina ha di suo (le barre dello spazio, il codice).
 */
@Composable
internal fun AccountStatusCard(
    glyph: AccountGlyph,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    hue: AccountHue = glyph.hue,
    actions: List<AccountAction> = emptyList(),
    onClick: (() -> Unit)? = null,
    /** Il lavoro in corso riguarda questa scheda: la sua icona respira finché dura. */
    working: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) = FluidCard(modifier = modifier, glass = true, onClick = onClick) {
    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (largeText()) {
            AccountIcon(glyph, Modifier.breathing(working), hue = hue, size = 52.dp)
            StatusWords(title, text)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                AccountIcon(glyph, Modifier.breathing(working), hue = hue, size = 52.dp)
                StatusWords(title, text, Modifier.weight(1f))
            }
        }
        content()
        if (actions.isNotEmpty()) AccountActions(actions)
    }
}

/** Un respiro piccolo: il segno d'attesa vero sta sul tasto, questo dice solo che la scheda è viva. */
@Composable
private fun Modifier.breathing(active: Boolean): Modifier {
    if (!active || LocalFluidMotionPolicy.current.reducedMotion) return this
    val breath by rememberInfiniteTransition(label = "account-work").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1_100, easing = FluidMotion.EaseInOut), RepeatMode.Reverse), label = "account-breath",
    )
    return graphicsLayer {
        scaleX = 1f + 0.07f * breath
        scaleY = scaleX
    }
}

@Composable
private fun StatusWords(title: String, text: String, modifier: Modifier = Modifier) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Heading),
            fontWeight = FontWeight.SemiBold,
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

/** Il server non risponde: lo si dice una volta sola, con il modo di riprovare. */
@Composable
internal fun AccountOfflineCard(text: String, busy: Boolean, retry: () -> Unit) = AccountStatusCard(
    AccountGlyph.Offline, stringResource(R.string.acct_offline_title), text,
    modifier = Modifier.testTag("account-offline"),
    actions = listOf(AccountAction(stringResource(R.string.status_retry), FluidButtonStyle.Tinted, !busy, retry)),
)

/**
 * Una frase per chi ha appena toccato qualcosa: com'è andata, o perché no. [working] è il lavoro in corso: si dice solo se dura.
 */
internal class HubNote(val text: String, val tone: FluidNotificationTone, val dismiss: (() -> Unit)? = null, val working: Boolean = false)

private val GoodNews = setOf(
    R.string.hub_backup_done, R.string.hub_backup_unchanged, R.string.hub_places_synced, R.string.people_code_copied,
    R.string.acct_done_code_saved, R.string.acct_done_canceled, R.string.acct_done_deletion_off, R.string.acct_done_people_keys, R.string.acct_done_app_in, R.string.acct_done_app_out,
    // Le stesse parole con cui il fatto compare fra le attività.
    R.string.hub_event_passkey_add, R.string.hub_event_passkey_remove, R.string.hub_event_recovery_remove, R.string.hub_event_keys_rotate,
    R.string.hub_event_signout_others, R.string.acct_event_device_out, R.string.acct_event_google_link, R.string.hub_event_google_unlink,
)

@Composable
internal fun hubNote(@StringRes message: Int, dismiss: (() -> Unit)? = null) = HubNote(
    stringResource(message),
    when (message) {
        in GoodNews -> FluidNotificationTone.Success
        R.string.acct_done_waiting -> FluidNotificationTone.Info
        else -> FluidNotificationTone.Warning
    },
    dismiss,
)

/**
 * Porta la frase nell'avviso di vetro dell'engine, lo stesso degli aggiornamenti: si vede da qualunque punto della pagina e
 * TalkBack lo legge da solo. Sta in basso: in alto coprirebbe il titolo della pagina. Chiuso o scaduto, la frase è detta;
 * una nuova prende il posto di quella di prima, e chi cambia pagina non se la porta dietro.
 */
@Composable
internal fun AccountNote(note: HubNote?) {
    val host = LocalFluidNotificationHostState.current ?: return
    val dismiss by rememberUpdatedState(note?.dismiss)
    val words by rememberUpdatedState(note?.text)
    // Il lavoro in corso cambia parole a ogni passo, ma resta lo stesso avviso: si riscrive dov'è.
    LaunchedEffect(host, note?.text?.takeUnless { note.working }, note?.working) {
        if (note == null) return@LaunchedEffect
        // Un lavoro breve non ha bisogno di parole; e chi apre una pagina non deve trovarci la frase di quella prima.
        delay(if (note.working) 700 else 60)
        val id = if (note.working) "account:working" else "account:${note.text}"
        fun notification(text: String) = FluidNotification(
            id, title = "", message = text, tone = note.tone, replaceGroup = "account",
            durationMillis = if (note.working) 60_000 else 8_000, placement = FluidNotificationPlacement.Bottom,
        )
        val rewriting = if (note.working) launch { snapshotFlow { words }.collect { text -> if (text != null) host.updateCurrent(notification(text)) } } else null
        try {
            val end = host.showForResult(notification(words ?: note.text))
            if (end == FluidNotificationResult.Dismissed || end == FluidNotificationResult.TimedOut) dismiss?.invoke()
        } finally {
            rewriting?.cancel()
            host.cancel(id)
        }
    }
}

/** Un tasto per riga: il primo è quello della pagina. Sul tablet si ferma a una misura che la mano riconosce come tasto. */
@Composable
internal fun AccountActions(actions: List<AccountAction>, size: FluidButtonSize = FluidButtonSize.Medium) =
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val waiting = LocalAccountWaiting.current
        for (action in actions) {
            val mark = remember { Any() }
            val working = waiting?.isOn(mark) == true
            Column {
                FluidButton(
                    action.label,
                    {
                        waiting?.touch(mark, button = true)
                        action.onClick()
                    },
                    style = action.style, size = size, enabled = action.enabled || working, loading = working, fillWidth = true,
                )
                if (working) waiting?.InSight()
                WorkSteps(waiting?.work?.takeIf { working }, PaddingValues(start = 4.dp, top = 14.dp, end = 4.dp, bottom = 4.dp))
            }
        }
    }

/** Uno spazio usato: il nome, quanto di quanto, e la barra del suo colore. TalkBack legge le parole, non la barra. */
@Composable
internal fun AccountSpaceBar(label: String, used: String, fraction: Float, hue: AccountHue, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        val words: @Composable (Modifier) -> Unit = { name ->
            Text(label, name, style = MaterialTheme.typography.titleSmall)
            Text(used, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (largeText()) words(Modifier) else Row(verticalAlignment = Alignment.CenterVertically) { words(Modifier.weight(1f)) }
        FluidProgressBar(progress = { fraction }, color = hue.top, height = 8.dp, modifier = Modifier.fillMaxWidth().clearAndSetSemantics {})
    }

/**
 * L'icona di un'app: quella vera se il catalogo o il telefono ce l'hanno, altrimenti l'iniziale sul colore dell'app. Un
 * robottino uguale per tutte non distinguerebbe niente.
 */
@Composable
internal fun AccountAppIcon(packageName: String, name: String, iconUrl: String, modifier: Modifier = Modifier, size: Dp = AccountIconSize) {
    val context = LocalContext.current
    val known = iconUrl.isNotBlank() || remember(packageName) {
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess
    }
    val shape = remember(size) { ContinuousCornerShape(size * 0.3125f) }
    if (known) {
        // Il nome lo dice già la riga: l'icona qui è muta.
        AppIcon(iconUrl, packageName, name, modifier.size(size).clearAndSetSemantics {}, shape = shape)
        return
    }
    val fill = fluidIdentityColor(packageName)
    Box(modifier.size(size).background(fill, shape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        val letter = with(LocalDensity.current) { (size * 0.46f).toSp() }
        Text(
            name.removePrefix("Pampa ").removePrefix("Fluid ").take(1).uppercase(),
            color = if (fill.luminance() > 0.18f) Color.Black else Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = letter, lineHeight = letter),
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Byte come li scrive il contratto, a potenze di 1024: il tetto di 50 MB si legge «50 MB», non «52». */
internal fun accountBytes(bytes: Long, locale: Locale): String {
    val mega = bytes / (1024.0 * 1024.0)
    val kilo = bytes / 1024.0
    val (value, unit) = if (mega >= 0.95) mega to "MB" else kilo to "kB"
    val digits = if (unit == "MB" && value < 9.95) 1 else 0
    val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = digits }
    // Qualcosa non è mai «0 kB».
    return number.format(if (bytes in 1..1023) 1.0 else value) + "\u00A0" + unit
}

@Composable
internal fun spaceLabel(used: Long, cap: Long): String {
    val locale = LocalLocale.current.platformLocale
    return stringResource(R.string.acct_space_of, accountBytes(used, locale), accountBytes(cap, locale))
}

/** «oggi alle 8:12», «ieri alle 21:40», «il 3 dic 2026»: quanto basta per sapere se è recente. */
@Composable
internal fun accountMoment(millis: Long, now: Long = System.currentTimeMillis()): String {
    val locale = LocalLocale.current.platformLocale
    val time = accountTime(millis)
    return when (daysBetween(millis, now)) {
        0 -> stringResource(R.string.acct_today_at, time)
        1 -> stringResource(R.string.acct_yesterday_at, time)
        else -> stringResource(R.string.acct_on_day, remember(millis, locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(millis)) })
    }
}

/** Lo stesso per i giorni del server, che li conta in UTC e non sa l'ora: «oggi», «ieri», «il 3 dic 2026». */
@Composable
internal fun accountDay(epochDay: Long, today: Long = System.currentTimeMillis() / 86_400_000L): String = when (today - epochDay) {
    0L -> stringResource(R.string.acct_day_today)
    1L -> stringResource(R.string.acct_day_yesterday)
    else -> stringResource(R.string.acct_on_day, hubDay(epochDay))
}

@Composable
internal fun accountTime(millis: Long): String {
    val context = LocalContext.current
    return remember(millis, context) { AndroidDateFormat.getTimeFormat(context).format(Date(millis)) }
}

/** I giorni di calendario fra due istanti, nel fuso del telefono. */
internal fun daysBetween(millis: Long, now: Long): Int {
    fun midnight(at: Long) = Calendar.getInstance().apply {
        timeInMillis = at
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return Math.round((midnight(now) - midnight(millis)) / 86_400_000.0).toInt()
}

@Composable
internal fun accountLongDay(millis: Long, style: Int = DateFormat.LONG): String {
    val locale = LocalLocale.current.platformLocale
    return remember(millis, locale, style) { DateFormat.getDateInstance(style, locale).format(Date(millis)) }
}
