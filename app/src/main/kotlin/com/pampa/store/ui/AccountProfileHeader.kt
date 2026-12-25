package com.pampa.store.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.pampa.store.R
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPriority
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarTitleMode
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val PortraitSize = 96.dp
private val DockSize = 38.dp
private val NameGap = 12.dp

private fun Float.ramp(start: Float, end: Float) = ((this - start) / (end - start)).coerceIn(0f, 1f)

private class ProfileTravel(
    private val list: LazyListState,
    private val scroll: FluidCollapseScroll,
    private val headerHeight: () -> Int,
    private val reduced: Boolean,
    private val folded: Boolean,
) : NestedScrollConnection {
    private var velocity = 0f

    private val fullDistance: Int
        get() = headerHeight().coerceAtLeast(1)

    /**
     * Vero solo se l'intera pagina (`identity` + `body` in un unico item, sempre misurata al fotogramma 0)
     * ha abbastanza corsa sotto la testata da farla uscire interamente prima del fondo: evita vuoti trasparenti
     * su pagine corte e azzera ogni discontinuità lazy anche con testata alta o più sezioni.
     */
    val canDock: Boolean
        get() {
            if (folded || headerHeight() <= 0) return false
            val layout = list.layoutInfo
            val page = layout.visibleItemsInfo.firstOrNull() ?: return false
            val maxScroll = page.size + layout.afterContentPadding - layout.viewportEndOffset
            return maxScroll >= fullDistance
        }

    val distance: Float
        get() = fullDistance.toFloat()

    val progress: Float
        get() = when {
            folded -> 1f
            !scroll.hasItems || !canDock -> 0f
            scroll.firstVisibleItemIndex > 0 -> 1f
            else -> (scroll.firstVisibleItemScrollOffset / distance).coerceIn(0f, 1f)
        }

    override suspend fun onPreFling(available: Velocity): Velocity {
        velocity = -available.y
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        settle(velocity)
        return Velocity.Zero
    }

    suspend fun settle(speed: Float) {
        val fraction = progress
        if (fraction > 0f && fraction < 1f) {
            val end = fraction + speed * 0.08f / distance >= 0.5f
            val delta = (if (end) distance else 0f) - scroll.firstVisibleItemScrollOffset
            if (reduced) list.scrollBy(delta) else list.animateScrollBy(delta, FluidMotion.snappy())
        }
    }
}

@Composable
internal fun StoreAccountHeader(
    identity: String,
    name: String,
    supporting: String?,
    badge: @Composable () -> Unit,
    metrics: FluidScreenMetrics,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onProfile: () -> Unit,
    avatar: Painter? = null,
    cover: Painter? = null,
    body: @Composable ColumnScope.() -> Unit,
) = key(identity) {
    val list = rememberLazyListState()
    val scroll = rememberFluidCollapseScroll(list)
    val reduced = LocalFluidMotionPolicy.current.reducedMotion
    // La copertina è la foto in grande: finché non ce n'è una sarebbe vuota, e l'avatar porta al Profilo come il nome.
    val picture = avatar != null || cover != null
    var expanded by remember(picture) { mutableStateOf(false) }
    val front by LocalFluidRouteFront.current
    val title = name.ifBlank { stringResource(R.string.account_hero_eyebrow) }
    val profileLabel = stringResource(R.string.acct_profile_title)
    val refreshLabel = stringResource(R.string.acct_refresh)
    val maxContent = LocalStoreLayout.current.contentMaxWidth
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val folded = maxHeight < 480.dp && width > maxHeight
        val headerHeight = remember { mutableIntStateOf(0) }
        val travel = remember(list, reduced, folded) { ProfileTravel(list, scroll, headerHeight::intValue, reduced, folded) }
        LaunchedEffect(travel) {
            snapshotFlow { if (list.isScrollInProgress) null else travel.progress }.collectLatest { fraction ->
                if (fraction != null && fraction > 0f && fraction < 1f) {
                    delay(120)
                    if (!list.isScrollInProgress) launch { travel.settle(0f) }
                }
            }
        }
        val docked by remember(travel) { derivedStateOf { travel.progress >= 0.90f } }
        val compact by remember(travel) { derivedStateOf { travel.progress >= 0.62f } }
        BackHandler(enabled = front && expanded && !compact) { expanded = false }
        val coverHeight = minOf(268.dp, width * 0.58f, maxHeight * 0.40f).coerceAtLeast(148.dp)
        FluidScreen(
            title = title,
            modifier = Modifier.nestedScroll(travel),
            listState = list,
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            metrics = metrics,
            contentMaxWidth = maxContent,
            ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
            toolbar = {
                title(if (docked) FluidToolbarTitleMode.Inline else FluidToolbarTitleMode.None)
                button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh,
                    placement = FluidToolbarPlacement.Leading)
                item("account-profile", label = profileLabel, placement = FluidToolbarPlacement.PinnedTrailing,
                    priority = FluidToolbarPriority.High, onClick = onProfile) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(FluidIcons.Person, null, Modifier.size(22.dp).graphicsLayer {
                            alpha = 1f - travel.progress.ramp(0.38f, 0.64f)
                        })
                        ProfileFace(name, identity, avatar ?: cover, DockSize, Modifier.testTag("account-avatar-docked").graphicsLayer {
                            alpha = travel.progress.ramp(0.46f, 0.7f)
                        })
                    }
                }
            },
        ) {
            // Tutta la pagina in un unico item (`identity` + `body`): `page.size` e `headerHeight` sono sempre noti al
            // fotogramma 0, anche con testata molto alta (copertina aperta / 200% testo) e corpo corto multi-sezione.
            item(key = "page") {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(FluidScreenDefaults.ItemSpacing),
                ) {
                    if (!folded) {
                        val expansion by animateFloatAsState(
                            if (expanded) 1f else 0f, if (reduced) snap() else FluidMotion.smooth(), label = "account-cover",
                        )
                        val artHeight = lerp(PortraitSize, coverHeight, expansion.coerceIn(0f, 1f))
                        val barRadius = FluidScreenDefaults.ControlRowHeight / 2
                        var nameHeight by remember { mutableIntStateOf(0) }
                        Column(
                            Modifier.fillMaxWidth()
                                .onSizeChanged { headerHeight.intValue = it.height }
                                .semantics { isTraversalGroup = true },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ProfileArtwork(
                                name, identity, avatar, cover, expanded, expansion, width, artHeight, compact, reduced, travel,
                            ) { if (picture) expanded = !expanded else onProfile() }
                            Column(
                                Modifier.padding(top = NameGap).widthIn(max = 520.dp)
                                    .graphicsLayer {
                                        if (!reduced) {
                                            val anchor = (artHeight + NameGap + barRadius).toPx() + nameHeight / 2f
                                            translationY = (travel.distance - anchor) * travel.progress
                                        }
                                    }
                                    .then(if (docked) Modifier.clearAndSetSemantics { } else Modifier
                                        .testTag("account-identity")
                                        .fluidPressable(onClick = onProfile, role = Role.Button, grip = FluidPressGrip.YieldsToScroll)
                                        .semantics(mergeDescendants = true) { heading() })
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    title,
                                    Modifier.onSizeChanged { nameHeight = it.height }.graphicsLayer {
                                        val fraction = travel.progress
                                        alpha = 1f - fraction.ramp(0.73f, 0.91f)
                                        if (!reduced) {
                                            scaleX = 1f - 0.24f * fraction
                                            scaleY = scaleX
                                        }
                                    },
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Column(
                                    Modifier.graphicsLayer { alpha = 1f - travel.progress.ramp(0.12f, 0.54f) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (supporting != null) Text(
                                        supporting, Modifier.padding(top = 2.dp), textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    badge()
                                }
                            }
                        }
                    }
                    body()
                }
            }
        }
    }
}

@Composable
private fun ProfileFace(name: String, identity: String, avatar: Painter?, size: Dp, modifier: Modifier) {
    FluidAvatar(
        name = name, key = identity, size = size, modifier = modifier,
        image = avatar?.let { painter ->
            { Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        },
    )
}

@Composable
private fun ProfileArtwork(
    name: String,
    identity: String,
    avatar: Painter?,
    cover: Painter?,
    expanded: Boolean,
    expansion: Float,
    width: Dp,
    height: Dp,
    compact: Boolean,
    reduced: Boolean,
    travel: ProfileTravel,
    onTap: () -> Unit,
) {
    val picture = avatar != null || cover != null
    val label = stringResource(if (expanded) R.string.acct_cover_close else R.string.acct_cover_open)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val liquid = !reduced && Build.VERSION.SDK_INT >= 31 && rememberFluidGlassAmbient().allowed
    val amount = expansion.coerceIn(0f, 1f)
    val bleed = (FluidScreenDefaults.topBarHeight() + 80.dp) * amount
    val artWidth = lerp(PortraitSize, width, amount)
    val lens = FluidScreenDefaults.ControlRowHeight
    val target = width / 2 - FluidMetrics.ScreenEdgeMargin - lens / 2
    val accent = fluidIdentityColor(identity)
    val colors = MaterialTheme.colorScheme
    val artwork = cover ?: avatar
    val touch = if (compact) Modifier.clearAndSetSemantics { } else Modifier
        // Senza foto fa quello che fa il nome, subito sotto: TalkBack ne legge uno solo.
        .then(if (picture) Modifier.testTag("account-avatar").semantics { contentDescription = label; traversalIndex = 1f }
            else Modifier.clearAndSetSemantics { testTag = "account-avatar" })
        .fluidPressable(onClick = onTap, role = Role.Button, grip = FluidPressGrip.YieldsToScroll, pressedScale = if (picture) 1f else 0.96f)
    Box(
        Modifier.fillMaxWidth().height(height),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.requiredSize(artWidth, height).then(touch), contentAlignment = Alignment.Center) {
            if (amount > 0f) {
                val corners = lerp(PortraitSize / 2, 0.dp, amount)
                Box(
                    Modifier.requiredSize(artWidth, height + bleed).offset(y = -bleed / 2)
                        .graphicsLayer {
                            alpha = amount * (1f - travel.progress.ramp(0f, 0.60f))
                            shape = RoundedCornerShape(corners)
                            clip = true
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                        .drawWithCache {
                            val fade = Brush.verticalGradient(
                                0f to Color.Black, 0.20f to Color.Black.copy(alpha = 0.91f),
                                0.50f to Color.Black.copy(alpha = 0.5f), 0.80f to Color.Black.copy(alpha = 0.09f),
                                1f to Color.Transparent, startY = size.height - height.toPx() * 0.48f,
                            )
                            val ground = Brush.linearGradient(listOf(accent, colors.primary, colors.tertiary))
                            val contrast = Brush.verticalGradient(
                                listOf(colors.surface.copy(alpha = 0.56f), Color.Transparent),
                                startY = 80.dp.toPx() * amount, endY = bleed.toPx() + height.toPx() * 0.28f,
                            )
                            val light = Brush.radialGradient(
                                listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                                center = Offset(size.width * 0.28f, size.height * 0.72f),
                                radius = size.maxDimension * 0.72f,
                            )
                            onDrawWithContent {
                                drawRect(ground)
                                drawRect(light)
                                drawContent()
                                drawRect(contrast)
                                drawRect(fade, blendMode = BlendMode.DstIn)
                            }
                        },
                ) {
                    if (artwork != null) Image(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            ProfileFace(
                name, identity, avatar ?: cover, PortraitSize,
                Modifier.graphicsLayer {
                    val flight = travel.progress.ramp(0f, 0.68f)
                    val path = flight * flight * (3f - 2f * flight)
                    val fullImage = if (artwork != null) amount else 0f
                    alpha = (1f - flight.ramp(0.68f, 1f)) * (1f - fullImage * (1f - flight.ramp(0f, 0.4f)))
                    if (!reduced) {
                        val stretch = if (liquid) 0.075f * 4f * path * (1f - path) else 0f
                        val scale = 1f + 0.18f * amount * (1f - path) - (1f - DockSize / PortraitSize) * path
                        scaleX = scale * (1f + stretch)
                        scaleY = scale * (1f - stretch)
                        translationX = direction * target.toPx() * path * (2f - path)
                        translationY = (travel.distance * 0.68f - (height + lens).toPx() / 2 * flight) * flight
                    }
                }.border(2.dp, Color.White.copy(alpha = 0.36f), CircleShape),
            )
        }
    }
}
