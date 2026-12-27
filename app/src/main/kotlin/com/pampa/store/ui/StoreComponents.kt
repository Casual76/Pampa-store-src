package com.pampa.store.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pampa.store.R
import com.pampa.store.data.Channel
import com.pampa.store.data.DownloadState
import com.pampa.store.data.StoreApp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidColumnsDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.icons.Android
import dev.antigravity.fluidengine.ui.fluid.icons.CloudOff
import dev.antigravity.fluidengine.ui.fluid.icons.Error
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.OpenInNew
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone

/**
 * Come si dispone una pagina dello Store.
 *
 * Una barra sola su ogni schermo (la pillola in basso, anche sul tablet: scelta D2 di Alessio), quindi
 * lo schermo largo non perde una colonna per il rail e la usa dentro le pagine: liste di app su due
 * colonne e una misura di pagina più ampia. Il guscio lo decide una volta sola dalla finestra, e le
 * pagine lo leggono da qui.
 */
@Immutable
internal data class StoreLayout(val wide: Boolean = false) {
    /** Quante colonne per le liste di app: due sullo schermo largo, una sul telefono. */
    val appColumns: Int get() = if (wide) 2 else 1

    /** La misura della pagina: quella di lettura dell'engine sul telefono, quella a colonne sul tablet. */
    val contentMaxWidth: Dp
        get() = if (wide) FluidColumnsDefaults.WideContentMaxWidth else FluidScreenDefaults.ContentMaxWidth

    companion object {
        /** La soglia dell'engine per le forme compatte: sotto è il telefono in verticale. */
        val WideBreakpoint: Dp = 600.dp
    }
}

internal val LocalStoreLayout = staticCompositionLocalOf { StoreLayout() }

/**
 * Gli `id` della barra dichiarata condivisi fra le schede: lo stesso `id` è lo stesso vetro, così
 * passando da Home al Catalogo il tasto «Aggiorna» e il profilo restano fermi al pixel e si
 * trasformano solo i tasti che cambiano.
 */
internal object StoreToolbarIds {
    const val Refresh = "refresh"
    const val Transfers = "transfers"
    const val Account = "account"
    const val Open = "open"
}

/**
 * Le app in un gruppo di vetro, o in due colonne sullo schermo largo.
 *
 * Il vetro va sul contenitore, mai sulla riga: un pannello per colonna, quante che siano le righe che
 * ci finiscono dentro. Le colonne si riempiono dall'alto in basso, così la lettura resta quella del
 * telefono (prima la colonna di sinistra, poi quella di destra).
 */
@Composable
fun StoreAppGroup(
    apps: List<StoreApp>,
    onOpenApp: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Avvia un'app installata. Quando c'è, una pressione lunga la apre senza passare dal dettaglio. */
    onLaunchApp: ((String) -> Unit)? = null,
    columns: Int = LocalStoreLayout.current.appColumns,
) {
    val chunks = apps.inColumns(columns)
    if (chunks.size <= 1) {
        AppListGroup(apps, onOpenApp, onLaunchApp, modifier)
        return
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(FluidColumnsDefaults.Spacing),
        verticalAlignment = Alignment.Top,
    ) {
        chunks.forEach { column ->
            AppListGroup(column, onOpenApp, onLaunchApp, Modifier.weight(1f))
        }
    }
}

/** [this] diviso in al più [columns] colonne contigue, la prima la più lunga. Puro, per provarlo. */
internal fun <T> List<T>.inColumns(columns: Int): List<List<T>> {
    if (isEmpty()) return emptyList()
    val count = columns.coerceIn(1, size)
    val perColumn = (size + count - 1) / count
    return chunked(perColumn)
}

@Composable
private fun AppListGroup(
    apps: List<StoreApp>,
    onOpenApp: (String) -> Unit,
    onLaunchApp: ((String) -> Unit)?,
    modifier: Modifier,
) {
    FluidListGroup(modifier = modifier, glass = true) {
        apps.forEachIndexed { index, app ->
            StoreAppRow(
                app = app,
                onClick = { onOpenApp(app.entry.id) },
                onLaunch = onLaunchApp
                    ?.takeIf { app.installedVersion != null && app.entry.packageName.isNotBlank() }
                    ?.let { launch -> { launch(app.entry.packageName) } },
            )
            if (index != apps.lastIndex) FluidListDivider()
        }
    }
}

@Composable
private fun StoreAppRow(app: StoreApp, onClick: () -> Unit, onLaunch: (() -> Unit)? = null) {
    // Un'app senza release non ha un bottone da mostrare, e chiamarla "Installa" sarebbe una
    // promessa che il dettaglio poi non mantiene.
    val unreleased = app.entry.stable == null && app.entry.beta == null
    val label = when {
        app.downloadState != DownloadState.Idle -> downloadLabel(app.downloadState)
        app.hasUpdate -> stringResource(R.string.status_update)
        app.installedVersion != null -> app.installedVersion
        unreleased -> stringResource(R.string.status_coming_soon)
        else -> stringResource(R.string.status_install)
    }
    val tone = when {
        app.downloadState != DownloadState.Idle -> downloadTone(app.downloadState)
        app.hasUpdate -> FluidTone.Primary
        app.installedVersion != null -> FluidTone.Success
        else -> FluidTone.Neutral
    }
    val openLabel = stringResource(R.string.action_open_app)
    val storeCardLabel = stringResource(R.string.action_store_card)
    val betaLabel = stringResource(R.string.channel_beta)
    FluidListRow(
        title = app.entry.name,
        subtitle = appTagline(app),
        tone = tone,
        // Senza la piastrella grigia, come in Aggiornamenti: dentro, l’icona vera restava di circa 20 dp.
        leadingTile = false,
        leading = { AppIcon(app.entry.iconUrl, app.entry.packageName, app.entry.name) },
        badge = { FluidStatusBadge(label, tone = tone) },
        labels = if (app.installedChannel == Channel.BETA) {
            { FluidGlassBadge(text = betaLabel) }
        } else {
            null
        },
        subtitleMaxLines = 2,
        onClick = onClick,
        contextActions = onLaunch?.let { launch ->
            {
                listOf(
                    FluidContextAction(openLabel, FluidIcons.OpenInNew, onClick = launch),
                    FluidContextAction(storeCardLabel, FluidIcons.Info, onClick = onClick),
                )
            }
        },
    )
}

/**
 * La riga sotto il nome: quello che il catalogo dice dell'app, o la categoria se non dice niente.
 *
 * Fino alla 1.9.x qui c'era una tabella di frasi scritte a mano per id, con app che il catalogo non ha
 * più: una descrizione cambiata nel manifest non arrivava mai alla lista.
 */
internal fun appTagline(app: StoreApp): String =
    app.entry.description.lineSequence().firstOrNull(String::isNotBlank)?.trim()
        ?: app.entry.category

@Composable
fun AppIcon(
    url: String,
    packageName: String,
    name: String,
    modifier: Modifier = Modifier,
    shape: Shape = ContinuousCornerShape(FluidRadius.Small),
) {
    val context = LocalContext.current
    val installedIcon = remember(packageName) {
        packageName.takeIf(String::isNotBlank)?.let {
            runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull()
        }
    }
    val model: Any? = url.takeIf(String::isNotBlank) ?: installedIcon
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (model == null) {
            Icon(FluidIcons.Android, contentDescription = null, modifier = Modifier.size(24.dp))
        } else {
            AsyncImage(
                model = model,
                contentDescription = stringResource(R.string.cd_app_icon, name),
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

/**
 * Il segno di un avviso che si tocca, nella piastrella davanti al titolo di `FluidInlineMessage`.
 *
 * Senza un tocco l'avviso e' una frase e non ha bisogno di un segno; con un tocco il segno dice, prima
 * di leggere, se la cosa e' un errore, un'attenzione o un'informazione.
 */
internal fun noticeIcon(tone: FluidTone): ImageVector = when (tone) {
    FluidTone.Danger -> FluidIcons.Error
    FluidTone.Warning -> FluidIcons.Warning
    FluidTone.Neutral -> FluidIcons.CloudOff
    else -> FluidIcons.Info
}

/** Manca il permesso di Android di installare app: il tocco porta alla sua pagina. [blocked]: qualcosa lo sta aspettando, e al ritorno riparte. */
@Composable
internal fun InstallPermissionNotice(blocked: Boolean, onOpen: () -> Unit) = FluidInlineMessage(
    title = stringResource(R.string.permission_needed),
    message = stringResource(if (blocked) R.string.permission_needed_resume else R.string.permission_needed_message),
    tone = FluidTone.Warning,
    onClick = onOpen,
    action = stringResource(R.string.permission_open),
    leading = { Icon(noticeIcon(FluidTone.Warning), contentDescription = null) },
    modifier = Modifier.testTag("install-permission"),
)

/** L'etichetta della pillola di stato, in un posto solo per riga, coda e catalogo. */
@Composable
internal fun downloadLabel(state: DownloadState): String = when (state) {
    is DownloadState.Downloading -> state.progress?.let { percentLabel(it) }
        ?: stringResource(R.string.status_downloading_short)
    is DownloadState.Paused -> stringResource(R.string.status_paused)
    is DownloadState.Waiting -> stringResource(R.string.status_waiting)
    is DownloadState.Verifying -> stringResource(R.string.status_verifying)
    is DownloadState.AwaitingUser -> stringResource(R.string.status_confirm)
    is DownloadState.Installing -> stringResource(R.string.status_installing)
    is DownloadState.Installed -> stringResource(R.string.status_done)
    // Un'etichetta non si tocca: dice com'è andata, e «Riprova» sta sul tasto.
    is DownloadState.Error -> stringResource(if (state.code == "download_cancelled" || state.code == "aborted") R.string.status_cancelled else R.string.status_failed)
    DownloadState.Queued -> stringResource(R.string.status_queued)
    DownloadState.Idle -> stringResource(R.string.status_update)
}

/** «45%», con la percentuale intera che il formato della lingua sa scrivere. */
@Composable
internal fun percentLabel(progress: Float): String =
    stringResource(R.string.percent_value, (progress.coerceIn(0f, 1f) * 100).toInt())

internal fun downloadTone(state: DownloadState): FluidTone = when (state) {
    is DownloadState.Error -> FluidTone.Danger
    is DownloadState.Installed -> FluidTone.Success
    DownloadState.Queued -> FluidTone.Neutral
    DownloadState.Idle -> FluidTone.Primary
    else -> FluidTone.Info
}
