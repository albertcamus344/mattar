package com.mattar.app.designsystem.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mattar.app.R
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Applies the unified Android-default predictive back scale and horizontal shift transform
 * derived from [MattarMotion.predictiveBackVisualState].
 */
fun Modifier.predictiveBackTransform(
    progressProvider: () -> Float,
    swipeEdgeProvider: () -> Int,
): Modifier = graphicsLayer {
    val visualState = MattarMotion.predictiveBackVisualState(
        progress = progressProvider(),
        swipeEdge = swipeEdgeProvider(),
    )
    if (visualState.isActive) {
        if (visualState.scale != 1f) {
            scaleX = visualState.scale
            scaleY = visualState.scale
        }
        translationX = visualState.translationXDp.toPx()
    }
}

/**
 * Standard Android-default Predictive Back Container for full-screen modal/overlay surfaces:
 * Tracks live system back-swipe gestures via [PredictiveBackHandler], applying subtle decelerated
 * scale and horizontal shift aligned with `NavHost` predictive back without corner-radius or shape
 * morphing.
 */
@Composable
fun PredictiveBackContainer(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    resetOnCommit: Boolean = true,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        BackHandler(enabled = enabled, onBack = onBack)
        Box(modifier = modifier.fillMaxSize()) {
            content()
        }
        return
    }

    val progressAnim = remember { Animatable(0f) }
    var swipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val scope = rememberCoroutineScope()
    val cancelSpec = MattarMotion.PredictiveBack.cancelSpec()

    LaunchedEffect(enabled) {
        if (!enabled && progressAnim.value > 0f) {
            progressAnim.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                swipeEdge = backEvent.swipeEdge
                progressAnim.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            onBack()
            if (resetOnCommit && progressAnim.value > 0f) {
                scope.launch {
                    progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = cancelSpec,
                    )
                }
            }
        } catch (_: CancellationException) {
            scope.launch {
                progressAnim.animateTo(
                    targetValue = 0f,
                    animationSpec = cancelSpec,
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val progress = progressAnim.value.coerceIn(0f, 1f)
                if (progress > MattarMotion.PredictiveBack.ActiveThreshold) {
                    val direction = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                    translationX = size.width * direction * progress
                }
            },
    ) {
        content()
    }
}

/**
 * Spring-physics press scale modifier for smooth, tactile interaction feedback.
 * Places [clickable] BEFORE [graphicsLayer] so the Material pressed/ripple indicator fills 100% of
 * any container background placed before this modifier with zero edge gaps.
 */
fun Modifier.springClick(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val base = this.clickable(
        interactionSource = interactionSource,
        indication = androidx.compose.foundation.LocalIndication.current,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    )
    if (reducedMotion) {
        base
    } else {
        val isPressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (isPressed && enabled) pressedScale else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "mattar_spring_scale",
        )
        base.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    }
}

/**
 * Container-aware spring press modifier: wraps [graphicsLayer] OUTSIDE [clip], [background],
 * optional [border], and [clickable] so the entire button scales uniformly and the tonal pressed
 * indicator expands to the full rounded container edge without gaps.
 */
fun Modifier.springContainerClick(
    shape: androidx.compose.ui.graphics.Shape,
    color: Color,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    borderColor: Color = Color.Transparent,
    borderWidth: Dp = 0.dp,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val scaled = if (reducedMotion) {
        this
    } else {
        val isPressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (isPressed && enabled) pressedScale else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "mattar_spring_container_scale",
        )
        this.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    }
    scaled
        .clip(shape)
        .background(color)
        .let { mod ->
            if (borderWidth > 0.dp && borderColor != Color.Transparent) {
                mod.border(borderWidth, borderColor, shape)
            } else {
                mod
            }
        }
        .clickable(
            interactionSource = interactionSource,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick,
        )
}

/**
 * Container-aware spring press modifier backed by [selectable].
 */
fun Modifier.springContainerSelectable(
    selected: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    color: Color,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    borderColor: Color = Color.Transparent,
    borderWidth: Dp = 0.dp,
    role: Role? = Role.Tab,
    onClick: () -> Unit,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val scaled = if (reducedMotion) {
        this
    } else {
        val isPressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (isPressed && enabled) pressedScale else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "mattar_spring_container_selectable_scale",
        )
        this.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    }
    scaled
        .clip(shape)
        .background(color)
        .let { mod ->
            if (borderWidth > 0.dp && borderColor != Color.Transparent) {
                mod.border(borderWidth, borderColor, shape)
            } else {
                mod
            }
        }
        .selectable(
            selected = selected,
            interactionSource = interactionSource,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
}

/**
 * Marks a composable as a TalkBack heading landmark (WCAG 2.2 SC 1.3.1).
 */
fun Modifier.sectionHeading(): Modifier = semantics { heading() }

/**
 * Reusable 48.dp minimum touch-target icon action that decouples compact visual chrome
 * from an accessible 48.dp x 48.dp hit target.
 */
@Composable
fun AccessibleIconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    visualSize: Dp = 36.dp,
    iconSize: Dp = 20.dp,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(visualSize)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/**
 * Reusable 48.dp minimum touch-target color swatch circle with [Role.RadioButton] semantics
 * and explicit localized color description.
 */
@Composable
fun AccessibleColorSwatch(
    color: Color,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    visualSize: Dp = 30.dp,
    unselectedVisualSize: Dp = 26.dp,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(if (selected) visualSize else unselectedVisualSize)
                .clip(CircleShape)
                .then(
                    if (selected) {
                        Modifier.border(2.dp, scheme.primary, CircleShape)
                    } else {
                        Modifier
                    },
                )
                .padding(if (selected) 3.dp else 0.dp)
                .clip(CircleShape)
                .background(color)
                .border(
                    width = 0.75.dp,
                    color = scheme.outlineVariant.copy(alpha = 0.65f),
                    shape = CircleShape,
                ),
        )
    }
}

/**
 * Top App Bar:
 * - Left: Left-aligned, high-contrast headline title.
 * - Right: Containerless Search and Settings icon buttons, optional [extraActions], or custom [trailing] content.
 */
@Composable
fun MattarTopAppBar(
    modifier: Modifier = Modifier,
    title: String = "Mattar",
    titleFontSize: TextUnit = 26.sp,
    isScrolled: Boolean = false,
    applyStatusBarsPadding: Boolean = false,
    navigationIcon: (@Composable () -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    extraActions: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val containerColor by animateColorAsState(
        targetValue = if (isScrolled) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "mattar_top_bar_container",
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .heightIn(min = 64.dp)
                .padding(
                    start = if (navigationIcon != null) 4.dp else 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (navigationIcon != null) {
                Arrangement.spacedBy(4.dp)
            } else {
                Arrangement.SpaceBetween
            },
        ) {
            navigationIcon?.invoke()

            // Left-aligned headline title
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                fontSize = titleFontSize,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = if (trailing != null || extraActions != null || onSearchClick != null || onProfileClick != null) 12.dp else 0.dp)
                    .sectionHeading(),
            )

            // Right: Containerless Search and Settings icons
            val hasTrailingActions = trailing != null || extraActions != null || onSearchClick != null || onProfileClick != null
            if (hasTrailingActions) {
                Box {
                    if (trailing != null) {
                        trailing()
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            extraActions?.invoke()

                            if (onSearchClick != null) {
                                val searchCd = stringResource(R.string.open_search_cd)
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .springClick(role = Role.Button, onClick = onSearchClick)
                                        .semantics { contentDescription = searchCd }
                                        .testTag("global_search_button"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }

                            if (onProfileClick != null) {
                                val settingsCd = stringResource(R.string.open_settings_cd)
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .springClick(role = Role.Button, onClick = onProfileClick)
                                        .semantics {
                                            contentDescription = settingsCd
                                        }
                                        .testTag("profile_settings_button"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Settings,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Generalized Material 3 Contextual Selection Top App Bar with a customizable trailing [actions] slot.
 *
 * Enforces the shared full-width 64dp `secondaryContainer` surface, clear-selection button, and
 * selection count header across Files, Home, Select files, and Trash.
 */
@Composable
fun ContextualTopBar(
    selectedCount: Int,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
    interceptBack: Boolean = true,
    actions: @Composable RowScope.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        BackHandler(enabled = interceptBack && selectedCount > 0) {
            onClearSelection()
        }
    } else {
        PredictiveBackHandler(enabled = interceptBack && selectedCount > 0) { progressFlow ->
            try {
                progressFlow.collect { }
                onClearSelection()
            } catch (_: CancellationException) {
                // Back gesture cancelled; keep current selection.
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onClearSelection,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Close,
                        contentDescription = stringResource(R.string.chrome_clear_selection_cd),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Text(
                    text = stringResource(R.string.components_selected_count, selectedCount),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = actions,
            )
        }
    }
}

/**
 * Material 3 Contextual Selection Top App Bar for multi-document batch operations.
 * Automatically intercepts the system back gesture via [PredictiveBackHandler] (or [BackHandler]
 * when reduced motion is active) to exit selection mode cleanly.
 */
@Composable
fun ContextualTopBar(
    selectedCount: Int,
    totalCount: Int,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier,
    onMergeSelected: (() -> Unit)? = null,
    onMoveSelected: (() -> Unit)? = null,
    onShareSelected: (() -> Unit)? = null,
) {
    var overflowOpen by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val showSecondaryActionsInline = maxWidth >= 440.dp
        ContextualTopBar(
            selectedCount = selectedCount,
            onClearSelection = onClearSelection,
        ) {
            IconButton(
                onClick = onSelectAll,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.SelectAll,
                    contentDescription = stringResource(
                        if (selectedCount == totalCount) {
                            R.string.chrome_deselect_all_documents_cd
                        } else {
                            R.string.chrome_select_all_documents_cd
                        },
                    ),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (showSecondaryActionsInline && onMergeSelected != null && selectedCount >= 2) {
                IconButton(
                    onClick = onMergeSelected,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.MergeType,
                        contentDescription = stringResource(R.string.chrome_merge_selected_pdfs_cd),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (showSecondaryActionsInline && onMoveSelected != null && selectedCount >= 1) {
                IconButton(
                    onClick = onMoveSelected,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.DriveFileMove,
                        contentDescription = stringResource(R.string.chrome_move_selected_files_cd),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (onShareSelected != null && selectedCount >= 1) {
                IconButton(
                    onClick = onShareSelected,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Share,
                        contentDescription = pluralStringResource(
                            R.plurals.components_share_selected_documents_cd,
                            selectedCount,
                        ),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (selectedCount >= 1) {
                Box {
                    IconButton(
                        onClick = { overflowOpen = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.MoreVert,
                            contentDescription = stringResource(R.string.chrome_more_selected_actions_cd),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    MattarDropdownMenu(
                        expanded = overflowOpen,
                        onDismissRequest = { overflowOpen = false },
                        modifier = Modifier.widthIn(min = 224.dp),
                    ) {
                        if (onMergeSelected != null && !showSecondaryActionsInline && selectedCount >= 2) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.components_merge_selected), color = MaterialTheme.colorScheme.onSurface) },
                                onClick = {
                                    overflowOpen = false
                                    onMergeSelected()
                                },
                            )
                        }

                        if (onMoveSelected != null && !showSecondaryActionsInline && selectedCount >= 1) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.components_move_to_folder), color = MaterialTheme.colorScheme.onSurface) },
                                onClick = {
                                    overflowOpen = false
                                    onMoveSelected()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.components_remove), color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                overflowOpen = false
                                onDeleteSelected()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared 56dp pill search bar used across Global Search and Select files.
 */
@Composable
fun MattarSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onBackClick: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    backContentDescription: String = "Back",
    clearContentDescription: String = "Clear search query",
    backButtonTestTag: String? = null,
    inputTestTag: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    showTrailingSearchIcon: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBackClick,
                modifier = Modifier
                    .size(48.dp)
                    .then(if (backButtonTestTag != null) Modifier.testTag(backButtonTestTag) else Modifier),
            ) {
                Icon(
                    imageVector = MaterialSymbols.ArrowBack,
                    contentDescription = backContentDescription,
                    tint = scheme.onSurface,
                )
            }

            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = scheme.onSurface,
                ),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier
                    .weight(1f)
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .padding(horizontal = 6.dp)
                    .then(if (inputTestTag != null) Modifier.testTag(inputTestTag) else Modifier),
                decorationBox = { innerTextField ->
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                },
            )

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Close,
                        contentDescription = clearContentDescription,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else if (showTrailingSearchIcon) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Search,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * Shared 56dp Open PDF Floating Action Button using [MaterialSymbols.FolderOpen] across Files and Select files.
 */
@Composable
fun DocumentOpenFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier
            .size(56.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 2f
            }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 6.dp,
            pressedElevation = 10.dp,
        ),
    ) {
        Icon(
            imageVector = MaterialSymbols.FolderOpen,
            contentDescription = stringResource(R.string.chrome_open_pdf_device_cd),
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Ensures standard Android stretch overscroll is available even when a scrollable page's content
 * fits within the viewport (`canScroll() == false`).
 *
 * Inner Compose scrollables (`LazyColumn`, `LazyVerticalGrid`, `verticalScroll`) consume vertical
 * pointer drags even when they cannot scroll and forward unconsumed deltas up the nested-scroll
 * hierarchy while skipping their own `OverscrollEffect`. Intercepting those unconsumed nested
 * scroll and fling deltas here drives Android's native stretch `OverscrollEffect` cleanly whenever
 * the inner container cannot scroll, without interfering when it can.
 */
@Composable
fun Modifier.alwaysVerticalStretchOverscroll(
    allowDownwardOverscroll: Boolean = true,
    canScroll: () -> Boolean,
): Modifier {
    val overscrollEffect = rememberOverscrollEffect() ?: return this
    val latestCanScroll by rememberUpdatedState(canScroll)
    val latestAllowDownward by rememberUpdatedState(allowDownwardOverscroll)
    val connection = remember(overscrollEffect) {
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!latestCanScroll() && overscrollEffect.isInProgress && available.y != 0f) {
                    val vertical = Offset(0f, available.y)
                    val effectConsumed = overscrollEffect.applyToScroll(vertical, source) { Offset.Zero }
                    return Offset(0f, effectConsumed.y)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!latestCanScroll() && available.y != 0f) {
                    if (!latestAllowDownward && available.y > 0f && !overscrollEffect.isInProgress) {
                        return Offset.Zero
                    }
                    val vertical = Offset(0f, available.y)
                    val effectConsumed = overscrollEffect.applyToScroll(vertical, source) { Offset.Zero }
                    return Offset(0f, effectConsumed.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity {
                if (available.y == 0f && !overscrollEffect.isInProgress) {
                    return Velocity.Zero
                }
                if (!latestCanScroll() || overscrollEffect.isInProgress) {
                    if (!latestAllowDownward && available.y > 0f && !overscrollEffect.isInProgress) {
                        return Velocity.Zero
                    }
                    val wasInProgress = overscrollEffect.isInProgress
                    val vertical = Velocity(0f, available.y)
                    overscrollEffect.applyToFling(vertical) { Velocity.Zero }
                    // Only report consumption when releasing an active overscroll stretch so
                    // parent nested-scroll containers (e.g. expanding headers, sheet dismiss)
                    // still receive unconsumed velocities.
                    return if (wasInProgress && (latestAllowDownward || available.y <= 0f)) {
                        vertical
                    } else {
                        Velocity.Zero
                    }
                }
                return Velocity.Zero
            }
        }
    }
    return this
        .overscroll(overscrollEffect)
        .nestedScroll(connection)
}
