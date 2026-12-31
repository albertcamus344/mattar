package com.mattar.app.features.viewer.viewport

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleIconAction
import com.mattar.app.designsystem.components.MaterialSymbols
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalScrubberRecompositionObserver = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Vertical fast-scroll scrubber with physical touch drag tracking,
 * active page HUD pill, and an expandable [PageZoomPopover] offering non-gesture
 * page stepping and zoom controls for TalkBack, Switch Access, and keyboard users.
 *
 * - Never blocks document touches outside the pill, slim right-edge rail, and active popover.
 * - Handles both pill dragging (relative delta tracking without oscillation) and
 *   track tap/drag jumps across 1..N+ page documents.
 */
@Composable
fun FastScrollScrubber(
    pageCount: Int,
    currentPage: Int,
    listState: LazyListState,
    onScrubToPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 12.dp,
    bottomInset: Dp = 92.dp,
    zoom: Float = 1f,
    onZoomIn: (() -> Unit)? = null,
    onZoomOut: (() -> Unit)? = null,
    onResetZoom: (() -> Unit)? = null,
    showPageZoomPopover: Boolean = false,
    onTogglePageZoomPopover: ((Boolean) -> Unit)? = null,
    onPageIndicatorClick: (() -> Unit)? = null,
    progressOverride: Float? = null,
    isHorizontal: Boolean = false,
    reflowFontSizeSp: Float? = null,
    onDecreaseReflowFontSize: (() -> Unit)? = null,
    onIncreaseReflowFontSize: (() -> Unit)? = null,
    onResetReflowFontSize: (() -> Unit)? = null,
) {
    if (pageCount <= 1) return

    LocalScrubberRecompositionObserver.current?.invoke()

    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val overrideAnimSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    var lastHapticPage by remember { mutableIntStateOf(-1) }
    var lastScrubbedPage by remember { mutableIntStateOf(-1) }
    val containerHeightPxState = remember { mutableIntStateOf(0) }

    val currentScrubCallback by rememberUpdatedState(onScrubToPage)
    val currentTogglePopover by rememberUpdatedState(onTogglePageZoomPopover)
    val currentPageIndicatorClick by rememberUpdatedState(onPageIndicatorClick)
    val currentShowPopover by rememberUpdatedState(showPageZoomPopover)
    val currentProgressOverrideState = rememberUpdatedState(progressOverride)

    val scrollProgress = remember(listState, pageCount) {
        derivedStateOf {
            computeScrollProgress(
                pageCount = pageCount,
                layoutInfo = listState.layoutInfo,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                canScrollBackward = listState.canScrollBackward,
                canScrollForward = listState.canScrollForward,
            )
        }
    }

    val overrideAnimatable = remember { Animatable(progressOverride?.coerceIn(0f, 1f) ?: 0f) }
    LaunchedEffect(progressOverride) {
        val target = progressOverride?.coerceIn(0f, 1f) ?: return@LaunchedEffect
        if (overrideAnimatable.value != target) {
            overrideAnimatable.animateTo(
                targetValue = target,
                animationSpec = overrideAnimSpec,
            )
        }
    }

    val readActiveProgress = remember(scrollProgress, overrideAnimatable) {
        {
            when {
                isDragging -> dragProgress
                currentProgressOverrideState.value != null -> overrideAnimatable.value
                else -> scrollProgress.value
            }
        }
    }

    val pillScale by animateFloatAsState(
        targetValue = if (isDragging) 1.06f else 1.0f,
        label = "scrubberScale",
    )

    val displayPage = if (isDragging && pageCount > 1) {
        (dragProgress * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
    } else {
        currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    }

    val pageIndicatorDesc = stringResource(R.string.page_indicator_cd, displayPage + 1, pageCount)
    val nextPageLabel = stringResource(R.string.next_page_cd)
    val prevPageLabel = stringResource(R.string.previous_page_cd)
    val zoomInLabel = stringResource(R.string.zoom_in_cd)
    val zoomOutLabel = stringResource(R.string.zoom_out_cd)
    val resetZoomLabel = stringResource(R.string.reset_zoom_cd)
    val hasReflowFontControls = reflowFontSizeSp != null &&
        (onDecreaseReflowFontSize != null || onIncreaseReflowFontSize != null || onResetReflowFontSize != null)
    val popoverControlsLabel = stringResource(
        if (hasReflowFontControls && onZoomIn == null && onZoomOut == null) {
            R.string.page_and_text_size_controls_cd
        } else {
            R.string.page_and_zoom_controls_cd
        },
    )

    val scrubberCustomActions = remember(
        displayPage,
        pageCount,
        zoom,
        onZoomIn,
        onZoomOut,
        onResetZoom,
        onTogglePageZoomPopover,
        showPageZoomPopover,
        nextPageLabel,
        prevPageLabel,
        zoomInLabel,
        zoomOutLabel,
        resetZoomLabel,
        popoverControlsLabel,
    ) {
        buildScrubberAccessibilityActions(
            displayPage = displayPage,
            pageCount = pageCount,
            zoom = zoom,
            showPageZoomPopover = showPageZoomPopover,
            onTogglePageZoomPopover = onTogglePageZoomPopover,
            onScrubToPage = currentScrubCallback,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetZoom = onResetZoom,
            nextPageLabel = nextPageLabel,
            prevPageLabel = prevPageLabel,
            zoomInLabel = zoomInLabel,
            zoomOutLabel = zoomOutLabel,
            resetZoomLabel = resetZoomLabel,
            popoverControlsLabel = popoverControlsLabel,
        )
    }

    if (isHorizontal) {
        HorizontalFastScrollScrubber(
            pageCount = pageCount,
            displayPage = displayPage,
            progress = readActiveProgress(),
            isDragging = isDragging,
            pillScale = pillScale,
            bottomInset = bottomInset,
            zoom = zoom,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetZoom = onResetZoom,
            reflowFontSizeSp = reflowFontSizeSp,
            onDecreaseReflowFontSize = onDecreaseReflowFontSize,
            onIncreaseReflowFontSize = onIncreaseReflowFontSize,
            onResetReflowFontSize = onResetReflowFontSize,
            showPageZoomPopover = showPageZoomPopover,
            onTogglePageZoomPopover = onTogglePageZoomPopover,
            onPageIndicatorClick = onPageIndicatorClick,
            pageIndicatorDesc = pageIndicatorDesc,
            popoverControlsLabel = popoverControlsLabel,
            customActions = scrubberCustomActions,
            onDragProgressChange = { active, fraction ->
                isDragging = active
                if (active) {
                    dragProgress = fraction
                    val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                    if (targetPage != lastHapticPage) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        lastHapticPage = targetPage
                    }
                    if (targetPage != lastScrubbedPage) {
                        lastScrubbedPage = targetPage
                        currentScrubCallback(targetPage)
                    }
                } else {
                    lastHapticPage = -1
                    lastScrubbedPage = -1
                }
            },
            onTapProgress = { fraction ->
                val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                lastScrubbedPage = targetPage
                currentScrubCallback(targetPage)
            },
            onJumpPage = { target ->
                val safe = target.coerceIn(0, pageCount - 1)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                currentScrubCallback(safe)
            },
            modifier = modifier,
        )
        return
    }

    val pillHeightPx = with(density) { 48.dp.toPx() }

    Box(
        modifier = modifier
            .padding(top = topInset, bottom = bottomInset)
            .fillMaxHeight()
            .wrapContentWidth(Alignment.End)
            .onSizeChanged { size -> containerHeightPxState.intValue = size.height }
            .semantics {
                isTraversalGroup = true
                traversalIndex = 5f
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        // Slim right-edge guide rail + touch target (only when scrollable across multiple pages)
        if (pageCount > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(24.dp)
                    .fillMaxHeight()
                    .pointerInput(pageCount) {
                        detectTapGestures { offset ->
                            val totalHeightPx = containerHeightPxState.intValue.toFloat().coerceAtLeast(1f)
                            val fraction = (offset.y / totalHeightPx).coerceIn(0f, 1f)
                            val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            lastScrubbedPage = targetPage
                            currentScrubCallback(targetPage)
                        }
                    }
                    .pointerInput(pageCount) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                isDragging = true
                                val totalHeightPx = containerHeightPxState.intValue.toFloat().coerceAtLeast(1f)
                                val fraction = (offset.y / totalHeightPx).coerceIn(0f, 1f)
                                dragProgress = fraction
                                val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                                if (targetPage != lastHapticPage) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    lastHapticPage = targetPage
                                }
                                if (targetPage != lastScrubbedPage) {
                                    lastScrubbedPage = targetPage
                                    currentScrubCallback(targetPage)
                                }
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val totalHeightPx = containerHeightPxState.intValue.toFloat().coerceAtLeast(1f)
                                val fraction = (change.position.y / totalHeightPx).coerceIn(0f, 1f)
                                dragProgress = fraction
                                val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                                if (targetPage != lastHapticPage) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    lastHapticPage = targetPage
                                }
                                if (targetPage != lastScrubbedPage) {
                                    lastScrubbedPage = targetPage
                                    currentScrubCallback(targetPage)
                                }
                            },
                            onDragEnd = {
                                isDragging = false
                                lastHapticPage = -1
                                lastScrubbedPage = -1
                            },
                            onDragCancel = {
                                isDragging = false
                                lastHapticPage = -1
                                lastScrubbedPage = -1
                            },
                        )
                    },
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 3.dp, top = 12.dp, bottom = 12.dp)
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(
                            if (isDragging) {
                                scheme.primary.copy(alpha = 0.65f)
                            } else {
                                scheme.outlineVariant.copy(alpha = 0.45f)
                            },
                            CircleShape,
                        ),
                )
            }
        }

        // The draggable Page Indicator Pill (48dp minimum touch height)
        Box(
            modifier = Modifier
                .padding(end = if (pageCount > 1) 10.dp else 12.dp)
                .offset {
                    val maxTravelPx = (containerHeightPxState.intValue.toFloat() - pillHeightPx).coerceAtLeast(1f)
                    val offsetY = if (pageCount > 1) {
                        (readActiveProgress() * maxTravelPx).roundToInt()
                    } else {
                        0
                    }
                    IntOffset(0, offsetY)
                }
                .heightIn(min = 48.dp)
                .testTag("fast_scroll_pill")
                .fastScrollPillSemantics(
                    pageIndicatorDesc = pageIndicatorDesc,
                    popoverControlsLabel = popoverControlsLabel,
                    showPageZoomPopover = showPageZoomPopover,
                    onTogglePageZoomPopover = onTogglePageZoomPopover,
                    onPageIndicatorClick = onPageIndicatorClick,
                    actions = scrubberCustomActions,
                )
                .pointerInput(pageCount, pillHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val touchSlop = viewConfiguration.touchSlop
                        var dragStarted = false
                        var totalDy = 0f
                        val startProgress = readActiveProgress()

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val delta = change.positionChange()
                            if (abs(delta.y) > 0f || abs(delta.x) > 0f) {
                                totalDy += delta.y
                                if (!dragStarted && pageCount > 1 && abs(totalDy) >= touchSlop) {
                                    dragStarted = true
                                    isDragging = true
                                }
                                if (dragStarted) {
                                    change.consume()
                                    val maxTravelPx = (containerHeightPxState.intValue.toFloat() - pillHeightPx).coerceAtLeast(1f)
                                    val fraction = (startProgress + totalDy / maxTravelPx).coerceIn(0f, 1f)
                                    dragProgress = fraction
                                    val targetPage = (fraction * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
                                    if (targetPage != lastHapticPage) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        lastHapticPage = targetPage
                                    }
                                    if (targetPage != lastScrubbedPage) {
                                        lastScrubbedPage = targetPage
                                        currentScrubCallback(targetPage)
                                    }
                                }
                            }
                        }

                        if (dragStarted) {
                            isDragging = false
                            lastHapticPage = -1
                            lastScrubbedPage = -1
                        } else {
                            val togglePopover = currentTogglePopover
                            if (togglePopover != null) {
                                togglePopover(!currentShowPopover)
                            } else {
                                currentPageIndicatorClick?.invoke()
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .scale(pillScale)
                    .shadow(
                        elevation = if (isDragging || showPageZoomPopover) 12.dp else 6.dp,
                        shape = CircleShape,
                        clip = false,
                    ),
                shape = CircleShape,
                color = if (isDragging || showPageZoomPopover) scheme.primaryContainer else scheme.surfaceContainerHighest.copy(alpha = 0.96f),
                contentColor = if (isDragging || showPageZoomPopover) scheme.onPrimaryContainer else scheme.onSurface,
            ) {
                Box(
                    modifier = Modifier.padding(
                        horizontal = if (pageCount > 1) 12.dp else 14.dp,
                        vertical = 8.dp,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${displayPage + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (isDragging || showPageZoomPopover) scheme.onPrimaryContainer else scheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Expandable Page & Zoom Popover (accessible single-tap alternative to drag scrubbing & pinch-zoom)
        AnimatedVisibility(
            visible = showPageZoomPopover && onTogglePageZoomPopover != null,
            enter = fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleIn(initialScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
            exit = fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleOut(targetScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 14.dp),
        ) {
            PageZoomPopover(
                currentPage = displayPage,
                pageCount = pageCount,
                zoom = zoom,
                onScrubToPage = onScrubToPage,
                onZoomIn = onZoomIn,
                onZoomOut = onZoomOut,
                onResetZoom = onResetZoom,
                reflowFontSizeSp = reflowFontSizeSp,
                onDecreaseReflowFontSize = onDecreaseReflowFontSize,
                onIncreaseReflowFontSize = onIncreaseReflowFontSize,
                onResetReflowFontSize = onResetReflowFontSize,
                onPageIndicatorClick = onPageIndicatorClick?.let { jumpClick ->
                    {
                        onTogglePageZoomPopover?.invoke(false)
                        jumpClick()
                    }
                },
            )
        }
    }
}

/**
 * Compact popover providing accessible single-tap and slider alternatives
 * to vertical fast-scroll dragging and two-finger pinch-to-zoom. All controls meet 48dp touch targets.
 */
@Composable
fun PageZoomPopover(
    currentPage: Int,
    pageCount: Int,
    zoom: Float,
    onScrubToPage: (Int) -> Unit,
    onZoomIn: (() -> Unit)?,
    onZoomOut: (() -> Unit)?,
    onResetZoom: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onPageIndicatorClick: (() -> Unit)? = null,
    reflowFontSizeSp: Float? = null,
    onDecreaseReflowFontSize: (() -> Unit)? = null,
    onIncreaseReflowFontSize: (() -> Unit)? = null,
    onResetReflowFontSize: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val zoomPercent = (zoom * 100f).roundToInt().coerceAtLeast(1)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Surface(
        modifier = modifier
            .widthIn(min = 248.dp, max = 304.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 4f
            }
            .testTag("page_zoom_popover"),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainerHighest,
        contentColor = scheme.onSurface,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Row 1: Page stepper (< | page / count + Slider | >)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AccessibleIconAction(
                    icon = MaterialSymbols.ChevronLeft,
                    contentDescription = stringResource(R.string.previous_page_cd),
                    onClick = { if (currentPage > 0) onScrubToPage(currentPage - 1) },
                    enabled = currentPage > 0,
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .testTag("popover_prev_page"),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (onPageIndicatorClick != null) {
                        val goToPageDesc = "Go to page, currently ${currentPage + 1} of $pageCount"
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onPageIndicatorClick)
                                .padding(horizontal = 12.dp)
                                .testTag("popover_go_to_page")
                                .clearAndSetSemantics {
                                    contentDescription = goToPageDesc
                                    role = Role.Button
                                    onClick(label = "Go to page") {
                                        onPageIndicatorClick()
                                        true
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${currentPage + 1} / $pageCount",
                                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                                maxLines = 1,
                            )
                        }
                    } else {
                        Text(
                            text = "${currentPage + 1} / $pageCount",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                        )
                    }
                    if (pageCount > 1) {
                        val sliderDesc = stringResource(R.string.page_slider_cd, currentPage + 1, pageCount)
                        Slider(
                            value = currentPage.toFloat(),
                            onValueChange = { onScrubToPage(it.roundToInt().coerceIn(0, pageCount - 1)) },
                            valueRange = 0f..(pageCount - 1).toFloat(),
                            steps = (pageCount - 2).coerceAtLeast(0),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = sliderDesc }
                                .testTag("popover_page_slider"),
                        )
                    }
                }
                AccessibleIconAction(
                    icon = MaterialSymbols.ChevronRight,
                    contentDescription = stringResource(R.string.next_page_cd),
                    onClick = { if (currentPage < pageCount - 1) onScrubToPage(currentPage + 1) },
                    enabled = currentPage < pageCount - 1,
                    modifier = Modifier.testTag("popover_next_page"),
                )
            }

            // Row 2: Segmented zoom pill (- | 100% | +) or Reflow text-size stepper (- | 18 sp | +)
            val hasZoomControls = onZoomIn != null || onZoomOut != null || onResetZoom != null
            val hasReflowFontControls = reflowFontSizeSp != null &&
                (onDecreaseReflowFontSize != null || onIncreaseReflowFontSize != null || onResetReflowFontSize != null)
            if (hasReflowFontControls && !hasZoomControls) {
                val clampedSp = com.mattar.app.model.UserProfilePreferences.clampReflowFontSizeSp(reflowFontSizeSp!!)
                val roundedSp = clampedSp.roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = scheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccessibleIconAction(
                                icon = MaterialSymbols.Remove,
                                contentDescription = stringResource(R.string.viewer_reflow_decrease_font_cd),
                                onClick = { onDecreaseReflowFontSize?.invoke() },
                                enabled = onDecreaseReflowFontSize != null &&
                                    clampedSp > com.mattar.app.model.UserProfilePreferences.MIN_REFLOW_FONT_SIZE_SP + 0.01f,
                                modifier = Modifier.testTag("popover_reflow_font_decrease"),
                            )
                            val resetFontDesc = stringResource(R.string.viewer_reflow_reset_font_cd, roundedSp)
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 64.dp)
                                    .clip(CircleShape)
                                    .testTag("popover_reflow_font_reset")
                                    .clickable(
                                        enabled = onResetReflowFontSize != null,
                                        role = Role.Button,
                                        onClick = { onResetReflowFontSize?.invoke() },
                                    )
                                    .clearAndSetSemantics {
                                        contentDescription = resetFontDesc
                                        role = Role.Button
                                        if (onResetReflowFontSize != null) {
                                            onClick {
                                                onResetReflowFontSize()
                                                true
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_reflow_font_size_value, roundedSp),
                                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                )
                            }
                            AccessibleIconAction(
                                icon = MaterialSymbols.Add,
                                contentDescription = stringResource(R.string.viewer_reflow_increase_font_cd),
                                onClick = { onIncreaseReflowFontSize?.invoke() },
                                enabled = onIncreaseReflowFontSize != null &&
                                    clampedSp < com.mattar.app.model.UserProfilePreferences.MAX_REFLOW_FONT_SIZE_SP - 0.01f,
                                modifier = Modifier.testTag("popover_reflow_font_increase"),
                            )
                        }
                    }
                }
            } else if (hasZoomControls) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = scheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccessibleIconAction(
                                icon = MaterialSymbols.Remove,
                                contentDescription = stringResource(R.string.zoom_out_cd),
                                onClick = { onZoomOut?.invoke() },
                                enabled = onZoomOut != null && zoom > 1.01f,
                                modifier = Modifier.testTag("popover_zoom_out"),
                            )
                            val resetDesc = stringResource(R.string.reset_zoom_from_cd, zoomPercent)
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 56.dp)
                                    .clip(CircleShape)
                                    .testTag("popover_zoom_reset")
                                    .clickable(
                                        enabled = onResetZoom != null,
                                        role = Role.Button,
                                        onClick = { onResetZoom?.invoke() },
                                    )
                                    .clearAndSetSemantics {
                                        contentDescription = resetDesc
                                        role = Role.Button
                                        if (onResetZoom != null) {
                                            onClick {
                                                onResetZoom()
                                                true
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "$zoomPercent%",
                                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                )
                            }
                            AccessibleIconAction(
                                icon = MaterialSymbols.Add,
                                contentDescription = stringResource(R.string.zoom_in_cd),
                                onClick = { onZoomIn?.invoke() },
                                enabled = onZoomIn != null && zoom < 7.99f,
                                modifier = Modifier.testTag("popover_zoom_in"),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun computeScrollProgress(
    pageCount: Int,
    layoutInfo: androidx.compose.foundation.lazy.LazyListLayoutInfo,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
): Float {
    if (pageCount <= 1) return 0f
    if (!canScrollBackward) return 0f
    if (!canScrollForward) return 1f
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) {
        return (firstVisibleItemIndex / (pageCount - 1).toFloat()).coerceIn(0f, 1f)
    }
    val spacing = layoutInfo.mainAxisItemSpacing
    var sizeSum = 0.0
    for (i in 0 until visible.size) {
        sizeSum += visible[i].size + spacing
    }
    val avgItemSize = (sizeSum / visible.size).toFloat().coerceAtLeast(1f)
    val viewportH = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset)
        .toFloat()
        .coerceAtLeast(1f)
    val contentBefore = layoutInfo.beforeContentPadding.toFloat()
    val contentAfter = layoutInfo.afterContentPadding.toFloat()
    val totalExtent = (pageCount * avgItemSize + contentBefore + contentAfter - viewportH)
        .coerceAtLeast(1f)
    val firstInfo = visible.firstOrNull()
    val scrolledPx = if (firstInfo != null) {
        contentBefore + firstInfo.index * avgItemSize - firstInfo.offset
    } else {
        firstVisibleItemIndex * avgItemSize + firstVisibleItemScrollOffset
    }
    return (scrolledPx / totalExtent).coerceIn(0f, 1f)
}

private fun buildScrubberAccessibilityActions(
    displayPage: Int,
    pageCount: Int,
    zoom: Float,
    showPageZoomPopover: Boolean,
    onTogglePageZoomPopover: ((Boolean) -> Unit)?,
    onScrubToPage: (Int) -> Unit,
    onZoomIn: (() -> Unit)?,
    onZoomOut: (() -> Unit)?,
    onResetZoom: (() -> Unit)?,
    nextPageLabel: String,
    prevPageLabel: String,
    zoomInLabel: String,
    zoomOutLabel: String,
    resetZoomLabel: String,
    popoverControlsLabel: String,
): List<CustomAccessibilityAction> = buildList {
    if (onTogglePageZoomPopover != null) {
        add(
            CustomAccessibilityAction(popoverControlsLabel) {
                onTogglePageZoomPopover(!showPageZoomPopover)
                true
            },
        )
    }
    if (displayPage < pageCount - 1) {
        add(
            CustomAccessibilityAction(nextPageLabel) {
                onScrubToPage(displayPage + 1)
                true
            },
        )
    }
    if (displayPage > 0) {
        add(
            CustomAccessibilityAction(prevPageLabel) {
                onScrubToPage(displayPage - 1)
                true
            },
        )
    }
    if (onZoomIn != null && zoom < 7.95f) {
        add(
            CustomAccessibilityAction(zoomInLabel) {
                onZoomIn()
                true
            },
        )
    }
    if (onZoomOut != null && zoom > 1.05f) {
        add(
            CustomAccessibilityAction(zoomOutLabel) {
                onZoomOut()
                true
            },
        )
    }
    if (onResetZoom != null && abs(zoom - 1f) > 0.05f) {
        add(
            CustomAccessibilityAction(resetZoomLabel) {
                onResetZoom()
                true
            },
        )
    }
}

private fun Modifier.fastScrollPillSemantics(
    pageIndicatorDesc: String,
    popoverControlsLabel: String,
    showPageZoomPopover: Boolean,
    onTogglePageZoomPopover: ((Boolean) -> Unit)?,
    onPageIndicatorClick: (() -> Unit)?,
    actions: List<CustomAccessibilityAction>,
): Modifier = semantics(mergeDescendants = true) {
    contentDescription = pageIndicatorDesc
    role = Role.Button
    if (onTogglePageZoomPopover != null) {
        stateDescription = if (showPageZoomPopover) "Expanded" else "Collapsed"
        onClick(label = popoverControlsLabel) {
            onTogglePageZoomPopover(!showPageZoomPopover)
            true
        }
    } else if (onPageIndicatorClick != null) {
        onClick(label = "Go to page") {
            onPageIndicatorClick()
            true
        }
    }
    if (actions.isNotEmpty()) {
        customActions = actions
    }
}

@Composable
private fun HorizontalFastScrollScrubber(
    pageCount: Int,
    displayPage: Int,
    progress: Float,
    isDragging: Boolean,
    pillScale: Float,
    bottomInset: Dp,
    zoom: Float,
    onZoomIn: (() -> Unit)?,
    onZoomOut: (() -> Unit)?,
    onResetZoom: (() -> Unit)?,
    showPageZoomPopover: Boolean,
    onTogglePageZoomPopover: ((Boolean) -> Unit)?,
    onPageIndicatorClick: (() -> Unit)?,
    pageIndicatorDesc: String,
    popoverControlsLabel: String,
    customActions: List<CustomAccessibilityAction>,
    onDragProgressChange: (active: Boolean, fraction: Float) -> Unit,
    onTapProgress: (fraction: Float) -> Unit,
    onJumpPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    reflowFontSizeSp: Float? = null,
    onDecreaseReflowFontSize: (() -> Unit)? = null,
    onIncreaseReflowFontSize: (() -> Unit)? = null,
    onResetReflowFontSize: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val trackWidthPxState = remember { mutableIntStateOf(0) }
    val pillWidthPxState = remember { mutableIntStateOf(0) }
    val currentDragCb by rememberUpdatedState(onDragProgressChange)
    val currentTapCb by rememberUpdatedState(onTapProgress)
    val currentJumpClick by rememberUpdatedState(onPageIndicatorClick)
    val currentTogglePopover by rememberUpdatedState(onTogglePageZoomPopover)
    val currentShowPopover by rememberUpdatedState(showPageZoomPopover)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = bottomInset)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 5f
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(
            visible = showPageZoomPopover && onTogglePageZoomPopover != null,
            enter = fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleIn(initialScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
            exit = fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleOut(targetScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
        ) {
            PageZoomPopover(
                currentPage = displayPage,
                pageCount = pageCount,
                zoom = zoom,
                onScrubToPage = onJumpPage,
                onZoomIn = onZoomIn,
                onZoomOut = onZoomOut,
                onResetZoom = onResetZoom,
                reflowFontSizeSp = reflowFontSizeSp,
                onDecreaseReflowFontSize = onDecreaseReflowFontSize,
                onIncreaseReflowFontSize = onIncreaseReflowFontSize,
                onResetReflowFontSize = onResetReflowFontSize,
                onPageIndicatorClick = onPageIndicatorClick?.let { jumpClick ->
                    {
                        onTogglePageZoomPopover?.invoke(false)
                        jumpClick()
                    }
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("fast_scroll_horizontal_track")
                .onSizeChanged { trackWidthPxState.intValue = it.width }
                .pointerInput(pageCount) {
                    detectTapGestures { offset ->
                        val totalW = trackWidthPxState.intValue.toFloat().coerceAtLeast(1f)
                        val frac = (offset.x / totalW).coerceIn(0f, 1f)
                        currentTapCb(frac)
                    }
                }
                .pointerInput(pageCount) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            val totalW = trackWidthPxState.intValue.toFloat().coerceAtLeast(1f)
                            currentDragCb(true, (offset.x / totalW).coerceIn(0f, 1f))
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val totalW = trackWidthPxState.intValue.toFloat().coerceAtLeast(1f)
                            currentDragCb(true, (change.position.x / totalW).coerceIn(0f, 1f))
                        },
                        onDragEnd = { currentDragCb(false, 0f) },
                        onDragCancel = { currentDragCb(false, 0f) },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            // Horizontal guide rail
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(scheme.outlineVariant.copy(alpha = 0.45f)),
            )

            // Active progress highlight
            val clampedProgress = progress.coerceIn(0f, 1f)
            val usableTrackPx = (trackWidthPxState.intValue - pillWidthPxState.intValue).coerceAtLeast(0)
            val pillOffsetX = (clampedProgress * usableTrackPx).roundToInt()
            val currentPillOffsetX by rememberUpdatedState(pillOffsetX)

            Box(
                modifier = Modifier
                    .offset { IntOffset(x = pillOffsetX, y = 0) }
                    .heightIn(min = 48.dp)
                    .onSizeChanged { pillWidthPxState.intValue = it.width }
                    .testTag("fast_scroll_pill")
                    .fastScrollPillSemantics(
                        pageIndicatorDesc = pageIndicatorDesc,
                        popoverControlsLabel = popoverControlsLabel,
                        showPageZoomPopover = showPageZoomPopover,
                        onTogglePageZoomPopover = onTogglePageZoomPopover,
                        onPageIndicatorClick = onPageIndicatorClick,
                        actions = customActions,
                    )
                    .pointerInput(pageCount) {
                        detectTapGestures {
                            val togglePopover = currentTogglePopover
                            if (togglePopover != null) {
                                togglePopover(!currentShowPopover)
                            } else {
                                currentJumpClick?.invoke()
                            }
                        }
                    }
                    .pointerInput(pageCount) {
                        var pillTrackX = 0f
                        var lastPillOffset = 0
                        detectDragGestures(
                            onDragStart = { offset ->
                                val totalW = trackWidthPxState.intValue.toFloat().coerceAtLeast(1f)
                                lastPillOffset = currentPillOffsetX
                                pillTrackX = (lastPillOffset + offset.x).coerceIn(0f, totalW)
                                currentDragCb(true, (pillTrackX / totalW).coerceIn(0f, 1f))
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val totalW = trackWidthPxState.intValue.toFloat().coerceAtLeast(1f)
                                val curOffset = currentPillOffsetX
                                val offsetShift = (curOffset - lastPillOffset).toFloat()
                                lastPillOffset = curOffset
                                pillTrackX = (pillTrackX + dragAmount.x + offsetShift).coerceIn(0f, totalW)
                                currentDragCb(true, (pillTrackX / totalW).coerceIn(0f, 1f))
                            },
                            onDragEnd = { currentDragCb(false, 0f) },
                            onDragCancel = { currentDragCb(false, 0f) },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .scale(pillScale)
                        .shadow(
                            elevation = if (isDragging || showPageZoomPopover) 12.dp else 6.dp,
                            shape = CircleShape,
                            clip = false,
                        ),
                    shape = CircleShape,
                    color = if (isDragging || showPageZoomPopover) {
                        scheme.primaryContainer
                    } else {
                        scheme.surfaceContainerHighest.copy(alpha = 0.96f)
                    },
                    contentColor = if (isDragging || showPageZoomPopover) {
                        scheme.onPrimaryContainer
                    } else {
                        scheme.onSurface
                    },
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${displayPage + 1} / $pageCount",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (isDragging || showPageZoomPopover) {
                                scheme.onPrimaryContainer
                            } else {
                                scheme.onSurface
                            },
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
