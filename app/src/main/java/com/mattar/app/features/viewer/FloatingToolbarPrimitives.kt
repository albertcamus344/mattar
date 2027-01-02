package com.mattar.app.features.viewer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.springContainerSelectable
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope

internal val FloatingToolbarItemSize: Dp = 48.dp
internal val FloatingToolbarItemSpacing: Dp = 2.dp
internal val FloatingToolbarInnerHorizontalPadding: Dp = 2.dp
internal val FloatingToolbarPillPadding: PaddingValues = PaddingValues(horizontal = 4.dp, vertical = 5.dp)

/**
 * Computes the exact scrollable max width for a floating toolbar strip displaying
 * [visibleIconCount] 48dp items with 2dp spacing and 2dp inner horizontal padding on each side:
 * - 4 visible icons -> 202.dp (`4 * 48 + 3 * 2 + 4`)
 * - 5 visible icons -> 252.dp (`5 * 48 + 4 * 2 + 4`)
 */
internal fun floatingToolbarStripMaxWidth(visibleIconCount: Int): Dp {
    val count = visibleIconCount.coerceAtLeast(1)
    return FloatingToolbarItemSize * count +
        FloatingToolbarItemSpacing * (count - 1) +
        FloatingToolbarInnerHorizontalPadding * 2
}

/**
 * Shared scrollable strip for floating editor toolbars (`AnnotateToolStrip`,
 * `ImageSelectionActionBar`). Enforces consistent 2dp inner horizontal padding, 2dp item spacing,
 * and bounded scrollable width so circular selection rings never clip at strip edges.
 */
@Composable
internal fun FloatingToolbarScrollableStrip(
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .widthIn(max = maxWidth)
            .horizontalScroll(scrollState)
            .padding(horizontal = FloatingToolbarInnerHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FloatingToolbarItemSpacing),
        content = content,
    )
}

/**
 * Shared circular tonal toolbar button with a 48dp touch target,
 * circular tonal active state (`primaryContainer`), and `MaterialTheme.motionScheme` color
 * transitions.
 *
 * When [innerCircleSize] equals [FloatingToolbarItemSize] (48dp), uses [springContainerSelectable]
 * directly on the full 48dp touch target. When smaller (e.g. 40dp for `format_bar_more` matching
 * `StyleToggleButton`), centers the circular tonal fill inside a 48dp touch box.
 */
@Composable
internal fun CircularTonalToolbarButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String? = null,
    destructive: Boolean = false,
    colorDotArgb: Int? = null,
    role: Role = Role.Button,
    iconSize: Dp = 22.dp,
    innerCircleSize: Dp = FloatingToolbarItemSize,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val labelSuffix = tag ?: contentDescription
    val containerColor by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer else Color.Transparent,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "ctb_bg_$labelSuffix",
    )
    val baseIconColor = when {
        destructive -> scheme.error
        selected -> scheme.onPrimaryContainer
        else -> scheme.onSurfaceVariant
    }
    val iconColor by animateColorAsState(
        targetValue = if (enabled) baseIconColor else baseIconColor.copy(alpha = 0.38f),
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "ctb_fg_$labelSuffix",
    )

    val taggedModifier = if (tag != null) modifier.testTag(tag) else modifier

    if (innerCircleSize >= FloatingToolbarItemSize) {
        Box(
            modifier = taggedModifier
                .size(FloatingToolbarItemSize)
                .springContainerSelectable(
                    selected = selected,
                    shape = CircleShape,
                    color = containerColor,
                    enabled = enabled,
                    role = role,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconColor,
                modifier = Modifier.size(iconSize),
            )
            if (colorDotArgb != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 7.dp, bottom = 7.dp)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(Color(colorDotArgb or (0xFF shl 24)))
                        .border(
                            width = 1.5.dp,
                            color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
                            shape = CircleShape,
                        ),
                )
            }
        }
    } else {
        Box(
            modifier = taggedModifier
                .size(FloatingToolbarItemSize)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = role, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(innerCircleSize)
                    .clip(CircleShape)
                    .background(containerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = iconColor,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

/**
 * Shared responsive container for floating editor style popovers (`AnnotateStylePopover`,
 * `SignStylePopover`). Caps height dynamically from the available viewer height above the bottom
 * editor dock and wraps content in a vertical scroll container so controls never clip on short
 * landscape or split-screen viewports.
 */
@Composable
internal fun ResponsiveStylePopoverContainer(
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    shadowElevation: Dp = 6.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val boundedMaxHeight = maxHeight.coerceAtLeast(120.dp)
    val scrollState = rememberScrollState()
    Surface(
        modifier = modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .heightIn(max = boundedMaxHeight)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 3f
            },
        shape = MaterialTheme.shapes.large,
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shadowElevation = shadowElevation,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alwaysVerticalStretchOverscroll {
                    scrollState.canScrollForward || scrollState.canScrollBackward
                }
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

/**
 * Shared floating page action pill used across annotation, text, vector,
 * markup, and read-selection overlays.
 *
 * Uses `surfaceContainerHigh`, `onSurface`, `shadowElevation = 6.dp`, `CircleShape`, and zero
 * `BorderStroke` to match the floating editor dock. Measures its actual rendered dimensions with
 * [onSizeChanged], positions itself collision-free via [computeFloatingPillPlacement], and bounds
 * its inner row with `widthIn(max = maxPillWidth)` + `horizontalScroll` so controls never clip on
 * narrow viewports or scaled fonts. An optional [trailingContent] slot remains pinned outside the
 * horizontal scroll area so primary actions (such as Delete) stay immediately reachable.
 */
@Composable
internal fun FloatingOverlayActionPill(
    anchorLeftDp: Dp,
    anchorTopDp: Dp,
    anchorWidthDp: Dp,
    anchorHeightDp: Dp,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    hostScope: PageOverlayHostScope,
    modifier: Modifier = Modifier,
    zIndex: Float = 32f,
    fallbackWidthDp: Float = 180f,
    fallbackHeightDp: Float = 52f,
    anchorStartClearanceDp: Dp = 0.dp,
    anchorTopClearanceDp: Dp = 0.dp,
    anchorEndClearanceDp: Dp = 0.dp,
    anchorBottomClearanceDp: Dp = 0.dp,
    siblingRectsDp: List<PillObstacleRectDp> = emptyList(),
    sizeKey: Any? = Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(2.dp),
    testTag: String? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val measuredSizeState = remember(sizeKey) { mutableStateOf(IntSize.Zero) }
    val currentVisibleBoundsProvider by rememberUpdatedState(hostScope.visiblePageBoundsDpProvider)
    val visibleWidthDp = currentVisibleBoundsProvider()?.width?.dp ?: pageWidthDp
    val maxPillWidth = (minOf(pageWidthDp, visibleWidthDp) - 16.dp).coerceAtLeast(120.dp)

    Surface(
        modifier = modifier
            .zIndex(zIndex)
            .offset {
                val measured = measuredSizeState.value
                val pillWidthDp = if (measured.width > 0) measured.width.toDp().value else fallbackWidthDp
                val pillHeightDp = if (measured.height > 0) measured.height.toDp().value else fallbackHeightDp
                val placement = computeFloatingPillPlacement(
                    blockLeftDp = (anchorLeftDp - anchorStartClearanceDp).value,
                    blockTopDp = (anchorTopDp - anchorTopClearanceDp).value,
                    blockWidthDp = (anchorWidthDp + anchorStartClearanceDp + anchorEndClearanceDp).value,
                    blockHeightDp = (anchorHeightDp + anchorTopClearanceDp + anchorBottomClearanceDp).value,
                    pillWidthDp = pillWidthDp,
                    pillHeightDp = pillHeightDp,
                    pageWidthDp = pageWidthDp.value,
                    pageHeightDp = pageHeightDp.value,
                    siblingRectsDp = siblingRectsDp,
                    visibleBoundsDp = currentVisibleBoundsProvider(),
                )
                IntOffset(
                    x = placement.xDp.dp.roundToPx(),
                    y = placement.yDp.dp.roundToPx(),
                )
            }
            .onSizeChanged { measuredSizeState.value = it }
            .semantics {
                isTraversalGroup = true
                traversalIndex = 2f
            }
            .pointerInput(Unit) { detectTapGestures { } }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        shape = CircleShape,
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
    ) {
        if (trailingContent == null) {
            Row(
                modifier = Modifier
                    .widthIn(max = maxPillWidth)
                    .horizontalScroll(rememberScrollState())
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = horizontalArrangement,
                content = content,
            )
        } else {
            Row(
                modifier = Modifier
                    .widthIn(max = maxPillWidth)
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = horizontalArrangement,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = horizontalArrangement,
                    content = content,
                )
                trailingContent()
            }
        }
    }
}
