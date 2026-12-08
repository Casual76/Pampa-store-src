package com.pampa.store.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pampa.store.R
import com.pampa.store.data.CatalogSort
import com.pampa.store.data.OwnershipFilter
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.sortedFor
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMotif
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidLoadingBlock
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Person
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone

/** Sentinella distinta per «Tutte le categorie», così non collide con una categoria vuota del manifest. */
private const val AllCategories = "\u0000all"

@Composable
fun CatalogScreen(
    state: StoreUiState,
    onRefresh: () -> Unit,
    onSearch: (String) -> Unit,
    onCategory: (String?) -> Unit,
    onOwnership: (OwnershipFilter) -> Unit,
    onOpenApp: (String) -> Unit,
    onLaunchApp: (String) -> Unit,
    onOpenAccount: () -> Unit = {},
) {
    val layout = LocalStoreLayout.current
    // L'ordine è un modo di guardare, non un filtro: resta della schermata (e della rotazione).
    var sort by rememberSaveable { mutableStateOf(CatalogSort.NAME) }
    val apps = remember(state.visibleApps, sort) { state.visibleApps.sortedFor(sort) }

    val ownershipLabels = OwnershipFilter.entries.associateWith { ownershipLabel(it) }
    val allCategoriesLabel = stringResource(R.string.catalog_all_categories)
    val categoryOptions = remember(state.categories, allCategoriesLabel) {
        listOf(FluidSelectOption(AllCategories, allCategoriesLabel)) +
            state.categories.map { FluidSelectOption(it, it) }
    }
    val sortOptions = CatalogSort.entries.map { option ->
        FluidSelectOption(option, sortLabel(option), supportingText = sortDetail(option))
    }
    val refreshLabel = stringResource(R.string.action_refresh_catalog)
    val accountLabel = stringResource(R.string.tab_account)

    FluidScreen(
        title = stringResource(R.string.tab_catalog),
        subtitle = stringResource(R.string.catalog_subtitle),
        titleFacets = listOf(
            pluralStringResource(R.plurals.facet_results, apps.size, apps.size),
            ownershipLabels.getValue(state.ownershipFilter),
        ),
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        contentMaxWidth = layout.contentMaxWidth,
        ambient = FluidAmbient(
            tone = FluidHeroTone.SecondaryToTertiary,
            motif = FluidHeroMotif.Cards,
        ),
        toolbar = {
            button(StoreToolbarIds.Refresh, FluidIcons.Refresh, refreshLabel, onClick = onRefresh)
            button(StoreToolbarIds.Account, FluidIcons.Person, accountLabel, onClick = onOpenAccount)
        },
    ) {
        // Il campo di vetro della pagina, con la goccia «×» che lo svuota: sta nella lista (e non nella
        // barra in basso, che è della pillola delle schede) e resta digitabile anche dai test.
        item {
            FluidTextField(
                value = state.searchQuery,
                onValueChange = onSearch,
                placeholder = stringResource(R.string.catalog_search_placeholder),
                leading = { Icon(FluidIcons.Search, contentDescription = null) },
                glass = true,
                clearDroplet = true,
                modifier = Modifier.fillMaxWidth().testTag("catalog-search"),
            )
        }
        item {
            FluidGlassTabs(
                options = OwnershipFilter.entries,
                selected = state.ownershipFilter,
                onSelect = onOwnership,
                label = { ownershipLabels.getValue(it) },
                modifier = Modifier.testTag("catalog-ownership-filter"),
            )
        }
        item {
            val category: @Composable (Modifier) -> Unit = { modifier ->
                FluidSelect(
                    options = categoryOptions,
                    selected = state.selectedCategory ?: AllCategories,
                    onSelect = { onCategory(if (it == AllCategories) null else it) },
                    label = stringResource(R.string.catalog_category),
                    enabled = state.categories.isNotEmpty(),
                    modifier = modifier.testTag("catalog-category"),
                )
            }
            val order: @Composable (Modifier) -> Unit = { modifier ->
                FluidSelect(
                    options = sortOptions,
                    selected = sort,
                    onSelect = { sort = it },
                    label = stringResource(R.string.catalog_sort),
                    modifier = modifier.testTag("catalog-sort"),
                )
            }
            // Sul tablet le due tendine stanno affiancate; sul telefono (e col testo grande) una sotto l'altra.
            if (layout.wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    category(Modifier.weight(1f))
                    order(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    category(Modifier.fillMaxWidth())
                    order(Modifier.fillMaxWidth())
                }
            }
        }

        if (state.isLoading && state.apps.isEmpty()) {
            item { FluidLoadingBlock() }
        } else if (state.error != null && state.apps.isEmpty()) {
            item {
                FluidInlineMessage(
                    title = stringResource(R.string.catalog_load_failed),
                    message = state.error,
                    tone = FluidTone.Danger,
                    onClick = onRefresh,
                    leading = { Icon(noticeIcon(FluidTone.Danger), contentDescription = null) },
                )
            }
        } else if (apps.isEmpty()) {
            item {
                FluidEmptyState(
                    title = stringResource(R.string.catalog_empty_title),
                    detail = stringResource(R.string.catalog_empty_detail),
                )
            }
        } else {
            item {
                FluidSectionHeader(
                    title = stringResource(R.string.catalog_available_apps),
                    detail = pluralStringResource(R.plurals.catalog_in_filter, apps.size, apps.size),
                )
            }
            item {
                StoreAppGroup(
                    apps = apps,
                    onOpenApp = onOpenApp,
                    modifier = Modifier.testTag("catalog-app-list"),
                    onLaunchApp = onLaunchApp,
                )
            }
        }

        state.warning?.let { warning ->
            item {
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun ownershipLabel(filter: OwnershipFilter): String = stringResource(
    when (filter) {
        OwnershipFilter.ALL -> R.string.filter_all
        OwnershipFilter.INSTALLED -> R.string.filter_installed
        OwnershipFilter.UPDATABLE -> R.string.filter_updatable
    },
)

@Composable
private fun sortLabel(sort: CatalogSort): String = stringResource(
    when (sort) {
        CatalogSort.NAME -> R.string.sort_name
        CatalogSort.UPDATES -> R.string.sort_updates
        CatalogSort.INSTALLED -> R.string.sort_installed
    },
)

@Composable
private fun sortDetail(sort: CatalogSort): String = stringResource(
    when (sort) {
        CatalogSort.NAME -> R.string.sort_name_detail
        CatalogSort.UPDATES -> R.string.sort_updates_detail
        CatalogSort.INSTALLED -> R.string.sort_installed_detail
    },
)
