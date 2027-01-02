package com.mattar.app.features.viewer.viewport

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.designsystem.theme.PdfPageThemeTokens
import com.mattar.app.designsystem.theme.contrastInkFor
import com.mattar.app.model.CustomMarginTrimConfig
import com.mattar.app.model.MarginTrimMode
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pdf.MarginTrimDetector
import com.mattar.app.pdf.PageMarginTrimCache
import com.mattar.app.pdf.PageMarginTrimCacheKey
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Continuous document viewing canvas hosting multi-page vertical rendering,
 * pinch-to-zoom/pan physics, pluggable overlay layers, floating zoom reset chip,
 * and the fast-scroll scrubber.
 */
@Composable
fun PdfViewportCanvas(
    session: PdfDocumentSession,
    pageCount: Int,
    version: Int,
    controller: PdfViewportController,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(top = 12.dp, bottom = 115.dp),
    pageSpacing: Dp = 14.dp,
    showScrubber: Boolean = true,
    scrubberBottomInset: Dp = 92.dp,
    zoomResetTopInset: Dp = 12.dp,
    showPageZoomPopover: Boolean? = null,
    onShowPageZoomPopoverChange: ((Boolean) -> Unit)? = null,
    onPageIndicatorClick: (() -> Unit)? = null,
    layoutMode: PdfViewLayoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
    twoPageCoverSeparate: Boolean = true,
    fitToWidthLocked: Boolean = false,
    marginTrimMode: MarginTrimMode = MarginTrimMode.OFF,
    marginTrimPaddingFraction: Float = UserProfilePreferences.DEFAULT_MARGIN_TRIM_PADDING,
    customMarginTrim: CustomMarginTrimConfig = CustomMarginTrimConfig(),
    isReadMode: Boolean = true,
    pageColorTheme: PdfPageColorTheme = PdfPageColorTheme.DAY,
    reflowFontSizeSp: Float = UserProfilePreferences.DEFAULT_REFLOW_FONT_SIZE_SP,
    reflowLineSpacing: ReflowLineSpacing = ReflowLineSpacing.COMFORTABLE,
    onReflowFontSizeChange: ((Float) -> Unit)? = null,
    onLoadReflowPageBlocks: (suspend (Int) -> Result<List<PdfTextBlock>>)? = null,
    onViewOriginalPage: ((Int) -> Unit)? = null,
    searchQuery: String = "",
    searchMatchCase: Boolean = false,
    searchMatchWholeWord: Boolean = false,
    activeSearchPageIndex: Int = -1,
    activeSearchOrdinalOnPage: Int = -1,
    onPageTap: ((Int) -> Unit)? = null,
    onDoubleTap: ((Int) -> Unit)? = null,
    pageItemContent: @Composable (pageIndex: Int, widthDp: Dp, hostScope: PageOverlayHostScope) -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val controllerImpl = controller as? PdfViewportControllerImpl
    val autoCropCache = remember(session) { PageMarginTrimCache() }

    var internalShowPopover by remember { mutableStateOf(false) }
    val popoverVisible = showPageZoomPopover ?: internalShowPopover
    val setPopoverVisible: (Boolean) -> Unit = { visible ->
        if (onShowPageZoomPopoverChange != null) {
            onShowPageZoomPopoverChange(visible)
        } else {
            internalShowPopover = visible
        }
    }

    val zoomInAction: () -> Unit = {
        controller.animateZoom((controller.zoomState.value + 0.25f).coerceAtMost(com.mattar.app.pdf.TiledPageLayout.MAX_ZOOM_RESTING))
    }
    val zoomOutAction: () -> Unit = {
        controller.animateZoom((controller.zoomState.value - 0.25f).coerceAtLeast(1.0f))
    }
    val resetZoomAction: () -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        controller.resetZoom()
    }

    val zoomInLabel = stringResource(R.string.zoom_in_cd)
    val zoomOutLabel = stringResource(R.string.zoom_out_cd)
    val resetZoomLabel = stringResource(R.string.reset_zoom_cd)
    val nextPageLabel = stringResource(R.string.next_page_cd)
    val prevPageLabel = stringResource(R.string.previous_page_cd)
    val isReflow = layoutMode == PdfViewLayoutMode.REFLOW && isReadMode && onLoadReflowPageBlocks != null
    val pageZoomControlsLabel = stringResource(
        if (isReflow && onReflowFontSizeChange != null) {
            R.string.page_and_text_size_controls_cd
        } else {
            R.string.page_and_zoom_controls_cd
        },
    )
    val isTwoPageSpread = !isReflow && layoutMode == PdfViewLayoutMode.TWO_PAGE_SPREAD
    val isHorizontal = !isReflow && layoutMode.isHorizontalPager
    val pagerItemCount = if (isTwoPageSpread) {
        TwoPageSpreadMapping.spreadCountFor(pageCount, twoPageCoverSeparate).coerceAtLeast(1)
    } else {
        pageCount.coerceAtLeast(1)
    }
    val pagerState = rememberPagerState(
        initialPage = if (isTwoPageSpread) {
            TwoPageSpreadMapping.spreadIndexForPage(
                pageIndex = initialPagerPage(controller, pageCount),
                pageCount = pageCount,
                coverSeparate = twoPageCoverSeparate,
            )
        } else {
            initialPagerPage(controller, pageCount)
        },
        pageCount = { pagerItemCount },
    )

    SideEffect {
        controllerImpl?.fitToWidthLocked = fitToWidthLocked
        controllerImpl?.horizontalPagerActive = isHorizontal
    }

    LaunchedEffect(isHorizontal, isTwoPageSpread, twoPageCoverSeparate, pageCount) {
        if (isHorizontal && pageCount > 0) {
            val canonicalPage = controller.currentPageState.value.coerceIn(0, pageCount - 1)
            val targetSlot = if (isTwoPageSpread) {
                TwoPageSpreadMapping.spreadIndexForPage(canonicalPage, pageCount, twoPageCoverSeparate)
            } else {
                canonicalPage
            }
            if (pagerState.currentPage != targetSlot) {
                pagerState.scrollToPage(targetSlot)
            }
        }
    }

    LaunchedEffect(isHorizontal, isTwoPageSpread, twoPageCoverSeparate, pageCount, pagerState) {
        if (!isHorizontal) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }.collect { slot ->
            val canonicalPage = if (isTwoPageSpread) {
                TwoPageSpreadMapping.canonicalPageForSpread(slot, pageCount, twoPageCoverSeparate)
            } else {
                slot
            }
            controllerImpl?.updateCurrentPageFromPager(canonicalPage)
        }
    }

    DisposableEffect(isHorizontal, isTwoPageSpread, twoPageCoverSeparate, pageCount, controllerImpl, pagerState, reducedMotion) {
        if (isHorizontal) {
            val suspendJump: suspend (Int, Boolean) -> Unit = { targetPage, animated ->
                val safePage = targetPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                val targetSlot = if (isTwoPageSpread) {
                    TwoPageSpreadMapping.spreadIndexForPage(safePage, pageCount, twoPageCoverSeparate)
                } else {
                    safePage
                }.coerceIn(0, (pagerItemCount - 1).coerceAtLeast(0))
                if (animated && !reducedMotion) {
                    pagerState.animateScrollToPage(targetSlot)
                } else {
                    pagerState.scrollToPage(targetSlot)
                }
            }
            controllerImpl?.pagerJumpSuspendHandler = suspendJump
            controllerImpl?.pagerJumpHandler = { target, animated ->
                scope.launch { suspendJump(target, animated) }
            }
            controllerImpl?.pagerTwoFingerStepHandler = { delta ->
                val targetSlot = (pagerState.currentPage + delta).coerceIn(0, (pagerItemCount - 1).coerceAtLeast(0))
                if (targetSlot != pagerState.currentPage) {
                    scope.launch {
                        if (reducedMotion) {
                            pagerState.scrollToPage(targetSlot)
                        } else {
                            pagerState.animateScrollToPage(targetSlot)
                        }
                    }
                }
            }
        } else {
            controllerImpl?.pagerJumpHandler = null
            controllerImpl?.pagerJumpSuspendHandler = null
            controllerImpl?.pagerTwoFingerStepHandler = null
        }
        onDispose {
            if (isHorizontal) {
                controllerImpl?.pagerJumpHandler = null
                controllerImpl?.pagerJumpSuspendHandler = null
                controllerImpl?.pagerTwoFingerStepHandler = null
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .semantics {
                val activeZoom = controller.zoomState.value
                val activePage = controller.currentPageState.value
                customActions = buildList {
                    if (!isReflow) {
                        if (activeZoom < 7.95f) {
                            add(
                                CustomAccessibilityAction(zoomInLabel) {
                                    zoomInAction()
                                    true
                                },
                            )
                        }
                        if (activeZoom > 1.05f) {
                            add(
                                CustomAccessibilityAction(zoomOutLabel) {
                                    zoomOutAction()
                                    true
                                },
                            )
                        }
                        if (abs(activeZoom - 1f) > 0.05f) {
                            add(
                                CustomAccessibilityAction(resetZoomLabel) {
                                    resetZoomAction()
                                    true
                                },
                            )
                        }
                    }
                    if (activePage < pageCount - 1) {
                        add(
                            CustomAccessibilityAction(nextPageLabel) {
                                val next = (controller.currentPageState.value + 1).coerceAtMost(pageCount - 1)
                                controller.animateScrollToPage(next)
                                true
                            },
                        )
                    }
                    if (activePage > 0) {
                        add(
                            CustomAccessibilityAction(prevPageLabel) {
                                val prev = (controller.currentPageState.value - 1).coerceAtLeast(0)
                                controller.animateScrollToPage(prev)
                                true
                            },
                        )
                    }
                    add(
                        CustomAccessibilityAction(pageZoomControlsLabel) {
                            setPopoverVisible(!popoverVisible)
                            true
                        },
                    )
                }
            }
            .then(
                if (controllerImpl != null && !isReflow) {
                    Modifier.pdfViewportPinchGesture(controllerImpl)
                } else {
                    Modifier
                },
            ),
    ) {
        val viewportWidthDp = maxWidth
        val viewportHeightDp = maxHeight
        val horizontalMarginDp = 14.dp
        val availableWidth = (maxWidth - horizontalMarginDp * 2).coerceAtLeast(120.dp)

        val viewportWidthPx = with(density) { viewportWidthDp.toPx() }
        val horizontalMarginPx = with(density) { horizontalMarginDp.toPx() }
        SideEffect {
            controllerImpl?.updateViewportMetrics(
                viewportWidthPx = viewportWidthPx,
                horizontalMarginPx = horizontalMarginPx,
            )
        }

        if (isReflow) {
            ReflowPdfPageViewport(
                session = session,
                pageCount = pageCount,
                version = version,
                controller = controller,
                pageColorTheme = pageColorTheme,
                reflowFontSizeSp = reflowFontSizeSp,
                reflowLineSpacing = reflowLineSpacing,
                contentPadding = contentPadding,
                onLoadReflowPageBlocks = onLoadReflowPageBlocks,
                onViewOriginalPage = onViewOriginalPage,
                searchQuery = searchQuery,
                searchMatchCase = searchMatchCase,
                searchMatchWholeWord = searchMatchWholeWord,
                activeSearchPageIndex = activeSearchPageIndex,
                activeSearchOrdinalOnPage = activeSearchOrdinalOnPage,
                onPageTap = onPageTap,
            )
        } else if (isTwoPageSpread) {
            TwoPageHorizontalPdfViewport(
                session = session,
                pageCount = pageCount,
                version = version,
                coverSeparate = twoPageCoverSeparate,
                controller = controller,
                controllerImpl = controllerImpl,
                pagerState = pagerState,
                availableWidth = availableWidth,
                horizontalMarginDp = horizontalMarginDp,
                viewportWidthDp = viewportWidthDp,
                viewportHeightDp = viewportHeightDp,
                contentPadding = contentPadding,
                marginTrimMode = marginTrimMode,
                marginTrimPaddingFraction = marginTrimPaddingFraction,
                customMarginTrim = customMarginTrim,
                autoCropCache = autoCropCache,
                onPageTap = onPageTap,
                onDoubleTap = onDoubleTap,
                pageItemContent = pageItemContent,
            )
        } else if (isHorizontal) {
            HorizontalPdfPageViewport(
                session = session,
                pageCount = pageCount,
                version = version,
                controller = controller,
                controllerImpl = controllerImpl,
                pagerState = pagerState,
                availableWidth = availableWidth,
                horizontalMarginDp = horizontalMarginDp,
                viewportWidthDp = viewportWidthDp,
                viewportHeightDp = viewportHeightDp,
                contentPadding = contentPadding,
                marginTrimMode = marginTrimMode,
                marginTrimPaddingFraction = marginTrimPaddingFraction,
                customMarginTrim = customMarginTrim,
                autoCropCache = autoCropCache,
                onPageTap = onPageTap,
                onDoubleTap = onDoubleTap,
                pageItemContent = pageItemContent,
            )
        } else {
            VerticalPdfPageViewport(
                session = session,
                pageCount = pageCount,
                version = version,
                controller = controller,
                availableWidth = availableWidth,
                horizontalMarginDp = horizontalMarginDp,
                viewportWidthDp = viewportWidthDp,
                viewportHeightDp = viewportHeightDp,
                viewportWidthPx = viewportWidthPx,
                horizontalMarginPx = horizontalMarginPx,
                contentPadding = contentPadding,
                pageSpacing = pageSpacing,
                fitToWidthLocked = fitToWidthLocked,
                marginTrimMode = marginTrimMode,
                marginTrimPaddingFraction = marginTrimPaddingFraction,
                customMarginTrim = customMarginTrim,
                autoCropCache = autoCropCache,
                onPageTap = onPageTap,
                onDoubleTap = onDoubleTap,
                pageItemContent = pageItemContent,
            )
        }

        // Floating Material 3 zoom reset pill at top-start whenever zoomed away from 100%
        // so it never overlaps bottom toolbars, style popovers, banners, or format bars.
        if (!isReflow) {
            ZoomResetPillOverlay(
                controller = controller,
                zoomResetTopInset = zoomResetTopInset,
                onResetZoom = resetZoomAction,
                modifier = Modifier.align(Alignment.TopStart),
            )
        }

        // Dismiss the page/zoom popover when tapping anywhere on the PDF canvas.
        if (showScrubber && popoverVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { setPopoverVisible(false) }
                    }
                    .testTag("page_zoom_popover_scrim"),
            )
        }

        // Fast scroll scrubber attached to the right edge with physical drag tracking & accessible popover
        if (showScrubber) {
            FastScrollScrubberOverlay(
                controller = controller,
                pageCount = pageCount,
                isHorizontal = isHorizontal,
                scrubberBottomInset = scrubberBottomInset,
                onZoomIn = if (isReflow) null else zoomInAction,
                onZoomOut = if (isReflow) null else zoomOutAction,
                onResetZoom = if (isReflow) null else resetZoomAction,
                reflowFontSizeSp = if (isReflow && onReflowFontSizeChange != null) reflowFontSizeSp else null,
                onDecreaseReflowFontSize = if (isReflow && onReflowFontSizeChange != null) {
                    {
                        onReflowFontSizeChange(
                            UserProfilePreferences.clampReflowFontSizeSp(reflowFontSizeSp - 2f),
                        )
                    }
                } else {
                    null
                },
                onIncreaseReflowFontSize = if (isReflow && onReflowFontSizeChange != null) {
                    {
                        onReflowFontSizeChange(
                            UserProfilePreferences.clampReflowFontSizeSp(reflowFontSizeSp + 2f),
                        )
                    }
                } else {
                    null
                },
                onResetReflowFontSize = if (isReflow && onReflowFontSizeChange != null) {
                    {
                        onReflowFontSizeChange(UserProfilePreferences.DEFAULT_REFLOW_FONT_SIZE_SP)
                    }
                } else {
                    null
                },
                showPageZoomPopover = popoverVisible,
                onTogglePageZoomPopover = setPopoverVisible,
                onPageIndicatorClick = onPageIndicatorClick,
                modifier = Modifier.align(
                    if (isHorizontal) Alignment.BottomCenter else Alignment.CenterEnd,
                ),
            )
        }
    }
}

@Composable
internal fun ReflowPdfPageViewport(
    session: PdfDocumentSession,
    pageCount: Int,
    version: Int,
    controller: PdfViewportController,
    pageColorTheme: PdfPageColorTheme,
    reflowFontSizeSp: Float,
    reflowLineSpacing: ReflowLineSpacing,
    contentPadding: PaddingValues,
    onLoadReflowPageBlocks: suspend (Int) -> Result<List<PdfTextBlock>>,
    onViewOriginalPage: ((Int) -> Unit)? = null,
    searchQuery: String = "",
    searchMatchCase: Boolean = false,
    searchMatchWholeWord: Boolean = false,
    activeSearchPageIndex: Int = -1,
    activeSearchOrdinalOnPage: Int = -1,
    onPageTap: ((Int) -> Unit)? = null,
) {
    val tokens = PdfPageThemeTokens.forTheme(pageColorTheme)
    val inkColor = contrastInkFor(tokens.pageContainer)
    val mutedInk = inkColor.copy(alpha = 0.68f)
    val clampedFontSp = UserProfilePreferences.clampReflowFontSizeSp(reflowFontSizeSp)
    val bodyLineHeightSp = (clampedFontSp * reflowLineSpacing.multiplier).sp
    val headingFontSp = (clampedFontSp * 1.24f).coerceAtMost(34f)
    val headingLineHeightSp = (headingFontSp * 1.3f).sp

    val cache = remember(session, version) { ReflowPageCache(ReflowPageCache.DEFAULT_MAX_PAGES) }
    DisposableEffect(cache) {
        onDispose { cache.clear() }
    }
    val latestLoader = rememberUpdatedState(onLoadReflowPageBlocks)
    val latestOnPageTap = rememberUpdatedState(onPageTap)

    SelectionContainer {
        LazyColumn(
            state = controller.listState,
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.pageContainer)
                .alwaysVerticalStretchOverscroll(
                    canScroll = { controller.listState.canScrollForward || controller.listState.canScrollBackward },
                )
                .testTag("pdf_reflow_viewport"),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(
                count = pageCount,
                key = { idx -> "reflow_page_${idx}_v$version" },
            ) { pageIndex ->
                var retryNonce by remember(session, version, pageIndex) { mutableIntStateOf(0) }
                var pageState by remember(session, version, pageIndex) {
                    mutableStateOf(cache.get(pageIndex)?.toLoadState() ?: ReflowPageLoadState.Loading)
                }
                LaunchedEffect(session, version, pageIndex, retryNonce) {
                    val cached = cache.get(pageIndex)
                    if (cached != null) {
                        pageState = cached.toLoadState()
                        return@LaunchedEffect
                    }
                    pageState = ReflowPageLoadState.Loading
                    val pageWidthPt = runCatching { session.pageInfo(pageIndex).widthPt }.getOrDefault(612f)
                    val result = withContext(Dispatchers.IO) {
                        runCatching { latestLoader.value(pageIndex) }
                            .getOrElse { err -> Result.failure(err) }
                    }
                    result.fold(
                        onSuccess = { blocks ->
                            val built = buildReflowPageContent(
                                pageIndex = pageIndex,
                                blocks = blocks,
                                pageWidthPt = pageWidthPt,
                            )
                            cache.put(pageIndex, built)
                            pageState = built.toLoadState()
                        },
                        onFailure = { err ->
                            // Never cache extraction errors so retries and revisit can recover.
                            pageState = ReflowPageLoadState.Error(err.message)
                        },
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(pageIndex) {
                            detectTapGestures(
                                onTap = { latestOnPageTap.value?.invoke(pageIndex) },
                            )
                        }
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .testTag("reflow_page_$pageIndex"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.viewer_reflow_page_marker, pageIndex + 1),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = mutedInk,
                            modifier = Modifier.testTag("reflow_page_marker_$pageIndex"),
                        )
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            color = inkColor.copy(alpha = 0.14f),
                        )
                    }

                    when (val state = pageState) {
                        ReflowPageLoadState.Loading -> {
                            Text(
                                text = stringResource(R.string.viewer_reflow_loading_page),
                                style = MaterialTheme.typography.bodyMedium,
                                color = mutedInk,
                                modifier = Modifier
                                    .padding(vertical = 12.dp)
                                    .testTag("reflow_page_loading_$pageIndex"),
                            )
                        }
                        is ReflowPageLoadState.Error -> {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reflow_error_card_$pageIndex"),
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.viewer_reflow_error_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkColor,
                                    )
                                    Text(
                                        text = stringResource(R.string.viewer_reflow_error_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = mutedInk,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MattarSheetSecondaryButton(
                                            onClick = { retryNonce++ },
                                            fillMaxWidth = false,
                                            minHeight = 48.dp,
                                            modifier = Modifier.testTag("reflow_retry_button_$pageIndex"),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.common_retry),
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        if (onViewOriginalPage != null) {
                                            MattarSheetSecondaryButton(
                                                onClick = { onViewOriginalPage(pageIndex) },
                                                fillMaxWidth = false,
                                                minHeight = 48.dp,
                                                modifier = Modifier.testTag("reflow_error_view_original_button_$pageIndex"),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.viewer_reflow_view_original_page),
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        is ReflowPageLoadState.ImageOnly -> {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reflow_scanned_fallback_card_$pageIndex"),
                                shape = MaterialTheme.shapes.medium,
                                color = inkColor.copy(alpha = 0.06f),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.viewer_reflow_scanned_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkColor,
                                    )
                                    Text(
                                        text = stringResource(R.string.viewer_reflow_scanned_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = mutedInk,
                                    )
                                    if (onViewOriginalPage != null) {
                                        Spacer(Modifier.height(4.dp))
                                        MattarSheetSecondaryButton(
                                            onClick = { onViewOriginalPage(pageIndex) },
                                            fillMaxWidth = false,
                                            minHeight = 48.dp,
                                            modifier = Modifier.testTag("reflow_view_original_button_$pageIndex"),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.viewer_reflow_view_original_page),
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is ReflowPageLoadState.Ready -> {
                            val content = state.content
                            val trimmedQuery = searchQuery.trim()
                            val activeOrdinalOnThisPage = if (activeSearchPageIndex == pageIndex) {
                                activeSearchOrdinalOnPage
                            } else {
                                -1
                            }
                            val highlightedParagraphs = remember(
                                content.paragraphs,
                                trimmedQuery,
                                searchMatchCase,
                                searchMatchWholeWord,
                                activeOrdinalOnThisPage,
                                pageColorTheme,
                            ) {
                                buildReflowHighlightedParagraphs(
                                    paragraphs = content.paragraphs,
                                    query = trimmedQuery,
                                    matchCase = searchMatchCase,
                                    activeOrdinalOnPage = activeOrdinalOnThisPage,
                                    pageColorTheme = pageColorTheme,
                                    matchWholeWord = searchMatchWholeWord,
                                )
                            }
                            content.paragraphs.forEachIndexed { paraIdx, paragraph ->
                                val isHeading = paragraph.kind == ReflowParagraphKind.HEADING
                                val highlightResult = highlightedParagraphs[paraIdx]
                                val bringIntoViewRequester = remember(pageIndex, paraIdx) { BringIntoViewRequester() }
                                LaunchedEffect(
                                    activeSearchPageIndex,
                                    activeSearchOrdinalOnPage,
                                    trimmedQuery,
                                    highlightResult.containsActiveMatch,
                                ) {
                                    if (highlightResult.containsActiveMatch) {
                                        runCatching { bringIntoViewRequester.bringIntoView() }
                                    }
                                }
                                Text(
                                    text = highlightResult.annotatedText,
                                    fontSize = if (isHeading) headingFontSp.sp else clampedFontSp.sp,
                                    lineHeight = if (isHeading) headingLineHeightSp else bodyLineHeightSp,
                                    fontWeight = if (isHeading) FontWeight.Bold else FontWeight.Normal,
                                    color = inkColor,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .bringIntoViewRequester(bringIntoViewRequester)
                                        .testTag("reflow_paragraph_${pageIndex}_$paraIdx"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val FULL_PAGE_CROP_RECT = android.graphics.RectF(0f, 0f, 1f, 1f)

@Composable
private fun rememberEffectivePageCropNorm(
    session: PdfDocumentSession,
    pageIndex: Int,
    version: Int,
    marginTrimMode: MarginTrimMode,
    marginTrimPaddingFraction: Float,
    customMarginTrim: CustomMarginTrimConfig,
    autoCropCache: PageMarginTrimCache,
): android.graphics.RectF {
    if (marginTrimMode == MarginTrimMode.OFF) return FULL_PAGE_CROP_RECT
    if (marginTrimMode == MarginTrimMode.CUSTOM) {
        return remember(customMarginTrim, pageIndex) {
            val insets = customMarginTrim.insetsForPage(pageIndex)
            android.graphics.RectF(
                insets.left,
                insets.top,
                (1f - insets.right).coerceAtLeast(insets.left + 0.05f),
                (1f - insets.bottom).coerceAtLeast(insets.top + 0.05f),
            )
        }
    }
    val paddingPercent = (marginTrimPaddingFraction * 100f).roundToInt().coerceIn(0, 10)
    val cacheKey = remember(session, version, pageIndex, paddingPercent) {
        PageMarginTrimCacheKey(
            docId = session.file.absolutePath,
            docVersion = version,
            pageIndex = pageIndex,
            paddingPercent = paddingPercent,
        )
    }
    val cached = remember(autoCropCache, cacheKey) { autoCropCache.get(cacheKey) }
    val detected by androidx.compose.runtime.produceState(
        initialValue = cached ?: FULL_PAGE_CROP_RECT,
        key1 = session,
        key2 = cacheKey,
    ) {
        val hit = autoCropCache.get(cacheKey)
        if (hit != null) {
            value = hit
            return@produceState
        }
        val bounds = withContext(Dispatchers.Default) {
            val lowRes = withContext(Dispatchers.IO) {
                session.renderPageSuspend(pageIndex, 200)
            } ?: return@withContext FULL_PAGE_CROP_RECT
            MarginTrimDetector.detectNormalizedContentBounds(
                bitmap = lowRes,
                paddingFraction = marginTrimPaddingFraction,
            )
        }
        autoCropCache.put(cacheKey, bounds)
        value = bounds
    }
    return detected
}

@Composable
private fun TwoPageHorizontalPdfViewport(
    session: PdfDocumentSession,
    pageCount: Int,
    version: Int,
    coverSeparate: Boolean,
    controller: PdfViewportController,
    controllerImpl: PdfViewportControllerImpl?,
    pagerState: androidx.compose.foundation.pager.PagerState,
    availableWidth: Dp,
    horizontalMarginDp: Dp,
    viewportWidthDp: Dp,
    viewportHeightDp: Dp,
    contentPadding: PaddingValues,
    marginTrimMode: MarginTrimMode,
    marginTrimPaddingFraction: Float,
    customMarginTrim: CustomMarginTrimConfig,
    autoCropCache: PageMarginTrimCache,
    onPageTap: ((Int) -> Unit)?,
    onDoubleTap: ((Int) -> Unit)?,
    pageItemContent: @Composable (pageIndex: Int, widthDp: Dp, hostScope: PageOverlayHostScope) -> Unit,
) {
    val zoom by controller.zoomState.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val pageInfoVersion by session.pageInfoVersion.collectAsStateWithLifecycle()
    val gutterDp = 10.dp
    val latestOnPageTap = rememberUpdatedState(onPageTap)
    val latestOnDoubleTap = rememberUpdatedState(onDoubleTap)

    HorizontalPager(
        state = pagerState,
        userScrollEnabled = true,
        modifier = Modifier
            .fillMaxSize()
            .testTag("pdf_two_page_spread_pager"),
        beyondViewportPageCount = 1,
    ) { spreadIndex ->
        if (pageCount <= 0) return@HorizontalPager
        val (leftPageIndex, rightPageIndex) = TwoPageSpreadMapping.spreadPagesFor(
            spreadIndex = spreadIndex,
            pageCount = pageCount,
            coverSeparate = coverSeparate,
        )
        val hasTwoPages = rightPageIndex != null
        val singleSlotWidthDp = if (hasTwoPages) {
            ((availableWidth - gutterDp) / 2f).coerceAtLeast(80.dp) * zoom
        } else {
            // Single cover or trailing odd page uses the same half-spread width on wide screens
            // or full available width on compact screens so cover pages stay crisp and centered.
            val baseSlot = if (availableWidth >= 520.dp) {
                ((availableWidth - gutterDp) / 2f).coerceAtLeast(220.dp)
            } else {
                availableWidth
            }
            baseSlot * zoom
        }

        val spreadVerticalScroll = rememberScrollState()
        val spreadHorizontalScroll = rememberScrollState()
        val isZoomedIn = zoom > 1.01f
        LaunchedEffect(isZoomedIn) {
            if (!isZoomedIn && spreadHorizontalScroll.value != 0) {
                spreadHorizontalScroll.scrollTo(0)
            }
        }
        DisposableEffect(spreadIndex, pagerState.currentPage, controllerImpl, spreadVerticalScroll, spreadHorizontalScroll) {
            if (spreadIndex == pagerState.currentPage) {
                controllerImpl?.activePagerScrollStates = spreadVerticalScroll to spreadHorizontalScroll
            }
            onDispose {
                if (controllerImpl?.activePagerScrollStates?.first === spreadVerticalScroll) {
                    controllerImpl.activePagerScrollStates = null
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(spreadVerticalScroll)
                .horizontalScroll(
                    state = spreadHorizontalScroll,
                    enabled = isZoomedIn,
                )
                .padding(contentPadding)
                .padding(horizontal = horizontalMarginDp)
                .testTag("pdf_spread_slot_$spreadIndex"),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gutterDp),
            ) {
                val pagesInSpread = listOfNotNull(leftPageIndex, rightPageIndex)
                pagesInSpread.forEach { pageIndex ->
                    val info = remember(session, pageIndex, version, pageInfoVersion) {
                        session.pageInfo(pageIndex)
                    }
                    val cropNorm = rememberEffectivePageCropNorm(
                        session = session,
                        pageIndex = pageIndex,
                        version = version,
                        marginTrimMode = marginTrimMode,
                        marginTrimPaddingFraction = marginTrimPaddingFraction,
                        customMarginTrim = customMarginTrim,
                        autoCropCache = autoCropCache,
                    )
                    val geometry = remember(
                        pageIndex,
                        info,
                        cropNorm.left,
                        cropNorm.top,
                        cropNorm.right,
                        cropNorm.bottom,
                    ) {
                        PageGeometry(
                            pageIndex = pageIndex,
                            widthPt = info.widthPt,
                            heightPt = info.heightPt,
                            cropLeftNorm = cropNorm.left,
                            cropTopNorm = cropNorm.top,
                            cropRightNorm = cropNorm.right,
                            cropBottomNorm = cropNorm.bottom,
                        )
                    }
                    val pageHeightDp = singleSlotWidthDp * (geometry.croppedVisualHeightPt / geometry.croppedVisualWidthPt)
                    val exactWidthPx = with(density) { singleSlotWidthDp.toPx() }.coerceAtLeast(80f)
                    val scaleFactor = exactWidthPx / geometry.croppedVisualWidthPt
                    val visibleBoundsState = remember(
                        singleSlotWidthDp,
                        pageHeightDp,
                        viewportWidthDp,
                        viewportHeightDp,
                        contentPadding,
                        spreadVerticalScroll,
                        spreadHorizontalScroll,
                        density,
                    ) {
                        derivedStateOf {
                            val safePageW = singleSlotWidthDp.value.coerceAtLeast(1f)
                            val safePageH = pageHeightDp.value.coerceAtLeast(1f)
                            val topClearanceDp = contentPadding.calculateTopPadding().value
                            val bottomClearanceDp = contentPadding.calculateBottomPadding().value
                            val scrollYDp = with(density) { spreadVerticalScroll.value.toDp().value }
                            val visTop = (scrollYDp + topClearanceDp).coerceIn(0f, safePageH)
                            val minBot = (visTop + 48f).coerceAtMost(safePageH)
                            val visBottom = (scrollYDp + viewportHeightDp.value - bottomClearanceDp).coerceIn(minBot, safePageH)
                            Rect(0f, visTop, safePageW, visBottom)
                        }
                    }
                    val latestVisibleBoundsState = rememberUpdatedState(visibleBoundsState)
                    val hostScope = remember(pageIndex, singleSlotWidthDp, pageHeightDp, scaleFactor, zoom, density, geometry) {
                        PageOverlayHostScopeImpl(
                            pageIndex = pageIndex,
                            pageWidthDp = singleSlotWidthDp,
                            pageHeightDp = pageHeightDp,
                            scaleFactor = scaleFactor,
                            zoom = zoom,
                            density = density,
                            geometry = geometry,
                            visiblePageBoundsDpProvider = { latestVisibleBoundsState.value.value },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .pointerInput(pageIndex, controller) {
                                detectTapGestures(
                                    onTap = { latestOnPageTap.value?.invoke(pageIndex) },
                                    onDoubleTap = { tapOffset ->
                                        val customDoubleTap = latestOnDoubleTap.value
                                        if (customDoubleTap != null) {
                                            customDoubleTap(pageIndex)
                                        } else {
                                            controller.toggleZoom(tapOffset)
                                        }
                                    },
                                )
                            },
                    ) {
                        pageItemContent(pageIndex, singleSlotWidthDp, hostScope)
                    }
                }
            }
        }
    }
}

@Composable
private fun HorizontalPdfPageViewport(
    session: PdfDocumentSession,
    pageCount: Int,
    version: Int,
    controller: PdfViewportController,
    controllerImpl: PdfViewportControllerImpl?,
    pagerState: androidx.compose.foundation.pager.PagerState,
    availableWidth: Dp,
    horizontalMarginDp: Dp,
    viewportWidthDp: Dp,
    viewportHeightDp: Dp,
    contentPadding: PaddingValues,
    marginTrimMode: MarginTrimMode,
    marginTrimPaddingFraction: Float,
    customMarginTrim: CustomMarginTrimConfig,
    autoCropCache: PageMarginTrimCache,
    onPageTap: ((Int) -> Unit)?,
    onDoubleTap: ((Int) -> Unit)?,
    pageItemContent: @Composable (pageIndex: Int, widthDp: Dp, hostScope: PageOverlayHostScope) -> Unit,
) {
    val zoom by controller.zoomState.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val pageInfoVersion by session.pageInfoVersion.collectAsStateWithLifecycle()
    val pageWidth = availableWidth * zoom
    val latestOnPageTap = rememberUpdatedState(onPageTap)
    val latestOnDoubleTap = rememberUpdatedState(onDoubleTap)

    HorizontalPager(
        state = pagerState,
        // Always keep pager scroll enabled: at 1x zoom inner horizontal scroll is disabled
        // so swipes turn pages with zero resistance; when zoomed in (>1x), inner horizontal
        // scroll consumes pan within the page and hands off unconsumed edge delta to the pager.
        userScrollEnabled = true,
        modifier = Modifier
            .fillMaxSize()
            .testTag("pdf_horizontal_pager"),
        beyondViewportPageCount = 1,
    ) { pageIndex ->
        if (pageIndex !in 0 until pageCount) return@HorizontalPager
        val info = remember(session, pageIndex, version, pageInfoVersion) { session.pageInfo(pageIndex) }
        val cropNorm = rememberEffectivePageCropNorm(
            session = session,
            pageIndex = pageIndex,
            version = version,
            marginTrimMode = marginTrimMode,
            marginTrimPaddingFraction = marginTrimPaddingFraction,
            customMarginTrim = customMarginTrim,
            autoCropCache = autoCropCache,
        )
        val geometry = remember(
            pageIndex,
            info,
            cropNorm.left,
            cropNorm.top,
            cropNorm.right,
            cropNorm.bottom,
        ) {
            PageGeometry(
                pageIndex = pageIndex,
                widthPt = info.widthPt,
                heightPt = info.heightPt,
                cropLeftNorm = cropNorm.left,
                cropTopNorm = cropNorm.top,
                cropRightNorm = cropNorm.right,
                cropBottomNorm = cropNorm.bottom,
            )
        }
        val pageHeightDp = pageWidth * (geometry.croppedVisualHeightPt / geometry.croppedVisualWidthPt)
        val exactWidthPx = with(density) { pageWidth.toPx() }.coerceAtLeast(120f)
        val scaleFactor = exactWidthPx / geometry.croppedVisualWidthPt
        val pageVerticalScroll = rememberScrollState()
        val pageHorizontalScroll = rememberScrollState()
        val isZoomedIn = zoom > 1.01f
        LaunchedEffect(isZoomedIn) {
            if (!isZoomedIn && pageHorizontalScroll.value != 0) {
                pageHorizontalScroll.scrollTo(0)
            }
        }
        DisposableEffect(pageIndex, pagerState.currentPage, controllerImpl, pageVerticalScroll, pageHorizontalScroll) {
            if (pageIndex == pagerState.currentPage) {
                controllerImpl?.activePagerScrollStates = pageVerticalScroll to pageHorizontalScroll
            }
            onDispose {
                if (controllerImpl?.activePagerScrollStates?.first === pageVerticalScroll) {
                    controllerImpl.activePagerScrollStates = null
                }
            }
        }
        val visibleBoundsState = remember(
            pageWidth,
            pageHeightDp,
            viewportWidthDp,
            viewportHeightDp,
            contentPadding,
            pageVerticalScroll,
            pageHorizontalScroll,
            density,
        ) {
            derivedStateOf {
                val safePageW = pageWidth.value.coerceAtLeast(1f)
                val safePageH = pageHeightDp.value.coerceAtLeast(1f)
                val topClearanceDp = contentPadding.calculateTopPadding().value
                val bottomClearanceDp = contentPadding.calculateBottomPadding().value
                val scrollXDp = with(density) { pageHorizontalScroll.value.toDp().value }
                val scrollYDp = with(density) { pageVerticalScroll.value.toDp().value }
                val visLeft = scrollXDp.coerceIn(0f, safePageW)
                val visRight = (scrollXDp + viewportWidthDp.value).coerceIn(visLeft, safePageW)
                val visTop = (scrollYDp + topClearanceDp).coerceIn(0f, safePageH)
                val minBot = (visTop + 48f).coerceAtMost(safePageH)
                val visBottom = (scrollYDp + viewportHeightDp.value - bottomClearanceDp).coerceIn(minBot, safePageH)
                Rect(visLeft, visTop, visRight, visBottom)
            }
        }
        val latestVisibleBoundsState = rememberUpdatedState(visibleBoundsState)
        val hostScope = remember(pageIndex, pageWidth, pageHeightDp, scaleFactor, zoom, density, geometry) {
            PageOverlayHostScopeImpl(
                pageIndex = pageIndex,
                pageWidthDp = pageWidth,
                pageHeightDp = pageHeightDp,
                scaleFactor = scaleFactor,
                zoom = zoom,
                density = density,
                geometry = geometry,
                visiblePageBoundsDpProvider = { latestVisibleBoundsState.value.value },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(pageVerticalScroll)
                .horizontalScroll(
                    state = pageHorizontalScroll,
                    enabled = isZoomedIn,
                )
                .padding(contentPadding)
                .padding(horizontal = horizontalMarginDp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .pointerInput(pageIndex, controller) {
                        detectTapGestures(
                            onTap = { latestOnPageTap.value?.invoke(pageIndex) },
                            onDoubleTap = { tapOffset ->
                                val customDoubleTap = latestOnDoubleTap.value
                                if (customDoubleTap != null) {
                                    customDoubleTap(pageIndex)
                                } else {
                                    controller.toggleZoom(tapOffset)
                                }
                            },
                        )
                    },
            ) {
                pageItemContent(pageIndex, pageWidth, hostScope)
            }
        }
    }
}

@Composable
private fun VerticalPdfPageViewport(
    session: PdfDocumentSession,
    pageCount: Int,
    version: Int,
    controller: PdfViewportController,
    availableWidth: Dp,
    horizontalMarginDp: Dp,
    viewportWidthDp: Dp,
    viewportHeightDp: Dp,
    viewportWidthPx: Float,
    horizontalMarginPx: Float,
    contentPadding: PaddingValues,
    pageSpacing: Dp,
    fitToWidthLocked: Boolean,
    marginTrimMode: MarginTrimMode,
    marginTrimPaddingFraction: Float,
    customMarginTrim: CustomMarginTrimConfig,
    autoCropCache: PageMarginTrimCache,
    onPageTap: ((Int) -> Unit)?,
    onDoubleTap: ((Int) -> Unit)?,
    pageItemContent: @Composable (pageIndex: Int, widthDp: Dp, hostScope: PageOverlayHostScope) -> Unit,
) {
    val zoom by controller.zoomState.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val pageInfoVersion by session.pageInfoVersion.collectAsStateWithLifecycle()
    val pageWidth = availableWidth * zoom
    val totalRowWidth = pageWidth + horizontalMarginDp * 2
    val totalRowWidthPx = with(density) { totalRowWidth.toPx() }
    val latestViewportWidthPx = rememberUpdatedState(viewportWidthPx)
    val latestTotalRowWidthPx = rememberUpdatedState(totalRowWidthPx)
    val latestHorizontalMarginPx = rememberUpdatedState(horizontalMarginPx)
    val latestOnPageTap = rememberUpdatedState(onPageTap)
    val latestOnDoubleTap = rememberUpdatedState(onDoubleTap)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(
                state = controller.horizontalScrollState,
                enabled = !fitToWidthLocked || zoom > 1.01f,
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = controller.listState,
            modifier = Modifier
                .width(totalRowWidth)
                .fillMaxHeight()
                .alwaysVerticalStretchOverscroll {
                    controller.listState.canScrollForward || controller.listState.canScrollBackward
                },
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(pageSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(
                count = pageCount,
                key = { pageIndex -> pageIndex },
                contentType = { "pdf_page" },
            ) { pageIndex ->
                val info = remember(session, pageIndex, version, pageInfoVersion) { session.pageInfo(pageIndex) }
                val cropNorm = rememberEffectivePageCropNorm(
                    session = session,
                    pageIndex = pageIndex,
                    version = version,
                    marginTrimMode = marginTrimMode,
                    marginTrimPaddingFraction = marginTrimPaddingFraction,
                    customMarginTrim = customMarginTrim,
                    autoCropCache = autoCropCache,
                )
                val geometry = remember(
                    pageIndex,
                    info,
                    cropNorm.left,
                    cropNorm.top,
                    cropNorm.right,
                    cropNorm.bottom,
                ) {
                    PageGeometry(
                        pageIndex = pageIndex,
                        widthPt = info.widthPt,
                        heightPt = info.heightPt,
                        cropLeftNorm = cropNorm.left,
                        cropTopNorm = cropNorm.top,
                        cropRightNorm = cropNorm.right,
                        cropBottomNorm = cropNorm.bottom,
                    )
                }
                val pageHeightDp = pageWidth * (geometry.croppedVisualHeightPt / geometry.croppedVisualWidthPt)
                val exactWidthPx = with(density) { pageWidth.toPx() }.coerceAtLeast(120f)
                val scaleFactor = exactWidthPx / geometry.croppedVisualWidthPt

                val visibleBoundsState = remember(
                    pageIndex,
                    pageWidth,
                    pageHeightDp,
                    viewportWidthDp,
                    viewportHeightDp,
                    contentPadding,
                    totalRowWidth,
                    density,
                    controller,
                ) {
                    derivedStateOf {
                        val layoutInfo = controller.listState.layoutInfo
                        val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == pageIndex }
                        val scrollXDp = with(density) { controller.horizontalScrollState.value.toDp().value }
                        val rowLeftPaddingDp = ((viewportWidthDp.value - totalRowWidth.value) / 2f).coerceAtLeast(0f) + 14f
                        computeVisiblePageBoundsDp(
                            pageWidthDp = pageWidth.value,
                            pageHeightDp = pageHeightDp.value,
                            viewportWidthDp = viewportWidthDp.value,
                            viewportHeightDp = viewportHeightDp.value,
                            scrollXDp = scrollXDp,
                            rowLeftPaddingDp = rowLeftPaddingDp,
                            viewportStartPx = layoutInfo.viewportStartOffset,
                            viewportEndPx = layoutInfo.viewportEndOffset,
                            itemOffsetPx = itemInfo?.offset,
                            itemSizePx = itemInfo?.size,
                            densityScale = density.density,
                            topBarClearanceDp = contentPadding.calculateTopPadding().value,
                            bottomToolbarClearanceDp = contentPadding.calculateBottomPadding().value.coerceAtLeast(82f),
                        )
                    }
                }

                val latestVisibleBoundsState = rememberUpdatedState(visibleBoundsState)
                val hostScope = remember(pageIndex, pageWidth, pageHeightDp, scaleFactor, zoom, density, geometry) {
                    PageOverlayHostScopeImpl(
                        pageIndex = pageIndex,
                        pageWidthDp = pageWidth,
                        pageHeightDp = pageHeightDp,
                        scaleFactor = scaleFactor,
                        zoom = zoom,
                        density = density,
                        geometry = geometry,
                        visiblePageBoundsDpProvider = { latestVisibleBoundsState.value.value },
                    )
                }

                Box(
                    modifier = Modifier
                        .pointerInput(pageIndex, controller) {
                            detectTapGestures(
                                onTap = { latestOnPageTap.value?.invoke(pageIndex) },
                                onDoubleTap = { tapOffset ->
                                    val customDoubleTap = latestOnDoubleTap.value
                                    if (customDoubleTap != null) {
                                        customDoubleTap(pageIndex)
                                    } else {
                                        val rowLeftOffsetPx = (
                                            (latestViewportWidthPx.value - latestTotalRowWidthPx.value) / 2f
                                        ).coerceAtLeast(0f)
                                        val viewportX = rowLeftOffsetPx +
                                            latestHorizontalMarginPx.value -
                                            controller.horizontalScrollState.value +
                                            tapOffset.x
                                        val layoutInfo = controller.listState.layoutInfo
                                        val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == pageIndex }
                                        val itemTopInViewport = if (itemInfo != null) {
                                            (itemInfo.offset - layoutInfo.viewportStartOffset).toFloat()
                                        } else {
                                            0f
                                        }
                                        val viewportY = itemTopInViewport + tapOffset.y
                                        controller.toggleZoom(Offset(viewportX, viewportY))
                                    }
                                },
                            )
                        },
                ) {
                    pageItemContent(pageIndex, pageWidth, hostScope)
                }
            }
        }
    }
}

@Composable
private fun ZoomResetPillOverlay(
    controller: PdfViewportController,
    zoomResetTopInset: Dp,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val zoom by controller.zoomState.collectAsStateWithLifecycle()
    val reducedMotion = LocalReducedMotion.current
    AnimatedVisibility(
        visible = zoom < 0.95f || zoom > 1.05f,
        enter = MattarMotion.enter(
            reducedMotion,
            fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleIn(initialScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
        ),
        exit = MattarMotion.exit(
            reducedMotion,
            fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) +
                scaleOut(targetScale = 0.92f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()),
        ),
        modifier = modifier.padding(start = 16.dp, top = zoomResetTopInset),
    ) {
        ZoomResetPill(
            zoom = zoom,
            onResetZoom = onResetZoom,
        )
    }
}

@Composable
private fun FastScrollScrubberOverlay(
    controller: PdfViewportController,
    pageCount: Int,
    isHorizontal: Boolean,
    scrubberBottomInset: Dp,
    onZoomIn: (() -> Unit)?,
    onZoomOut: (() -> Unit)?,
    onResetZoom: (() -> Unit)?,
    showPageZoomPopover: Boolean,
    onTogglePageZoomPopover: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onPageIndicatorClick: (() -> Unit)? = null,
    reflowFontSizeSp: Float? = null,
    onDecreaseReflowFontSize: (() -> Unit)? = null,
    onIncreaseReflowFontSize: (() -> Unit)? = null,
    onResetReflowFontSize: (() -> Unit)? = null,
) {
    val currentPage by controller.currentPageState.collectAsStateWithLifecycle()
    val zoom by controller.zoomState.collectAsStateWithLifecycle()
    val horizontalProgress = if (isHorizontal && pageCount > 1) {
        currentPage.toFloat().coerceIn(0f, (pageCount - 1).toFloat()) / (pageCount - 1).toFloat()
    } else {
        null
    }
    FastScrollScrubber(
        pageCount = pageCount,
        currentPage = currentPage,
        listState = controller.listState,
        onScrubToPage = { targetPage ->
            controller.scrollToPage(targetPage)
        },
        bottomInset = scrubberBottomInset,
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
        progressOverride = horizontalProgress,
        isHorizontal = isHorizontal,
        modifier = modifier,
    )
}

@Composable
private fun ZoomResetPill(
    zoom: Float,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val zoomPercent = (zoom * 100f).roundToInt().coerceAtLeast(1)
    val resetDesc = stringResource(R.string.reset_zoom_from_cd, zoomPercent)

    Surface(
        onClick = onResetZoom,
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("zoom_reset_pill")
            .semantics(mergeDescendants = true) {
                isTraversalGroup = true
                traversalIndex = 6f
                contentDescription = resetDesc
                role = Role.Button
            },
        shape = CircleShape,
        color = scheme.surfaceContainerHigh.copy(alpha = 0.95f),
        contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = MaterialSymbols.FitScreen,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "$zoomPercent%",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = stringResource(R.string.common_fit),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

internal fun computeVisiblePageBoundsDp(
    pageWidthDp: Float,
    pageHeightDp: Float,
    viewportWidthDp: Float,
    viewportHeightDp: Float,
    scrollXDp: Float,
    rowLeftPaddingDp: Float,
    viewportStartPx: Int,
    viewportEndPx: Int,
    itemOffsetPx: Int?,
    itemSizePx: Int?,
    densityScale: Float,
    topBarClearanceDp: Float = 0f,
    bottomToolbarClearanceDp: Float = 82f,
): Rect {
    val safePageW = pageWidthDp.coerceAtLeast(1f)
    val safePageH = pageHeightDp.coerceAtLeast(1f)
    val safeDensity = densityScale.coerceAtLeast(0.5f)
    val visLeft = (scrollXDp - rowLeftPaddingDp).coerceIn(0f, safePageW)
    val visRight = (scrollXDp - rowLeftPaddingDp + viewportWidthDp).coerceIn(visLeft, safePageW)
    val (visTop, visBottom) = if (itemOffsetPx != null && itemSizePx != null) {
        val topDp = (viewportStartPx - itemOffsetPx).coerceAtLeast(0) / safeDensity + topBarClearanceDp
        val botDp = (viewportEndPx - itemOffsetPx).coerceAtMost(itemSizePx) / safeDensity
        val safeTop = topDp.coerceIn(0f, safePageH)
        val minBot = (safeTop + 48f).coerceAtMost(safePageH)
        val safeBot = (botDp - bottomToolbarClearanceDp).coerceIn(minBot, safePageH)
        safeTop to safeBot
    } else {
        topBarClearanceDp.coerceIn(0f, safePageH) to
            (viewportHeightDp - bottomToolbarClearanceDp).coerceAtLeast(48f).coerceAtMost(safePageH)
    }
    return Rect(visLeft, visTop, visRight, visBottom)
}

private fun initialPagerPage(
    controller: PdfViewportController,
    pageCount: Int,
): Int = controller.currentPageState.value.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

internal data class ReflowHighlightedParagraph(
    val annotatedText: AnnotatedString,
    val matchCount: Int,
    val containsActiveMatch: Boolean,
)

internal fun buildReflowHighlightedParagraphs(
    paragraphs: List<ReflowParagraph>,
    query: String,
    matchCase: Boolean,
    activeOrdinalOnPage: Int,
    pageColorTheme: PdfPageColorTheme,
    matchWholeWord: Boolean = false,
): List<ReflowHighlightedParagraph> {
    if (query.isEmpty() || paragraphs.isEmpty()) {
        return paragraphs.map {
            ReflowHighlightedParagraph(
                annotatedText = AnnotatedString(it.text),
                matchCount = 0,
                containsActiveMatch = false,
            )
        }
    }
    val (matchBg, matchFg, activeBg, activeFg) = when (pageColorTheme) {
        PdfPageColorTheme.NIGHT_INVERT -> listOf(
            androidx.compose.ui.graphics.Color(0xFF6B5B1A),
            androidx.compose.ui.graphics.Color(0xFFFFF8E1),
            androidx.compose.ui.graphics.Color(0xFFFFB300),
            androidx.compose.ui.graphics.Color(0xFF1A1400),
        )
        PdfPageColorTheme.SEPIA -> listOf(
            androidx.compose.ui.graphics.Color(0xFFFFE082),
            androidx.compose.ui.graphics.Color(0xFF2B2118),
            androidx.compose.ui.graphics.Color(0xFFFB8C00),
            androidx.compose.ui.graphics.Color(0xFF1B1208),
        )
        PdfPageColorTheme.DAY -> listOf(
            androidx.compose.ui.graphics.Color(0xFFFFF176),
            androidx.compose.ui.graphics.Color(0xFF1A1A1A),
            androidx.compose.ui.graphics.Color(0xFFFF9800),
            androidx.compose.ui.graphics.Color(0xFF1A1A1A),
        )
    }
    val normalStyle = SpanStyle(background = matchBg, color = matchFg)
    val activeStyle = SpanStyle(background = activeBg, color = activeFg, fontWeight = FontWeight.Bold)

    var runningOrdinal = 0
    return paragraphs.map { paragraph ->
        val text = paragraph.text
        var localMatches = 0
        var hasActive = false
        val annotated = buildAnnotatedString {
            append(text)
            var searchFrom = 0
            while (searchFrom <= text.length - query.length) {
                val idx = com.mattar.app.features.viewer.findNextSearchMatch(
                    haystack = text,
                    needle = query,
                    startIndex = searchFrom,
                    matchWholeWord = matchWholeWord,
                    ignoreCase = !matchCase,
                )
                if (idx < 0) break
                val isActive = runningOrdinal == activeOrdinalOnPage
                if (isActive) hasActive = true
                addStyle(
                    style = if (isActive) activeStyle else normalStyle,
                    start = idx,
                    end = idx + query.length,
                )
                runningOrdinal++
                localMatches++
                searchFrom = idx + query.length.coerceAtLeast(1)
            }
        }
        ReflowHighlightedParagraph(
            annotatedText = annotated,
            matchCount = localMatches,
            containsActiveMatch = hasActive,
        )
    }
}
