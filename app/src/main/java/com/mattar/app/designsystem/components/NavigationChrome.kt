package com.mattar.app.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.model.AppTab

private fun AppTab.navigationIcon(selected: Boolean): ImageVector = when (this) {
    AppTab.Home -> if (selected) MaterialSymbols.HomeFilled else MaterialSymbols.Home
    AppTab.Create -> if (selected) MaterialSymbols.AddCircleFilled else MaterialSymbols.AddCircle
    AppTab.Files -> if (selected) MaterialSymbols.FilesFilled else MaterialSymbols.Files
    AppTab.Tools -> if (selected) MaterialSymbols.BuildFilled else MaterialSymbols.Build
}

@Composable
private fun MattarNavDestinationItem(
    tab: AppTab,
    isSelected: Boolean,
    pillMinWidth: Dp,
    pillMaxWidth: Dp,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val icon = tab.navigationIcon(isSelected)

    // elongating tonal pill animation:
    // Expands to the full capsule on selection or press, honoring LocalReducedMotion.
    val reducedMotion = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val pillWidthDp = if (reducedMotion) {
        if (isSelected || isPressed) pillMaxWidth else pillMinWidth
    } else {
        val minWidthValue = pillMinWidth.value
        val maxWidthValue = pillMaxWidth.value
        val pillWidthAnim = remember { Animatable(if (isSelected) maxWidthValue else minWidthValue) }
        val fastSpatial = motion.fastSpatialSpec<Float>()
        val defaultSpatial = motion.defaultSpatialSpec<Float>()
        LaunchedEffect(isSelected, isPressed, minWidthValue, maxWidthValue) {
            when {
                isPressed -> {
                    pillWidthAnim.animateTo(
                        targetValue = maxWidthValue,
                        animationSpec = fastSpatial,
                    )
                }
                isSelected -> {
                    if (pillWidthAnim.value < minWidthValue + 4f) {
                        pillWidthAnim.snapTo(minWidthValue)
                    }
                    pillWidthAnim.animateTo(
                        targetValue = maxWidthValue,
                        animationSpec = defaultSpatial,
                    )
                }
                else -> {
                    pillWidthAnim.animateTo(
                        targetValue = minWidthValue,
                        animationSpec = fastSpatial,
                    )
                }
            }
        }
        pillWidthAnim.value.dp
    }

    val pillColor by animateColorAsState(
        targetValue = when {
            isSelected && isPressed -> scheme.secondaryContainer.copy(alpha = 0.88f)
            isSelected -> scheme.secondaryContainer
            else -> Color.Transparent
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "nav_pill_color_${tab.name}",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            isSelected -> scheme.onSecondaryContainer
            isPressed -> scheme.onSurface
            else -> scheme.onSurfaceVariant
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "nav_icon_tint_${tab.name}",
    )
    val labelColor by animateColorAsState(
        targetValue = if (isSelected || isPressed) scheme.onSurface else scheme.onSurfaceVariant,
        animationSpec = motion.fastEffectsSpec(),
        label = "nav_label_color_${tab.name}",
    )

    Column(
        modifier = modifier.selectable(
            selected = isSelected,
            interactionSource = interactionSource,
            indication = null,
            role = Role.Tab,
            onClick = onSelect,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = pillMaxWidth, height = 32.dp)
                .clip(CircleShape)
                .indication(
                    interactionSource = interactionSource,
                    indication = androidx.compose.foundation.LocalIndication.current,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isSelected || pillColor.alpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .width(pillWidthDp)
                        .height(32.dp)
                        .clip(CircleShape)
                        .background(pillColor),
                )
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = labelColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Bottom Navigation Bar with pill active indicator and dynamic theming:
 * - Compact 64.dp content row sitting directly above the system gesture bar (`navigationBarsPadding()`).
 * - Uses Filled Material Symbols (`HomeFilled`, `AddCircleFilled`, `FilesFilled`/`FolderFilled`, `BuildFilled`)
 *   when selected and Outlined symbols when unselected.
 * - Features the elongating tonal pill animation: when a tab button is pressed or
 *   selected, the tonal indicator (`MaterialTheme.colorScheme.secondaryContainer`) starts compact (`18.dp`) and elongates smoothly
 *   with expressive spring physics (`dampingRatio = 0.64f`, `stiffness = Spring.StiffnessMediumLow`)
 *   to the full `64.dp x 32.dp` capsule.
 */
@Composable
fun MattarBottomBar(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                isTraversalGroup = true
                traversalIndex = 10f
            },
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .heightIn(min = 80.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceAround,
        ) {
            AppTab.entries.forEach { tab ->
                MattarNavDestinationItem(
                    tab = tab,
                    isSelected = selected == tab,
                    pillMinWidth = 24.dp,
                    pillMaxWidth = 64.dp,
                    onSelect = { onSelect(tab) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 68.dp),
                )
            }
        }
    }
}

/**
 * Navigation Rail for Medium/Expanded screens (foldables, tablets, landscape).
 * Mirrors [MattarBottomBar] with Filled vs. Outlined Material Symbols and spring-animated secondaryContainer pills.
 */
@Composable
fun MattarNavigationRail(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val railScrollState = rememberScrollState()
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 84.dp, max = 140.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = -5f
            },
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                .widthIn(min = 84.dp, max = 140.dp)
                .alwaysVerticalStretchOverscroll {
                    railScrollState.canScrollForward || railScrollState.canScrollBackward
                }
                .verticalScroll(railScrollState)
                .padding(vertical = 16.dp, horizontal = 8.dp)
                .selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            AppTab.entries.forEach { tab ->
                MattarNavDestinationItem(
                    tab = tab,
                    isSelected = selected == tab,
                    pillMinWidth = 24.dp,
                    pillMaxWidth = 56.dp,
                    onSelect = { onSelect(tab) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(vertical = 6.dp)
                        .testTag("nav_rail_${tab.name.lowercase()}"),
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
        modifier = if (equalWeight) modifier.fillMaxWidth() else modifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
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
                        onCheckedChange = { if (enabled) onSelect(index) },
                        modifier = baseModifier.semantics { this.selected = selected }.then(itemModifier(index, item)),
                        enabled = enabled,
                        shapes = shapes,
                        colors = toggleColors,
                        contentPadding = itemContentPadding,
                    ) {
                        itemContent(index, item, selected)
                    }
                },
                menuContent = { state ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                            if (enabled) {
                                onSelect(index)
                            }
                            state.dismiss()
                        },
                        enabled = enabled,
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

/**
 * Connected Button Group switcher for bottom sheets and studio panels.
 */
@Composable
fun SegmentedTabSwitch(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    itemTestTag: ((Int, String) -> String)? = null,
    enabled: Boolean = true,
) {
    ConnectedButtonGroup(
        options = tabs,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        itemTestTag = itemTestTag,
        enabled = enabled,
    )
}
