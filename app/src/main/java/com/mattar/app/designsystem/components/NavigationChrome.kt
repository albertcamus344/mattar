package com.mattar.app.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.model.AppTab

private fun AppTab.navigationIcon(selected: Boolean): ImageVector = when (this) {
    AppTab.Home -> if (selected) MaterialSymbols.HomeFilled else MaterialSymbols.Home
    AppTab.Create -> if (selected) MaterialSymbols.AddCircleFilled else MaterialSymbols.AddCircle
    AppTab.Files -> if (selected) MaterialSymbols.FilesFilled else MaterialSymbols.Files
    AppTab.Tools -> if (selected) MaterialSymbols.BuildFilled else MaterialSymbols.Build
}

/**
 * Material 3 Bottom Navigation Bar with filled/outlined Material Symbols and dynamic theming.
 */
@Composable
fun MattarBottomBar(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = scheme.onSecondaryContainer,
        selectedTextColor = scheme.onSurface,
        indicatorColor = scheme.secondaryContainer,
        unselectedIconColor = scheme.onSurfaceVariant,
        unselectedTextColor = scheme.onSurfaceVariant,
    )
    NavigationBar(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                isTraversalGroup = true
                traversalIndex = 10f
            },
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        windowInsets = NavigationBarDefaults.windowInsets.union(
            WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
        ),
    ) {
        AppTab.entries.forEach { tab ->
            val isSelected = selected == tab
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelect(tab) },
                icon = {
                    Icon(
                        imageVector = tab.navigationIcon(isSelected),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                label = {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                },
                colors = itemColors,
            )
        }
    }
}

/**
 * Material 3 Navigation Rail for Medium/Expanded screens (foldables, tablets, landscape).
 */
@Composable
fun MattarNavigationRail(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val railScrollState = rememberScrollState()
    val itemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = scheme.onSecondaryContainer,
        selectedTextColor = scheme.onSurface,
        indicatorColor = scheme.secondaryContainer,
        unselectedIconColor = scheme.onSurfaceVariant,
        unselectedTextColor = scheme.onSurfaceVariant,
    )
    NavigationRail(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 84.dp, max = 140.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = -5f
            },
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .alwaysVerticalStretchOverscroll {
                    railScrollState.canScrollForward || railScrollState.canScrollBackward
                }
                .verticalScroll(railScrollState)
                .padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            AppTab.entries.forEach { tab ->
                val isSelected = selected == tab
                NavigationRailItem(
                    selected = isSelected,
                    onClick = { onSelect(tab) },
                    modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}"),
                    icon = {
                        Icon(
                            imageVector = tab.navigationIcon(isSelected),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    label = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    },
                    colors = itemColors,
                )
            }
        }
    }
}

/**
 * Shared Connected Button Group built on native [ButtonGroup] and
 * [ToggleButton] APIs, encapsulating `@OptIn(ExperimentalMaterial3ExpressiveApi::class)` in the
 * design system layer.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ConnectedButtonGroup(
    items: List<T>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    equalWeight: Boolean = true,
    itemContentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
    itemModifier: (Int, T) -> Modifier = { _, _ -> Modifier },
    itemLabel: (Int, T) -> String = { idx, item -> item.toString().ifBlank { "Option ${idx + 1}" } },
    enabled: Boolean = true,
    itemEnabled: (Int, T) -> Boolean = { _, _ -> true },
    itemContent: @Composable RowScope.(index: Int, item: T, selected: Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val toggleColors = ToggleButtonDefaults.toggleButtonColors(
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurfaceVariant,
        checkedContainerColor = scheme.secondaryContainer,
        checkedContentColor = scheme.onSecondaryContainer,
    )
    val leadingShapes = ButtonGroupDefaults.connectedLeadingButtonShapes()
    val middleShapes = ButtonGroupDefaults.connectedMiddleButtonShapes()
    val trailingShapes = ButtonGroupDefaults.connectedTrailingButtonShapes()
    ButtonGroup(
        overflowIndicator = { menuState ->
            ButtonGroupDefaults.OverflowIndicator(menuState = menuState)
        },
        modifier = (if (equalWeight) modifier.fillMaxWidth() else modifier).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            val effectiveEnabled = enabled && itemEnabled(index, item)
            val shapes = when {
                items.size == 1 -> leadingShapes
                index == 0 -> leadingShapes
                index == items.lastIndex -> trailingShapes
                else -> middleShapes
            }
            val label = itemLabel(index, item)
            customItem(
                buttonGroupContent = {
                    val baseModifier = if (equalWeight) {
                        Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    } else {
                        Modifier.defaultMinSize(minHeight = 48.dp)
                    }
                    ToggleButton(
                        checked = selected,
                        onCheckedChange = { if (effectiveEnabled) onSelect(index) },
                        modifier = baseModifier.then(itemModifier(index, item)),
                        enabled = effectiveEnabled,
                        shapes = shapes,
                        colors = toggleColors,
                        contentPadding = itemContentPadding,
                    ) {
                        itemContent(index, item, selected)
                    }
                },
                menuContent = { state ->
                    MattarSelectableMenuItem(
                        text = label,
                        selected = selected,
                        enabled = effectiveEnabled,
                        onClick = {
                            if (effectiveEnabled) {
                                onSelect(index)
                            }
                            state.dismiss()
                        },
                    )
                },
            )
        }
    }
}

/**
 * Text-based Connected Button Group for settings, sheets, and studio panels.
 */
@Composable
fun ConnectedButtonGroup(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    itemTestTag: ((Int, String) -> String)? = null,
    enabled: Boolean = true,
    itemEnabled: ((Int, String) -> Boolean)? = null,
) {
    ConnectedButtonGroup(
        items = options,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        equalWeight = true,
        itemModifier = { index, label ->
            val tag = itemTestTag?.invoke(index, label)
            if (tag != null) Modifier.testTag(tag) else Modifier
        },
        itemLabel = { _, label -> label },
        enabled = enabled,
        itemEnabled = { index, label -> itemEnabled?.invoke(index, label) ?: true },
    ) { _, label, selected ->
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
