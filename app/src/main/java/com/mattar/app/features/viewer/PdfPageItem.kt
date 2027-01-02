package com.mattar.app.features.viewer

import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.designsystem.theme.PdfPageThemeTokens
import com.mattar.app.designsystem.theme.contrastInkFor
import com.mattar.app.features.viewer.editor.InPlaceTextEditor
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.ContentSelectionSummary
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.features.viewer.viewport.detectSingleFingerDragGestures
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DEFAULT_INK_PRESSURE
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.ShapeType
import com.mattar.app.model.findPdfLinkAt
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.TiledPageBitmapCache
import com.mattar.app.pdf.TiledPageLayout
import com.mattar.app.pdf.caretGeometryAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.foundation.Canvas as ComposeCanvas

// Visual comparison tests run natively with PDFium in Rust.

internal const val ZOOM_RENDER_DEBOUNCE_MS = 140L
internal const val LIVE_PREVIEW_DEBOUNCE_MS = 200L
private val STANDARD_PAGE_MARGINS_PT = floatArrayOf(36f, 72f)

/**
 * Computes snapped drag delta (in pixels) and the final active alignment guides (at most one
 * vertical and one horizontal) by evaluating page center, standard margins, and all sibling
 * blocks independently along X and Y axes.
 */
internal fun computeSmartSnapAndGuides(
    block: PdfTextBlock,
    rawDxPx: Float,
    rawDyPx: Float,
    scaleFactor: Float,
    pageWidthPt: Float,
    pageHeightPt: Float,
    siblingBlocks: List<PdfTextBlock>,
    snapThresholdPt: Float = 3.5f,
): Pair<Offset, List<com.mattar.app.features.viewer.editor.AlignmentGuide>> {
    if (!scaleFactor.isFinite() || scaleFactor <= 1e-4f) {
        return Offset(rawDxPx, rawDyPx) to emptyList()
    }
    val rawDxPt = rawDxPx / scaleFactor
    val rawDyPt = rawDyPx / scaleFactor
    val candLeft = block.x + rawDxPt
    val candTop = block.y + rawDyPt
    val candCenterX = candLeft + block.width / 2f
    val candCenterY = candTop + block.height / 2f

    var bestDxAbs = Float.MAX_VALUE
    var snappedLeft = candLeft
    var verticalGuidePt: Float? = null

    var bestDyAbs = Float.MAX_VALUE
    var snappedTop = candTop
    var horizontalGuidePt: Float? = null

    fun considerX(deltaAbs: Float, targetLeft: Float, guidePosPt: Float) {
        if (deltaAbs <= snapThresholdPt && deltaAbs < bestDxAbs) {
            bestDxAbs = deltaAbs
            snappedLeft = targetLeft
            verticalGuidePt = guidePosPt
        }
    }

    fun considerY(deltaAbs: Float, targetTop: Float, guidePosPt: Float) {
        if (deltaAbs <= snapThresholdPt && deltaAbs < bestDyAbs) {
            bestDyAbs = deltaAbs
            snappedTop = targetTop
            horizontalGuidePt = guidePosPt
        }
    }

    // Page center guides
    considerX(
        deltaAbs = abs(candCenterX - pageWidthPt / 2f),
        targetLeft = pageWidthPt / 2f - block.width / 2f,
        guidePosPt = pageWidthPt / 2f,
    )
    considerY(
        deltaAbs = abs(candCenterY - pageHeightPt / 2f),
        targetTop = pageHeightPt / 2f - block.height / 2f,
        guidePosPt = pageHeightPt / 2f,
    )

    // Standard page margins (36 pt / 72 pt)
    for (margin in STANDARD_PAGE_MARGINS_PT) {
        considerX(
            deltaAbs = abs(candLeft - margin),
            targetLeft = margin,
            guidePosPt = margin,
        )
        considerX(
            deltaAbs = abs((candLeft + block.width) - (pageWidthPt - margin)),
            targetLeft = pageWidthPt - margin - block.width,
            guidePosPt = pageWidthPt - margin,
        )
    }

    // Sibling block left/baseline alignment guides (evaluate both axes across all siblings)
    for (sib in siblingBlocks) {
        considerX(
            deltaAbs = abs(candLeft - sib.x),
            targetLeft = sib.x,
            guidePosPt = sib.x,
        )
        considerY(
            deltaAbs = abs(candTop - sib.y),
            targetTop = sib.y,
            guidePosPt = sib.y,
        )
    }

    val guides = buildList {
        verticalGuidePt?.let {
            add(com.mattar.app.features.viewer.editor.AlignmentGuide(isHorizontal = false, positionPt = it))
        }
        horizontalGuidePt?.let {
            add(com.mattar.app.features.viewer.editor.AlignmentGuide(isHorizontal = true, positionPt = it))
        }
    }
    return Offset((snappedLeft - block.x) * scaleFactor, (snappedTop - block.y) * scaleFactor) to guides
}

/**
 * Quantizes any requested page render width into discrete power/step buckets so pinch-zoom and
 * double-tap animations reuse cached bitmaps via GPU scaling instead of restarting PDFium on
 * every frame across phone resolutions.
 */
internal fun quantizeRenderWidthPx(widthPx: Int): Int {
    val clamped = widthPx.coerceIn(
        PdfDocumentSession.MIN_RENDER_WIDTH,
        PdfDocumentSession.MAX_RENDER_WIDTH,
    )
    return when {
        clamped <= 512 -> 512
        clamped <= 768 -> 768
        clamped <= 1024 -> 1024
        clamped <= 1536 -> 1536
        else -> 2048
    }
}

/**
 * Pure GPU color matrix for page reading themes. Returns null for Day mode (no color filter).
 */
internal fun pageColorMatrixFor(theme: PdfPageColorTheme): ColorMatrix? = when (theme) {
    PdfPageColorTheme.DAY -> null
    PdfPageColorTheme.NIGHT_INVERT -> ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    PdfPageColorTheme.SEPIA -> ColorMatrix(
        floatArrayOf(
            0.95f, 0.04f, 0.01f, 0f, 8f,
            0.03f, 0.90f, 0.02f, 0f, 4f,
            0.01f, 0.03f, 0.78f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
}

private val EmptyContentSelectionSummaryFlow: kotlinx.coroutines.flow.StateFlow<ContentSelectionSummary> =
    MutableStateFlow(ContentSelectionSummary())

/**
 * Applies the active reading color theme matrix to a single [Color], keeping inline text
 * overlays visually consistent with the rendered PDF surface in Night Invert and Sepia modes.
 */
internal fun transformColorForPageTheme(color: Color, theme: PdfPageColorTheme): Color {
    val matrix = pageColorMatrixFor(theme)?.values ?: return color
    val r = color.red * 255f
    val g = color.green * 255f
    val b = color.blue * 255f
    val a = color.alpha * 255f
    val outR = (matrix[0] * r + matrix[1] * g + matrix[2] * b + matrix[3] * a + matrix[4]).coerceIn(0f, 255f) / 255f
    val outG = (matrix[5] * r + matrix[6] * g + matrix[7] * b + matrix[8] * a + matrix[9]).coerceIn(0f, 255f) / 255f
    val outB = (matrix[10] * r + matrix[11] * g + matrix[12] * b + matrix[13] * a + matrix[14]).coerceIn(0f, 255f) / 255f
    val outA = (matrix[15] * r + matrix[16] * g + matrix[17] * b + matrix[18] * a + matrix[19]).coerceIn(0f, 255f) / 255f
    return Color(red = outR, green = outG, blue = outB, alpha = outA)
}

/**
 * Single page item in the continuous document canvas.
 * Decoupled from specific editing features through the pluggable [PageOverlayHostScope],
 * allowing editing and annotation overlay layers to attach to the page.
 */
@Composable
fun PdfPageItem(
    renderConfig: PdfPageRenderConfig,
    modifier: Modifier = Modifier,
    content: PdfPageContentData = PdfPageContentData(),
    selection: PdfPageSelectionState = PdfPageSelectionState(),
    tools: PdfPageToolConfig = PdfPageToolConfig(),
    editing: PdfPageEditingBindings = PdfPageEditingBindings(),
    callbacks: PdfPageCallbacks = PdfPageCallbacks(),
) {
    val session = renderConfig.session
    val pageIndex = renderConfig.pageIndex
    val widthDp = renderConfig.widthDp
    val version = renderConfig.version
    val mode = renderConfig.mode
    val pageColorTheme = renderConfig.pageColorTheme
    val zoomBucket = renderConfig.zoomBucket
    val zoomProvider = renderConfig.zoomProvider
    val visibleNormRectProvider = renderConfig.visibleNormRectProvider
    val tiledBitmapCache = renderConfig.tiledBitmapCache
    val accessibleInputEnabled = renderConfig.accessibleInputEnabled

    val textBlocks = content.textBlocks
    val imageBlocks = content.imageBlocks
    val inkAnnotations = content.inkAnnotations
    val shapeAnnotations = content.shapeAnnotations
    val stampAnnotations = content.stampAnnotations
    val noteAnnotations = content.noteAnnotations
    val markupAnnotations = content.markupAnnotations
    val freeTextAnnotations = content.freeTextAnnotations
    val vectorBlocks = content.vectorBlocks
    val searchHighlightRects = content.searchHighlightRects
    val activeSearchHighlightRects = content.activeSearchHighlightRects
    val customOverlays = content.customOverlays

    val readSelectionClearNonce = selection.readSelectionClearNonce
    val newTextDraft = selection.newTextDraft

    val editTool = tools.editTool
    val annotateTool = tools.annotateTool
    val shapeType = tools.shapeType
    val signTool = tools.signTool

    val hostScope = editing.hostScope
    val coordinator = editing.coordinator
    val keyboardRequestNonce = editing.keyboardRequestNonce
    val formatPanelExpanded = editing.formatPanelExpanded
    val formatPanelRequestNonce = editing.formatPanelRequestNonce

    val onReadPageTap = callbacks.onReadPageTap
    val onLoadPageLinks = callbacks.onLoadPageLinks
    val onLinkClicked = callbacks.onLinkClicked
    val onSelectMarkup = callbacks.onSelectMarkup
    val onSelectVector = callbacks.onSelectVector
    val onNewTextDraftChange = callbacks.onNewTextDraftChange
    val onTextTap = callbacks.onTextTap
    val onImageTap = callbacks.onImageTap
    val onSelectInk = callbacks.onSelectInk
    val onSelectShape = callbacks.onSelectShape
    val onSelectStamp = callbacks.onSelectStamp
    val onSelectFreeText = callbacks.onSelectFreeText
    val onPageTap = callbacks.onPageTap
    val onTextMarkup = callbacks.onTextMarkup
    val onDropNoteAt = callbacks.onDropNoteAt
    val onDropStampAt = callbacks.onDropStampAt
    val onDropFreeTextAt = callbacks.onDropFreeTextAt
    val onDropShapeAt = callbacks.onDropShapeAt
    val onSignTapAt = callbacks.onSignTapAt
    val onAddTextTapAt = callbacks.onAddTextTapAt
    val onRedactTextBlock = callbacks.onRedactTextBlock
    val density = LocalDensity.current
    val widthPx = with(density) { widthDp.roundToPx() }.coerceAtLeast(120)
    val pageInfoVersion by session.pageInfoVersion.collectAsStateWithLifecycle()
    val info = if (hostScope != null) {
        remember(hostScope.geometry, pageIndex) {
            PdfPageInfo(
                index = pageIndex,
                widthPt = hostScope.geometry.widthPt,
                heightPt = hostScope.geometry.heightPt,
            )
        }
    } else {
        remember(session, pageIndex, version, pageInfoVersion) { session.pageInfo(pageIndex) }
    }
    val activeGeometry = hostScope?.geometry
    val heightDp = if (activeGeometry != null) {
        widthDp * (activeGeometry.croppedVisualHeightPt / activeGeometry.croppedVisualWidthPt)
    } else {
        widthDp * (info.heightPt / info.widthPt)
    }
    val scale = if (activeGeometry != null) {
        widthPx / activeGeometry.croppedVisualWidthPt
    } else {
        widthPx / info.widthPt
    }
    val cropOffsetXPt = activeGeometry?.cropOffsetXPt ?: 0f
    val cropOffsetYPt = activeGeometry?.cropOffsetYPt ?: 0f
    val cropWidthFraction = if (activeGeometry != null) {
        (activeGeometry.normalizedCropRight - activeGeometry.normalizedCropLeft).coerceIn(0.05f, 1f)
    } else {
        1f
    }

    val coordSummary by (coordinator?.selectionSummary ?: EmptyContentSelectionSummaryFlow).collectAsStateWithLifecycle()
    val activeEditBlock = remember(mode, pageIndex, coordSummary.isEditingInPlace, coordSummary.selectedText) {
        val sel = coordSummary.selectedText
        if (mode == EditorMode.Edit && coordSummary.isEditingInPlace && sel != null && sel.pageIndex == pageIndex) {
            sel
        } else {
            null
        }
    }

    // Quantize render width into discrete buckets so pinch-zoom transitions use GPU scaling
    // instead of restarting PDFium on every frame across all phone resolutions.
    val quantizedRenderWidthPx = remember(widthPx, cropWidthFraction) {
        quantizeRenderWidthPx((widthPx / cropWidthFraction).roundToInt())
    }

    var renderRetryNonce by remember(session, pageIndex, version) { mutableIntStateOf(0) }
    var lastReadyBitmap by remember(session, pageIndex) { mutableStateOf<android.graphics.Bitmap?>(null) }

    val renderDebounceState = remember(session, pageIndex) {
        object {
            var lastVersion: Int = version
            var lastRetryNonce: Int = renderRetryNonce
        }
    }
    var debouncedRenderWidthPx by remember(session, pageIndex) {
        mutableIntStateOf(quantizedRenderWidthPx)
    }

    // Bypass debounce immediately when document version or manual retry changes so edits and
    // retries never wait for the zoom settle timer or kick off a render at a stale bucket width.
    val immediateRenderKeyChanged = version != renderDebounceState.lastVersion ||
        renderRetryNonce != renderDebounceState.lastRetryNonce
    val renderWidthPx = if (immediateRenderKeyChanged) {
        quantizedRenderWidthPx
    } else {
        debouncedRenderWidthPx
    }

    val latestWidthPx by rememberUpdatedState(widthPx)
    @OptIn(ExperimentalCoroutinesApi::class)
    androidx.compose.runtime.LaunchedEffect(session, pageIndex, quantizedRenderWidthPx, version, renderRetryNonce) {
        val keyChanged = version != renderDebounceState.lastVersion ||
            renderRetryNonce != renderDebounceState.lastRetryNonce
        renderDebounceState.lastVersion = version
        renderDebounceState.lastRetryNonce = renderRetryNonce
        if (debouncedRenderWidthPx == quantizedRenderWidthPx) return@LaunchedEffect
        val hasReadyBitmap = lastReadyBitmap?.let { !it.isRecycled } == true
        if (hasReadyBitmap && !keyChanged) {
            androidx.compose.runtime.snapshotFlow { latestWidthPx }
                .mapLatest {
                    delay(ZOOM_RENDER_DEBOUNCE_MS)
                }
                .first()
        }
        debouncedRenderWidthPx = quantizedRenderWidthPx
    }

    // Asynchronous bitmap loading with offscreen cancellation
    val bitmap by produceState<BitmapState>(BitmapState.Loading, session, pageIndex, renderWidthPx, version, renderRetryNonce) {
        value = BitmapState.Loading
        val rendered = withContext(Dispatchers.IO) {
            session.renderPageSuspend(pageIndex, renderWidthPx)
        }
        if (rendered != null) {
            lastReadyBitmap = rendered
            value = BitmapState.Ready(rendered)
        } else {
            value = BitmapState.Failed
        }
    }

    // Resolve or build PageOverlayHostScope
    val scope: PageOverlayHostScope = hostScope ?: remember(pageIndex, widthDp, heightDp, scale, density) {
        val geometry = PageGeometry(
            pageIndex = pageIndex,
            widthPt = info.widthPt,
            heightPt = info.heightPt,
        )
        PageOverlayHostScopeImpl(
            pageIndex = pageIndex,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
            scaleFactor = scale,
            zoom = 1f,
            density = density,
            geometry = geometry,
        )
    }

    // Read-mode long-press text selection state (hoisted into ViewerUiState when callbacks.onReadSelectionChange is provided)
    var localReadSelectionResult by remember(pageIndex, mode, version, readSelectionClearNonce) {
        mutableStateOf<SelectiveTextSelectionResult?>(null)
    }
    var localReadSelectionAnchorPdf by remember(pageIndex, mode, version, readSelectionClearNonce) {
        mutableStateOf<Offset?>(null)
    }
    val onHoistedReadSelectionChange = callbacks.onReadSelectionChange
    val readSelectionResult = if (onHoistedReadSelectionChange != null) {
        selection.readSelectionResult
    } else {
        localReadSelectionResult
    }
    val readSelectionAnchorPdf = if (onHoistedReadSelectionChange != null) {
        selection.readSelectionAnchorPdf
    } else {
        localReadSelectionAnchorPdf
    }
    val latestReadSelectionResult by rememberUpdatedState(readSelectionResult)
    val latestReadSelectionAnchorPdf by rememberUpdatedState(readSelectionAnchorPdf)
    val latestOnHoistedReadSelectionChange by rememberUpdatedState(onHoistedReadSelectionChange)
    val updateReadSelection: (SelectiveTextSelectionResult?, Offset?) -> Unit = { nextResult, nextAnchor ->
        val hoisted = latestOnHoistedReadSelectionChange
        if (hoisted != null) {
            hoisted(nextResult, nextAnchor)
        } else {
            localReadSelectionResult = nextResult
            localReadSelectionAnchorPdf = nextAnchor
        }
    }
    val readSelectionScope = rememberCoroutineScope()
    var cachedPageLinks by remember(pageIndex, version) { mutableStateOf<List<PdfLinkAnnotation>?>(null) }
    val latestOnLoadPageLinks by rememberUpdatedState(onLoadPageLinks)
    LaunchedEffect(pageIndex, version, mode) {
        if (mode == EditorMode.Read && cachedPageLinks == null) {
            val loader = latestOnLoadPageLinks ?: return@LaunchedEffect
            cachedPageLinks = runCatching { loader(pageIndex) }.getOrDefault(emptyList())
        }
    }
    val latestOnLinkClicked by rememberUpdatedState(onLinkClicked)
    val latestOnReadPageTap by rememberUpdatedState(onReadPageTap)
    val pageColorFilter = remember(pageColorTheme) {
        pageColorMatrixFor(pageColorTheme)?.let(ColorFilter::colorMatrix)
    }
    val pageThemeTokens = PdfPageThemeTokens.forTheme(pageColorTheme)

    val pageCardShape = RectangleShape
    Box(
        modifier = modifier
            .size(widthDp, heightDp)
            .semantics { isTraversalGroup = true }
            .shadow(10.dp, pageCardShape, clip = false)
            .clip(pageCardShape)
            .background(pageThemeTokens.pageContainer),
    ) {
        // Base PDF Render Layer with smooth flicker-free GPU scaling during zoom transitions
        val readyBitmap = (bitmap as? BitmapState.Ready)?.bitmap?.takeIf { !it.isRecycled }
            ?: lastReadyBitmap?.takeIf { !it.isRecycled }
        val displayImageBitmap = remember(readyBitmap) { readyBitmap?.asImageBitmap() }
        if (displayImageBitmap != null) {
            val viewCropRect = if (scope.geometry.hasViewCrop) {
                RectF(
                    scope.geometry.normalizedCropLeft,
                    scope.geometry.normalizedCropTop,
                    scope.geometry.normalizedCropRight,
                    scope.geometry.normalizedCropBottom,
                )
            } else {
                null
            }
            if (viewCropRect != null) {
                val pageDesc = stringResource(R.string.viewer_page_number_label, pageIndex + 1)
                val srcLeft = (viewCropRect.left * displayImageBitmap.width).roundToInt()
                    .coerceIn(0, (displayImageBitmap.width - 1).coerceAtLeast(0))
                val srcTop = (viewCropRect.top * displayImageBitmap.height).roundToInt()
                    .coerceIn(0, (displayImageBitmap.height - 1).coerceAtLeast(0))
                val srcRight = (viewCropRect.right * displayImageBitmap.width).roundToInt()
                    .coerceIn(srcLeft + 1, displayImageBitmap.width.coerceAtLeast(1))
                val srcBottom = (viewCropRect.bottom * displayImageBitmap.height).roundToInt()
                    .coerceIn(srcTop + 1, displayImageBitmap.height.coerceAtLeast(1))
                ComposeCanvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = pageDesc },
                ) {
                    drawImage(
                        image = displayImageBitmap,
                        srcOffset = IntOffset(srcLeft, srcTop),
                        srcSize = IntSize(
                            (srcRight - srcLeft).coerceAtLeast(1),
                            (srcBottom - srcTop).coerceAtLeast(1),
                        ),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(
                            size.width.roundToInt().coerceAtLeast(1),
                            size.height.roundToInt().coerceAtLeast(1),
                        ),
                        colorFilter = pageColorFilter,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            } else {
                Image(
                    bitmap = displayImageBitmap,
                    contentDescription = stringResource(R.string.viewer_page_number_label, pageIndex + 1),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                    colorFilter = pageColorFilter,
                    filterQuality = FilterQuality.Medium,
                )
            }
            // High-zoom (1.4x–8x) viewport-tiled rendering layer composited over the instant base bitmap.
            if (zoomBucket >= 2 && tiledBitmapCache != null && readyBitmap != null) {
                PdfPageTileLayer(
                    session = session,
                    pageIndex = pageIndex,
                    version = version,
                    widthPx = widthPx,
                    pageAspectRatio = info.heightPt / info.widthPt,
                    zoomBucket = zoomBucket,
                    zoomProvider = zoomProvider,
                    visibleNormRectProvider = visibleNormRectProvider,
                    tiledBitmapCache = tiledBitmapCache,
                    pageColorFilter = pageColorFilter,
                    viewCropNorm = viewCropRect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            when (bitmap) {
                BitmapState.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Text(
                            ViewerErrorMapper.map(ViewerErrorCode.PAGE_RENDER_FAILED).message.asString(),
                            color = pageThemeTokens.renderErrorText,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FilledTonalButton(
                            onClick = { renderRetryNonce++ },
                            modifier = Modifier.testTag("page_render_retry_button"),
                        ) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                }
                BitmapState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    com.mattar.app.designsystem.components.DelayedIndicator {
                        com.mattar.app.designsystem.components.MiniLoader(size = 28.dp)
                    }
                }
                else -> Unit
            }
        }

        if (searchHighlightRects.isNotEmpty() || activeSearchHighlightRects.isNotEmpty()) {
            ComposeCanvas(
                modifier = Modifier.fillMaxSize(),
            ) {
                val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                val activeStrokeWidth = 1.75.dp.toPx()
                searchHighlightRects.forEach { rect ->
                    val left = ((rect.left - cropOffsetXPt) * scale).coerceIn(0f, size.width)
                    val top = ((rect.top - cropOffsetYPt) * scale).coerceIn(0f, size.height)
                    val width = (rect.width() * scale).coerceIn(2f, (size.width - left).coerceAtLeast(2f))
                    val height = (rect.height() * scale).coerceIn(2f, (size.height - top).coerceAtLeast(2f))
                    drawRoundRect(
                        color = pageThemeTokens.searchHighlightFill,
                        topLeft = Offset(left, top),
                        size = Size(width, height),
                        cornerRadius = corner,
                    )
                }
                activeSearchHighlightRects.forEach { rect ->
                    val left = ((rect.left - cropOffsetXPt) * scale).coerceIn(0f, size.width)
                    val top = ((rect.top - cropOffsetYPt) * scale).coerceIn(0f, size.height)
                    val width = (rect.width() * scale).coerceIn(2f, (size.width - left).coerceAtLeast(2f))
                    val height = (rect.height() * scale).coerceIn(2f, (size.height - top).coerceAtLeast(2f))
                    drawRoundRect(
                        color = pageThemeTokens.activeSearchHighlightFill,
                        topLeft = Offset(left, top),
                        size = Size(width, height),
                        cornerRadius = corner,
                    )
                    drawRoundRect(
                        color = pageThemeTokens.activeSearchHighlightStroke,
                        topLeft = Offset(left, top),
                        size = Size(width, height),
                        cornerRadius = corner,
                        style = Stroke(width = activeStrokeWidth),
                    )
                }
            }
        }

        val pageTextBlocks = textBlocks
        val pageImageBlocks = imageBlocks
        val nonBackdropImages = remember(pageImageBlocks, info.widthPt, info.heightPt) {
            pageImageBlocks.filter { block ->
                !(block.width >= info.widthPt * 0.99f && block.height >= info.heightPt * 0.99f)
            }
        }
        val nonBackdropVectors = remember(vectorBlocks, info.widthPt, info.heightPt) {
            val pageArea = (info.widthPt * info.heightPt).coerceAtLeast(1f)
            vectorBlocks.filter { block ->
                !(block.fillColorArgb != null && block.width * block.height >= pageArea * 0.92f)
            }
        }

        val latestScale by rememberUpdatedState(scale)
        val latestScope by rememberUpdatedState(scope)
        val latestPageTextBlocks by rememberUpdatedState(pageTextBlocks)
        val latestNonBackdropImages by rememberUpdatedState(nonBackdropImages)
        val latestNonBackdropVectors by rememberUpdatedState(nonBackdropVectors)
        val latestNewTextDraft by rememberUpdatedState(newTextDraft)
        val latestCoordinator by rememberUpdatedState(coordinator)
        val latestOnTextTap by rememberUpdatedState(onTextTap)
        val latestOnImageTap by rememberUpdatedState(onImageTap)
        val latestOnSelectVector by rememberUpdatedState(onSelectVector)
        val latestOnRedactTextBlock by rememberUpdatedState(onRedactTextBlock)
        val latestOnAddTextTapAt by rememberUpdatedState(onAddTextTapAt)
        val latestOnPageTap by rememberUpdatedState(onPageTap)
        val latestOnSelectInk by rememberUpdatedState(onSelectInk)
        val latestOnSelectShape by rememberUpdatedState(onSelectShape)
        val latestOnSelectStamp by rememberUpdatedState(onSelectStamp)
        val latestOnSelectMarkup by rememberUpdatedState(onSelectMarkup)
        val latestOnSelectFreeText by rememberUpdatedState(onSelectFreeText)
        val latestOnDropNoteAt by rememberUpdatedState(onDropNoteAt)
        val latestOnDropStampAt by rememberUpdatedState(onDropStampAt)
        val latestOnDropFreeTextAt by rememberUpdatedState(onDropFreeTextAt)
        val latestOnDropShapeAt by rememberUpdatedState(onDropShapeAt)
        val latestOnSignTapAt by rememberUpdatedState(onSignTapAt)

        fun selectParagraphAt(targetBlock: PdfTextBlock, touchXPt: Float, touchYPt: Float, gesture: TextGesture) {
            val coord = latestCoordinator
            val currentState = coord?.selectionState?.value
            val current = currentState?.selectedText
            val currentIsSameBlock = current != null &&
                (current.id == targetBlock.id || current.id.startsWith("${targetBlock.id}_L"))
            val alreadySelected = currentIsSameBlock && currentState.isEditingInPlace == false
            if (currentState?.isEditingInPlace == true && current != null && !currentIsSameBlock) {
                coord.finishEditing()
            }
            val charIdx = targetBlock.hitTestCharacterIndex(touchXPt, touchYPt)
            when {
                gesture == TextGesture.Tap && !alreadySelected -> {
                    coord?.selectText(targetBlock, startInPlaceEditing = false, charIndex = charIdx)
                }
                gesture == TextGesture.DoubleTap -> {
                    coord?.selectText(targetBlock, startInPlaceEditing = true, charIndex = charIdx)
                    val (s, e) = com.mattar.app.features.viewer.editor.wordRangeAt(targetBlock.text, charIdx)
                    coord?.updateSelection(s, e)
                }
                else -> coord?.selectText(targetBlock, startInPlaceEditing = true, charIndex = charIdx)
            }
            latestOnTextTap(targetBlock)
        }

        val pageNotes = noteAnnotations
        val pageMarkups = markupAnnotations
        val pageInks = inkAnnotations
        val pageShapes = shapeAnnotations
        val pageStamps = stampAnnotations
        val pageFreeTexts = freeTextAnnotations
        val latestPageNotes by rememberUpdatedState(pageNotes)
        val latestPageMarkups by rememberUpdatedState(pageMarkups)
        val latestPageInks by rememberUpdatedState(pageInks)
        val latestPageShapes by rememberUpdatedState(pageShapes)
        val latestPageStamps by rememberUpdatedState(pageStamps)
        val latestPageFreeTexts by rememberUpdatedState(pageFreeTexts)
        val latestSelectedImageId by rememberUpdatedState(selection.selectedImageId)
        val latestSelectedVectorId by rememberUpdatedState(selection.selectedVectorId)
        val latestSelectedInkId by rememberUpdatedState(selection.selectedInkId)
        val latestSelectedShapeId by rememberUpdatedState(selection.selectedShapeId)
        val latestSelectedStampId by rememberUpdatedState(selection.selectedStampId)
        val latestSelectedMarkupId by rememberUpdatedState(selection.selectedMarkupId)
        val latestSelectedFreeTextId by rememberUpdatedState(selection.selectedFreeTextId)

        var lastCycleTapPx by remember(pageIndex, mode, editTool, annotateTool) { mutableStateOf<Offset?>(null) }
        var lastCycleKeys by remember(pageIndex, mode, editTool, annotateTool) { mutableStateOf<List<String>>(emptyList()) }
        var lastCycleIndex by remember(pageIndex, mode, editTool, annotateTool) { mutableIntStateOf(-1) }

        fun dispatchPageHitTarget(target: PageHitTarget, ptX: Float, ptY: Float) {
            when (target) {
                is PageHitTarget.FreeText -> latestOnSelectFreeText(target.freeText.id)
                is PageHitTarget.Stamp -> latestOnSelectStamp(target.stamp.id)
                is PageHitTarget.Shape -> latestOnSelectShape(target.shape.id)
                is PageHitTarget.Ink -> latestOnSelectInk(target.ink.id)
                is PageHitTarget.Markup -> latestOnSelectMarkup(target.markup.id)
                is PageHitTarget.Image -> {
                    latestCoordinator?.selectImage(target.block)
                    latestOnImageTap(target.block)
                }
                is PageHitTarget.Text -> {
                    if (editTool == EditTool.Redact) {
                        latestOnRedactTextBlock(target.block)
                    } else {
                        selectParagraphAt(target.block, ptX, ptY, TextGesture.Tap)
                    }
                }
                is PageHitTarget.Vector -> latestOnSelectVector(target.vector)
            }
        }

        fun matchesCurrentSelection(target: PageHitTarget): Boolean {
            return when (target) {
                is PageHitTarget.FreeText -> latestSelectedFreeTextId == target.freeText.id
                is PageHitTarget.Stamp -> latestSelectedStampId == target.stamp.id
                is PageHitTarget.Shape -> latestSelectedShapeId == target.shape.id
                is PageHitTarget.Ink -> latestSelectedInkId == target.ink.id
                is PageHitTarget.Markup -> latestSelectedMarkupId == target.markup.id
                is PageHitTarget.Image -> (latestSelectedImageId ?: latestCoordinator?.selectionState?.value?.selectedImage?.id) == target.block.id
                is PageHitTarget.Text -> {
                    val curId = latestCoordinator?.selectionState?.value?.selectedText?.id
                    curId != null && (curId == target.block.id || curId.startsWith("${target.block.id}_L"))
                }
                is PageHitTarget.Vector -> latestSelectedVectorId == target.vector.id
            }
        }

        fun collectCurrentHitStack(ptX: Float, ptY: Float, minHitPt: Float): List<PageHitTarget> {
            return collectPageHitStack(
                ptX = ptX,
                ptY = ptY,
                minHitSizePt = minHitPt,
                mode = mode,
                editTool = editTool,
                annotateTool = annotateTool,
                hasNewTextDraft = latestNewTextDraft != null,
                freeTexts = latestPageFreeTexts,
                stamps = latestPageStamps,
                shapes = latestPageShapes,
                inks = latestPageInks,
                markups = latestPageMarkups,
                nonBackdropImages = latestNonBackdropImages,
                textBlocks = latestPageTextBlocks,
                nonBackdropVectors = latestNonBackdropVectors,
            )
        }

        fun handleCycleOrSelectTap(
            ptX: Float,
            ptY: Float,
            screenOffset: Offset?,
            fallbackDeselect: (() -> Unit)? = null,
            onSingleTextTap: ((PdfTextBlock) -> Unit)? = null,
        ) {
            val currentScope = latestScope
            val minHitPt = with(currentScope.density) { 10.dp.toPx() } /
                currentScope.scaleFactor.coerceAtLeast(0.001f)
            val tapPx = screenOffset ?: currentScope.converter.visualPdfToScreenMatrix.let { mat ->
                Offset(mat.mapX(ptX, ptY), mat.mapY(ptX, ptY))
            }
            val cycleTolerancePx = with(currentScope.density) { 14.dp.toPx() }
            val stack = collectCurrentHitStack(ptX, ptY, minHitPt)
            if (stack.isEmpty()) {
                lastCycleTapPx = null
                lastCycleKeys = emptyList()
                lastCycleIndex = -1
                if (fallbackDeselect != null) {
                    fallbackDeselect()
                } else {
                    latestOnSelectInk(null)
                    latestOnSelectShape(null)
                    latestOnSelectStamp(null)
                    latestOnSelectMarkup(null)
                    latestOnSelectFreeText(null)
                    if (mode == EditorMode.Edit) {
                        if (editTool == EditTool.Text) {
                            latestOnAddTextTapAt(ptX, ptY)
                        } else if (editTool != EditTool.Redact) {
                            latestOnPageTap()
                        }
                    }
                }
                return
            }
            if (stack.size == 1) {
                lastCycleTapPx = tapPx
                lastCycleKeys = listOf(stack[0].key)
                lastCycleIndex = 0
                val single = stack[0]
                if (matchesCurrentSelection(single)) {
                    if (single is PageHitTarget.Text && onSingleTextTap != null) {
                        onSingleTextTap(single.block)
                    } else if (fallbackDeselect != null) {
                        fallbackDeselect()
                    } else {
                        dispatchPageHitTarget(single, ptX, ptY)
                    }
                } else {
                    dispatchPageHitTarget(single, ptX, ptY)
                }
                return
            }
            val keys = stack.map { it.key }
            val prevTap = lastCycleTapPx
            val sameTapSpot = prevTap != null && (tapPx - prevTap).getDistance() <= cycleTolerancePx
            val selectedIdx = stack.indexOfFirst { matchesCurrentSelection(it) }
            val nextIdx = when {
                sameTapSpot && keys == lastCycleKeys && lastCycleIndex >= 0 -> (lastCycleIndex + 1) % stack.size
                selectedIdx >= 0 -> (selectedIdx + 1) % stack.size
                else -> 0
            }
            lastCycleTapPx = tapPx
            lastCycleKeys = keys
            lastCycleIndex = nextIdx
            dispatchPageHitTarget(stack[nextIdx], ptX, ptY)
        }

        // Unified page-level tap & hit-test overlay (never keyed on scaleFactor so pinch-zoom causes 0 restarts).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("page_unified_hit_overlay_$pageIndex")
                .pointerInput(pageIndex, mode, editTool, annotateTool, shapeType, signTool) {
                    detectTapGestures(
                        onTap = { offset ->
                            val currentScope = latestScope
                            val pt = currentScope.converter.screenPxToVisualPdf(offset.x, offset.y)
                            val ptX = pt.x
                            val ptY = pt.y
                            when (mode) {
                                EditorMode.Read -> {
                                    if (latestReadSelectionResult != null) {
                                        updateReadSelection(null, null)
                                    } else {
                                        val loadedLinks = cachedPageLinks
                                        val linkLoader = latestOnLoadPageLinks
                                        if (loadedLinks != null) {
                                            val hit = findPdfLinkAt(loadedLinks, ptX, ptY)
                                            if (hit != null) {
                                                latestOnLinkClicked(hit)
                                            } else {
                                                latestOnReadPageTap()
                                            }
                                        } else if (linkLoader != null) {
                                            readSelectionScope.launch {
                                                val links = runCatching { linkLoader(pageIndex) }.getOrDefault(emptyList())
                                                cachedPageLinks = links
                                                val hit = findPdfLinkAt(links, ptX, ptY)
                                                if (hit != null) {
                                                    latestOnLinkClicked(hit)
                                                } else {
                                                    latestOnReadPageTap()
                                                }
                                            }
                                        } else {
                                            latestOnReadPageTap()
                                        }
                                    }
                                }
                                EditorMode.Edit -> {
                                    handleCycleOrSelectTap(ptX = ptX, ptY = ptY, screenOffset = offset)
                                }
                                EditorMode.Annotate -> {
                                    when (annotateTool) {
                                        AnnotateTool.Select -> {
                                            handleCycleOrSelectTap(
                                                ptX = ptX,
                                                ptY = ptY,
                                                screenOffset = offset,
                                                fallbackDeselect = {
                                                    latestOnSelectInk(null)
                                                    latestOnSelectShape(null)
                                                    latestOnSelectStamp(null)
                                                    latestOnSelectMarkup(null)
                                                    latestOnSelectFreeText(null)
                                                },
                                            )
                                        }
                                        AnnotateTool.Note -> latestOnDropNoteAt(ptX, ptY)
                                        AnnotateTool.Stamp -> latestOnDropStampAt(ptX, ptY)
                                        AnnotateTool.FreeText -> latestOnDropFreeTextAt(ptX, ptY)
                                        AnnotateTool.Shape, AnnotateTool.Rectangle, AnnotateTool.Circle, AnnotateTool.Arrow, AnnotateTool.Line -> {
                                            val resolvedType = when (annotateTool) {
                                                AnnotateTool.Rectangle -> ShapeType.Rectangle
                                                AnnotateTool.Circle -> ShapeType.Circle
                                                AnnotateTool.Arrow -> ShapeType.Arrow
                                                AnnotateTool.Line -> ShapeType.Line
                                                else -> shapeType
                                            }
                                            when (resolvedType) {
                                                ShapeType.Rectangle -> latestOnDropShapeAt(ShapeType.Rectangle, ptX - 60f, ptY - 35f, 120f, 70f)
                                                ShapeType.Circle -> latestOnDropShapeAt(ShapeType.Circle, ptX - 45f, ptY - 45f, 90f, 90f)
                                                ShapeType.Arrow -> latestOnDropShapeAt(ShapeType.Arrow, ptX - 55f, ptY - 18f, 110f, 36f)
                                                ShapeType.Line -> latestOnDropShapeAt(ShapeType.Line, ptX - 60f, ptY, 120f, 0f)
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                                EditorMode.Sign -> {
                                    latestOnSignTapAt(ptX, ptY)
                                }
                                else -> Unit
                            }
                        },
                        onDoubleTap = { offset ->
                            if (mode == EditorMode.Edit && editTool != EditTool.Redact) {
                                val currentScope = latestScope
                                val pt = currentScope.converter.screenPxToVisualPdf(offset.x, offset.y)
                                val minHitPt = with(currentScope.density) { 10.dp.toPx() } /
                                    currentScope.scaleFactor.coerceAtLeast(0.001f)
                                val hit = hitTestEditPageTarget(
                                    ptX = pt.x,
                                    ptY = pt.y,
                                    minHitSizePt = minHitPt,
                                    textBlocks = latestPageTextBlocks,
                                    nonBackdropImages = emptyList(),
                                    nonBackdropVectors = emptyList(),
                                    editTool = editTool,
                                    hasNewTextDraft = latestNewTextDraft != null,
                                )
                                if (hit is EditPageHitTarget.Text) {
                                    selectParagraphAt(hit.block, pt.x, pt.y, TextGesture.DoubleTap)
                                }
                            }
                        },
                    )
                },
        )

        // -----------------------------------------------------------------------------------------
        // Pluggable Custom Overlays
        // -----------------------------------------------------------------------------------------
        customOverlays.forEach { overlay ->
            overlay(scope)
        }

        // Text nodes use the extractor's column-aware (or tagged) reading order.
        // Emitted only when assistive input (TalkBack / Switch Access) is active.
        val highlightParagraphLabel = stringResource(R.string.action_highlight_paragraph)
        val underlineParagraphLabel = stringResource(R.string.action_underline_paragraph)
        val strikeoutParagraphLabel = stringResource(R.string.action_strikeout_paragraph)
        val redactParagraphLabel = stringResource(R.string.action_redact_paragraph)

        if (accessibleInputEnabled && mode != EditorMode.Edit) {
            pageTextBlocks.forEachIndexed { index, block ->
                val blockActions = if (mode == EditorMode.Annotate) {
                    listOf(
                        CustomAccessibilityAction(highlightParagraphLabel) {
                            onTextMarkup(block, AnnotateTool.Highlight)
                            true
                        },
                        CustomAccessibilityAction(underlineParagraphLabel) {
                            onTextMarkup(block, AnnotateTool.Underline)
                            true
                        },
                        CustomAccessibilityAction(strikeoutParagraphLabel) {
                            onTextMarkup(block, AnnotateTool.Strikeout)
                            true
                        },
                    )
                } else {
                    emptyList()
                }
                AccessibleTextBlock(
                    block = block,
                    hostScope = scope,
                    readingIndex = index,
                    extraActions = blockActions,
                    onActivate = {
                        if (mode == EditorMode.Annotate &&
                            (annotateTool == AnnotateTool.Highlight || annotateTool == AnnotateTool.Underline || annotateTool == AnnotateTool.Strikeout)
                        ) {
                            onTextMarkup(block, annotateTool)
                        } else {
                            onTextTap(block)
                        }
                    },
                )
            }
        }

        // -----------------------------------------------------------------------------------------
        val cycleOrSelectTap = remember(scope) {
            CycleOrSelectTapHandler { ptX, ptY, screenOffset, onSingleTextTap, fallbackDeselect ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = screenOffset,
                    onSingleTextTap = onSingleTextTap,
                    fallbackDeselect = fallbackDeselect,
                )
            }
        }

        if (mode == EditorMode.Edit) {
            PdfPageEditOverlays(
                renderConfig = renderConfig,
                content = content,
                selection = selection,
                tools = tools,
                editing = editing,
                callbacks = callbacks,
                scope = scope,
                widthDp = widthDp,
                heightDp = heightDp,
                scale = scale,
                renderWidthPx = renderWidthPx,
                readyBitmap = readyBitmap,
                pageColorFilter = pageColorFilter,
                coordSummary = coordSummary,
                activeEditBlock = activeEditBlock,
                nonBackdropImages = nonBackdropImages,
                nonBackdropVectors = nonBackdropVectors,
                redactParagraphLabel = redactParagraphLabel,
                onCycleOrSelectTap = cycleOrSelectTap,
            )
        }

        if (mode == EditorMode.Read && (pageTextBlocks.isNotEmpty() || callbacks.onLoadPageTextBlocks != null)) {
            PdfPageReadSelectionOverlay(
                renderConfig = renderConfig,
                pageTextBlocks = pageTextBlocks,
                callbacks = callbacks,
                scope = scope,
                widthDp = widthDp,
                heightDp = heightDp,
                scale = scale,
                readSelectionResult = readSelectionResult,
                onReadSelectionResultChange = { updated ->
                    updateReadSelection(updated, if (updated == null) null else latestReadSelectionAnchorPdf)
                },
                readSelectionAnchorPdf = readSelectionAnchorPdf,
                onReadSelectionAnchorPdfChange = { updatedAnchor ->
                    updateReadSelection(latestReadSelectionResult, updatedAnchor)
                },
            )
        }

        PdfPageStickyNotesOverlay(
            renderConfig = renderConfig,
            pageNotes = pageNotes,
            selection = selection,
            tools = tools,
            callbacks = callbacks,
            scope = scope,
            scale = scale,
            widthDp = widthDp,
            heightDp = heightDp,
            pageContainerColor = pageThemeTokens.pageContainer,
        )

        PdfPageSignOverlays(
            renderConfig = renderConfig,
            content = content,
            selection = selection,
            editing = editing,
            callbacks = callbacks,
            scope = scope,
            widthDp = widthDp,
            heightDp = heightDp,
            coordSummary = coordSummary,
        )

        if (mode == EditorMode.Annotate) {
            PdfPageAnnotateDrawingOverlays(
                renderConfig = renderConfig,
                content = content,
                tools = tools,
                callbacks = callbacks,
                scope = scope,
                scale = scale,
            )
        }

        if (mode == EditorMode.Annotate || mode == EditorMode.Edit) {
            PdfPageEditableAnnotationsOverlay(
                renderConfig = renderConfig,
                content = content,
                selection = selection,
                tools = tools,
                callbacks = callbacks,
                scope = scope,
                widthDp = widthDp,
                heightDp = heightDp,
                onCycleOrSelectTap = cycleOrSelectTap,
            )
        }

        // -----------------------------------------------------------------------------------------
        // Live In-Place New Text Box Overlay (Edit -> Add text, or Sign -> Text)
        // -----------------------------------------------------------------------------------------
        if (newTextDraft != null && newTextDraft.pageIndex == pageIndex) {
            LiveAddTextOverlay(
                draft = newTextDraft,
                hostScope = scope,
                onDraftChange = onNewTextDraftChange,
                keyboardRequestNonce = keyboardRequestNonce,
                formatPanelExpanded = formatPanelExpanded,
                formatPanelRequestNonce = formatPanelRequestNonce,
                pageColorTheme = pageColorTheme,
            )
        }
    }
}

internal fun interface CycleOrSelectTapHandler {
    fun invoke(
        ptX: Float,
        ptY: Float,
        screenOffset: Offset?,
        onSingleTextTap: ((PdfTextBlock) -> Unit)?,
        fallbackDeselect: (() -> Unit)?,
    )
}

@Composable
internal fun BoxScope.PdfPageEditOverlays(
    renderConfig: PdfPageRenderConfig,
    content: PdfPageContentData,
    selection: PdfPageSelectionState,
    tools: PdfPageToolConfig,
    editing: PdfPageEditingBindings,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    widthDp: Dp,
    heightDp: Dp,
    scale: Float,
    renderWidthPx: Int,
    readyBitmap: Bitmap?,
    pageColorFilter: ColorFilter?,
    coordSummary: ContentSelectionSummary,
    activeEditBlock: PdfTextBlock?,
    nonBackdropImages: List<PdfImageBlock>,
    nonBackdropVectors: List<PdfVectorBlock>,
    redactParagraphLabel: String,
    onCycleOrSelectTap: CycleOrSelectTapHandler,
) {
    val session = renderConfig.session
    val pageIndex = renderConfig.pageIndex
    val version = renderConfig.version
    val workingFile = renderConfig.workingFile
    val rustBackend = renderConfig.rustBackend
    val accessibleInputEnabled = renderConfig.accessibleInputEnabled
    val pageTextBlocks = content.textBlocks
    val pageImageBlocks = content.imageBlocks
    val selectedVectorId = selection.selectedVectorId
    val selectedImageId = selection.selectedImageId
    val imageCropMode = selection.imageCropMode
    val imageAspectLocked = selection.imageAspectLocked
    val imageCropRectPt = selection.imageCropRectPt
    val newTextDraft = selection.newTextDraft
    val editTool = tools.editTool
    val coordinator = editing.coordinator
    val keyboardRequestNonce = editing.keyboardRequestNonce
    val formatPanelExpanded = editing.formatPanelExpanded
    val formatPanelRequestNonce = editing.formatPanelRequestNonce
    val inlineBannerPulseNonce = editing.inlineBannerPulseNonce
    val onOpenEditInSheet = editing.onOpenEditInSheet
    val onActiveInlineIssueChange = editing.onActiveInlineIssueChange
    val onSelectVector = callbacks.onSelectVector
    val onVectorMoved = callbacks.onVectorMoved
    val onOpenVectorStyle = callbacks.onOpenVectorStyle
    val onDeleteVector = callbacks.onDeleteVector
    val onImageTap = callbacks.onImageTap
    val onImageMoved = callbacks.onImageMoved
    val onImageResized = callbacks.onImageResized
    val onImageRotated = callbacks.onImageRotated
    val onImageCropRectChanged = callbacks.onImageCropRectChanged
    val onRedactTextBlock = callbacks.onRedactTextBlock
    val onTextTap = callbacks.onTextTap
    val onDeleteText = callbacks.onDeleteText
    val latestScale by rememberUpdatedState(scale)
    val latestOnRedactArea by rememberUpdatedState(callbacks.onRedactArea)
    val clipboard = LocalClipboard.current
    var redactDragStart by remember { mutableStateOf<Offset?>(null) }
    var redactDragEnd by remember { mutableStateOf<Offset?>(null) }

    fun handleCycleOrSelectTap(
        ptX: Float,
        ptY: Float,
        screenOffset: Offset? = null,
        onSingleTextTap: ((PdfTextBlock) -> Unit)? = null,
        fallbackDeselect: (() -> Unit)? = null,
    ) = onCycleOrSelectTap.invoke(ptX, ptY, screenOffset, onSingleTextTap, fallbackDeselect)

    val overlayScope = rememberCoroutineScope()

    // 0. Selected native vector overlay and action pill (emitted only for the active vector).
    if (editTool == EditTool.Select && selectedVectorId != null) {
        val selectedVector = remember(nonBackdropVectors, selectedVectorId, pageIndex) {
            nonBackdropVectors.firstOrNull { it.pageIndex == pageIndex && it.id == selectedVectorId }
        }
        if (selectedVector != null) {
            VectorBlockOverlay(
                vector = selectedVector,
                hostScope = scope,
                selected = true,
                onTap = { onSelectVector(selectedVector) },
                onTapAt = { ptX, ptY ->
                    handleCycleOrSelectTap(
                        ptX = ptX,
                        ptY = ptY,
                        screenOffset = null,
                        fallbackDeselect = { onSelectVector(null) },
                    )
                },
                onMoved = { dx, dy -> onVectorMoved(selectedVector, dx, dy) },
            )
            VectorActionPill(
                vector = selectedVector,
                hostScope = scope,
                pageWidthDp = widthDp,
                pageHeightDp = heightDp,
                onStyle = { onOpenVectorStyle(selectedVector) },
                onDelete = { onDeleteVector(selectedVector) },
            )
        }
    }

    // 1. Selected image overlay (emitted only for the single active selected image;
    // passive image taps are handled by the unified page-level hit-test overlay).
    if (editTool != EditTool.Redact && (editTool != EditTool.Text || newTextDraft == null)) {
        val activeSelectedImgId = selectedImageId ?: coordSummary.selectedImage?.id
        val selectedImage = remember(pageImageBlocks, nonBackdropImages, activeSelectedImgId, pageIndex) {
            if (activeSelectedImgId == null) {
                null
            } else {
                nonBackdropImages.firstOrNull { it.pageIndex == pageIndex && it.id == activeSelectedImgId }
                    ?: pageImageBlocks.firstOrNull { it.pageIndex == pageIndex && it.id == activeSelectedImgId }
            }
        }
        if (selectedImage != null) {
            val defaultCrop = RectF(
                selectedImage.x,
                selectedImage.y,
                selectedImage.x + selectedImage.width,
                selectedImage.y + selectedImage.height,
            )
            InteractiveImageOverlay(
                block = selectedImage,
                hostScope = scope,
                selected = true,
                cropMode = imageCropMode,
                aspectLocked = imageAspectLocked,
                cropRectPt = imageCropRectPt ?: defaultCrop,
                onTap = {
                    coordinator?.selectImage(selectedImage)
                    onImageTap(selectedImage)
                },
                onSelectedBodyTapAt = { ptX, ptY ->
                    handleCycleOrSelectTap(
                        ptX = ptX,
                        ptY = ptY,
                        screenOffset = null,
                        fallbackDeselect = {
                            coordinator?.selectImage(selectedImage)
                            onImageTap(selectedImage)
                        },
                    )
                },
                onMoved = { dx, dy -> onImageMoved(selectedImage, dx, dy) },
                onResized = { nx, ny, nw, nh -> onImageResized(selectedImage, nx, ny, nw, nh) },
                onRotated = { deg -> onImageRotated(selectedImage, deg) },
                onCropRectChanged = onImageCropRectChanged,
            )
        }
    }

    // 2. Assistive text nodes (gated on active TalkBack / Switch Access).
    if (accessibleInputEnabled) {
        val editingId = activeEditBlock?.id
        pageTextBlocks.forEachIndexed { readingIndex, block ->
            val isEditingThisBlock = editingId != null &&
                (editingId == block.id || editingId.startsWith("${block.id}_L"))
            if (!isEditingThisBlock) {
                val editBlockActions = if (editTool == EditTool.Redact) {
                    listOf(
                        CustomAccessibilityAction(redactParagraphLabel) {
                            onRedactTextBlock(block)
                            true
                        },
                    )
                } else {
                    emptyList()
                }
                AccessibleTextBlock(
                    block = block,
                    hostScope = scope,
                    readingIndex = readingIndex,
                    actionLabel = if (editTool == EditTool.Redact) redactParagraphLabel else null,
                    extraActions = editBlockActions,
                    onActivate = {
                        if (editTool == EditTool.Redact) {
                            onRedactTextBlock(block)
                        } else {
                            if (coordSummary.isEditingInPlace) coordinator?.finishEditing()
                            coordinator?.selectText(block, startInPlaceEditing = true)
                            onTextTap(block)
                        }
                    },
                )
            }
        }
    }

    // 3. Active selection chrome and action pill (only for the single selected block on this page).
    val selectedBlock = coordSummary.selectedText?.takeIf { it.pageIndex == pageIndex }
    val selectedLineOwner = if (!coordSummary.isEditingInPlace &&
        selectedBlock != null &&
        editTool != EditTool.Redact &&
        (editTool != EditTool.Text || newTextDraft == null)
    ) {
        pageTextBlocks.firstOrNull {
            it.pageIndex == pageIndex &&
                (selectedBlock.id == it.id || selectedBlock.id.startsWith("${it.id}_L"))
        }
    } else {
        null
    }
    if (selectedLineOwner != null && selectedBlock != null) {
        val pageBlocks = remember(pageTextBlocks, selectedLineOwner.id, selectedBlock.id) {
            pageTextBlocks.filter { it.id != selectedLineOwner.id && it.id != selectedBlock.id }
        }
        SelectedTextBox(
            block = selectedBlock,
            siblingBlocks = pageBlocks,
            hostScope = scope,
            pageBitmap = readyBitmap,
            pageColorFilter = pageColorFilter,
            onTapAt = { x, y ->
                handleCycleOrSelectTap(
                    ptX = x,
                    ptY = y,
                    screenOffset = null,
                    onSingleTextTap = {
                        coordinator?.selectText(selectedBlock, startInPlaceEditing = true, charIndex = selectedBlock.hitTestCharacterIndex(x, y))
                    },
                )
            },
            onDoubleTapAt = { x, y ->
                val idx = selectedBlock.hitTestCharacterIndex(x, y)
                coordinator?.selectText(selectedBlock, startInPlaceEditing = true, charIndex = idx)
                val (s, e) = com.mattar.app.features.viewer.editor.wordRangeAt(selectedBlock.text, idx)
                coordinator?.updateSelection(s, e)
            },
            onMoved = { dx, dy ->
                overlayScope.launch { coordinator?.moveText(selectedBlock, dx, dy) }
            },
            onResized = { newWidthPt ->
                overlayScope.launch { coordinator?.resizeTextWidth(selectedBlock, newWidthPt) }
            },
            onResizedFromLeft = { dxPt, newWidthPt ->
                overlayScope.launch { coordinator?.resizeTextWidthFromLeft(selectedBlock, dxPt, newWidthPt) }
            },
            onRotated = { deltaDeg ->
                overlayScope.launch { coordinator?.rotateText(selectedBlock, deltaDeg) }
            },
        )
        val isReadOnlyBlock = selectedBlock.isReadOnly || com.mattar.app.model.unsupportedScriptIn(selectedBlock.text) != null
        FloatingTextActionPill(
            block = selectedBlock,
            isReadOnly = isReadOnlyBlock,
            hostScope = scope,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
            siblingBlocks = pageBlocks,
            onEdit = { coordinator?.selectText(selectedBlock, startInPlaceEditing = true) },
            onCopy = {
                val textToCopy = selectedBlock.text
                overlayScope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("PDF text", textToCopy)))
                }
            },
            onDelete = {
                if (!isReadOnlyBlock) {
                    onDeleteText(selectedBlock)
                    coordinator?.cancelEditing()
                }
            },
            onCancel = { coordinator?.cancelEditing() },
        )
    }

    // 4. Scoped active in-place editing layer: collects full coordinator.selectionState
    // only on the owning page while typing so sibling pages never recompose per keystroke.
    val editingOwner = if (activeEditBlock != null) {
        pageTextBlocks.firstOrNull { activeEditBlock.id == it.id || activeEditBlock.id.startsWith("${it.id}_L") }
    } else {
        null
    }
    if (editingOwner != null && activeEditBlock != null && coordinator != null) {
        ActiveInPlaceTextEditingLayer(
            session = session,
            activeEditBlock = activeEditBlock,
            coordinator = coordinator,
            scope = scope,
            widthDp = widthDp,
            renderWidthPx = renderWidthPx,
            version = version,
            workingFile = workingFile,
            rustBackend = rustBackend,
            keyboardRequestNonce = keyboardRequestNonce,
            formatPanelExpanded = formatPanelExpanded,
            formatPanelRequestNonce = formatPanelRequestNonce,
            pageColorFilter = pageColorFilter,
            onOpenEditInSheet = onOpenEditInSheet,
            onActiveInlineIssueChange = onActiveInlineIssueChange,
            inlineBannerPulseNonce = inlineBannerPulseNonce,
        )
    }

    // Redaction drag marquee
    if (editTool == EditTool.Redact) {
        val errorColor = MaterialTheme.colorScheme.error
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pageIndex) {
                    detectSingleFingerDragGestures(
                        onDragStart = { offset ->
                            redactDragStart = offset
                            redactDragEnd = offset
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            redactDragEnd = change.position
                        },
                        onDragEnd = {
                            val start = redactDragStart
                            val end = redactDragEnd
                            if (start != null && end != null) {
                                val activeScale = latestScale
                                val left = min(start.x, end.x) / activeScale
                                val top = min(start.y, end.y) / activeScale
                                val right = max(start.x, end.x) / activeScale
                                val bottom = max(start.y, end.y) / activeScale
                                if (right - left > 8f && bottom - top > 8f) {
                                    latestOnRedactArea(RectF(left, top, right, bottom))
                                }
                            }
                            redactDragStart = null
                            redactDragEnd = null
                        },
                        onDragCancel = {
                            redactDragStart = null
                            redactDragEnd = null
                        },
                    )
                },
        ) {
            val start = redactDragStart
            val end = redactDragEnd
            if (start != null && end != null) {
                val left = min(start.x, end.x)
                val top = min(start.y, end.y)
                val w = abs(end.x - start.x)
                val h = abs(end.y - start.y)
                drawRect(
                    color = errorColor.copy(alpha = 0.22f),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                )
                drawRect(
                    color = errorColor,
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                    ),
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.PdfPageReadSelectionOverlay(
    renderConfig: PdfPageRenderConfig,
    pageTextBlocks: List<PdfTextBlock>,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    widthDp: Dp,
    heightDp: Dp,
    scale: Float,
    readSelectionResult: SelectiveTextSelectionResult?,
    onReadSelectionResultChange: (SelectiveTextSelectionResult?) -> Unit,
    readSelectionAnchorPdf: Offset?,
    onReadSelectionAnchorPdfChange: (Offset?) -> Unit,
) {
    val pageIndex = renderConfig.pageIndex
    val version = renderConfig.version
    val onLoadPageTextBlocks = callbacks.onLoadPageTextBlocks
    val onReadTextCopied = callbacks.onReadTextCopied
    val latestOnReadTextShare by rememberUpdatedState(callbacks.onReadTextShare)
    val latestOnReadTextDefine by rememberUpdatedState(callbacks.onReadTextDefine)
    val onSelectiveTextMarkup = callbacks.onSelectiveTextMarkup
    val latestOnSelectiveHighlightWithNote by rememberUpdatedState(callbacks.onSelectiveHighlightWithNote)
    val latestOnReadTextSearch by rememberUpdatedState(callbacks.onReadTextSearch)
    val latestScope by rememberUpdatedState(scope)
    val readSelectionScope = rememberCoroutineScope()
    val hapticFeedback = androidx.compose.ui.platform.LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    val latestReadSelectionAnchorPdf by rememberUpdatedState(readSelectionAnchorPdf)

    val selectionHighlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    var onDemandReadBlocks by remember(pageIndex, version) { mutableStateOf<List<PdfTextBlock>>(emptyList()) }
    val effectiveReadBlocks = pageTextBlocks.ifEmpty { onDemandReadBlocks }
    val readLineIndex = remember(effectiveReadBlocks) { buildTextMarkupLineIndex(effectiveReadBlocks) }
    val latestEffectiveReadBlocks by rememberUpdatedState(effectiveReadBlocks)
    val latestReadLineIndex by rememberUpdatedState(readLineIndex)
    val latestOnLoadPageTextBlocks by rememberUpdatedState(onLoadPageTextBlocks)
    ComposeCanvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(pageIndex, version) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { startPx ->
                        val startPdf = latestScope.converter.screenPxToVisualPdf(startPx.x, startPx.y)
                        val currentBlocks = latestEffectiveReadBlocks
                        if (currentBlocks.isNotEmpty()) {
                            val wordSel = computeWordSelectionAt(currentBlocks, startPdf)
                            if (!wordSel.isEmpty) {
                                hapticFeedback.performHapticFeedback(
                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                                )
                                onReadSelectionAnchorPdfChange(startPdf)
                                onReadSelectionResultChange(wordSel)
                            } else {
                                onReadSelectionAnchorPdfChange(null)
                                onReadSelectionResultChange(null)
                            }
                        } else {
                            val loader = latestOnLoadPageTextBlocks
                            if (loader != null) {
                                onReadSelectionAnchorPdfChange(startPdf)
                                readSelectionScope.launch {
                                    val loaded = loader(pageIndex)
                                    onDemandReadBlocks = loaded
                                    if (loaded.isNotEmpty()) {
                                        val wordSel = computeWordSelectionAt(loaded, startPdf)
                                        if (!wordSel.isEmpty) {
                                            hapticFeedback.performHapticFeedback(
                                                androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                                            )
                                            onReadSelectionResultChange(wordSel)
                                        } else {
                                            onReadSelectionAnchorPdfChange(null)
                                            onReadSelectionResultChange(null)
                                        }
                                    } else {
                                        onReadSelectionAnchorPdfChange(null)
                                        onReadSelectionResultChange(null)
                                    }
                                }
                            }
                        }
                    },
                    onDrag = { change, _ ->
                        val anchor = latestReadSelectionAnchorPdf ?: return@detectDragGesturesAfterLongPress
                        change.consume()
                        val lineIndex = latestReadLineIndex
                        if (lineIndex.isEmpty) return@detectDragGesturesAfterLongPress
                        val currentPdf = latestScope.converter.screenPxToVisualPdf(change.position.x, change.position.y)
                        val dragSel = computeSelectiveTextSelection(lineIndex, anchor, currentPdf)
                        if (!dragSel.isEmpty) {
                            onReadSelectionResultChange(dragSel)
                        }
                    },
                    onDragEnd = {
                        onReadSelectionAnchorPdfChange(null)
                    },
                    onDragCancel = {
                        onReadSelectionAnchorPdfChange(null)
                    },
                )
            },
    ) {
        val activeSel = readSelectionResult
        if (activeSel != null && !activeSel.isEmpty) {
            val mat = scope.converter.visualPdfToScreenMatrix
            activeSel.spans.forEach { span ->
                val l = mat.mapX(span.rectPt.left, span.rectPt.top)
                val t = mat.mapY(span.rectPt.left, span.rectPt.top)
                val r = mat.mapX(span.rectPt.right, span.rectPt.bottom)
                val b = mat.mapY(span.rectPt.right, span.rectPt.bottom)
                drawRoundRect(
                    color = selectionHighlightColor,
                    topLeft = Offset(l - 1f * scale, t - 1f * scale),
                    size = Size((r - l) + 2f * scale, (b - t) + 2f * scale),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
            }
        }
    }

    val activeSel = readSelectionResult
    if (activeSel != null && !activeSel.isEmpty) {
        val firstSpan = activeSel.spans.first()
        val lastSpan = activeSel.spans.last()
        val startHandleAnchorPdf = Offset(
            x = firstSpan.rectPt.left,
            y = (firstSpan.rectPt.top + firstSpan.rectPt.bottom) * 0.5f,
        )
        val endHandleAnchorPdf = Offset(
            x = lastSpan.rectPt.right,
            y = (lastSpan.rectPt.top + lastSpan.rectPt.bottom) * 0.5f,
        )
        ReadSelectionTeardropHandle(
            isStart = true,
            anchorXPt = firstSpan.rectPt.left,
            anchorBottomYPt = firstSpan.rectPt.bottom,
            hostScope = scope,
            fixedOtherEndPdf = endHandleAnchorPdf,
            currentSelfPdf = startHandleAnchorPdf,
            onDragToPdfPoint = { newPointPdf, fixedEndPdf ->
                val lineIndex = latestReadLineIndex
                if (!lineIndex.isEmpty) {
                    val updated = computeSelectiveTextSelection(lineIndex, newPointPdf, fixedEndPdf)
                    if (!updated.isEmpty) {
                        onReadSelectionResultChange(updated)
                    }
                }
            },
        )
        ReadSelectionTeardropHandle(
            isStart = false,
            anchorXPt = lastSpan.rectPt.right,
            anchorBottomYPt = lastSpan.rectPt.bottom,
            hostScope = scope,
            fixedOtherEndPdf = startHandleAnchorPdf,
            currentSelfPdf = endHandleAnchorPdf,
            onDragToPdfPoint = { newPointPdf, fixedStartPdf ->
                val lineIndex = latestReadLineIndex
                if (!lineIndex.isEmpty) {
                    val updated = computeSelectiveTextSelection(lineIndex, fixedStartPdf, newPointPdf)
                    if (!updated.isEmpty) {
                        onReadSelectionResultChange(updated)
                    }
                }
            },
        )
        ReadTextSelectionActionBar(
            selection = activeSel,
            hostScope = scope,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
            onCopy = {
                val textToCopy = activeSel.selectedText
                readSelectionScope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("PDF text", textToCopy)))
                }
                onReadTextCopied(textToCopy)
                onReadSelectionResultChange(null)
            },
            onShare = {
                val textToShare = activeSel.selectedText.trim()
                onReadSelectionResultChange(null)
                if (textToShare.isNotEmpty()) {
                    latestOnReadTextShare(textToShare)
                }
            },
            onDefine = {
                val textToDefine = activeSel.selectedText.trim()
                onReadSelectionResultChange(null)
                if (textToDefine.isNotEmpty()) {
                    latestOnReadTextDefine(textToDefine)
                }
            },
            onHighlight = {
                onSelectiveTextMarkup(activeSel.spans, AnnotateTool.Highlight)
                onReadSelectionResultChange(null)
            },
            onHighlightWithNote = {
                latestOnSelectiveHighlightWithNote(activeSel.spans)
                onReadSelectionResultChange(null)
            },
            onUnderline = {
                onSelectiveTextMarkup(activeSel.spans, AnnotateTool.Underline)
                onReadSelectionResultChange(null)
            },
            onStrikeout = {
                onSelectiveTextMarkup(activeSel.spans, AnnotateTool.Strikeout)
                onReadSelectionResultChange(null)
            },
            onSearch = {
                val query = activeSel.selectedText.trim()
                onReadSelectionResultChange(null)
                if (query.isNotEmpty()) {
                    latestOnReadTextSearch(query)
                }
            },
        )
    }
}

@Composable
internal fun BoxScope.PdfPageStickyNotesOverlay(
    renderConfig: PdfPageRenderConfig,
    pageNotes: List<PdfNoteAnnotation>,
    selection: PdfPageSelectionState,
    tools: PdfPageToolConfig,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    scale: Float,
    widthDp: Dp,
    heightDp: Dp,
    pageContainerColor: Color,
) {
    val mode = renderConfig.mode
    val pendingNotePosition = selection.pendingNotePosition
    val annotateTool = tools.annotateTool
    val editTool = tools.editTool
    val onNoteTap = callbacks.onNoteTap
    val onNoteMove = callbacks.onNoteMove

    if (pendingNotePosition != null && (mode == EditorMode.Annotate || mode == EditorMode.Edit)) {
        val draftCenterX = scope.toScreenDp(pendingNotePosition.first)
        val draftCenterY = scope.toScreenDp(pendingNotePosition.second)
        val scheme = MaterialTheme.colorScheme
        Box(
            modifier = Modifier
                .zIndex(25f)
                .offset(
                    x = (draftCenterX - 15.dp).coerceIn((-15).dp, widthDp - 15.dp),
                    y = (draftCenterY - 15.dp).coerceIn((-15).dp, heightDp - 15.dp),
                )
                .size(30.dp)
                .testTag("pending_sticky_note_preview"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = scheme.primaryContainer.copy(alpha = 0.85f),
                border = androidx.compose.foundation.BorderStroke(1.5.dp, scheme.primary),
                shadowElevation = 4.dp,
                modifier = Modifier.size(28.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.StickyNote2,
                        contentDescription = stringResource(R.string.viewer_new_sticky_note_position_cd),
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
    if ((mode == EditorMode.Read || mode == EditorMode.Annotate || mode == EditorMode.Edit) && pageNotes.isNotEmpty()) {
        val canInteractNotes = mode == EditorMode.Read ||
            (mode == EditorMode.Annotate && (annotateTool == AnnotateTool.Select || annotateTool == AnnotateTool.Note)) ||
            (mode == EditorMode.Edit && editTool == EditTool.Select)
        val canDragNotes = (mode == EditorMode.Annotate && (annotateTool == AnnotateTool.Select || annotateTool == AnnotateTool.Note)) ||
            (mode == EditorMode.Edit && editTool == EditTool.Select)
        pageNotes.forEach { note ->
            androidx.compose.runtime.key(note.id) {
                StickyNotePin(
                    note = note,
                    canInteract = canInteractNotes,
                    canDrag = canDragNotes,
                    scale = scale,
                    widthDp = widthDp,
                    heightDp = heightDp,
                    pageWidthPt = scope.geometry.widthPt,
                    pageHeightPt = scope.geometry.heightPt,
                    baseCenterXDp = scope.toScreenDp(note.x),
                    baseCenterYDp = scope.toScreenDp(note.y),
                    pageContainerColor = pageContainerColor,
                    onTap = onNoteTap,
                    onMove = onNoteMove,
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.PdfPageSignOverlays(
    renderConfig: PdfPageRenderConfig,
    content: PdfPageContentData,
    selection: PdfPageSelectionState,
    editing: PdfPageEditingBindings,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    widthDp: Dp,
    heightDp: Dp,
    coordSummary: ContentSelectionSummary,
) {
    val pageIndex = renderConfig.pageIndex
    val mode = renderConfig.mode
    val pageColorTheme = renderConfig.pageColorTheme
    val pageFormFields = content.formFields
    val pageImageBlocks = content.imageBlocks
    val pageTrackedFormMarks = content.trackedFormMarks
    val trackedSignatureImageIds = content.trackedSignatureImageIds
    val trackedFormMarkIds = content.trackedFormMarkIds
    val selectedImageId = selection.selectedImageId
    val selectedFormMarkId = selection.selectedFormMarkId
    val pendingSignatureDraft = selection.pendingSignatureDraft
    val pendingFormMarkDraft = selection.pendingFormMarkDraft
    val activeFormFieldName = selection.activeFormFieldName
    val activeFormDraftTextProvider = selection.activeFormDraftTextProvider
    val coordinator = editing.coordinator
    val onFormFieldDraftChange = callbacks.onFormFieldDraftChange
    val onFormFieldActivate = callbacks.onFormFieldActivate
    val onFormFieldTap = callbacks.onFormFieldTap
    val onFormFieldCommit = callbacks.onFormFieldCommit
    val onFormFieldAdvanceNext = callbacks.onFormFieldAdvanceNext
    val onFormFieldDismiss = callbacks.onFormFieldDismiss
    val onImageTap = callbacks.onImageTap
    val onImageMoved = callbacks.onImageMoved
    val onImageResized = callbacks.onImageResized
    val onImageRotated = callbacks.onImageRotated
    val onImageCropRectChanged = callbacks.onImageCropRectChanged
    val onPendingSignatureDraftChange = callbacks.onPendingSignatureDraftChange
    val onConfirmSignatureDraft = callbacks.onConfirmSignatureDraft
    val onCancelSignatureDraft = callbacks.onCancelSignatureDraft
    val onPendingFormMarkDraftChange = callbacks.onPendingFormMarkDraftChange
    val onConfirmFormMarkDraft = callbacks.onConfirmFormMarkDraft
    val onCancelFormMarkDraft = callbacks.onCancelFormMarkDraft
    val onSelectFormMark = callbacks.onSelectFormMark
    val onUpdateFormMark = callbacks.onUpdateFormMark
    val onDeleteFormMark = callbacks.onDeleteFormMark

    if ((mode == EditorMode.Read || mode == EditorMode.Sign) && pageFormFields.isNotEmpty()) {
        pageFormFields.forEach { field ->
            val onActivateField = remember(field.fullyQualifiedName, onFormFieldActivate, onFormFieldTap) {
                { target: AcroFormFieldInfo ->
                    onFormFieldActivate(target)
                    onFormFieldTap(target)
                }
            }
            InPlaceAcroFormFieldOverlay(
                field = field,
                hostScope = scope,
                pageColorTheme = pageColorTheme,
                isActive = activeFormFieldName == field.fullyQualifiedName,
                draftTextProvider = activeFormDraftTextProvider,
                onDraftTextChange = onFormFieldDraftChange,
                onActivateField = onActivateField,
                onCommitValue = onFormFieldCommit,
                onAdvanceNext = onFormFieldAdvanceNext,
                onDismissActive = onFormFieldDismiss,
            )
        }
    }

    if (mode == EditorMode.Sign && trackedSignatureImageIds.isNotEmpty()) {
        val activeSelectedImgId = selectedImageId ?: coordSummary.selectedImage?.id
        pageImageBlocks.filter { it.id in trackedSignatureImageIds }.forEach { block ->
            val isSel = block.id == activeSelectedImgId
            val defaultCrop = RectF(block.x, block.y, block.x + block.width, block.y + block.height)
            InteractiveImageOverlay(
                block = block,
                hostScope = scope,
                selected = isSel,
                cropMode = false,
                aspectLocked = true,
                cropRectPt = defaultCrop,
                onTap = {
                    coordinator?.selectImage(block)
                    onImageTap(block)
                },
                onMoved = { dx, dy -> onImageMoved(block, dx, dy) },
                onResized = { nx, ny, nw, nh -> onImageResized(block, nx, ny, nw, nh) },
                onRotated = { deg -> onImageRotated(block, deg) },
                onCropRectChanged = onImageCropRectChanged,
            )
        }
    }

    if (mode == EditorMode.Sign && trackedFormMarkIds.isNotEmpty() && pageTrackedFormMarks.isNotEmpty()) {
        TrackedFormMarkOverlay(
            marks = pageTrackedFormMarks,
            trackedMarkIds = trackedFormMarkIds,
            selectedMarkId = selectedFormMarkId,
            hostScope = scope,
            pageWidthDp = widthDp,
            onSelectMark = onSelectFormMark,
            onUpdateMark = onUpdateFormMark,
            onDeleteMark = onDeleteFormMark,
        )
    }

    if (mode == EditorMode.Sign && pendingSignatureDraft != null && pendingSignatureDraft.pageIndex == pageIndex) {
        SignatureDraftOverlay(
            draft = pendingSignatureDraft,
            hostScope = scope,
            onDraftChange = onPendingSignatureDraftChange,
            onConfirm = onConfirmSignatureDraft,
            onCancel = onCancelSignatureDraft,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
        )
    }

    if (mode == EditorMode.Sign && pendingFormMarkDraft != null && pendingFormMarkDraft.pageIndex == pageIndex) {
        FormMarkDraftOverlay(
            draft = pendingFormMarkDraft,
            hostScope = scope,
            onDraftChange = onPendingFormMarkDraftChange,
            onConfirm = onConfirmFormMarkDraft,
            onCancel = onCancelFormMarkDraft,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
        )
    }
}

@Composable
internal fun BoxScope.PdfPageAnnotateDrawingOverlays(
    renderConfig: PdfPageRenderConfig,
    content: PdfPageContentData,
    tools: PdfPageToolConfig,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    scale: Float,
) {
    val pageIndex = renderConfig.pageIndex
    val version = renderConfig.version
    val pageTextBlocks = content.textBlocks
    val pageInks = content.inkAnnotations
    val annotateTool = tools.annotateTool
    val shapeType = tools.shapeType
    val penColor = tools.penColor
    val penWidth = tools.penWidth
    val penOpacity = tools.penOpacity
    val stylusOnlyMode = tools.stylusOnlyMode
    val highlighterColor = tools.highlighterColor
    val highlighterWidth = tools.highlighterWidth
    val highlighterOpacity = tools.highlighterOpacity
    val underlineColor = tools.underlineColor
    val strikeoutColor = tools.strikeoutColor
    val shapeColor = tools.shapeColor
    val shapeFillColor = tools.shapeFillColor
    val shapeStrokeWidth = tools.shapeStrokeWidth
    val shapeOpacity = tools.shapeOpacity
    val onEraseInkAnnotations = callbacks.onEraseInkAnnotations
    val latestScale by rememberUpdatedState(scale)
    val latestScope by rememberUpdatedState(scope)
    val latestOnSelectiveTextMarkup by rememberUpdatedState(callbacks.onSelectiveTextMarkup)
    val latestOnInkCompleted by rememberUpdatedState(callbacks.onInkCompleted)
    val latestOnDropShapeAt by rememberUpdatedState(callbacks.onDropShapeAt)

    val pendingCommittedStrokes = remember(pageIndex, version) { mutableStateListOf<PendingVisualStroke>() }
    var pendingCommittedMarkups by remember(pageIndex, version) {
        mutableStateOf<List<Triple<AnnotateTool, Int, List<SelectiveMarkupSpan>>>>(emptyList())
    }
    var markupDragStart by remember(pageIndex, annotateTool, pageTextBlocks, scale) { mutableStateOf<Offset?>(null) }
    var markupPreviewSpans by remember(pageIndex, annotateTool, pageTextBlocks, scale) {
        mutableStateOf<List<SelectiveMarkupSpan>>(emptyList())
    }
    val activeStrokeBuffer = remember(pageIndex, annotateTool) { IncrementalStrokeBuffer() }
    var shapeDragStart by remember(pageIndex, annotateTool) { mutableStateOf<Offset?>(null) }
    var shapeDragEnd by remember(pageIndex, annotateTool) { mutableStateOf<Offset?>(null) }

    val pageBlocks = pageTextBlocks

    // 1. Selective drag-to-markup layer (Text Highlight, Underline, Strikeout)
    if (annotateTool == AnnotateTool.Highlight ||
        annotateTool == AnnotateTool.Underline ||
        annotateTool == AnnotateTool.Strikeout
    ) {
        val markupColor = when (annotateTool) {
            AnnotateTool.Highlight -> highlighterColor
            AnnotateTool.Underline -> underlineColor
            else -> strikeoutColor
        }
        val markupLineIndex = remember(pageBlocks) { buildTextMarkupLineIndex(pageBlocks) }
        val markupAlpha = if (annotateTool == AnnotateTool.Highlight) highlighterOpacity else 0.92f
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pageIndex, annotateTool, markupLineIndex, markupColor, markupAlpha) {
                    detectSingleFingerDragGestures(
                        onDragStart = { offset ->
                            markupDragStart = offset
                            markupPreviewSpans = emptyList()
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val currentEnd = change.position
                            val st = markupDragStart
                            markupPreviewSpans = if (st != null) {
                                val converter = latestScope.converter
                                val startPdf = converter.screenPxToVisualPdf(st.x, st.y)
                                val endPdf = converter.screenPxToVisualPdf(currentEnd.x, currentEnd.y)
                                computeSelectiveTextMarkupRects(markupLineIndex, startPdf, endPdf)
                            } else {
                                emptyList()
                            }
                        },
                        onDragEnd = {
                            val spans = markupPreviewSpans
                            markupDragStart = null
                            markupPreviewSpans = emptyList()
                            if (spans.isNotEmpty()) {
                                pendingCommittedMarkups = pendingCommittedMarkups + Triple(annotateTool, markupColor, spans)
                                latestOnSelectiveTextMarkup(spans, annotateTool)
                            }
                        },
                        onDragCancel = {
                            markupDragStart = null
                            markupPreviewSpans = emptyList()
                        },
                    )
                },
        ) {
            fun drawMarkupSpans(tool: AnnotateTool, argb: Int, alpha: Float, spans: List<SelectiveMarkupSpan>) {
                val color = Color(argb or (0xFF shl 24)).copy(alpha = alpha)
                val mat = scope.converter.visualPdfToScreenMatrix
                spans.forEach { span ->
                    val l = mat.mapX(span.rectPt.left, span.rectPt.top)
                    val t = mat.mapY(span.rectPt.left, span.rectPt.top)
                    val r = mat.mapX(span.rectPt.right, span.rectPt.bottom)
                    val b = mat.mapY(span.rectPt.right, span.rectPt.bottom)
                    when (tool) {
                        AnnotateTool.Highlight -> drawRect(
                            color = color,
                            topLeft = Offset(l - 1.5f * scale, t - 1f * scale),
                            size = Size((r - l) + 3f * scale, (b - t) + 2f * scale),
                            blendMode = androidx.compose.ui.graphics.BlendMode.Multiply,
                        )
                        AnnotateTool.Underline -> {
                            val lineY = (b - 1.5f * scale).coerceAtLeast(t + 1f)
                            drawLine(
                                color = color,
                                start = Offset(l, lineY),
                                end = Offset(r, lineY),
                                strokeWidth = (1.5f * scale).coerceAtLeast(1.5f),
                                cap = StrokeCap.Round,
                            )
                        }
                        else -> {
                            val strikeY = t + (b - t) * 0.52f
                            drawLine(
                                color = color,
                                start = Offset(l, strikeY),
                                end = Offset(r, strikeY),
                                strokeWidth = (1.5f * scale).coerceAtLeast(1.5f),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            }

            pendingCommittedMarkups.forEach { (t, c, s) ->
                val a = if (t == AnnotateTool.Highlight) highlighterOpacity else 0.92f
                drawMarkupSpans(t, c, a, s)
            }
            if (markupPreviewSpans.isNotEmpty()) {
                drawMarkupSpans(annotateTool, markupColor, markupAlpha, markupPreviewSpans)
            }
        }
    }

    // 2. Shape drag-to-draw layer (drag to draw custom size, or tap to drop preset size)
    val isShapeMode = annotateTool in listOf(
        AnnotateTool.Shape, AnnotateTool.Rectangle, AnnotateTool.Circle, AnnotateTool.Arrow, AnnotateTool.Line,
    )
    if (isShapeMode) {
        val resolvedShape = when (annotateTool) {
            AnnotateTool.Rectangle -> ShapeType.Rectangle
            AnnotateTool.Circle -> ShapeType.Circle
            AnnotateTool.Arrow -> ShapeType.Arrow
            AnnotateTool.Line -> ShapeType.Line
            else -> shapeType
        }
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pageIndex, resolvedShape) {
                    detectSingleFingerDragGestures(
                        onDragStart = { offset ->
                            shapeDragStart = offset
                            shapeDragEnd = offset
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            shapeDragEnd = change.position
                        },
                        onDragEnd = {
                            val st = shapeDragStart
                            val en = shapeDragEnd
                            if (st != null && en != null) {
                                val activeScale = latestScale
                                val dx = abs(en.x - st.x) / activeScale
                                val dy = abs(en.y - st.y) / activeScale
                                if (dx > 6f || dy > 6f) {
                                    if (resolvedShape == ShapeType.Line || resolvedShape == ShapeType.Arrow) {
                                        latestOnDropShapeAt(
                                            resolvedShape,
                                            st.x / activeScale,
                                            st.y / activeScale,
                                            (en.x - st.x) / activeScale,
                                            (en.y - st.y) / activeScale,
                                        )
                                    } else {
                                        latestOnDropShapeAt(
                                            resolvedShape,
                                            min(st.x, en.x) / activeScale,
                                            min(st.y, en.y) / activeScale,
                                            dx.coerceAtLeast(12f),
                                            dy.coerceAtLeast(12f),
                                        )
                                    }
                                }
                            }
                            shapeDragStart = null
                            shapeDragEnd = null
                        },
                        onDragCancel = {
                            shapeDragStart = null
                            shapeDragEnd = null
                        },
                    )
                },
        ) {
            val st = shapeDragStart
            val en = shapeDragEnd
            if (st != null && en != null) {
                val alpha = shapeOpacity.coerceIn(0.15f, 1f)
                val c = Color(shapeColor or (0xFF shl 24)).copy(alpha = alpha)
                val fillC = shapeFillColor?.let { Color(it or (0xFF shl 24)).copy(alpha = alpha) }
                val sw = (shapeStrokeWidth * scale).coerceAtLeast(2f)
                val rectTopLeft = Offset(min(st.x, en.x), min(st.y, en.y))
                val rectSize = Size(abs(en.x - st.x), abs(en.y - st.y))
                when (resolvedShape) {
                    ShapeType.Rectangle -> {
                        if (fillC != null) drawRect(color = fillC, topLeft = rectTopLeft, size = rectSize)
                        drawRect(color = c, topLeft = rectTopLeft, size = rectSize, style = Stroke(width = sw))
                    }
                    ShapeType.Circle -> {
                        if (fillC != null) drawOval(color = fillC, topLeft = rectTopLeft, size = rectSize)
                        drawOval(color = c, topLeft = rectTopLeft, size = rectSize, style = Stroke(width = sw))
                    }
                    ShapeType.Line, ShapeType.Arrow -> drawLine(
                        color = c,
                        start = st,
                        end = en,
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }

    // 3. Instant-commit Pen, Freehand Highlighter & Whole-Stroke Eraser layer
    val isHighlighterTool = annotateTool == AnnotateTool.Highlighter
    val isPenTool = annotateTool == AnnotateTool.Pen
    val isEraserTool = annotateTool == AnnotateTool.Eraser
    if (isPenTool || isHighlighterTool || isEraserTool) {
        val activeColor = if (isHighlighterTool) highlighterColor else penColor
        val activeWidthPt = if (isHighlighterTool) highlighterWidth else penWidth
        val activeOpacity = if (isHighlighterTool) highlighterOpacity else penOpacity
        val latestStylusOnlyMode by rememberUpdatedState(stylusOnlyMode)
        val latestPageInks by rememberUpdatedState(pageInks)
        val latestOnEraseInkAnnotations by rememberUpdatedState(onEraseInkAnnotations)
        var eraserReticlePx by remember(pageIndex) { mutableStateOf<Offset?>(null) }
        var erasingHitIds by remember(pageIndex) { mutableStateOf<Set<String>>(emptySet()) }
        val eraserRadiusPx = with(LocalDensity.current) { 14.dp.toPx() }
        val scheme = MaterialTheme.colorScheme

        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(
                    pageIndex,
                    isHighlighterTool,
                    isEraserTool,
                    activeColor,
                    activeWidthPt,
                    activeOpacity,
                    activeStrokeBuffer,
                ) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerType = down.type
                        val isTailEraser = pointerType == androidx.compose.ui.input.pointer.PointerType.Eraser
                        val isErasingGesture = isEraserTool || isTailEraser

                        if (isErasingGesture) {
                            if (!isTailEraser && latestStylusOnlyMode &&
                                pointerType != androidx.compose.ui.input.pointer.PointerType.Stylus
                            ) {
                                return@awaitEachGesture
                            }
                            val activeScale = latestScale.coerceAtLeast(0.001f)
                            val radiusPt = (eraserRadiusPx / activeScale).coerceAtLeast(6f)
                            var prevPt = Offset(down.position.x / activeScale, down.position.y / activeScale)
                            var hitIds = findHitInkAnnotationIds(
                                annotations = latestPageInks,
                                fromPt = prevPt,
                                toPt = prevPt,
                                radiusPt = radiusPt,
                            )
                            eraserReticlePx = down.position
                            erasingHitIds = hitIds
                            var canceledByMultiTouch = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (shouldCancelInkStrokeOnMultiTouch(pointerType, pressedCount)) {
                                    canceledByMultiTouch = true
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                if (change.position != change.previousPosition) {
                                    change.consume()
                                    eraserReticlePx = change.position
                                    val curPt = Offset(change.position.x / activeScale, change.position.y / activeScale)
                                    val newlyHit = findHitInkAnnotationIds(
                                        annotations = latestPageInks,
                                        fromPt = prevPt,
                                        toPt = curPt,
                                        radiusPt = radiusPt,
                                    )
                                    if (newlyHit.isNotEmpty()) {
                                        hitIds = hitIds + newlyHit
                                        erasingHitIds = hitIds
                                    }
                                    prevPt = curPt
                                }
                            }
                            eraserReticlePx = null
                            erasingHitIds = emptySet()
                            if (!canceledByMultiTouch && hitIds.isNotEmpty()) {
                                latestOnEraseInkAnnotations(hitIds)
                            }
                            return@awaitEachGesture
                        }

                        if (!shouldStartInkStroke(pointerType, latestStylusOnlyMode)) {
                            return@awaitEachGesture
                        }

                        val startPos = down.position
                        val startPressure = normalizeInkPressure(pointerType, down.pressure)
                        activeStrokeBuffer.start(startPos, startPressure)
                        var canceledByMultiTouch = false
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (shouldCancelInkStrokeOnMultiTouch(pointerType, pressedCount)) {
                                canceledByMultiTouch = true
                                activeStrokeBuffer.cancel()
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (change.position != change.previousPosition) {
                                moved = true
                                change.consume()
                                activeStrokeBuffer.append(
                                    change.position,
                                    normalizeInkPressure(pointerType, change.pressure),
                                )
                            }
                        }
                        if (!canceledByMultiTouch) {
                            if (!moved) {
                                activeStrokeBuffer.append(startPos + Offset(0.5f, 0.5f), startPressure)
                            }
                            val completed = activeStrokeBuffer.finish()
                            if (completed != null) {
                                val activeScale = latestScale
                                val visualStroke = PendingVisualStroke(
                                    points = completed.points,
                                    pressures = completed.pressures,
                                    path = completed.path,
                                    color = activeColor,
                                    widthPt = activeWidthPt,
                                    opacity = activeOpacity,
                                    isHighlighter = isHighlighterTool,
                                )
                                pendingCommittedStrokes.add(visualStroke)
                                val converted = InkPath(
                                    points = completed.points.mapIndexed { idx, pt ->
                                        InkPoint(
                                            x = pt.x / activeScale,
                                            y = pt.y / activeScale,
                                            pressure = completed.pressures.getOrElse(idx) { DEFAULT_INK_PRESSURE },
                                        )
                                    },
                                    color = activeColor,
                                    strokeWidth = activeWidthPt,
                                    isHighlighter = isHighlighterTool,
                                    opacity = activeOpacity,
                                )
                                latestOnInkCompleted(
                                    PdfInkAnnotation(
                                        id = UUID.randomUUID().toString(),
                                        pageIndex = pageIndex,
                                        paths = listOf(converted),
                                    ),
                                )
                            }
                        }
                    }
                },
        ) {
            if (erasingHitIds.isNotEmpty()) {
                pageInks.forEach { ink ->
                    if (ink.id in erasingHitIds) {
                        ink.paths.forEach { inkPath ->
                            if (inkPath.points.size >= 2) {
                                val mat = scope.converter.visualPdfToScreenMatrix
                                val dimPath = androidx.compose.ui.graphics.Path().apply {
                                    val p0 = inkPath.points.first()
                                    moveTo(mat.mapX(p0.x, p0.y), mat.mapY(p0.x, p0.y))
                                    for (i in 1 until inkPath.points.size) {
                                        val pi = inkPath.points[i]
                                        lineTo(mat.mapX(pi.x, pi.y), mat.mapY(pi.x, pi.y))
                                    }
                                }
                                drawPath(
                                    path = dimPath,
                                    color = scheme.surface.copy(alpha = 0.72f),
                                    style = Stroke(
                                        width = ((inkPath.strokeWidth + 2f) * scale).coerceAtLeast(3f),
                                        cap = StrokeCap.Round,
                                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            pendingCommittedStrokes.forEach { st ->
                val strokeColor = Color(st.color or (0xFF shl 24)).copy(alpha = st.opacity)
                val baseWidthPx = (st.widthPt * scale).coerceAtLeast(1.5f)
                val strokeBlendMode = if (st.isHighlighter) {
                    androidx.compose.ui.graphics.BlendMode.Multiply
                } else {
                    androidx.compose.ui.graphics.BlendMode.SrcOver
                }
                if (hasVaryingPressure(st.pressures)) {
                    drawVariableWidthStrokeSegments(
                        points = st.points,
                        pressures = st.pressures,
                        color = strokeColor,
                        baseStrokeWidthPx = baseWidthPx,
                        blendMode = strokeBlendMode,
                    )
                } else {
                    drawPath(
                        path = st.path,
                        color = strokeColor,
                        style = Stroke(
                            width = baseWidthPx,
                            cap = StrokeCap.Round,
                            join = androidx.compose.ui.graphics.StrokeJoin.Round,
                        ),
                        blendMode = strokeBlendMode,
                    )
                }
            }
            drawIncrementalActiveStroke(
                buffer = activeStrokeBuffer,
                color = Color(activeColor or (0xFF shl 24)).copy(alpha = activeOpacity),
                strokeWidthPx = (activeWidthPt * scale).coerceAtLeast(1.5f),
                blendMode = if (isHighlighterTool) {
                    androidx.compose.ui.graphics.BlendMode.Multiply
                } else {
                    androidx.compose.ui.graphics.BlendMode.SrcOver
                },
            )
            eraserReticlePx?.let { center ->
                drawCircle(
                    color = scheme.error.copy(alpha = 0.14f),
                    radius = eraserRadiusPx,
                    center = center,
                )
                drawCircle(
                    color = scheme.error,
                    radius = eraserRadiusPx,
                    center = center,
                    style = Stroke(width = 1.75.dp.toPx()),
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.PdfPageEditableAnnotationsOverlay(
    renderConfig: PdfPageRenderConfig,
    content: PdfPageContentData,
    selection: PdfPageSelectionState,
    tools: PdfPageToolConfig,
    callbacks: PdfPageCallbacks,
    scope: PageOverlayHostScope,
    widthDp: Dp,
    heightDp: Dp,
    onCycleOrSelectTap: CycleOrSelectTapHandler,
) {
    val mode = renderConfig.mode
    val pageInks = content.inkAnnotations
    val pageShapes = content.shapeAnnotations
    val pageStamps = content.stampAnnotations
    val pageMarkups = content.markupAnnotations
    val pageFreeTexts = content.freeTextAnnotations
    val selectedInkId = selection.selectedInkId
    val selectedShapeId = selection.selectedShapeId
    val selectedStampId = selection.selectedStampId
    val selectedMarkupId = selection.selectedMarkupId
    val selectedFreeTextId = selection.selectedFreeTextId
    val annotateTool = tools.annotateTool
    val editTool = tools.editTool
    val onSelectInk = callbacks.onSelectInk
    val onUpdateInk = callbacks.onUpdateInk
    val onDeleteInk = callbacks.onDeleteInk
    val onSelectShape = callbacks.onSelectShape
    val onUpdateShape = callbacks.onUpdateShape
    val onDeleteShape = callbacks.onDeleteShape
    val onSelectStamp = callbacks.onSelectStamp
    val onUpdateStamp = callbacks.onUpdateStamp
    val onDeleteStamp = callbacks.onDeleteStamp
    val onSelectFreeText = callbacks.onSelectFreeText
    val onUpdateFreeText = callbacks.onUpdateFreeText
    val onDeleteFreeText = callbacks.onDeleteFreeText
    val onOpenAnnotationStyle = callbacks.onOpenAnnotationStyle
    val onSelectMarkup = callbacks.onSelectMarkup
    val onUpdateMarkupColor = callbacks.onUpdateMarkupColor
    val onEditMarkupNote = callbacks.onEditMarkupNote
    val onDeleteMarkup = callbacks.onDeleteMarkup

    fun handleCycleOrSelectTap(
        ptX: Float,
        ptY: Float,
        screenOffset: Offset? = null,
        onSingleTextTap: ((PdfTextBlock) -> Unit)? = null,
        fallbackDeselect: (() -> Unit)? = null,
    ) = onCycleOrSelectTap.invoke(ptX, ptY, screenOffset, onSingleTextTap, fallbackDeselect)

    val canSelectAnnotations = (mode == EditorMode.Annotate && annotateTool == AnnotateTool.Select) ||
        (mode == EditorMode.Edit && editTool == EditTool.Select)
    val canSelectStamps = canSelectAnnotations ||
        (mode == EditorMode.Annotate && annotateTool == AnnotateTool.Stamp)
    val canSelectFreeTexts = canSelectAnnotations ||
        (mode == EditorMode.Annotate && annotateTool == AnnotateTool.FreeText)
    val activeInkId = if (canSelectAnnotations) selectedInkId else null
    val activeShapeId = if (canSelectAnnotations) selectedShapeId else null
    val activeStampId = if (canSelectStamps) selectedStampId else null
    val activeMarkupId = if (canSelectAnnotations) selectedMarkupId else null
    val activeFreeTextId = if (canSelectFreeTexts) selectedFreeTextId else null

    if (pageInks.isNotEmpty() && canSelectAnnotations) {
        EditableInkAnnotationOverlay(
            annotations = pageInks,
            selectedInkId = activeInkId,
            hostScope = scope,
            pageWidthDp = widthDp,
            interactiveSelection = canSelectAnnotations,
            onSelectInk = onSelectInk,
            onUpdateInk = onUpdateInk,
            onDeleteInk = onDeleteInk,
            onStyleInk = { onOpenAnnotationStyle() },
            onSelectedBodyTapAt = { ptX, ptY ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = null,
                    fallbackDeselect = { onSelectInk(null) },
                )
            },
        )
    }
    if (pageShapes.isNotEmpty() && canSelectAnnotations) {
        EditableShapeAnnotationOverlay(
            shapes = pageShapes,
            selectedShapeId = activeShapeId,
            hostScope = scope,
            pageWidthDp = widthDp,
            interactiveSelection = canSelectAnnotations,
            onSelectShape = onSelectShape,
            onUpdateShape = onUpdateShape,
            onDeleteShape = onDeleteShape,
            onStyleShape = { onOpenAnnotationStyle() },
            onSelectedBodyTapAt = { ptX, ptY ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = null,
                    fallbackDeselect = { onSelectShape(null) },
                )
            },
        )
    }
    if (pageStamps.isNotEmpty() && canSelectStamps) {
        EditableStampAnnotationOverlay(
            stamps = pageStamps,
            selectedStampId = activeStampId,
            hostScope = scope,
            pageWidthDp = widthDp,
            interactiveSelection = canSelectStamps,
            onSelectStamp = onSelectStamp,
            onUpdateStamp = onUpdateStamp,
            onDeleteStamp = onDeleteStamp,
            onStyleStamp = { onOpenAnnotationStyle() },
            onSelectedBodyTapAt = { ptX, ptY ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = null,
                    fallbackDeselect = { onSelectStamp(null) },
                )
            },
        )
    }
    if (pageFreeTexts.isNotEmpty() && canSelectFreeTexts) {
        EditableFreeTextAnnotationOverlay(
            freeTexts = pageFreeTexts,
            selectedFreeTextId = activeFreeTextId,
            hostScope = scope,
            pageWidthDp = widthDp,
            interactiveSelection = canSelectFreeTexts,
            onSelectFreeText = onSelectFreeText,
            onUpdateFreeText = onUpdateFreeText,
            onDeleteFreeText = onDeleteFreeText,
            onStyleFreeText = { onOpenAnnotationStyle() },
            onSelectedBodyTapAt = { ptX, ptY ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = null,
                    fallbackDeselect = { onSelectFreeText(null) },
                )
            },
        )
    }
    if (pageMarkups.isNotEmpty() && canSelectAnnotations) {
        EditableTextMarkupOverlay(
            markups = pageMarkups,
            selectedMarkupId = activeMarkupId,
            hostScope = scope,
            pageWidthDp = widthDp,
            pageHeightDp = heightDp,
            interactiveSelection = canSelectAnnotations,
            onSelectMarkup = onSelectMarkup,
            onRecolorMarkup = onUpdateMarkupColor,
            onEditMarkupNote = onEditMarkupNote,
            onDeleteMarkup = onDeleteMarkup,
            onSelectedBodyTapAt = { ptX, ptY ->
                handleCycleOrSelectTap(
                    ptX = ptX,
                    ptY = ptY,
                    screenOffset = null,
                    fallbackDeselect = { onSelectMarkup(null) },
                )
            },
        )
    }
}

private data class PendingVisualStroke(
    val points: List<Offset>,
    val pressures: List<Float> = emptyList(),
    val path: androidx.compose.ui.graphics.Path,
    val color: Int,
    val widthPt: Float,
    val opacity: Float,
    val isHighlighter: Boolean,
)

private sealed interface BitmapState {
    data object Loading : BitmapState

    data object Failed : BitmapState

    data class Ready(val bitmap: android.graphics.Bitmap) : BitmapState
}

private data class CompiledPreviewFrame(
    val blockId: String,
    val workingFilePath: String,
    val version: Int,
    val renderWidthPx: Int,
    val contentRevision: Long,
    val bitmap: android.graphics.Bitmap,
)

/**
 * Isolated leaf composable that manages high-zoom (1.4x–8x) tile scheduling and draws ready tiles
 * in a single [ComposeCanvas] pass.
 *
 * Reads [zoomProvider], [visibleNormRectProvider], and the internal render tick exclusively inside
 * `derivedStateOf` / `snapshotFlow` / draw scope so tile completion and continuous zoom changes
 * never trigger recomposition of the parent [PdfPageItem].
 */
@Composable
internal fun PdfPageTileLayer(
    session: PdfDocumentSession,
    pageIndex: Int,
    version: Int,
    widthPx: Int,
    pageAspectRatio: Float,
    zoomBucket: Int,
    zoomProvider: () -> Float,
    visibleNormRectProvider: () -> RectF?,
    tiledBitmapCache: TiledPageBitmapCache,
    pageColorFilter: ColorFilter?,
    modifier: Modifier = Modifier,
    viewCropNorm: RectF? = null,
) {
    val cropL = viewCropNorm?.left?.coerceIn(0f, 0.9f) ?: 0f
    val cropT = viewCropNorm?.top?.coerceIn(0f, 0.9f) ?: 0f
    val cropR = viewCropNorm?.right?.coerceIn(cropL + 0.05f, 1f) ?: 1f
    val cropB = viewCropNorm?.bottom?.coerceIn(cropT + 0.05f, 1f) ?: 1f
    val cropW = (cropR - cropL).coerceAtLeast(0.05f)
    val cropH = (cropB - cropT).coerceAtLeast(0.05f)

    val visibleTilesState = remember(
        pageIndex,
        version,
        widthPx,
        pageAspectRatio,
        zoomBucket,
        zoomProvider,
        visibleNormRectProvider,
        cropL,
        cropT,
        cropR,
        cropB,
    ) {
        androidx.compose.runtime.derivedStateOf {
            if (zoomBucket < 2) {
                emptyList()
            } else {
                val activeZoom = zoomProvider()
                if (activeZoom < TiledPageLayout.TILED_RENDER_MIN_ZOOM) {
                    emptyList()
                } else {
                    val rawBaseWidthPx = (widthPx / (cropW * activeZoom.coerceAtLeast(1f))).roundToInt()
                    val base1xWidthPx = (((rawBaseWidthPx + 127) / 128) * 128)
                        .coerceIn(512, PdfDocumentSession.MAX_RENDER_WIDTH)
                    val base1xHeightPx = (base1xWidthPx * pageAspectRatio).roundToInt().coerceAtLeast(1)
                    val localVisible = visibleNormRectProvider() ?: RectF(0f, 0f, 1f, 1f)
                    val fullVisible = if (viewCropNorm != null) {
                        RectF(
                            cropL + localVisible.left.coerceIn(0f, 1f) * cropW,
                            cropT + localVisible.top.coerceIn(0f, 1f) * cropH,
                            cropL + localVisible.right.coerceIn(0f, 1f) * cropW,
                            cropT + localVisible.bottom.coerceIn(0f, 1f) * cropH,
                        )
                    } else {
                        localVisible
                    }
                    TiledPageLayout.computeVisibleTileSpecs(
                        pageIndex = pageIndex,
                        docVersion = version,
                        zoom = activeZoom,
                        basePageWidthPx = base1xWidthPx,
                        basePageHeightPx = base1xHeightPx,
                        visibleNormRect = fullVisible,
                        viewCropNorm = viewCropNorm,
                    )
                }
            }
        }
    }

    val tileRenderTick = remember(session, pageIndex, version) { mutableIntStateOf(0) }

    // Batch visible uncached tiles per viewport pass so PDFium opens the native page handle once
    // across all tiles in the pass while still checking coroutine cancellation between tiles.
    LaunchedEffect(session, pageIndex, version, zoomBucket, tiledBitmapCache, visibleTilesState) {
        tiledBitmapCache.evictVersionMismatch(version)
        val failedKeys = HashSet<com.mattar.app.pdf.TileKey>()
        while (true) {
            val pendingSpecs = visibleTilesState.value.filter {
                it.key !in failedKeys && tiledBitmapCache.get(it.key) == null
            }
            if (pendingSpecs.isEmpty()) {
                androidx.compose.runtime.snapshotFlow { visibleTilesState.value }
                    .first { specs ->
                        specs.any { it.key !in failedKeys && tiledBitmapCache.get(it.key) == null }
                    }
                continue
            }
            val rendered = session.renderTilesSuspend(pendingSpecs, tiledBitmapCache)
            if (rendered.isNotEmpty()) {
                tileRenderTick.intValue++
            }
            for (spec in pendingSpecs) {
                if (spec.key !in rendered && tiledBitmapCache.get(spec.key) == null) {
                    failedKeys.add(spec.key)
                }
            }
        }
    }

    val tileFallbackHolder = remember(tiledBitmapCache, session, pageIndex, version) {
        object {
            var lastBucket: Int = zoomBucket
            var lastSpecs: List<com.mattar.app.pdf.TileSpec> = emptyList()
            var fallbackSpecs: List<com.mattar.app.pdf.TileSpec> = emptyList()
        }
    }
    val tileImageCache = remember(tiledBitmapCache, session, pageIndex, version) {
        mutableMapOf<com.mattar.app.pdf.TileKey, Pair<Bitmap, androidx.compose.ui.graphics.ImageBitmap>>()
    }

    ComposeCanvas(modifier = modifier) {
        // Subscribe draw phase to tile completion ticks without recomposing the composable.
        @Suppress("UNUSED_EXPRESSION")
        tileRenderTick.intValue

        val currentSpecs = visibleTilesState.value
        if (tileFallbackHolder.lastBucket != zoomBucket) {
            tileFallbackHolder.fallbackSpecs = tileFallbackHolder.lastSpecs
            tileFallbackHolder.lastBucket = zoomBucket
        }
        tileFallbackHolder.lastSpecs = currentSpecs

        val canvasWidth = size.width
        val canvasHeight = size.height
        if (canvasWidth <= 0f || canvasHeight <= 0f) return@ComposeCanvas

        val readyCurrent = ArrayList<Pair<com.mattar.app.pdf.TileSpec, Bitmap>>(currentSpecs.size)
        val activeKeys = HashSet<com.mattar.app.pdf.TileKey>(currentSpecs.size + tileFallbackHolder.fallbackSpecs.size)

        // At most one TiledPageBitmapCache.get() per tile per draw frame.
        for (spec in currentSpecs) {
            activeKeys.add(spec.key)
            val bmp = tiledBitmapCache.get(spec.key)?.takeIf { !it.isRecycled }
            if (bmp != null) {
                readyCurrent.add(spec to bmp)
            } else {
                tileImageCache.remove(spec.key)
            }
        }

        val allCurrentCached = currentSpecs.isNotEmpty() && readyCurrent.size == currentSpecs.size
        if (allCurrentCached) {
            tileFallbackHolder.fallbackSpecs = emptyList()
        }

        fun drawTileBitmap(spec: com.mattar.app.pdf.TileSpec, tileBitmap: Bitmap) {
            val cachedEntry = tileImageCache[spec.key]
            val tileImageBitmap = if (cachedEntry != null && cachedEntry.first === tileBitmap) {
                cachedEntry.second
            } else {
                tileBitmap.asImageBitmap().also { tileImageCache[spec.key] = tileBitmap to it }
            }
            // Snap tile edges to integer pixels to eliminate 1 px seams between adjacent tiles.
            val mappedLeft = (spec.normLeft - cropL) / cropW
            val mappedTop = (spec.normTop - cropT) / cropH
            val mappedRight = (spec.normRight - cropL) / cropW
            val mappedBottom = (spec.normBottom - cropT) / cropH
            val leftPx = kotlin.math.floor(mappedLeft * canvasWidth).toInt()
            val topPx = kotlin.math.floor(mappedTop * canvasHeight).toInt()
            val rightPx = kotlin.math.ceil(mappedRight * canvasWidth).toInt().coerceAtLeast(leftPx + 1)
            val bottomPx = kotlin.math.ceil(mappedBottom * canvasHeight).toInt().coerceAtLeast(topPx + 1)
            drawImage(
                image = tileImageBitmap,
                dstOffset = IntOffset(leftPx, topPx),
                dstSize = IntSize(rightPx - leftPx, bottomPx - topPx),
                colorFilter = pageColorFilter,
                filterQuality = FilterQuality.Medium,
            )
        }

        if (!allCurrentCached && tileFallbackHolder.fallbackSpecs.isNotEmpty()) {
            val survivingFallbacks = ArrayList<com.mattar.app.pdf.TileSpec>(tileFallbackHolder.fallbackSpecs.size)
            for (fbSpec in tileFallbackHolder.fallbackSpecs) {
                if (fbSpec.key in activeKeys) continue
                activeKeys.add(fbSpec.key)
                val fbBitmap = tiledBitmapCache.get(fbSpec.key)?.takeIf { !it.isRecycled }
                if (fbBitmap != null) {
                    survivingFallbacks.add(fbSpec)
                    drawTileBitmap(fbSpec, fbBitmap)
                } else {
                    tileImageCache.remove(fbSpec.key)
                }
            }
            tileFallbackHolder.fallbackSpecs = survivingFallbacks
        }

        for ((spec, bmp) in readyCurrent) {
            drawTileBitmap(spec, bmp)
        }

        if (tileImageCache.size > activeKeys.size) {
            tileImageCache.entries.removeAll { (key, entry) ->
                key !in activeKeys || entry.first.isRecycled
            }
        }
    }
}

/**
 * Double-buffer pool for live in-place text preview bitmaps.
 *
 * A bitmap retired from Compose state is held in [pendingRetireBitmap] until Compose commits the
 * replacement frame (signaled via [promotePendingToSpare] from a `SideEffect`), ensuring a bitmap
 * is never overwritten or recycled while still referenced by an active Compose draw pass.
 */
internal class PreviewBitmapDoubleBuffer {
    private var spareBitmap: Bitmap? = null
    private var pendingRetireBitmap: Bitmap? = null

    fun takeSpareForRender(): Bitmap? {
        val candidate = spareBitmap
        spareBitmap = null
        return candidate?.takeIf { !it.isRecycled }
    }

    fun returnUnusedSpare(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        val existing = spareBitmap
        if (existing === bitmap) return
        if (existing != null && !existing.isRecycled) {
            runCatching { existing.recycle() }
        }
        spareBitmap = bitmap
    }

    fun retireDisplayedBitmap(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        if (bitmap === pendingRetireBitmap || bitmap === spareBitmap) return
        val previousPending = pendingRetireBitmap
        pendingRetireBitmap = bitmap
        if (previousPending != null && previousPending !== bitmap && !previousPending.isRecycled) {
            runCatching { previousPending.recycle() }
        }
    }

    fun promotePendingToSpare() {
        val pending = pendingRetireBitmap ?: return
        pendingRetireBitmap = null
        if (pending.isRecycled) return
        val existingSpare = spareBitmap
        if (existingSpare != null && existingSpare !== pending && !existingSpare.isRecycled) {
            runCatching { existingSpare.recycle() }
        }
        spareBitmap = pending
    }

    fun clearAndRecycleDetached() {
        val spare = spareBitmap
        spareBitmap = null
        if (spare != null && !spare.isRecycled) {
            runCatching { spare.recycle() }
        }
        val pending = pendingRetireBitmap
        pendingRetireBitmap = null
        if (pending != null && pending !== spare && !pending.isRecycled) {
            runCatching { pending.recycle() }
        }
    }
}

private enum class TextGesture { Tap, DoubleTap }

/**
 * The selected (not editing) text box: a solid frame that can be dragged to move the text.
 * While dragging, a copy of the box's pixels follows the finger; the move is committed on
 * release (the text keeps its font and style; see RustPdfEditingBackend.moveTextBlock).
 */
private enum class BoxDragMode { Move, ResizeWidth, ResizeLeft, Rotate }

/**
 * The selected (not editing) text box: a solid frame that can be dragged to move the text,
 * resized horizontally via side handles to reflow text to the new width, rotated when the
 * source text is rotated, and snapped with smart alignment guides while dragging.
 */
@Composable
private fun SelectedTextBox(
    block: PdfTextBlock,
    siblingBlocks: List<PdfTextBlock> = emptyList(),
    hostScope: PageOverlayHostScope,
    pageBitmap: android.graphics.Bitmap?,
    pageColorFilter: androidx.compose.ui.graphics.ColorFilter? = null,
    onTapAt: (xPt: Float, yPt: Float) -> Unit,
    onDoubleTapAt: (xPt: Float, yPt: Float) -> Unit,
    onMoved: (dxPt: Float, dyPt: Float) -> Unit,
    onResized: (newWidthPt: Float) -> Unit = {},
    onResizedFromLeft: (deltaXPt: Float, newWidthPt: Float) -> Unit = { _, w -> onResized(w) },
    onRotated: (deltaDegrees: Float) -> Unit = {},
) {
    val s = hostScope.scaleFactor
    var drag by remember(block.id) { mutableStateOf(Offset.Zero) }
    var snappedDrag by remember(block.id) { mutableStateOf(Offset.Zero) }
    var resizeDeltaPx by remember(block.id) { mutableFloatStateOf(0f) }
    var rotateDeltaDeg by remember(block.id) { mutableFloatStateOf(0f) }
    var dragMode by remember(block.id) { mutableStateOf<BoxDragMode?>(null) }
    var activeGuides by remember(block.id) { mutableStateOf<List<com.mattar.app.features.viewer.editor.AlignmentGuide>>(emptyList()) }
    val image = remember(pageBitmap) { pageBitmap?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val pad = 4f
    val isRotatedSource = abs(block.rotationDegrees) > 0.5f

    fun computeSnapAndGuides(rawDxPx: Float, rawDyPx: Float): Pair<Offset, List<com.mattar.app.features.viewer.editor.AlignmentGuide>> =
        computeSmartSnapAndGuides(
            block = block,
            rawDxPx = rawDxPx,
            rawDyPx = rawDyPx,
            scaleFactor = s,
            pageWidthPt = hostScope.geometry.widthPt,
            pageHeightPt = hostScope.geometry.heightPt,
            siblingBlocks = siblingBlocks,
        )

    if (dragMode == BoxDragMode.Move && activeGuides.isNotEmpty()) {
        com.mattar.app.features.viewer.editor.SmartGuidesOverlay(
            guides = activeGuides,
            scale = s,
        )
    }

    val touchPadX = 10.dp
    val touchPadTop = if (isRotatedSource) 18.dp else 4.dp
    val touchPadBottom = 4.dp
    val visualWidthDp = hostScope.toScreenDp(block.width + pad * 2).coerceAtLeast(16.dp)
    val visualHeightDp = hostScope.toScreenDp(block.height + pad * 2).coerceAtLeast(16.dp)
    val primaryColor = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val selectedTextBoxCd = stringResource(R.string.viewer_selected_text_box_cd, block.text.take(60))

    Box(
        modifier = Modifier
            .zIndex(20f)
            .offset(
                hostScope.toScreenDp(block.x - pad) - touchPadX,
                hostScope.toScreenDp(block.y - pad) - touchPadTop,
            )
            .size(visualWidthDp + touchPadX * 2, visualHeightDp + touchPadTop + touchPadBottom)
            .semantics { contentDescription = selectedTextBoxCd }
            .drawWithContent {
                val touchPadXPx = touchPadX.toPx()
                val touchPadTopPx = touchPadTop.toPx()
                val baseVisualW = (size.width - touchPadXPx * 2f).coerceAtLeast(18.dp.toPx())
                val baseVisualH = (size.height - touchPadTopPx - touchPadBottom.toPx()).coerceAtLeast(16.dp.toPx())
                val minW = 18.dp.toPx()
                val clampedLeftDelta = if (dragMode == BoxDragMode.ResizeLeft) {
                    resizeDeltaPx.coerceAtMost((baseVisualW - minW).coerceAtLeast(0f))
                } else {
                    0f
                }
                val dx = when (dragMode) {
                    BoxDragMode.Move -> snappedDrag.x
                    BoxDragMode.ResizeLeft -> clampedLeftDelta
                    else -> 0f
                }
                val dy = if (dragMode == BoxDragMode.Move) snappedDrag.y else 0f
                val targetW = when (dragMode) {
                    BoxDragMode.ResizeWidth -> (baseVisualW + resizeDeltaPx).coerceAtLeast(minW)
                    BoxDragMode.ResizeLeft -> (baseVisualW - clampedLeftDelta).coerceAtLeast(minW)
                    else -> baseVisualW
                }
                val frameX = touchPadXPx + dx
                val frameY = touchPadTopPx + dy

                if (dragMode == BoxDragMode.Move && image != null) {
                    // Translucent preview of the box at the drop position.
                    val bmpScale = image.width / (hostScope.geometry.widthPt.coerceAtLeast(1f))
                    drawImage(
                        image = image,
                        srcOffset = androidx.compose.ui.unit.IntOffset(((block.x - pad) * bmpScale).toInt(), ((block.y - pad) * bmpScale).toInt()),
                        srcSize = androidx.compose.ui.unit.IntSize(((block.width + pad * 2) * bmpScale).toInt().coerceAtLeast(1), ((block.height + pad * 2) * bmpScale).toInt().coerceAtLeast(1)),
                        dstOffset = androidx.compose.ui.unit.IntOffset(frameX.toInt(), frameY.toInt()),
                        dstSize = androidx.compose.ui.unit.IntSize(baseVisualW.toInt(), baseVisualH.toInt()),
                        alpha = 0.75f,
                        colorFilter = pageColorFilter,
                    )
                }
                drawRect(
                    color = primaryColor,
                    topLeft = Offset(frameX, frameY),
                    size = Size(targetW, baseVisualH),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                // Draw left and right resize handles
                val handleR = 4.dp.toPx()
                val midY = frameY + baseVisualH / 2f
                drawCircle(color = surfaceColor, radius = handleR, center = Offset(frameX, midY))
                drawCircle(color = primaryColor, radius = handleR, center = Offset(frameX, midY), style = Stroke(width = 1.5.dp.toPx()))
                drawCircle(color = surfaceColor, radius = handleR, center = Offset(frameX + targetW, midY))
                drawCircle(color = primaryColor, radius = handleR, center = Offset(frameX + targetW, midY), style = Stroke(width = 1.5.dp.toPx()))

                // Draw rotation stem and handle when source is rotated (or actively rotating)
                if (isRotatedSource || dragMode == BoxDragMode.Rotate) {
                    val topCenter = Offset(frameX + targetW / 2f, frameY)
                    val rotHandleCenter = Offset(frameX + targetW / 2f, frameY - 12.dp.toPx())
                    drawLine(color = primaryColor, start = topCenter, end = rotHandleCenter, strokeWidth = 1.5.dp.toPx())
                    drawCircle(color = primaryColor, radius = handleR, center = rotHandleCenter)
                }
            }
            .pointerInput(block.id, s, isRotatedSource) {
                detectTapGestures(
                    onTap = { o ->
                        val maxX = (size.width - touchPadX.toPx() * 2f).coerceAtLeast(0f)
                        val maxY = (size.height - touchPadTop.toPx() - touchPadBottom.toPx()).coerceAtLeast(0f)
                        val localX = (o.x - touchPadX.toPx()).coerceIn(0f, maxX)
                        val localY = (o.y - touchPadTop.toPx()).coerceIn(0f, maxY)
                        onTapAt(block.x - pad + localX / s, block.y - pad + localY / s)
                    },
                    onDoubleTap = { o ->
                        val maxX = (size.width - touchPadX.toPx() * 2f).coerceAtLeast(0f)
                        val maxY = (size.height - touchPadTop.toPx() - touchPadBottom.toPx()).coerceAtLeast(0f)
                        val localX = (o.x - touchPadX.toPx()).coerceIn(0f, maxX)
                        val localY = (o.y - touchPadTop.toPx()).coerceIn(0f, maxY)
                        onDoubleTapAt(block.x - pad + localX / s, block.y - pad + localY / s)
                    },
                )
            }
            .pointerInput(block.id, s, isRotatedSource) {
                detectDragGestures(
                    onDragStart = { startOffset ->
                        drag = Offset.Zero
                        snappedDrag = Offset.Zero
                        resizeDeltaPx = 0f
                        rotateDeltaDeg = 0f
                        activeGuides = emptyList()
                        val padXPx = touchPadX.toPx()
                        val padTopPx = touchPadTop.toPx()
                        val baseVisualW = (size.width - padXPx * 2f).coerceAtLeast(18.dp.toPx())
                        val innerEdgePx = 14.dp.toPx().coerceAtMost(baseVisualW * 0.30f)
                        val rightHandleHitStart = padXPx + baseVisualW - innerEdgePx
                        val leftHandleHitEnd = padXPx + innerEdgePx
                        dragMode = when {
                            isRotatedSource && startOffset.y <= padTopPx + innerEdgePx && abs(startOffset.x - size.width / 2f) <= 18.dp.toPx() ->
                                BoxDragMode.Rotate
                            startOffset.x >= rightHandleHitStart ->
                                BoxDragMode.ResizeWidth
                            startOffset.x <= leftHandleHitEnd ->
                                BoxDragMode.ResizeLeft
                            else ->
                                BoxDragMode.Move
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        when (dragMode) {
                            BoxDragMode.ResizeWidth, BoxDragMode.ResizeLeft -> {
                                resizeDeltaPx += amount.x
                            }
                            BoxDragMode.Rotate -> {
                                rotateDeltaDeg -= amount.x * 0.4f
                            }
                            else -> {
                                drag += amount
                                val (snapped, guides) = computeSnapAndGuides(drag.x, drag.y)
                                snappedDrag = snapped
                                activeGuides = guides
                            }
                        }
                    },
                    onDragEnd = {
                        val completedMode = dragMode
                        val moved = snappedDrag
                        val resizedPx = resizeDeltaPx
                        val rotatedDeg = rotateDeltaDeg
                        dragMode = null
                        drag = Offset.Zero
                        snappedDrag = Offset.Zero
                        resizeDeltaPx = 0f
                        rotateDeltaDeg = 0f
                        activeGuides = emptyList()
                        when (completedMode) {
                            BoxDragMode.ResizeWidth -> {
                                if (abs(resizedPx) > 4f) {
                                    onResized((block.width + resizedPx / s).coerceAtLeast(16f))
                                }
                            }
                            BoxDragMode.ResizeLeft -> {
                                if (abs(resizedPx) > 4f) {
                                    val minShiftPt = -block.x.coerceAtLeast(0f)
                                    val maxShiftPt = (block.width - 16f).coerceAtLeast(0f)
                                    val dxPt = (resizedPx / s).coerceIn(minShiftPt, maxShiftPt)
                                    val newWidthPt = (block.width - dxPt).coerceAtLeast(16f)
                                    onResizedFromLeft(dxPt, newWidthPt)
                                }
                            }
                            BoxDragMode.Rotate -> {
                                if (abs(rotatedDeg) > 1f) {
                                    onRotated(rotatedDeg)
                                }
                            }
                            BoxDragMode.Move -> {
                                if (moved.getDistance() > 2f) onMoved(moved.x / s, moved.y / s)
                            }
                            null -> Unit
                        }
                    },
                    onDragCancel = {
                        dragMode = null
                        drag = Offset.Zero
                        snappedDrag = Offset.Zero
                        resizeDeltaPx = 0f
                        rotateDeltaDeg = 0f
                        activeGuides = emptyList()
                    },
                )
            },
    )
}

/** Unified top-to-bottom hit-test target across annotations, images, text, and vectors. */
internal sealed interface PageHitTarget {
    val key: String

    data class Stamp(val stamp: PdfStampAnnotation) : PageHitTarget {
        override val key: String get() = "stamp:${stamp.id}"
    }

    data class Shape(val shape: PdfShapeAnnotation) : PageHitTarget {
        override val key: String get() = "shape:${shape.id}"
    }

    data class Ink(val ink: PdfInkAnnotation) : PageHitTarget {
        override val key: String get() = "ink:${ink.id}"
    }

    data class FreeText(val freeText: PdfFreeTextAnnotation) : PageHitTarget {
        override val key: String get() = "freetext:${freeText.id}"
    }

    data class Markup(val markup: PdfTextMarkupAnnotation) : PageHitTarget {
        override val key: String get() = "markup:${markup.id}"
    }

    data class Image(val block: PdfImageBlock) : PageHitTarget {
        override val key: String get() = "image:${block.id}"
    }

    data class Text(val block: PdfTextBlock) : PageHitTarget {
        override val key: String get() = "text:${block.id}"
    }

    data class Vector(val vector: PdfVectorBlock) : PageHitTarget {
        override val key: String get() = "vector:${vector.id}"
    }
}

private fun containsRotatedExpandedRect(
    ptX: Float,
    ptY: Float,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    minSizePt: Float,
    rotationDegrees: Float = 0f,
): Boolean {
    val cx = left + width / 2f
    val cy = top + height / 2f
    val dx = ptX - cx
    val dy = ptY - cy
    val lx: Float
    val ly: Float
    if (abs(rotationDegrees % 360f) > 0.5f) {
        val rad = Math.toRadians(-rotationDegrees.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        lx = dx * c - dy * s
        ly = dx * s + dy * c
    } else {
        lx = dx
        ly = dy
    }
    val halfW = max(width, minSizePt) / 2f
    val halfH = max(height, minSizePt) / 2f
    return abs(lx) <= halfW && abs(ly) <= halfH
}

/**
 * Collects every interactive element under `(ptX, ptY)` in reverse render Z-order (topmost first)
 * so repeated taps cycle deterministically through overlapping annotations, images, text, and vectors.
 */
internal fun collectPageHitStack(
    ptX: Float,
    ptY: Float,
    minHitSizePt: Float,
    mode: EditorMode,
    editTool: EditTool,
    annotateTool: AnnotateTool,
    hasNewTextDraft: Boolean,
    freeTexts: List<PdfFreeTextAnnotation> = emptyList(),
    stamps: List<PdfStampAnnotation> = emptyList(),
    shapes: List<PdfShapeAnnotation> = emptyList(),
    inks: List<PdfInkAnnotation> = emptyList(),
    markups: List<PdfTextMarkupAnnotation> = emptyList(),
    nonBackdropImages: List<PdfImageBlock> = emptyList(),
    textBlocks: List<PdfTextBlock> = emptyList(),
    nonBackdropVectors: List<PdfVectorBlock> = emptyList(),
): List<PageHitTarget> {
    val result = mutableListOf<PageHitTarget>()
    val includeAnnotations = (mode == EditorMode.Annotate && annotateTool == AnnotateTool.Select) ||
        (mode == EditorMode.Edit && editTool == EditTool.Select)
    if (includeAnnotations) {
        for (i in freeTexts.indices.reversed()) {
            val ft = freeTexts[i]
            if (containsRotatedExpandedRect(ptX, ptY, ft.x, ft.y, ft.width, ft.height, minHitSizePt, ft.rotationDegrees)) {
                result += PageHitTarget.FreeText(ft)
            }
        }
        for (i in stamps.indices.reversed()) {
            val st = stamps[i]
            if (containsRotatedExpandedRect(ptX, ptY, st.x, st.y, st.width, st.height, minHitSizePt, st.rotationDegrees)) {
                result += PageHitTarget.Stamp(st)
            }
        }
        for (i in shapes.indices.reversed()) {
            val sh = shapes[i]
            val minX = min(sh.x, sh.x + sh.width)
            val minY = min(sh.y, sh.y + sh.height)
            val w = abs(sh.width)
            val h = abs(sh.height)
            if (containsRotatedExpandedRect(ptX, ptY, minX, minY, w, h, minHitSizePt, sh.rotationDegrees)) {
                result += PageHitTarget.Shape(sh)
            }
        }
        for (i in inks.indices.reversed()) {
            val ink = inks[i]
            val b = ink.boundsPt()
            if (containsRotatedExpandedRect(ptX, ptY, b.left, b.top, b.width(), b.height(), minHitSizePt, ink.rotationDegrees)) {
                result += PageHitTarget.Ink(ink)
            }
        }
        for (i in markups.indices.reversed()) {
            val m = markups[i]
            if (containsRotatedExpandedRect(ptX, ptY, m.x, m.y, m.width, m.height, minHitSizePt)) {
                result += PageHitTarget.Markup(m)
            }
        }
    }
    if (mode == EditorMode.Edit) {
        if (editTool != EditTool.Text || !hasNewTextDraft) {
            if (editTool != EditTool.Redact) {
                for (i in nonBackdropImages.indices.reversed()) {
                    val img = nonBackdropImages[i]
                    val w = max(img.width, 24f)
                    val h = max(img.height, 24f)
                    if (ptX >= img.x && ptX <= img.x + w && ptY >= img.y && ptY <= img.y + h) {
                        result += PageHitTarget.Image(img)
                    }
                }
            }
            for (i in textBlocks.indices.reversed()) {
                val block = textBlocks[i]
                val w = max(block.width, minHitSizePt)
                val h = max(block.height, minHitSizePt)
                if (ptX >= block.x && ptX <= block.x + w && ptY >= block.y && ptY <= block.y + h) {
                    result += PageHitTarget.Text(block)
                }
            }
        }
        if (editTool == EditTool.Select) {
            for (i in nonBackdropVectors.indices.reversed()) {
                val v = nonBackdropVectors[i]
                val w = max(v.width, minHitSizePt)
                val h = max(v.height, minHitSizePt)
                if (ptX >= v.leftPt && ptX <= v.leftPt + w && ptY >= v.topPt && ptY <= v.topPt + h) {
                    result += PageHitTarget.Vector(v)
                }
            }
        }
    }
    return result
}

/** Hit-test result for the unified page-level Edit mode overlay. */
internal sealed interface EditPageHitTarget {
    data class Text(val block: PdfTextBlock) : EditPageHitTarget

    data class Image(val block: PdfImageBlock) : EditPageHitTarget

    data class Vector(val vector: PdfVectorBlock) : EditPageHitTarget

    data object EmptyPage : EditPageHitTarget
}

/**
 * Performs unified Edit-mode hit-testing in visual PDF point coordinates with strict priority
 * matching reverse render Z-order:
 * 1. Non-backdrop image blocks (skipped in Redact mode)
 * 2. Editable text blocks
 * 3. Non-backdrop vector paths
 * 4. Empty page background
 */
internal fun hitTestEditPageTarget(
    ptX: Float,
    ptY: Float,
    minHitSizePt: Float,
    textBlocks: List<PdfTextBlock>,
    nonBackdropImages: List<PdfImageBlock>,
    nonBackdropVectors: List<PdfVectorBlock>,
    editTool: EditTool,
    hasNewTextDraft: Boolean,
): EditPageHitTarget {
    val first = collectPageHitStack(
        ptX = ptX,
        ptY = ptY,
        minHitSizePt = minHitSizePt,
        mode = EditorMode.Edit,
        editTool = editTool,
        annotateTool = AnnotateTool.Select,
        hasNewTextDraft = hasNewTextDraft,
        nonBackdropImages = nonBackdropImages,
        textBlocks = textBlocks,
        nonBackdropVectors = nonBackdropVectors,
    ).firstOrNull()
    return when (first) {
        is PageHitTarget.Image -> EditPageHitTarget.Image(first.block)
        is PageHitTarget.Text -> EditPageHitTarget.Text(first.block)
        is PageHitTarget.Vector -> EditPageHitTarget.Vector(first.vector)
        else -> EditPageHitTarget.EmptyPage
    }
}

/**
 * Scoped live text editing subtree composed only on the single page with an active in-place edit.
 * Collecting [ContentEditingCoordinator.selectionState] here isolates per-keystroke recompositions
 * from `ViewerScreen` and sibling `PdfPageItem` instances.
 */
@Composable
private fun BoxScope.ActiveInPlaceTextEditingLayer(
    session: PdfDocumentSession,
    activeEditBlock: PdfTextBlock,
    coordinator: ContentEditingCoordinator,
    scope: PageOverlayHostScope,
    widthDp: Dp,
    renderWidthPx: Int,
    version: Int,
    workingFile: java.io.File?,
    rustBackend: com.mattar.app.pdf.scene.RustPdfEditingBackend?,
    keyboardRequestNonce: Int,
    formatPanelExpanded: Boolean = false,
    formatPanelRequestNonce: Int = 0,
    pageColorFilter: ColorFilter? = null,
    onOpenEditInSheet: () -> Unit,
    onActiveInlineIssueChange: (String?) -> Unit,
    inlineBannerPulseNonce: Int,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coordSelection by coordinator.selectionState.collectAsStateWithLifecycle()
    val selectedBlock = coordSelection.selectedText ?: activeEditBlock
    val activeLiveText = coordSelection.liveText
    val activeFormatting = coordSelection.formatting ?: selectedBlock.defaultFormatting()
    val isEditUnmodified = remember(
        selectedBlock,
        activeLiveText,
        activeFormatting,
        coordSelection.inlineStyleOps,
    ) {
        val def = selectedBlock.defaultFormatting()
        activeLiveText == selectedBlock.text &&
            abs(activeFormatting.fontSize - def.fontSize) < 0.05f &&
            activeFormatting.color == def.color &&
            activeFormatting.alignment == def.alignment &&
            activeFormatting.isBold == def.isBold &&
            activeFormatting.isItalic == def.isItalic &&
            activeFormatting.isUnderline == def.isUnderline &&
            activeFormatting.isStrikethrough == def.isStrikethrough &&
            activeFormatting.highlightColor == def.highlightColor &&
            abs(activeFormatting.letterSpacingPt - def.letterSpacingPt) < 0.01f &&
            abs(activeFormatting.lineSpacingScale - def.lineSpacingScale) < 0.001f &&
            activeFormatting.fontName == def.fontName &&
            coordSelection.inlineStyleOps.isEmpty()
    }

    var livePreviewRetryNonce by remember(workingFile?.absolutePath, selectedBlock.id, version) {
        mutableIntStateOf(0)
    }

    val liveGlyphSession by produceState<com.mattar.app.pdf.LivePdfGlyphSession?>(
        initialValue = null,
        workingFile,
        selectedBlock.id,
        selectedBlock.text,
        version,
        rustBackend,
        livePreviewRetryNonce,
    ) {
        value = null
        val wf = workingFile
        var opened: com.mattar.app.pdf.LivePdfGlyphSession? = null
        try {
            withContext(Dispatchers.IO) {
                opened = com.mattar.app.pdf.LivePdfGlyphSession.open(
                    file = wf,
                    block = selectedBlock,
                    rustBackend = rustBackend,
                    resolveUiText = { it.asString(context) },
                )
            }
            value = opened
            awaitDispose { }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { opened?.close() }
        }
    }

    val contentRev = liveGlyphSession?.contentRevision?.collectAsStateWithLifecycle()?.value ?: 0L
    val flowCollisionWarning = liveGlyphSession?.flowCollisionWarning?.collectAsStateWithLifecycle()?.value
    val unsupportedInputWarning = liveGlyphSession?.unsupportedInputWarning?.collectAsStateWithLifecycle()?.value

    var lastValidPreview by remember(workingFile?.absolutePath, selectedBlock.id, selectedBlock.text, version) {
        mutableStateOf<CompiledPreviewFrame?>(null)
    }
    var previewError by remember(workingFile?.absolutePath, selectedBlock.id, selectedBlock.text, version) {
        mutableStateOf<String?>(null)
    }
    val previewBufferPool = remember(workingFile?.absolutePath, selectedBlock.id, selectedBlock.text, version) {
        PreviewBitmapDoubleBuffer()
    }
    val previewFlushSeq = remember(workingFile?.absolutePath, selectedBlock.id, selectedBlock.text, version) {
        MutableStateFlow(0L)
    }
    val requestImmediatePreviewFlush = remember(previewFlushSeq) {
        { previewFlushSeq.value = previewFlushSeq.value + 1L }
    }

    // Flush debounce immediately when formatting toggles or inline style ops change.
    val lastFormattingKey = remember(workingFile?.absolutePath, selectedBlock.id, version) {
        object {
            var initialized = false
            var formatting = activeFormatting
            var ops = coordSelection.inlineStyleOps
        }
    }
    androidx.compose.runtime.LaunchedEffect(activeFormatting, coordSelection.inlineStyleOps) {
        if (!lastFormattingKey.initialized) {
            lastFormattingKey.initialized = true
            lastFormattingKey.formatting = activeFormatting
            lastFormattingKey.ops = coordSelection.inlineStyleOps
        } else if (lastFormattingKey.formatting != activeFormatting || lastFormattingKey.ops != coordSelection.inlineStyleOps) {
            lastFormattingKey.formatting = activeFormatting
            lastFormattingKey.ops = coordSelection.inlineStyleOps
            requestImmediatePreviewFlush()
        }
    }

    // Promote retired bitmaps into the reusable spare slot only after Compose commits the new frame.
    androidx.compose.runtime.SideEffect {
        previewBufferPool.promotePendingToSpare()
    }

    androidx.compose.runtime.DisposableEffect(previewBufferPool) {
        onDispose {
            lastValidPreview = null
            previewBufferPool.clearAndRecycleDetached()
        }
    }

    androidx.compose.runtime.LaunchedEffect(isEditUnmodified, selectedBlock.id, version) {
        if (isEditUnmodified) {
            val detached = lastValidPreview?.bitmap
            lastValidPreview = null
            previewError = null
            previewBufferPool.retireDisplayedBitmap(detached)
        }
    }
    androidx.compose.runtime.LaunchedEffect(
        workingFile?.absolutePath,
        selectedBlock.id,
        selectedBlock.text,
        renderWidthPx,
        version,
        liveGlyphSession,
        isEditUnmodified,
        livePreviewRetryNonce,
    ) {
        val wf = workingFile
        val live = liveGlyphSession
        if (wf == null || isEditUnmodified || live == null) {
            return@LaunchedEffect
        }
        if (live.block.id != selectedBlock.id || !live.isNativeRustActive) {
            previewError = ViewerErrorMapper.map(ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE).message.asString(context)
            return@LaunchedEffect
        }
        var handledFlushSeq = previewFlushSeq.value
        val forceImmediateRetry = livePreviewRetryNonce > 0
        live.contentRevision.collectLatest { rev ->
            if (rev <= 0L) {
                return@collectLatest
            }
            val currentFlush = previewFlushSeq.value
            val bypassDebounce = forceImmediateRetry || currentFlush > handledFlushSeq
            if (bypassDebounce) {
                handledFlushSeq = currentFlush
            } else {
                withTimeoutOrNull(LIVE_PREVIEW_DEBOUNCE_MS) {
                    previewFlushSeq.first { it > handledFlushSeq }
                }
                handledFlushSeq = previewFlushSeq.value
            }
            coroutineContext.ensureActive()
            val compiled = withContext(Dispatchers.IO) {
                live.compilePreviewPdf(expectedRevision = rev)
            }
            coroutineContext.ensureActive()
            when (compiled) {
                is com.mattar.app.pdf.LivePdfGlyphSession.PreviewCompileResult.Stale -> {
                    // Superseded by a newer revision before native compile started.
                }
                is com.mattar.app.pdf.LivePdfGlyphSession.PreviewCompileResult.Compiled -> {
                    if (compiled.contentRevision < live.contentRevision.value) {
                        return@collectLatest
                    }
                    val reuseCandidate = previewBufferPool.takeSpareForRender()
                    val rendered = try {
                        withContext(Dispatchers.IO) {
                            session.renderMemoryPdfPage(
                                pdfBytes = compiled.pdfBytes,
                                pageIndex = compiled.pageIndex,
                                targetWidthPx = renderWidthPx,
                                reuseBitmap = reuseCandidate,
                            )
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        previewBufferPool.returnUnusedSpare(reuseCandidate)
                        throw ce
                    }
                    if (reuseCandidate != null && reuseCandidate !== rendered) {
                        if (rendered == null) {
                            previewBufferPool.returnUnusedSpare(reuseCandidate)
                        } else if (!reuseCandidate.isRecycled) {
                            runCatching { reuseCandidate.recycle() }
                        }
                    }
                    coroutineContext.ensureActive()
                    if (rendered != null && !rendered.isRecycled) {
                        val prev = lastValidPreview
                        if (prev == null ||
                            prev.renderWidthPx != renderWidthPx ||
                            compiled.contentRevision >= prev.contentRevision
                        ) {
                            val supersededBitmap = prev?.bitmap?.takeIf { it !== rendered }
                            lastValidPreview = CompiledPreviewFrame(
                                blockId = selectedBlock.id,
                                workingFilePath = wf.absolutePath,
                                version = version,
                                renderWidthPx = renderWidthPx,
                                contentRevision = compiled.contentRevision,
                                bitmap = rendered,
                            )
                            previewBufferPool.retireDisplayedBitmap(supersededBitmap)
                            live.markPreviewRendered(compiled.contentRevision)
                        } else if (rendered !== prev.bitmap) {
                            previewBufferPool.returnUnusedSpare(rendered)
                        }
                        previewError = null
                    } else {
                        previewError = ViewerErrorMapper.map(ViewerErrorCode.LIVE_PREVIEW_RENDER_FAILED).message.asString(context)
                    }
                }
                is com.mattar.app.pdf.LivePdfGlyphSession.PreviewCompileResult.Collision -> {
                    previewError = null
                }
                is com.mattar.app.pdf.LivePdfGlyphSession.PreviewCompileResult.Failed -> {
                    previewError = compiled.message
                }
            }
        }
    }

    val previewErrorFlow = remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(previewError) {
        previewErrorFlow.value = previewError
    }
    val latestPreviewError by rememberUpdatedState(previewError)
    androidx.compose.runtime.DisposableEffect(coordinator, selectedBlock.id, liveGlyphSession, workingFile) {
        val wf = workingFile
        val live = liveGlyphSession
        coordinator.setLiveCompiledCommitHandler(selectedBlock.id) { block, liveText, formatting, ops ->
            if (wf == null || live == null || live.block.id != block.id || !live.isNativeRustActive) {
                com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
                    latestPreviewError ?: ViewerErrorMapper.map(ViewerErrorCode.LIVE_PREVIEW_NOT_READY).message.asString(context),
                )
            } else {
                val activeErr = latestPreviewError
                if (activeErr != null) {
                    com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(activeErr)
                } else {
                    val caretIndex = coordinator.selectionState.value.caretIndex
                    live.prepareCompiledCommitAwaitingPreview(
                        expectedText = liveText,
                        expectedFormatting = formatting,
                        expectedInlineStyleOps = ops,
                        expectedCaretIndex = caretIndex,
                        previewErrorFlow = previewErrorFlow,
                        onRequestImmediatePreview = requestImmediatePreviewFlush,
                    )
                }
            }
        }
        onDispose {
            coordinator.setLiveCompiledCommitHandler(selectedBlock.id, null)
        }
    }

    val validPreviewBitmap = lastValidPreview
        ?.takeIf {
            it.blockId == selectedBlock.id &&
                it.workingFilePath == workingFile?.absolutePath &&
                it.version == version &&
                !it.bitmap.isRecycled
        }
        ?.bitmap
    val isCompiledPreviewSynced = !isEditUnmodified &&
        validPreviewBitmap != null &&
        lastValidPreview?.contentRevision == contentRev

    val previewImageBitmap = remember(validPreviewBitmap) { validPreviewBitmap?.asImageBitmap() }
    if (!isEditUnmodified && previewImageBitmap != null) {
        Image(
            bitmap = previewImageBitmap,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
            colorFilter = pageColorFilter,
        )
    }

    val activeCaretGeometry = remember(selectedBlock, coordSelection.caretIndex) {
        selectedBlock.caretGeometryAt(coordSelection.caretIndex)
    }
    val selRange = coordSelection.selectionRange ?: (coordSelection.caretIndex..coordSelection.caretIndex)

    InPlaceTextEditor(
        block = selectedBlock,
        scale = scope.scaleFactor,
        pageWidthDp = widthDp,
        selected = true,
        isEditing = true,
        formatState = activeFormatting,
        liveText = activeLiveText,
        externalEditRevision = coordSelection.externalEditRevision,
        selectionRange = selRange,
        inlineStyleOps = coordSelection.inlineStyleOps,
        isSuppressedBitmapReady = isCompiledPreviewSynced,
        previewError = previewError,
        liveGlyphSession = liveGlyphSession,
        caretGeometry = activeCaretGeometry,
        onTextChange = { coordinator.updateLiveText(it) },
        onSelectionChange = { s, e -> coordinator.updateSelection(s, e) },
        onCommit = { coordinator.finishEditing() },
        onToggleFormat = { shortcut ->
            val fmt = coordinator.selectionState.value.formatting ?: selectedBlock.defaultFormatting()
            coordinator.updateFormatting(
                when (shortcut) {
                    com.mattar.app.features.viewer.editor.FormatShortcut.Bold -> fmt.copy(isBold = !fmt.isBold)
                    com.mattar.app.features.viewer.editor.FormatShortcut.Italic -> fmt.copy(isItalic = !fmt.isItalic)
                    com.mattar.app.features.viewer.editor.FormatShortcut.Underline -> fmt.copy(isUnderline = !fmt.isUnderline)
                },
            )
        },
        keyboardRequestNonce = keyboardRequestNonce,
        formatPanelExpanded = formatPanelExpanded,
        formatPanelRequestNonce = formatPanelRequestNonce,
        modifier = Modifier.zIndex(25f),
    )

    val activeIssueBanner = remember(flowCollisionWarning, unsupportedInputWarning, previewError, context) {
        (flowCollisionWarning ?: unsupportedInputWarning ?: previewError)
            ?.let { ViewerErrorMapper.sanitizeForDisplay(it).asString(context) }
    }
    val showPreviewRecoveryActions =
        flowCollisionWarning == null && unsupportedInputWarning == null && previewError != null
    val latestOnActiveInlineIssueChange by rememberUpdatedState(onActiveInlineIssueChange)
    androidx.compose.runtime.DisposableEffect(activeIssueBanner) {
        latestOnActiveInlineIssueChange(activeIssueBanner)
        onDispose {
            latestOnActiveInlineIssueChange(null)
        }
    }
    if (activeIssueBanner != null) {
        val bannerScale = remember { Animatable(1f) }
        val bannerPulseSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        androidx.compose.runtime.LaunchedEffect(inlineBannerPulseNonce) {
            if (inlineBannerPulseNonce > 0) {
                bannerScale.animateTo(1.03f, animationSpec = bannerPulseSpec)
                bannerScale.animateTo(1f, animationSpec = bannerPulseSpec)
            }
        }
        val blockedStateDesc = stringResource(R.string.viewer_inline_error_blocked_state)
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            shape = MaterialTheme.shapes.small,
            shadowElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .zIndex(30f)
                .graphicsLayer {
                    scaleX = bannerScale.value
                    scaleY = bannerScale.value
                }
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 1f
                    liveRegion = LiveRegionMode.Assertive
                    if (inlineBannerPulseNonce > 0) {
                        stateDescription = blockedStateDesc
                    }
                }
                .testTag("live_preview_error_banner"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Error,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = activeIssueBanner,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (showPreviewRecoveryActions) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            onClick = {
                                previewError = null
                                livePreviewRetryNonce++
                            },
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.16f),
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = CircleShape,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("live_preview_retry_button"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = ViewerRecoveryAction.RETRY_LIVE_PREVIEW.label.asString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Surface(
                            onClick = onOpenEditInSheet,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            contentColor = MaterialTheme.colorScheme.onError,
                            shape = CircleShape,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("live_preview_edit_in_sheet_button"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = ViewerRecoveryAction.EDIT_IN_SHEET.label.asString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Selectable native vector-path overlay for the active selected vector.
 */
@Composable
private fun VectorBlockOverlay(
    vector: PdfVectorBlock,
    hostScope: PageOverlayHostScope,
    selected: Boolean,
    onTap: () -> Unit,
    onTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onMoved: (dxPt: Float, dyPt: Float) -> Unit,
) {
    val latestScale by rememberUpdatedState(hostScope.scaleFactor)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnTapAt by rememberUpdatedState(onTapAt)
    val latestOnMoved by rememberUpdatedState(onMoved)
    var dragPx by remember(vector.id) { mutableStateOf(Offset.Zero) }
    var dragging by remember(vector.id) { mutableStateOf(false) }
    val x = hostScope.toScreenDp(vector.leftPt)
    val y = hostScope.toScreenDp(vector.topPt)
    val width = hostScope.toScreenDp(vector.width).coerceAtLeast(10.dp)
    val height = hostScope.toScreenDp(vector.height).coerceAtLeast(10.dp)
    val primaryColor = MaterialTheme.colorScheme.primary
    val shapeCd = stringResource(
        if (selected) R.string.viewer_selected_shape_cd else R.string.viewer_shape_tap_to_select_cd,
    )

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (x.toPx() + dragPx.x).roundToInt(),
                    (y.toPx() + dragPx.y).roundToInt(),
                )
            }
            .size(width, height)
            .drawBehind {
                if (selected) {
                    drawRoundRect(
                        color = primaryColor,
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())),
                        ),
                    )
                }
            }
            .semantics {
                contentDescription = shapeCd
            }
            .pointerInput(vector.id) {
                detectTapGestures { offset ->
                    val callback = latestOnTapAt
                    if (callback != null) {
                        val s = latestScale.coerceAtLeast(0.001f)
                        callback(vector.leftPt + offset.x / s, vector.topPt + offset.y / s)
                    } else {
                        latestOnTap()
                    }
                }
            }
            .pointerInput(vector.id) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDrag = { change, amount ->
                        change.consume()
                        dragPx += amount
                    },
                    onDragEnd = {
                        if (dragging) {
                            val s = latestScale.coerceAtLeast(0.001f)
                            latestOnMoved(dragPx.x / s, dragPx.y / s)
                        }
                        dragPx = Offset.Zero
                        dragging = false
                    },
                    onDragCancel = {
                        dragPx = Offset.Zero
                        dragging = false
                    },
                )
            },
    )
}

/** Floating Style/Delete pill for the selected vector path. */
@Composable
private fun VectorActionPill(
    vector: PdfVectorBlock,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    onStyle: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    FloatingOverlayActionPill(
        anchorLeftDp = hostScope.toScreenDp(vector.leftPt),
        anchorTopDp = hostScope.toScreenDp(vector.topPt),
        anchorWidthDp = hostScope.toScreenDp(vector.width),
        anchorHeightDp = hostScope.toScreenDp(vector.height),
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 30f,
        fallbackWidthDp = 168f,
        fallbackHeightDp = 52f,
        sizeKey = vector.id,
        testTag = "vector_action_pill",
    ) {
        PillActionItem(
            label = stringResource(R.string.viewer_action_style),
            contentColor = scheme.primary,
            isBold = true,
            testTag = "vector_action_style",
            onClick = onStyle,
        )
        PillActionItem(
            label = stringResource(R.string.action_delete),
            contentColor = scheme.error,
            isBold = true,
            testTag = "vector_action_delete",
            onClick = onDelete,
        )
    }
}

internal data class PillObstacleRectDp(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal data class FloatingPillPlacement(
    val xDp: Float,
    val yDp: Float,
)

private fun rectOverlapArea(
    ax0: Float,
    ay0: Float,
    ax1: Float,
    ay1: Float,
    bx0: Float,
    by0: Float,
    bx1: Float,
    by1: Float,
): Float {
    val w = (min(ax1, bx1) - max(ax0, bx0)).coerceAtLeast(0f)
    val h = (min(ay1, by1) - max(ay0, by0)).coerceAtLeast(0f)
    return w * h
}

/**
 * Computes a collision-free overlay position for [FloatingTextActionPill] using the actual
 * rendered pill dimensions so the bar clears line 1, avoids adjacent columns/cards, and stays
 * strictly inside [visibleBoundsDp] when zoomed or panned.
 */
internal fun computeFloatingPillPlacement(
    blockLeftDp: Float,
    blockTopDp: Float,
    blockWidthDp: Float,
    blockHeightDp: Float,
    pillWidthDp: Float,
    pillHeightDp: Float,
    pageWidthDp: Float,
    pageHeightDp: Float,
    siblingRectsDp: List<PillObstacleRectDp> = emptyList(),
    visibleBoundsDp: androidx.compose.ui.geometry.Rect? = null,
): FloatingPillPlacement {
    val edgePad = if (visibleBoundsDp != null) 8f else 6f
    val clearance = 10f
    val safeMinX = max(edgePad, (visibleBoundsDp?.left ?: 0f) + edgePad)
    val safeMaxX = min(
        pageWidthDp - pillWidthDp - edgePad,
        (visibleBoundsDp?.right ?: pageWidthDp) - pillWidthDp - edgePad,
    ).coerceAtLeast(safeMinX)
    val safeMinY = max(edgePad, (visibleBoundsDp?.top ?: 0f) + edgePad)
    val safeMaxY = min(
        pageHeightDp - pillHeightDp - edgePad,
        (visibleBoundsDp?.bottom ?: pageHeightDp) - pillHeightDp - edgePad,
    ).coerceAtLeast(safeMinY)

    val blockBottomDp = blockTopDp + blockHeightDp
    val blockRightDp = blockLeftDp + blockWidthDp

    val aboveY = blockTopDp - pillHeightDp - clearance
    val belowY = blockBottomDp + clearance
    val yCandidates = buildList {
        if (aboveY in safeMinY..safeMaxY) add(aboveY to true)
        if (belowY in safeMinY..safeMaxY) add(belowY to false)
    }.distinctBy { it.first }

    val visRightBound = (visibleBoundsDp?.right ?: pageWidthDp) - edgePad
    val visLeft = max(blockLeftDp, safeMinX)
    val visRight = min(blockRightDp, visRightBound)
    val anchorCenterX = if (visRight > visLeft) {
        visLeft + (visRight - visLeft - pillWidthDp) / 2f
    } else {
        blockLeftDp + (blockWidthDp - pillWidthDp) / 2f
    }
    val centeredX = anchorCenterX.coerceIn(safeMinX, safeMaxX)
    val sideCandidates = if (yCandidates.isEmpty()) {
        val leftX = blockLeftDp - pillWidthDp - clearance
        val rightX = blockRightDp + clearance
        val midY = (blockTopDp + (blockHeightDp - pillHeightDp) / 2f).coerceIn(safeMinY, safeMaxY)
        buildList {
            if (rightX in safeMinX..safeMaxX) add(rightX to midY)
            if (leftX in safeMinX..safeMaxX) add(leftX to midY)
        }
    } else {
        emptyList()
    }
    if (sideCandidates.isNotEmpty()) {
        var bestSide = sideCandidates.first()
        var bestSideScore = Float.POSITIVE_INFINITY
        for ((candX, candY) in sideCandidates) {
            val pillRight = candX + pillWidthDp
            val pillBottom = candY + pillHeightDp
            var siblingOverlap = 0f
            for (sib in siblingRectsDp) {
                siblingOverlap += rectOverlapArea(
                    candX, candY, pillRight, pillBottom,
                    sib.left, sib.top, sib.right, sib.bottom,
                )
            }
            val score = siblingOverlap * 12f
            if (score < bestSideScore) {
                bestSideScore = score
                bestSide = candX to candY
            }
        }
        return FloatingPillPlacement(xDp = bestSide.first, yDp = bestSide.second)
    }
    val resolvedYCandidates = yCandidates.ifEmpty {
        listOf(
            aboveY.coerceIn(safeMinY, safeMaxY) to true,
            belowY.coerceIn(safeMinY, safeMaxY) to false,
            (safeMinY + 4f).coerceIn(safeMinY, safeMaxY) to true,
            (safeMaxY - 4f).coerceIn(safeMinY, safeMaxY) to false,
        ).distinctBy { it.first }
    }
    val xCandidates = listOf(
        centeredX,
        blockLeftDp.coerceIn(safeMinX, safeMaxX),
        (blockRightDp - pillWidthDp).coerceIn(safeMinX, safeMaxX),
        safeMinX,
        safeMaxX,
    ).distinct()

    var bestX = centeredX
    var bestY = resolvedYCandidates.first().first
    var bestScore = Float.POSITIVE_INFINITY

    for ((candY, isAbove) in resolvedYCandidates) {
        val pillBottom = candY + pillHeightDp
        for (candX in xCandidates) {
            val pillRight = candX + pillWidthDp
            val selfOverlap = rectOverlapArea(
                candX, candY, pillRight, pillBottom,
                blockLeftDp - 2f, blockTopDp - 4f, blockRightDp + 2f, blockBottomDp + 4f,
            )
            var siblingOverlap = 0f
            for (sib in siblingRectsDp) {
                siblingOverlap += rectOverlapArea(
                    candX, candY, pillRight, pillBottom,
                    sib.left, sib.top, sib.right, sib.bottom,
                )
            }
            val placementBias = if (isAbove) 0f else 8f
            val centerDrift = abs(candX - centeredX) * 0.04f
            val score = selfOverlap * 120f + siblingOverlap * 12f + placementBias + centerDrift
            if (score < bestScore) {
                bestScore = score
                bestX = candX
                bestY = candY
            }
        }
    }

    return FloatingPillPlacement(xDp = bestX, yDp = bestY)
}

@Composable
internal fun ReadSelectionTeardropHandle(
    isStart: Boolean,
    anchorXPt: Float,
    anchorBottomYPt: Float,
    hostScope: PageOverlayHostScope,
    fixedOtherEndPdf: Offset,
    currentSelfPdf: Offset,
    onDragToPdfPoint: (newPointPdf: Offset, fixedOtherEndPdf: Offset) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val handleSizeDp = 20.dp
    val touchTargetDp = 48.dp
    val anchorXDp = hostScope.toScreenDp(anchorXPt)
    val anchorBottomDp = hostScope.toScreenDp(anchorBottomYPt)
    val visualLeftDp = if (isStart) anchorXDp - handleSizeDp else anchorXDp
    val boxLeftDp = visualLeftDp - (touchTargetDp - handleSizeDp) / 2f
    val boxTopDp = anchorBottomDp - (touchTargetDp - handleSizeDp) / 2f
    val latestScope by rememberUpdatedState(hostScope)
    val latestFixedOther by rememberUpdatedState(fixedOtherEndPdf)
    val latestCurrentSelf by rememberUpdatedState(currentSelfPdf)
    val latestOnDrag by rememberUpdatedState(onDragToPdfPoint)
    val density = LocalDensity.current
    val currentBoxOriginPx by rememberUpdatedState(
        with(density) { Offset(boxLeftDp.toPx(), boxTopDp.toPx()) },
    )
    val dragAccumPx = remember { mutableStateOf(Offset.Zero) }
    val dragOriginPdf = remember { mutableStateOf(Offset.Zero) }
    val dragAnchorOtherPdf = remember { mutableStateOf(Offset.Zero) }
    val lastBoxOriginPx = remember { mutableStateOf(Offset.Zero) }

    val handleCd = stringResource(
        if (isStart) R.string.read_sel_handle_start_cd else R.string.read_sel_handle_end_cd,
    )

    Box(
        modifier = Modifier
            .zIndex(33f)
            .offset(x = boxLeftDp, y = boxTopDp)
            .size(touchTargetDp)
            .testTag(if (isStart) "read_selection_handle_start" else "read_selection_handle_end")
            .semantics {
                contentDescription = handleCd
            }
            .pointerInput(isStart) {
                detectSingleFingerDragGestures(
                    onDragStart = {
                        dragAccumPx.value = Offset.Zero
                        dragOriginPdf.value = latestCurrentSelf
                        dragAnchorOtherPdf.value = latestFixedOther
                        lastBoxOriginPx.value = currentBoxOriginPx
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val curBoxOrigin = currentBoxOriginPx
                        val boxShift = curBoxOrigin - lastBoxOriginPx.value
                        lastBoxOriginPx.value = curBoxOrigin
                        dragAccumPx.value += dragAmount + boxShift
                        val safeScale = latestScope.scaleFactor.coerceAtLeast(0.001f)
                        val newPdf = Offset(
                            x = dragOriginPdf.value.x + dragAccumPx.value.x / safeScale,
                            y = dragOriginPdf.value.y + dragAccumPx.value.y / safeScale,
                        )
                        latestOnDrag(newPdf, dragAnchorOtherPdf.value)
                    },
                    onDragEnd = { dragAccumPx.value = Offset.Zero },
                    onDragCancel = { dragAccumPx.value = Offset.Zero },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val handleShape = if (isStart) {
            androidx.compose.foundation.shape.RoundedCornerShape(
                topStart = 10.dp,
                topEnd = 2.dp,
                bottomEnd = 10.dp,
                bottomStart = 10.dp,
            )
        } else {
            androidx.compose.foundation.shape.RoundedCornerShape(
                topStart = 2.dp,
                topEnd = 10.dp,
                bottomEnd = 10.dp,
                bottomStart = 10.dp,
            )
        }
        Surface(
            modifier = Modifier.size(handleSizeDp),
            shape = handleShape,
            color = scheme.primary,
            shadowElevation = 3.dp,
        ) {}
    }
}

@Composable
internal fun ReadTextSelectionActionBar(
    selection: SelectiveTextSelectionResult,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    onCopy: () -> Unit,
    onHighlight: () -> Unit,
    onUnderline: () -> Unit,
    onStrikeout: () -> Unit,
    onSearch: () -> Unit = {},
    onShare: () -> Unit = {},
    onDefine: () -> Unit = {},
    onHighlightWithNote: () -> Unit = {},
) {
    val minLeftPt = selection.spans.minOf { it.rectPt.left }
    val minTopPt = selection.spans.minOf { it.rectPt.top }
    val maxRightPt = selection.spans.maxOf { it.rectPt.right }
    val maxBottomPt = selection.spans.maxOf { it.rectPt.bottom }

    val blockLeftDp = hostScope.toScreenDp(minLeftPt)
    val blockTopDp = hostScope.toScreenDp(minTopPt)
    val blockWidthDp = hostScope.toScreenDp((maxRightPt - minLeftPt).coerceAtLeast(12f))
    val blockHeightDp = hostScope.toScreenDp((maxBottomPt - minTopPt).coerceAtLeast(12f))
    val scheme = MaterialTheme.colorScheme

    FloatingOverlayActionPill(
        anchorLeftDp = blockLeftDp,
        anchorTopDp = blockTopDp,
        anchorWidthDp = blockWidthDp,
        anchorHeightDp = blockHeightDp,
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 34f,
        fallbackWidthDp = (pageWidthDp.value - 16f).coerceIn(180f, 340f),
        fallbackHeightDp = 48f,
        anchorBottomClearanceDp = 32.dp,
        sizeKey = selection,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        testTag = "read_text_selection_action_bar",
    ) {
        PillActionItem(
            label = stringResource(R.string.read_sel_copy),
            contentColor = scheme.primary,
            isBold = true,
            testTag = "read_sel_copy",
            onClick = onCopy,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_share),
            contentColor = scheme.onSurface,
            testTag = "read_sel_share",
            onClick = onShare,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_define),
            contentColor = scheme.onSurface,
            testTag = "read_sel_define",
            onClick = onDefine,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_highlight),
            contentColor = scheme.onSurface,
            testTag = "read_sel_highlight",
            onClick = onHighlight,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_highlight_note),
            contentColor = scheme.onSurface,
            testTag = "read_sel_highlight_note",
            onClick = onHighlightWithNote,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_underline),
            contentColor = scheme.onSurface,
            testTag = "read_sel_underline",
            onClick = onUnderline,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_strikeout),
            contentColor = scheme.onSurface,
            testTag = "read_sel_strikeout",
            onClick = onStrikeout,
        )
        PillActionItem(
            label = stringResource(R.string.read_sel_search),
            contentColor = scheme.onSurface,
            testTag = "read_sel_search",
            onClick = onSearch,
        )
    }
}

@Composable
internal fun EditableTextMarkupOverlay(
    markups: List<PdfTextMarkupAnnotation>,
    selectedMarkupId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    onSelectMarkup: (String?) -> Unit,
    onRecolorMarkup: (PdfTextMarkupAnnotation, Int) -> Unit,
    onDeleteMarkup: (PdfTextMarkupAnnotation) -> Unit,
    onEditMarkupNote: (PdfTextMarkupAnnotation) -> Unit = {},
    interactiveSelection: Boolean = true,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val swatches = remember { MattarEditorSwatches.highlighterPalette.map { it.argb to it.label } }
    val safeFallbackWidthDp = (pageWidthDp.value - 16f).coerceIn(120f, 320f)
    val latestOnSelectedBodyTapAt by rememberUpdatedState(onSelectedBodyTapAt)
    val s = hostScope.scaleFactor
    markups.forEach { markup ->
        val leftDp = hostScope.toScreenDp(markup.x)
        val topDp = hostScope.toScreenDp(markup.y)
        val visualWidthDp = hostScope.toScreenDp(markup.width).coerceAtLeast(8.dp)
        val visualHeightDp = hostScope.toScreenDp(markup.height).coerceAtLeast(8.dp)
        val touchWidthDp = visualWidthDp.coerceAtLeast(48.dp)
        val touchHeightDp = visualHeightDp.coerceAtLeast(48.dp)
        val touchLeftDp = leftDp - (touchWidthDp - visualWidthDp) / 2f
        val touchTopDp = topDp - (touchHeightDp - visualHeightDp) / 2f
        val isSelected = markup.id == selectedMarkupId
        val excerpt = markup.contents.trim().take(48)
        val markupDescription = if (excerpt.isNotEmpty()) {
            stringResource(
                R.string.markup_target_with_note_cd,
                markup.type.label,
                markup.pageIndex + 1,
                excerpt,
            )
        } else {
            stringResource(
                R.string.markup_target_cd,
                markup.type.label,
                markup.pageIndex + 1,
            )
        }

        Box(
            modifier = Modifier
                .zIndex(if (isSelected) 24f else 14f)
                .offset(x = touchLeftDp, y = touchTopDp)
                .size(touchWidthDp, touchHeightDp)
                .then(
                    if (interactiveSelection && isSelected) {
                        Modifier.pointerInput(markup.id, s) {
                            detectTapGestures { offset ->
                                val callback = latestOnSelectedBodyTapAt
                                if (callback != null) {
                                    val safeScale = s.coerceAtLeast(0.001f)
                                    val padX = (touchWidthDp - visualWidthDp) / 2f
                                    val padY = (touchHeightDp - visualHeightDp) / 2f
                                    callback(
                                        markup.x + (offset.x - padX.toPx()) / safeScale,
                                        markup.y + (offset.y - padY.toPx()) / safeScale,
                                    )
                                } else {
                                    onSelectMarkup(null)
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .semantics {
                    contentDescription = markupDescription
                    selected = isSelected
                    if (interactiveSelection) {
                        onClick {
                            onSelectMarkup(if (isSelected) null else markup.id)
                            true
                        }
                    }
                }
                .testTag("markup_target_${markup.id}"),
            contentAlignment = Alignment.Center,
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .size(visualWidthDp, visualHeightDp)
                        .border(1.5.dp, scheme.primary, MaterialTheme.shapes.extraSmall),
                )
            }
        }

        if (isSelected) {
            FloatingOverlayActionPill(
                anchorLeftDp = leftDp,
                anchorTopDp = topDp,
                anchorWidthDp = visualWidthDp,
                anchorHeightDp = visualHeightDp,
                pageWidthDp = pageWidthDp,
                pageHeightDp = pageHeightDp,
                hostScope = hostScope,
                zIndex = 32f,
                fallbackWidthDp = safeFallbackWidthDp,
                fallbackHeightDp = 56f,
                sizeKey = markup.id,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                testTag = "markup_action_pill",
                trailingContent = {
                    PillActionItem(
                        label = stringResource(R.string.viewer_markup_action_note),
                        contentColor = scheme.primary,
                        isBold = true,
                        testTag = "markup_action_note",
                        onClick = { onEditMarkupNote(markup) },
                    )
                    PillActionItem(
                        label = stringResource(R.string.action_delete),
                        contentColor = scheme.error,
                        isBold = true,
                        testTag = "markup_action_delete",
                        onClick = { onDeleteMarkup(markup) },
                    )
                },
            ) {
                Row(
                    modifier = Modifier.selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    swatches.forEachIndexed { index, (argb, colorName) ->
                        val active = (markup.color and 0x00FFFFFF) == (argb and 0x00FFFFFF)
                        AccessibleColorSwatch(
                            color = Color(argb or (0xFF shl 24)),
                            selected = active,
                            contentDescription = stringResource(R.string.color_swatch_cd, colorName),
                            onClick = { onRecolorMarkup(markup, argb) },
                            visualSize = 30.dp,
                            unselectedVisualSize = 26.dp,
                            modifier = Modifier.testTag("markup_swatch_$index"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingTextActionPill(
    block: PdfTextBlock,
    isReadOnly: Boolean = false,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    siblingBlocks: List<PdfTextBlock> = emptyList(),
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    val padPt = 4f
    val isRotatedSource = abs(block.rotationDegrees) > 0.5f
    val blockLeftDp = hostScope.toScreenDp(block.x - padPt)
    val blockTopDp = hostScope.toScreenDp(block.y - padPt)
    val blockWidthDp = hostScope.toScreenDp(block.width + padPt * 2f)
    val blockHeightDp = hostScope.toScreenDp(block.height + padPt * 2f)

    val siblingRectsDp = remember(siblingBlocks, hostScope.scaleFactor, hostScope.zoom) {
        siblingBlocks.map { sib ->
            val left = hostScope.toScreenDp(sib.x).value
            val top = hostScope.toScreenDp(sib.y).value
            val w = hostScope.toScreenDp(sib.width).value
            val h = hostScope.toScreenDp(sib.height).value
            PillObstacleRectDp(left = left, top = top, right = left + w, bottom = top + h)
        }
    }

    val scheme = MaterialTheme.colorScheme
    FloatingOverlayActionPill(
        anchorLeftDp = blockLeftDp,
        anchorTopDp = blockTopDp,
        anchorWidthDp = blockWidthDp,
        anchorHeightDp = blockHeightDp,
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 30f,
        fallbackWidthDp = 210f,
        fallbackHeightDp = 52f,
        anchorTopClearanceDp = if (isRotatedSource) 18.dp else 0.dp,
        siblingRectsDp = siblingRectsDp,
        sizeKey = isReadOnly,
        testTag = "floating_text_action_pill",
    ) {
        if (isReadOnly) {
            PillActionItem(
                label = stringResource(R.string.viewer_action_read_only),
                contentColor = scheme.onSurfaceVariant,
                testTag = "pill_action_readonly",
                onClick = onEdit,
            )
            PillActionItem(
                label = stringResource(R.string.read_sel_copy),
                contentColor = scheme.onSurface,
                testTag = "pill_action_copy",
                onClick = onCopy,
            )
            PillActionItem(
                label = stringResource(R.string.common_close),
                contentColor = scheme.onSurfaceVariant,
                testTag = "pill_action_close",
                onClick = onCancel,
            )
        } else {
            PillActionItem(
                label = stringResource(R.string.editor_mode_edit),
                contentColor = scheme.primary,
                isBold = true,
                testTag = "pill_action_edit",
                onClick = onEdit,
            )
            PillActionItem(
                label = stringResource(R.string.read_sel_copy),
                contentColor = scheme.onSurface,
                testTag = "pill_action_copy",
                onClick = onCopy,
            )
            PillActionItem(
                label = stringResource(R.string.action_delete),
                contentColor = scheme.error,
                isBold = true,
                testTag = "pill_action_delete",
                onClick = onDelete,
            )
        }
    }
}

@Composable
internal fun PillActionItem(
    label: String,
    contentColor: Color,
    isBold: Boolean = false,
    testTag: String = "",
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = 52.dp, minHeight = 48.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (isBold) FontWeight.SemiBold else FontWeight.Medium,
            letterSpacing = 0.1.sp,
            maxLines = 1,
        )
    }
}

/** A bounded, focusable text node; pointer gestures remain with the visual overlay. */
@Composable
internal fun AccessibleTextBlock(
    block: PdfTextBlock,
    hostScope: PageOverlayHostScope,
    readingIndex: Int,
    actionLabel: String? = null,
    extraActions: List<CustomAccessibilityAction> = emptyList(),
    onActivate: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focusStrokeColor = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .offset(hostScope.toScreenDp(block.x), hostScope.toScreenDp(block.y))
            .size(hostScope.toScreenDp(block.width).coerceAtLeast(1.dp), hostScope.toScreenDp(block.height).coerceAtLeast(1.dp))
            .onFocusChanged { focused = it.isFocused }
            .drawBehind { if (focused) drawRect(focusStrokeColor, style = Stroke(2.dp.toPx())) }
            .semantics {
                text = AnnotatedString(block.text)
                role = Role.Button
                traversalIndex = readingIndex.toFloat()
                onClick(actionLabel ?: "Edit paragraph ${readingIndex + 1}") {
                    onActivate()
                    true
                }
                if (extraActions.isNotEmpty()) {
                    customActions = extraActions
                }
            }
            .onKeyEvent {
                if (it.type == KeyEventType.KeyUp && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
                    onActivate()
                    true
                } else {
                    false
                }
            }
            .focusable(),
    )
}

@Composable
private fun StickyNotePin(
    note: PdfNoteAnnotation,
    canInteract: Boolean,
    canDrag: Boolean,
    scale: Float,
    widthDp: Dp,
    heightDp: Dp,
    pageWidthPt: Float,
    pageHeightPt: Float,
    baseCenterXDp: Dp,
    baseCenterYDp: Dp,
    pageContainerColor: Color,
    onTap: (PdfNoteAnnotation) -> Unit,
    onMove: (PdfNoteAnnotation) -> Unit,
) {
    var dragDeltaPx by remember(note.id) { mutableStateOf(Offset.Zero) }
    var isDraggingNote by remember(note.id) { mutableStateOf(false) }
    var pendingTargetPt by remember(note.id) { mutableStateOf<Offset?>(null) }
    val latestNote by rememberUpdatedState(note)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnMove by rememberUpdatedState(onMove)
    val latestScale by rememberUpdatedState(scale)

    LaunchedEffect(note.x, note.y, pendingTargetPt) {
        val target = pendingTargetPt ?: return@LaunchedEffect
        if (hypot((note.x - target.x).toDouble(), (note.y - target.y).toDouble()) <= 0.5) {
            pendingTargetPt = null
        } else {
            delay(1500L)
            pendingTargetPt = null
        }
    }

    val baseNoteX = (baseCenterXDp - 24.dp).coerceIn((-24).dp, widthDp - 24.dp)
    val baseNoteY = (baseCenterYDp - 24.dp).coerceIn((-24).dp, heightDp - 24.dp)
    val pendingShiftPx = pendingTargetPt?.let { target ->
        Offset((target.x - note.x) * scale, (target.y - note.y) * scale)
    } ?: Offset.Zero
    val visualShiftPx = if (isDraggingNote) pendingShiftPx + dragDeltaPx else pendingShiftPx
    val stickyNoteCd = stringResource(R.string.viewer_sticky_note_preview_cd, note.contents.take(40))
    val openStickyNoteLabel = stringResource(R.string.viewer_open_sticky_note_action)
    Box(
        modifier = Modifier
            .zIndex(if (isDraggingNote) 24f else 18f)
            .offset(x = baseNoteX, y = baseNoteY)
            .size(48.dp)
            .then(
                if (canInteract) {
                    Modifier.pointerInput(note.id, canDrag) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (down.isConsumed) return@awaitEachGesture
                            val slop = viewConfiguration.touchSlop
                            var dragged = false
                            var canceledByScrollOrMultiTouch = false
                            var accum = Offset.Zero
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) {
                                    canceledByScrollOrMultiTouch = true
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) {
                                    canceledByScrollOrMultiTouch = true
                                    break
                                }
                                if (!change.pressed) {
                                    if (!canceledByScrollOrMultiTouch) {
                                        change.consume()
                                    }
                                    break
                                }
                                val delta = change.position - change.previousPosition
                                if (delta != Offset.Zero) {
                                    accum += delta
                                    if (!canDrag && accum.getDistance() >= slop) {
                                        canceledByScrollOrMultiTouch = true
                                        break
                                    }
                                    if (canDrag && !dragged && accum.getDistance() >= slop) {
                                        dragged = true
                                        isDraggingNote = true
                                    }
                                    if (dragged) {
                                        change.consume()
                                        dragDeltaPx = accum
                                    }
                                }
                            }
                            if (dragged && !canceledByScrollOrMultiTouch) {
                                val currentScale = latestScale.coerceAtLeast(0.01f)
                                val n = latestNote
                                val origin = pendingTargetPt ?: Offset(n.x, n.y)
                                val newX = (origin.x + accum.x / currentScale)
                                    .coerceIn(12f, (pageWidthPt - 12f).coerceAtLeast(12f))
                                val newY = (origin.y + accum.y / currentScale)
                                    .coerceIn(12f, (pageHeightPt - 12f).coerceAtLeast(12f))
                                pendingTargetPt = Offset(newX, newY)
                                isDraggingNote = false
                                dragDeltaPx = Offset.Zero
                                latestOnMove(n.copy(x = newX, y = newY))
                            } else {
                                isDraggingNote = false
                                dragDeltaPx = Offset.Zero
                                if (!canceledByScrollOrMultiTouch) {
                                    latestOnTap(latestNote)
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                },
            )
            .semantics {
                contentDescription = stickyNoteCd
                role = Role.Button
                onClick(label = openStickyNoteLabel) {
                    latestOnTap(latestNote)
                    true
                }
            }
            .testTag("sticky_note_pin_${note.id}"),
        contentAlignment = Alignment.Center,
    ) {
        val noteSurfaceColor = Color(note.color or (0xFF shl 24)).copy(alpha = 0.88f)
        val notePinInk = contrastInkFor(noteSurfaceColor.compositeOver(pageContainerColor))
        Surface(
            shape = CircleShape,
            color = noteSurfaceColor,
            shadowElevation = if (isDraggingNote) 8.dp else 3.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, notePinInk.copy(alpha = 0.22f)),
            modifier = Modifier
                .graphicsLayer {
                    translationX = visualShiftPx.x
                    translationY = visualShiftPx.y
                }
                .size(if (isDraggingNote) 30.dp else 26.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MaterialSymbols.StickyNote2,
                    contentDescription = null,
                    tint = notePinInk,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

internal fun shouldStartInkStroke(
    pointerType: androidx.compose.ui.input.pointer.PointerType,
    stylusOnlyMode: Boolean,
): Boolean {
    if (!stylusOnlyMode) return true
    return pointerType == androidx.compose.ui.input.pointer.PointerType.Stylus
}

internal fun shouldCancelInkStrokeOnMultiTouch(
    initialPointerType: androidx.compose.ui.input.pointer.PointerType,
    pressedCount: Int,
): Boolean {
    if (pressedCount <= 1) return false
    // When a stroke begins with a stylus or stylus tail eraser, ignore secondary palm/finger pointers.
    if (initialPointerType == androidx.compose.ui.input.pointer.PointerType.Stylus ||
        initialPointerType == androidx.compose.ui.input.pointer.PointerType.Eraser
    ) {
        return false
    }
    return true
}

internal fun findHitInkAnnotationIds(
    annotations: List<PdfInkAnnotation>,
    fromPt: Offset,
    toPt: Offset,
    radiusPt: Float,
): Set<String> {
    if (annotations.isEmpty()) return emptySet()
    val safeRadius = radiusPt.coerceAtLeast(1f)
    val hit = mutableSetOf<String>()
    for (annotation in annotations) {
        var matched = false
        for (path in annotation.paths) {
            val pts = path.points
            if (pts.isEmpty()) continue
            val threshold = safeRadius + (path.strokeWidth * 0.5f).coerceAtLeast(1f)
            val thresholdSq = threshold * threshold
            if (pts.size == 1) {
                val p = Offset(pts[0].x, pts[0].y)
                if (pointToSegmentDistanceSq(p, fromPt, toPt) <= thresholdSq) {
                    matched = true
                    break
                }
            } else {
                for (i in 0 until pts.size - 1) {
                    val a = Offset(pts[i].x, pts[i].y)
                    val b = Offset(pts[i + 1].x, pts[i + 1].y)
                    if (segmentToSegmentDistanceSq(fromPt, toPt, a, b) <= thresholdSq) {
                        matched = true
                        break
                    }
                }
                if (matched) break
            }
        }
        if (matched) {
            hit.add(annotation.id)
        }
    }
    return hit
}

private fun pointToSegmentDistanceSq(p: Offset, a: Offset, b: Offset): Float {
    val abX = b.x - a.x
    val abY = b.y - a.y
    val lenSq = abX * abX + abY * abY
    if (lenSq <= 1e-6f) {
        val dx = p.x - a.x
        val dy = p.y - a.y
        return dx * dx + dy * dy
    }
    val t = (((p.x - a.x) * abX + (p.y - a.y) * abY) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * abX
    val projY = a.y + t * abY
    val dx = p.x - projX
    val dy = p.y - projY
    return dx * dx + dy * dy
}

private fun segmentsIntersect(a: Offset, b: Offset, c: Offset, d: Offset): Boolean {
    fun cross(o: Offset, u: Offset, v: Offset): Float =
        (u.x - o.x) * (v.y - o.y) - (u.y - o.y) * (v.x - o.x)

    val d1 = cross(c, d, a)
    val d2 = cross(c, d, b)
    val d3 = cross(a, b, c)
    val d4 = cross(a, b, d)
    return ((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
        ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
}

private fun segmentToSegmentDistanceSq(a: Offset, b: Offset, c: Offset, d: Offset): Float {
    if (segmentsIntersect(a, b, c, d)) return 0f
    return minOf(
        pointToSegmentDistanceSq(a, c, d),
        pointToSegmentDistanceSq(b, c, d),
        pointToSegmentDistanceSq(c, a, b),
        pointToSegmentDistanceSq(d, a, b),
    )
}
