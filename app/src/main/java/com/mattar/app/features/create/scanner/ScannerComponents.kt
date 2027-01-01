package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.DelayedIndicator
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Live camera viewfinder overlay for document scanning:
 * - Renders 1 page quad (single sheet / single book page) or 2 separate quads (open 2-page spread)
 * - Soft animated theme-accent gradient wash and glowing border while scanning
 * - Success confirmation wash + centered themed circular checkmark on each captured page
 */
@Composable
fun LiveDocumentOverlayCanvas(
    quad: DocumentQuad,
    detected: Boolean,
    phase: AutoScanPhase,
    showGrid: Boolean,
    modifier: Modifier = Modifier,
    secondaryQuad: DocumentQuad? = null,
    showCheckmark: Boolean = false,
    showIdCardGuide: Boolean = false,
    spineX: Float? = null,
    focusPoint: Offset? = null,
    scanPrimaryColor: Color = MaterialTheme.colorScheme.primary,
    scanSecondaryColor: Color = MaterialTheme.colorScheme.secondary,
    confirmedColor: Color = LocalMattarExtendedColors.current.success,
    confirmationBadgeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    confirmationBadgeContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val reducedMotion = LocalReducedMotion.current
    val springSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val tlXState = animateFloatAsState(quad.topLeft.x, springSpec, label = "tlX")
    val tlYState = animateFloatAsState(quad.topLeft.y, springSpec, label = "tlY")
    val trXState = animateFloatAsState(quad.topRight.x, springSpec, label = "trX")
    val trYState = animateFloatAsState(quad.topRight.y, springSpec, label = "trY")
    val brXState = animateFloatAsState(quad.bottomRight.x, springSpec, label = "brX")
    val brYState = animateFloatAsState(quad.bottomRight.y, springSpec, label = "brY")
    val blXState = animateFloatAsState(quad.bottomLeft.x, springSpec, label = "blX")
    val blYState = animateFloatAsState(quad.bottomLeft.y, springSpec, label = "blY")

    val hasSecondary = secondaryQuad != null
    val sQuad = secondaryQuad ?: quad
    val stlXState = animateFloatAsState(sQuad.topLeft.x, springSpec, label = "stlX")
    val stlYState = animateFloatAsState(sQuad.topLeft.y, springSpec, label = "stlY")
    val strXState = animateFloatAsState(sQuad.topRight.x, springSpec, label = "strX")
    val strYState = animateFloatAsState(sQuad.topRight.y, springSpec, label = "strY")
    val sbrXState = animateFloatAsState(sQuad.bottomRight.x, springSpec, label = "sbrX")
    val sbrYState = animateFloatAsState(sQuad.bottomRight.y, springSpec, label = "sbrY")
    val sblXState = animateFloatAsState(sQuad.bottomLeft.x, springSpec, label = "sblX")
    val sblYState = animateFloatAsState(sQuad.bottomLeft.y, springSpec, label = "sblY")

    val confirmed = showCheckmark || phase == AutoScanPhase.ALREADY_SCANNED
    val sweepActive = !reducedMotion && detected && !confirmed
    val sweepPhaseState: State<Float>? = if (sweepActive) {
        val infiniteTransition = rememberInfiniteTransition(label = "scanSweep")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = com.mattar.app.designsystem.theme.MattarMotion.scannerWashSweepSpec,
            label = "sweepPhase",
        )
    } else {
        null
    }

    val checkScaleState = animateFloatAsState(
        targetValue = if (confirmed && detected) 1f else 0f,
        animationSpec = springSpec,
        label = "checkScale",
    )

    Spacer(
        modifier = modifier.drawWithCache {
            val primaryPath = Path()
            val secondaryPath = Path()
            val checkPath = Path()
            val spineDash = PathEffect.dashPathEffect(
                intervals = floatArrayOf(6.dp.toPx(), 5.dp.toPx()),
                phase = 0f,
            )
            val fillColors = listOf(
                confirmedColor.copy(alpha = 0.26f),
                scanSecondaryColor.copy(alpha = 0.22f),
                scanPrimaryColor.copy(alpha = 0.24f),
            )
            val borderColors = listOf(
                confirmedColor.copy(alpha = 0.96f),
                scanSecondaryColor.copy(alpha = 0.92f),
                scanPrimaryColor.copy(alpha = 0.96f),
            )
            val primaryFillBrush = MatrixLinearGradientBrush(fillColors)
            val primaryBorderBrush = MatrixLinearGradientBrush(borderColors)
            val secondaryFillBrush = MatrixLinearGradientBrush(fillColors)
            val secondaryBorderBrush = MatrixLinearGradientBrush(borderColors)
            val quadBorderStroke = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round)
            val gridStrokeWidth = 1.dp.toPx()
            val gridColor = Color.White.copy(alpha = 0.16f)
            val focusRingRadius = 26.dp.toPx()
            val focusRingStroke = Stroke(width = 2.dp.toPx())
            val focusDotRadius = 4.dp.toPx()
            val scrimColor = Color.Black.copy(alpha = 0.16f)
            val idGuideScrimColor = Color.Black.copy(alpha = 0.34f)
            val idGuideCornerRadius = 14.dp.toPx()
            val idGuideStroke = Stroke(width = 2.dp.toPx())
            val idGuideBracketStrokeWidth = 3.5.dp.toPx()
            val idGuideBracketLen = 22.dp.toPx()
            val idGuidePath = Path()

            onDrawBehind {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@onDrawBehind

                if (showGrid) {
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), gridStrokeWidth)
                    drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), gridStrokeWidth)
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), gridStrokeWidth)
                    drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), gridStrokeWidth)
                }

                if (showIdCardGuide) {
                    val maxGuideW = w * 0.84f
                    val maxGuideH = h * 0.56f
                    val guideW = min(maxGuideW, maxGuideH * ID_CARD_ASPECT_RATIO)
                    val guideH = guideW / ID_CARD_ASPECT_RATIO
                    val left = (w - guideW) * 0.5f
                    val top = (h - guideH) * 0.5f
                    val right = left + guideW
                    val bottom = top + guideH
                    idGuidePath.rewind()
                    idGuidePath.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            left = left,
                            top = top,
                            right = right,
                            bottom = bottom,
                            cornerRadius = CornerRadius(idGuideCornerRadius, idGuideCornerRadius),
                        ),
                    )
                    clipPath(idGuidePath, clipOp = ClipOp.Difference) {
                        drawRect(color = idGuideScrimColor)
                    }
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.55f),
                        topLeft = Offset(left, top),
                        size = Size(guideW, guideH),
                        cornerRadius = CornerRadius(idGuideCornerRadius, idGuideCornerRadius),
                        style = idGuideStroke,
                    )
                    val bracketColor = scanPrimaryColor.copy(alpha = 0.95f)
                    // Top-left bracket
                    drawLine(bracketColor, Offset(left, top + idGuideBracketLen), Offset(left, top), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    drawLine(bracketColor, Offset(left, top), Offset(left + idGuideBracketLen, top), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    // Top-right bracket
                    drawLine(bracketColor, Offset(right - idGuideBracketLen, top), Offset(right, top), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    drawLine(bracketColor, Offset(right, top), Offset(right, top + idGuideBracketLen), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    // Bottom-left bracket
                    drawLine(bracketColor, Offset(left, bottom - idGuideBracketLen), Offset(left, bottom), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    drawLine(bracketColor, Offset(left, bottom), Offset(left + idGuideBracketLen, bottom), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    // Bottom-right bracket
                    drawLine(bracketColor, Offset(right - idGuideBracketLen, bottom), Offset(right, bottom), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                    drawLine(bracketColor, Offset(right, bottom), Offset(right, bottom - idGuideBracketLen), idGuideBracketStrokeWidth, cap = StrokeCap.Round)
                }

                if (focusPoint != null) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.90f),
                        radius = focusRingRadius,
                        center = focusPoint,
                        style = focusRingStroke,
                    )
                    drawCircle(
                        color = confirmedColor.copy(alpha = 0.85f),
                        radius = focusDotRadius,
                        center = focusPoint,
                    )
                }

                if (!detected) return@onDrawBehind

                val tlX = tlXState.value
                val tlY = tlYState.value
                val trX = trXState.value
                val trY = trYState.value
                val brX = brXState.value
                val brY = brYState.value
                val blX = blXState.value
                val blY = blYState.value
                val sweepPhase = sweepPhaseState?.value ?: 0.5f
                val checkScale = checkScaleState.value

                val primaryNormPts = listOf(
                    NormalizedPoint(tlX, tlY),
                    NormalizedPoint(trX, trY),
                    NormalizedPoint(brX, brY),
                    NormalizedPoint(blX, blY),
                )
                val primaryPts = primaryNormPts.map { Offset(it.x * w, it.y * h) }
                val primaryVisiblePts = clipPolygonToUnitSquare(primaryNormPts).map { Offset(it.x * w, it.y * h) }
                primaryPath.rewind()
                primaryPath.moveTo(primaryPts[0].x, primaryPts[0].y)
                primaryPath.lineTo(primaryPts[1].x, primaryPts[1].y)
                primaryPath.lineTo(primaryPts[2].x, primaryPts[2].y)
                primaryPath.lineTo(primaryPts[3].x, primaryPts[3].y)
                primaryPath.close()

                // Subtle vertical spine guide for an open 2-page book spread.
                if (spineX != null) {
                    val sx = spineX.coerceIn(0f, 1f)
                    val topSpan = trX - tlX
                    val botSpan = brX - blX
                    val tTop = if (abs(topSpan) < 1e-4f) 0.5f else ((sx - tlX) / topSpan).coerceIn(0f, 1f)
                    val tBot = if (abs(botSpan) < 1e-4f) 0.5f else ((sx - blX) / botSpan).coerceIn(0f, 1f)
                    val spineTop = Offset(sx * w, (tlY + (trY - tlY) * tTop) * h)
                    val spineBottom = Offset(sx * w, (blY + (brY - blY) * tBot) * h)
                    drawLine(
                        color = Color.White.copy(alpha = 0.45f),
                        start = spineTop,
                        end = spineBottom,
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = spineDash,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = scanPrimaryColor.copy(alpha = 0.62f),
                        start = spineTop,
                        end = spineBottom,
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = spineDash,
                        cap = StrokeCap.Round,
                    )
                }

                val secondaryNormPts = if (hasSecondary) {
                    listOf(
                        NormalizedPoint(stlXState.value, stlYState.value),
                        NormalizedPoint(strXState.value, strYState.value),
                        NormalizedPoint(sbrXState.value, sbrYState.value),
                        NormalizedPoint(sblXState.value, sblYState.value),
                    )
                } else {
                    null
                }
                val secondaryPts = secondaryNormPts?.map { Offset(it.x * w, it.y * h) }
                val secondaryVisiblePts = secondaryNormPts?.let { pts ->
                    clipPolygonToUnitSquare(pts).map { Offset(it.x * w, it.y * h) }
                }
                if (secondaryPts != null) {
                    secondaryPath.rewind()
                    secondaryPath.moveTo(secondaryPts[0].x, secondaryPts[0].y)
                    secondaryPath.lineTo(secondaryPts[1].x, secondaryPts[1].y)
                    secondaryPath.lineTo(secondaryPts[2].x, secondaryPts[2].y)
                    secondaryPath.lineTo(secondaryPts[3].x, secondaryPts[3].y)
                    secondaryPath.close()
                }

                clipRect(0f, 0f, w, h) {
                    // Subtle dim scrim outside detected page(s)
                    clipPath(primaryPath, clipOp = ClipOp.Difference) {
                        if (hasSecondary) {
                            clipPath(secondaryPath, clipOp = ClipOp.Difference) {
                                drawRect(color = scrimColor)
                            }
                        } else {
                            drawRect(color = scrimColor)
                        }
                    }

                    drawDetectedPageQuad(
                        path = primaryPath,
                        checkPath = checkPath,
                        pts = primaryVisiblePts.ifEmpty { primaryPts },
                        confirmed = confirmed,
                        sweepPhase = sweepPhase,
                        checkScale = checkScale,
                        fillBrush = primaryFillBrush,
                        borderBrush = primaryBorderBrush,
                        borderStroke = quadBorderStroke,
                        confirmedColor = confirmedColor,
                        confirmationBadgeContainerColor = confirmationBadgeContainerColor,
                        confirmationBadgeContentColor = confirmationBadgeContentColor,
                    )
                    if (secondaryPts != null) {
                        drawDetectedPageQuad(
                            path = secondaryPath,
                            checkPath = checkPath,
                            pts = secondaryVisiblePts?.ifEmpty { secondaryPts } ?: secondaryPts,
                            confirmed = confirmed,
                            sweepPhase = 1f - sweepPhase,
                            checkScale = checkScale,
                            fillBrush = secondaryFillBrush,
                            borderBrush = secondaryBorderBrush,
                            borderStroke = quadBorderStroke,
                            confirmedColor = confirmedColor,
                            confirmationBadgeContainerColor = confirmationBadgeContainerColor,
                            confirmationBadgeContentColor = confirmationBadgeContentColor,
                        )
                    }
                }
            }
        },
    )
}

private class MatrixLinearGradientBrush(
    colors: List<Color>,
) : ShaderBrush() {
    private val shader = android.graphics.LinearGradient(
        0f,
        0f,
        1f,
        0f,
        IntArray(colors.size) { colors[it].toArgb() },
        null,
        android.graphics.Shader.TileMode.CLAMP,
    )
    private val matrix = Matrix()
    private val matrixValues = FloatArray(9)

    fun updateBounds(start: Offset, end: Offset) {
        var dx = end.x - start.x
        var dy = end.y - start.y
        if (dx * dx + dy * dy < 1e-6f) {
            dx = 1f
            dy = 0f
        }
        matrixValues[0] = dx
        matrixValues[1] = -dy
        matrixValues[2] = start.x
        matrixValues[3] = dy
        matrixValues[4] = dx
        matrixValues[5] = start.y
        matrixValues[6] = 0f
        matrixValues[7] = 0f
        matrixValues[8] = 1f
        matrix.setValues(matrixValues)
        shader.setLocalMatrix(matrix)
    }

    override fun createShader(size: Size): android.graphics.Shader = shader
}

private fun DrawScope.drawDetectedPageQuad(
    path: Path,
    checkPath: Path,
    pts: List<Offset>,
    confirmed: Boolean,
    sweepPhase: Float,
    checkScale: Float,
    fillBrush: MatrixLinearGradientBrush,
    borderBrush: MatrixLinearGradientBrush,
    borderStroke: Stroke,
    confirmedColor: Color,
    confirmationBadgeContainerColor: Color,
    confirmationBadgeContentColor: Color,
) {
    val minX = pts.minOf { it.x }
    val maxX = pts.maxOf { it.x }
    val minY = pts.minOf { it.y }
    val maxY = pts.maxOf { it.y }
    val spanX = (maxX - minX).coerceAtLeast(1f)

    if (confirmed) {
        // Soft translucent confirmation wash + crisp outline
        drawPath(path = path, color = confirmedColor.copy(alpha = 0.20f))
        drawPath(
            path = path,
            color = confirmedColor.copy(alpha = 0.94f),
            style = borderStroke,
        )
    } else {
        // Animated theme-accent wash sweeping smoothly across the page
        val shift = (sweepPhase - 0.5f) * 0.65f
        val start = Offset(minX + spanX * (0.15f + shift), minY)
        val end = Offset(maxX - spanX * (0.15f - shift), maxY)
        fillBrush.updateBounds(start, end)
        borderBrush.updateBounds(start, end)
        drawPath(path = path, brush = fillBrush)
        drawPath(
            path = path,
            brush = borderBrush,
            style = borderStroke,
        )
    }

    // Centered circular themed checkmark badge on captured / already-scanned page
    if (checkScale > 0.02f && pts.isNotEmpty()) {
        val radius = 19.dp.toPx() * checkScale
        val rawCx = pts.sumOf { it.x.toDouble() }.toFloat() / pts.size
        val rawCy = pts.sumOf { it.y.toDouble() }.toFloat() / pts.size
        val cx = rawCx.coerceIn(radius, (size.width - radius).coerceAtLeast(radius))
        val cy = rawCy.coerceIn(radius, (size.height - radius).coerceAtLeast(radius))
        drawCircle(
            color = confirmationBadgeContainerColor.copy(alpha = 0.96f),
            radius = radius,
            center = Offset(cx, cy),
        )
        checkPath.rewind()
        checkPath.moveTo(cx - radius * 0.36f, cy + radius * 0.02f)
        checkPath.lineTo(cx - radius * 0.08f, cy + radius * 0.30f)
        checkPath.lineTo(cx + radius * 0.38f, cy - radius * 0.24f)
        drawPath(
            path = checkPath,
            color = confirmationBadgeContentColor,
            style = Stroke(
                width = 2.8.dp.toPx() * checkScale,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/**
 * Computes fitted card dimensions for [CapturedPageFlyOverlay] from both container width and
 * container height so single-page and two-page spread cards never clip in landscape or portrait.
 */
internal fun computeCapturedFlyCardSize(
    containerWidth: Dp,
    containerHeight: Dp,
    isSpread: Boolean,
    contentAspect: Float = 0.72f,
): DpSize {
    if (containerWidth <= 0.dp || containerHeight <= 0.dp) return DpSize.Zero
    val cardAspect = contentAspect.coerceIn(0.42f, 1.9f)
    val maxWidth = containerWidth * if (isSpread) 0.76f else 0.78f
    val maxHeight = containerHeight * if (isSpread) 0.74f else 0.78f
    val fittedWidth = minOf(maxWidth, maxHeight * cardAspect)
    val fittedHeight = fittedWidth / cardAspect
    return DpSize(width = fittedWidth, height = fittedHeight)
}

/**
 * Crisp white paper card preview (or two slightly offset stacked cards for a 2-page spread)
 * that pops over the viewfinder on capture and glides smoothly toward the active thumbnail strip.
 */
@Composable
fun CapturedPageFlyOverlay(
    bitmaps: List<Bitmap>,
    animationKey: Int,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    flyToEnd: Boolean = false,
) {
    if (bitmaps.isEmpty() || animationKey == 0) return

    val reducedMotion = LocalReducedMotion.current
    val latestOnFinished by rememberUpdatedState(onFinished)
    if (reducedMotion) {
        LaunchedEffect(animationKey) {
            latestOnFinished()
        }
        return
    }

    val density = LocalDensity.current
    val scale = remember(animationKey) { Animatable(0.84f) }
    val alpha = remember(animationKey) { Animatable(0f) }
    val travelOffset = remember(animationKey) { Animatable(0f) }

    val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val defaultSpatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .semantics { hideFromAccessibility() },
        contentAlignment = Alignment.Center,
    ) {
        val isSpread = bitmaps.size >= 2
        val primaryBitmap = bitmaps.first()
        val cardAspect = if (primaryBitmap.width > 0 && primaryBitmap.height > 0) {
            primaryBitmap.width.toFloat() / primaryBitmap.height.toFloat()
        } else {
            0.72f
        }
        val cardSize = remember(maxWidth, maxHeight, isSpread, cardAspect) {
            computeCapturedFlyCardSize(
                containerWidth = maxWidth,
                containerHeight = maxHeight,
                isSpread = isSpread,
                contentAspect = cardAspect,
            )
        }
        val activeAxisPx = with(density) {
            if (flyToEnd) maxWidth.toPx() else maxHeight.toPx()
        }
        val travelPx = remember(activeAxisPx, density) {
            val stripInsetPx = with(density) { 76.dp.toPx() }
            val minTravelPx = with(density) { 72.dp.toPx() }
            val maxTravelPx = (activeAxisPx * 0.5f).coerceAtLeast(minTravelPx)
            (activeAxisPx * 0.5f - stripInsetPx).coerceIn(minTravelPx, maxTravelPx)
        }
        val latestTravelPx by rememberUpdatedState(travelPx)

        LaunchedEffect(animationKey) {
            // Phase 1: Pop in cleanly at center of viewfinder
            val popAlpha = launch { alpha.animateTo(1f, fastEffects) }
            val popScale = launch { scale.animateTo(1f, fastSpatial) }
            popAlpha.join()
            popScale.join()

            // Phase 2: Brief crisp hold so user sees scanned page card(s)
            delay(230L)

            // Phase 3: Glide & shrink toward the active thumbnail strip edge
            val moveJob = launch { travelOffset.animateTo(latestTravelPx, defaultSpatial) }
            val shrinkJob = launch { scale.animateTo(0.22f, defaultSpatial) }
            val fadeJob = launch {
                delay(180L)
                alpha.animateTo(0f, fastEffects)
            }
            moveJob.join()
            shrinkJob.join()
            fadeJob.join()
            latestOnFinished()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    if (flyToEnd) {
                        translationX = travelOffset.value
                    } else {
                        translationY = travelOffset.value
                    }
                    this.alpha = alpha.value
                },
            contentAlignment = Alignment.Center,
        ) {
            if (isSpread) {
                // Two slightly offset stacked white paper cards for a 2-page spread capture
                Surface(
                    modifier = Modifier
                        .size(cardSize)
                        .offset(x = (-8).dp, y = (-10).dp)
                        .testTag("captured_fly_card_primary")
                        .shadow(16.dp, MaterialTheme.shapes.extraSmall),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = Color.White,
                ) {
                    Image(
                        bitmap = bitmaps[0].asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
                Surface(
                    modifier = Modifier
                        .size(cardSize)
                        .offset(x = 6.dp, y = 8.dp)
                        .testTag("captured_fly_card_secondary")
                        .shadow(20.dp, MaterialTheme.shapes.extraSmall),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = Color.White,
                ) {
                    Image(
                        bitmap = bitmaps[1].asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            } else {
                Surface(
                    modifier = Modifier
                        .size(cardSize)
                        .testTag("captured_fly_card_primary")
                        .shadow(20.dp, MaterialTheme.shapes.extraSmall),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = Color.White,
                ) {
                    Image(
                        bitmap = bitmaps[0].asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }
    }
}

/**
 * Auto/Manual capture toggle button with an animated ring
 * around a center square when Auto-Capture is active.
 */
@Composable
fun AutoScanModeButton(
    autoEnabled: Boolean,
    isLockingOn: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeRingColor: Color = MaterialTheme.colorScheme.primary,
    inactiveRingColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f),
) {
    val reducedMotion = LocalReducedMotion.current
    val phaseState: State<Float>? = if (autoEnabled && !reducedMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "autoRing")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = com.mattar.app.designsystem.theme.MattarMotion.scannerAutoRingSpec,
            label = "ringPhase",
        )
    } else {
        null
    }

    val autoScanStateDesc = stringResource(
        when {
            autoEnabled && isLockingOn -> R.string.scanner_auto_scan_state_locking_on
            autoEnabled -> R.string.scanner_auto_scan_state_on
            else -> R.string.scanner_auto_scan_state_manual
        },
    )

    val autoScanModeCd = stringResource(R.string.scanner_auto_scan_mode_cd)
    val autoScanClickLabel = stringResource(
        if (autoEnabled) R.string.scanner_auto_scan_action_manual else R.string.scanner_auto_scan_action_enable,
    )
    Box(
        modifier = modifier
            .size(52.dp)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                contentDescription = autoScanModeCd
                role = Role.Switch
                stateDescription = autoScanStateDesc
            }
            .springClick(
                role = Role.Switch,
                onClickLabel = autoScanClickLabel,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val ringCenter = Offset(cx, cy)
                    val baseR = size.minDimension * 0.38f
                    val amp = if (isLockingOn) 2.4.dp.toPx() else 1.4.dp.toPx()
                    val steps = 72
                    val lobes = 8f
                    val wavePath = Path().apply {
                        for (i in 0..steps) {
                            val theta = (i.toFloat() / steps) * (2.0 * PI).toFloat()
                            val r = baseR + amp * sin(lobes * theta)
                            val x = cx + r * cos(theta)
                            val y = cy + r * sin(theta)
                            if (i == 0) moveTo(x, y) else lineTo(x, y)
                        }
                        close()
                    }
                    val waveStroke = Stroke(
                        width = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )
                    val inactiveStroke = Stroke(width = 2.2.dp.toPx())
                    val sq = 11.dp.toPx()
                    val sqTopLeft = Offset(cx - sq * 0.5f, cy - sq * 0.5f)
                    val sqSize = Size(sq, sq)
                    val sqCornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())

                    onDrawBehind {
                        val ringColor = if (autoEnabled) activeRingColor else inactiveRingColor
                        if (autoEnabled) {
                            val phase = phaseState?.value ?: 0f
                            val rotationDeg = (-phase / lobes) * (180f / PI.toFloat())
                            rotate(degrees = rotationDeg, pivot = ringCenter) {
                                drawPath(
                                    path = wavePath,
                                    color = ringColor,
                                    style = waveStroke,
                                )
                            }
                        } else {
                            drawCircle(
                                color = ringColor,
                                radius = baseR,
                                center = ringCenter,
                                style = inactiveStroke,
                            )
                        }

                        // Center rounded square indicator
                        drawRoundRect(
                            color = ringColor,
                            topLeft = sqTopLeft,
                            size = sqSize,
                            cornerRadius = sqCornerRadius,
                        )
                    }
                },
        )
    }
}

/**
 * shutter button with an animated circular autoscan lock-on ring.
 */
@Composable
fun ShutterButton(
    isCapturing: Boolean,
    autoScanProgress: Float,
    autoScanActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    autoScanRingColor: Color = LocalMattarExtendedColors.current.success,
) {
    val reducedMotion = LocalReducedMotion.current
    val animatedProgress by animateFloatAsState(
        targetValue = autoScanProgress.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "shutterProgress",
    )
    val ringColor = if (autoScanProgress > 0.05f) autoScanRingColor else Color.White.copy(alpha = 0.90f)
    val primaryColor = MaterialTheme.colorScheme.primary
    val shutterStateDesc = when {
        !enabled -> stringResource(R.string.scanner_shutter_state_unavailable)
        isCapturing -> stringResource(R.string.scanner_shutter_state_capturing)
        autoScanActive && autoScanProgress > 0.05f ->
            stringResource(
                R.string.scanner_shutter_state_locking_on,
                (autoScanProgress.coerceIn(0f, 1f) * 100f).roundToInt(),
            )
        else -> stringResource(R.string.scanner_shutter_state_ready)
    }

    val capturePageCd = stringResource(R.string.scanner_capture_page_cd)
    Box(
        modifier = modifier
            .size(76.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                contentDescription = capturePageCd
                role = Role.Button
                stateDescription = shutterStateDesc
            }
            .springClick(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = capturePageCd,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeW = 2.6.dp.toPx()
            val inset = strokeW / 2f + 2.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            drawCircle(
                color = Color.White.copy(alpha = if (autoScanActive) 0.45f else 0.88f),
                radius = size.minDimension / 2f - inset,
                style = Stroke(width = strokeW),
            )
            if (autoScanActive && animatedProgress > 0.01f) {
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = animatedProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            if (isCapturing) {
                DelayedIndicator {
                    MiniLoader(
                        size = 24.dp,
                        primaryColor = primaryColor,
                        containerColor = primaryColor.copy(alpha = 0.22f),
                    )
                }
            }
        }
    }
}

/**
 * Normalizes an arbitrary integer angle to an orthogonal clockwise rotation in {0, 90, 180, 270}.
 */
fun normalizeRotationDegrees(rotationDeg: Int): Int {
    val mod = ((rotationDeg % 360) + 360) % 360
    return ((mod + 45) / 90 % 4) * 90
}

/**
 * Maps a normalized [0, 1] point from unrotated raw image space into rotated display space.
 */
fun mapPointRawToRotated(point: NormalizedPoint, rotationDeg: Int): NormalizedPoint {
    return when (normalizeRotationDegrees(rotationDeg)) {
        90 -> NormalizedPoint(1f - point.y, point.x)
        180 -> NormalizedPoint(1f - point.x, 1f - point.y)
        270 -> NormalizedPoint(point.y, 1f - point.x)
        else -> point
    }.coercedBounded()
}

/**
 * Maps a normalized point (including bounded off-frame corners) from rotated display space
 * back into unrotated raw image space.
 */
fun mapPointRotatedToRaw(point: NormalizedPoint, rotationDeg: Int): NormalizedPoint {
    return when (normalizeRotationDegrees(rotationDeg)) {
        90 -> NormalizedPoint(point.y, 1f - point.x)
        180 -> NormalizedPoint(1f - point.x, 1f - point.y)
        270 -> NormalizedPoint(1f - point.y, point.x)
        else -> point
    }.coercedBounded()
}

/**
 * Maps a [DocumentQuad] from unrotated raw image space into rotated display space,
 * preserving corner indices so raw warp-then-rotate corner identity is never shifted.
 */
fun mapQuadRawToRotated(quad: DocumentQuad, rotationDeg: Int): DocumentQuad {
    val normRot = normalizeRotationDegrees(rotationDeg)
    if (normRot == 0) return quad
    return DocumentQuad(
        topLeft = mapPointRawToRotated(quad.topLeft, normRot),
        topRight = mapPointRawToRotated(quad.topRight, normRot),
        bottomRight = mapPointRawToRotated(quad.bottomRight, normRot),
        bottomLeft = mapPointRawToRotated(quad.bottomLeft, normRot),
    )
}

/**
 * Maps a [DocumentQuad] from rotated display space back into unrotated raw image space,
 * preserving corner indices.
 */
fun mapQuadRotatedToRaw(quad: DocumentQuad, rotationDeg: Int): DocumentQuad {
    val normRot = normalizeRotationDegrees(rotationDeg)
    if (normRot == 0) return quad
    return DocumentQuad(
        topLeft = mapPointRotatedToRaw(quad.topLeft, normRot),
        topRight = mapPointRotatedToRaw(quad.topRight, normRot),
        bottomRight = mapPointRotatedToRaw(quad.bottomRight, normRot),
        bottomLeft = mapPointRotatedToRaw(quad.bottomLeft, normRot),
    )
}

private fun shiftQuadCorners(quad: DocumentQuad, offset: Int): DocumentQuad {
    val pts = quad.points()
    val shift = ((offset % 4) + 4) % 4
    if (shift == 0) return quad
    return DocumentQuad(
        topLeft = pts[shift],
        topRight = pts[(shift + 1) % 4],
        bottomRight = pts[(shift + 2) % 4],
        bottomLeft = pts[(shift + 3) % 4],
    )
}

/**
 * Maps a visual corner or edge index (`0..3`, clockwise from visual top-left/top-edge)
 * to the corresponding raw index in a [mapQuadRawToRotated] quad under [rotationDeg].
 */
internal fun visualToRawQuadIndex(visualIndex: Int, rotationDeg: Int): Int {
    val steps = normalizeRotationDegrees(rotationDeg) / 90
    return (((visualIndex - steps) % 4) + 4) % 4
}

/**
 * Maps a raw corner or edge index (`0..3`) in a [mapQuadRawToRotated] quad under [rotationDeg]
 * back to its visual index (`0..3`, clockwise from visual top-left/top-edge).
 */
internal fun rawToVisualQuadIndex(rawIndex: Int, rotationDeg: Int): Int {
    val steps = normalizeRotationDegrees(rotationDeg) / 90
    return (((rawIndex + steps) % 4) + 4) % 4
}

/**
 * Splits a raw-space [DocumentQuad] along the vertical spine [spineX] in rotated display space,
 * returning left and right halves in raw image coordinates with preserved raw corner indices.
 */
fun splitQuadAlongDisplaySpine(
    rawQuad: DocumentQuad,
    rotationDeg: Int,
    spineX: Float = 0.5f,
): Pair<DocumentQuad, DocumentQuad> {
    val normRot = normalizeRotationDegrees(rotationDeg)
    if (normRot == 0) return DocumentQuad.splitAlongSpine(rawQuad, spineX)
    val steps = normRot / 90
    val rotatedQuad = mapQuadRawToRotated(rawQuad, normRot)
    val visualQuad = shiftQuadCorners(rotatedQuad, -steps)
    val (visualLeft, visualRight) = DocumentQuad.splitAlongSpine(visualQuad, spineX)
    val leftRaw = mapQuadRotatedToRaw(shiftQuadCorners(visualLeft, steps), normRot)
    val rightRaw = mapQuadRotatedToRaw(shiftQuadCorners(visualRight, steps), normRot)
    return leftRaw to rightRaw
}

/**
 * Rotates a bitmap orthogonally clockwise by 0, 90, 180, or 270 degrees.
 */
fun rotateBitmapOrthogonal(bitmap: Bitmap, rotationDeg: Int): Bitmap {
    val normRot = normalizeRotationDegrees(rotationDeg)
    if (normRot == 0 || bitmap.isRecycled) return bitmap
    val matrix = Matrix().apply { postRotate(normRot.toFloat()) }
    return runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrDefault(bitmap)
}

/**
 * Asynchronously rotates [bitmap] off the main thread for non-zero orthogonal rotations,
 * returning the active `(bitmap, activeRotationDeg)` pair so overlays stay synchronized with
 * the bitmap currently on screen. Deterministically recycles any owned rotated copies on
 * replacement, cancellation, or disposal.
 */
@Composable
fun rememberRotatedBitmap(
    bitmap: Bitmap,
    rotationDeg: Int,
): Pair<Bitmap, Int> {
    val normalizedRotation = normalizeRotationDegrees(rotationDeg)
    var rendered by remember(bitmap) { mutableStateOf(bitmap to 0) }
    val ownedRotated = rendered.first.takeIf { it !== bitmap }

    DisposableEffect(ownedRotated) {
        onDispose {
            if (ownedRotated != null && !ownedRotated.isRecycled) {
                ownedRotated.recycle()
            }
        }
    }

    LaunchedEffect(bitmap, normalizedRotation) {
        if (normalizedRotation == 0 || bitmap.isRecycled) {
            rendered = bitmap to 0
            return@LaunchedEffect
        }
        if (rendered.second == normalizedRotation && !rendered.first.isRecycled) {
            return@LaunchedEffect
        }
        var allocated: Bitmap? = null
        try {
            val result = withContext(Dispatchers.Default) {
                val bmp = rotateBitmapOrthogonal(bitmap, normalizedRotation)
                if (bmp !== bitmap) {
                    allocated = bmp
                }
                bmp
            }
            ensureActive()
            allocated = null
            val effectiveRot = if (result === bitmap) 0 else normalizedRotation
            rendered = result to effectiveRot
        } catch (ce: CancellationException) {
            val leaked = allocated
            if (leaked != null && !leaked.isRecycled) {
                leaked.recycle()
            }
            throw ce
        }
    }

    return if (normalizedRotation == 0 || rendered.first.isRecycled) {
        bitmap to 0
    } else {
        rendered
    }
}

/**
 * Selectable corner or edge handle for perspective crop adjustments via touch, toolbar nudge,
 * or hardware keyboard arrow keys.
 */
enum class CropHandle(
    val label: String,
    val cornerIndex: Int? = null,
    val edgeIndex: Int? = null,
) {
    TOP_LEFT("Top-left", cornerIndex = 0),
    TOP_RIGHT("Top-right", cornerIndex = 1),
    BOTTOM_RIGHT("Bottom-right", cornerIndex = 2),
    BOTTOM_LEFT("Bottom-left", cornerIndex = 3),
    TOP_EDGE("Top", edgeIndex = 0),
    RIGHT_EDGE("Right", edgeIndex = 1),
    BOTTOM_EDGE("Bottom", edgeIndex = 2),
    LEFT_EDGE("Left", edgeIndex = 3),
    ;

    companion object {
        fun forCorner(index: Int): CropHandle? = entries.firstOrNull { it.cornerIndex == index }

        fun forEdge(index: Int): CropHandle? = entries.firstOrNull { it.edgeIndex == index }
    }
}

/**
 * Applies a normalized display-space delta `(dxNorm, dyNorm)` to [handle] on [rawQuad] under
 * [rotationDeg], validating convexity and minimum area (`> 0.04f`) before mapping back to raw
 * image coordinates. Returns `null` if the resulting quad would be non-convex or too small.
 */
fun nudgeDocumentQuad(
    rawQuad: DocumentQuad,
    rotationDeg: Int,
    handle: CropHandle,
    dxNorm: Float,
    dyNorm: Float,
): DocumentQuad? {
    val normRot = normalizeRotationDegrees(rotationDeg)
    val displayQuad = mapQuadRawToRotated(rawQuad, normRot)
    val pts = displayQuad.points()
    val nextDisplay = when {
        handle.cornerIndex != null -> {
            val idx = visualToRawQuadIndex(handle.cornerIndex, normRot)
            val cur = pts[idx]
            displayQuad.withCorner(idx, NormalizedPoint(cur.x + dxNorm, cur.y + dyNorm).coercedBounded())
        }
        handle.edgeIndex != null -> {
            val i1 = visualToRawQuadIndex(handle.edgeIndex, normRot)
            val i2 = (i1 + 1) % 4
            val p1 = pts[i1]
            val p2 = pts[i2]
            displayQuad
                .withCorner(i1, NormalizedPoint(p1.x + dxNorm, p1.y + dyNorm).coercedBounded())
                .withCorner(i2, NormalizedPoint(p2.x + dxNorm, p2.y + dyNorm).coercedBounded())
        }
        else -> return null
    }
    if (!nextDisplay.isConvex() || nextDisplay.area() <= 0.04f || nextDisplay.visibleIntersectionArea() <= 0.04f) {
        return null
    }
    return mapQuadRotatedToRaw(nextDisplay, normRot)
}

/**
 * Computes a reachable canvas anchor position for a crop handle whose normalized coordinate
 * may lie slightly outside `[0f, 1f]`. Keeps the handle inside both [imageRect] and the visible
 * canvas inset so users can always grab and drag off-frame corners back into view.
 */
fun visibleCropHandleOffset(
    point: NormalizedPoint,
    imageRect: Rect,
    canvasWidth: Float,
    canvasHeight: Float,
    insetPx: Float = 0f,
): Offset {
    val rawX = imageRect.left + point.x * imageRect.width
    val rawY = imageRect.top + point.y * imageRect.height
    val minX = max(imageRect.left, insetPx).coerceAtMost(max(0f, canvasWidth - insetPx))
    val maxX = min(imageRect.right, canvasWidth - insetPx).coerceAtLeast(minX)
    val minY = max(imageRect.top, insetPx).coerceAtMost(max(0f, canvasHeight - insetPx))
    val maxY = min(imageRect.bottom, canvasHeight - insetPx).coerceAtLeast(minY)
    return Offset(
        x = rawX.coerceIn(minX, maxX),
        y = rawY.coerceIn(minY, maxY),
    )
}

/**
 * Formats an accessible percentage coordinate readout for [handle] in rotated display space.
 */
fun formatCropHandleReadout(
    rawQuad: DocumentQuad,
    rotationDeg: Int,
    handle: CropHandle,
): String {
    val normRot = normalizeRotationDegrees(rotationDeg)
    val displayQuad = mapQuadRawToRotated(rawQuad, normRot)
    val pts = displayQuad.points()
    val pt = when {
        handle.cornerIndex != null -> pts[visualToRawQuadIndex(handle.cornerIndex, normRot)]
        handle.edgeIndex != null -> {
            val i1 = visualToRawQuadIndex(handle.edgeIndex, normRot)
            val a = pts[i1]
            val b = pts[(i1 + 1) % 4]
            NormalizedPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
        }
        else -> NormalizedPoint(0.5f, 0.5f)
    }
    val minPct = (QUAD_COORD_MIN * 100f).roundToInt()
    val maxPct = (QUAD_COORD_MAX * 100f).roundToInt()
    val xPct = (pt.x * 100f).roundToInt().coerceIn(minPct, maxPct)
    val yPct = (pt.y * 100f).roundToInt().coerceIn(minPct, maxPct)
    return "${handle.label}: $xPct% across, $yPct% down"
}

/**
 * Resolves which raw corner index (`0..3`) in rotated display space should display the 92dp
 * magnifier loupe, or `-1` when the loupe must remain hidden (e.g. at rest).
 */
internal fun resolveMagnifierLoupeCorner(
    activeCorner: Int,
    selectedHandle: CropHandle?,
    showMagnifierLoupe: Boolean,
    rotationDeg: Int = 0,
): Int = when {
    activeCorner in 0..3 -> activeCorner
    showMagnifierLoupe -> selectedHandle?.cornerIndex?.let { visualToRawQuadIndex(it, rotationDeg) } ?: -1
    else -> -1
}

/**
 * Interactive 4-corner perspective crop editor with edge handles, hardware arrow-key nudging,
 * and a precision magnifier loupe.
 */
@Composable
fun InteractiveQuadCropCanvas(
    bitmap: Bitmap,
    quad: DocumentQuad,
    onQuadChange: (DocumentQuad) -> Unit,
    modifier: Modifier = Modifier,
    rotationDeg: Int = 0,
    selectedHandle: CropHandle? = null,
    onSelectedHandleChange: ((CropHandle?) -> Unit)? = null,
    nudgeStep: Float = 0.05f,
    showMagnifierLoupe: Boolean = false,
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var activeCorner by remember { mutableIntStateOf(-1) }
    var activeEdge by remember { mutableIntStateOf(-1) }
    var keyboardNudgePulse by remember { mutableIntStateOf(0) }
    var isKeyboardNudging by remember { mutableStateOf(false) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val normalizedRotation = normalizeRotationDegrees(rotationDeg)
    val (displayBitmap, activeRotation) = rememberRotatedBitmap(bitmap, normalizedRotation)
    val imageBitmap = remember(displayBitmap) {
        if (!displayBitmap.isRecycled) displayBitmap.asImageBitmap() else null
    }
    val displayQuad = remember(quad, activeRotation) {
        mapQuadRawToRotated(quad, activeRotation)
    }
    val latestRawQuad by rememberUpdatedState(quad)
    val latestDisplayQuad by rememberUpdatedState(displayQuad)
    val latestOnQuadChange by rememberUpdatedState(onQuadChange)
    val latestSelectedHandle by rememberUpdatedState(selectedHandle)
    val latestOnSelectedHandleChange by rememberUpdatedState(onSelectedHandleChange)
    val latestNudgeStep by rememberUpdatedState(nudgeStep)
    val highlightedCorner = if (activeCorner in 0..3) {
        activeCorner
    } else {
        selectedHandle?.cornerIndex?.let { visualToRawQuadIndex(it, activeRotation) } ?: -1
    }
    val highlightedEdge = if (activeEdge in 0..3) {
        activeEdge
    } else {
        selectedHandle?.edgeIndex?.let { visualToRawQuadIndex(it, activeRotation) } ?: -1
    }
    val loupeCorner = resolveMagnifierLoupeCorner(
        activeCorner = activeCorner,
        selectedHandle = selectedHandle,
        showMagnifierLoupe = showMagnifierLoupe || isKeyboardNudging,
        rotationDeg = activeRotation,
    )

    LaunchedEffect(keyboardNudgePulse) {
        if (keyboardNudgePulse > 0) {
            delay(1_200L)
            isKeyboardNudging = false
        }
    }

    LaunchedEffect(normalizedRotation, activeRotation) {
        activeCorner = -1
        activeEdge = -1
        isKeyboardNudging = false
    }

    // Compute exact ContentScale.Fit display rectangle inside containerSize
    val imageRect = remember(containerSize, displayBitmap, imageBitmap) {
        if (
            imageBitmap == null ||
            displayBitmap.isRecycled ||
            containerSize.width <= 0 ||
            containerSize.height <= 0 ||
            displayBitmap.width <= 0 ||
            displayBitmap.height <= 0
        ) {
            Rect.Zero
        } else {
            val cw = containerSize.width.toFloat()
            val ch = containerSize.height.toFloat()
            val bw = displayBitmap.width.toFloat()
            val bh = displayBitmap.height.toFloat()
            val scale = min(cw / bw, ch / bh)
            val dw = bw * scale
            val dh = bh * scale
            val left = (cw - dw) * 0.5f
            val top = (ch - dh) * 0.5f
            Rect(left, top, left + dw, top + dh)
        }
    }

    Box(
        modifier = modifier
            .onSizeChanged { containerSize = it }
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val handle = latestSelectedHandle ?: CropHandle.TOP_LEFT
                val step = latestNudgeStep
                val (dx, dy) = when (keyEvent.key) {
                    Key.DirectionUp -> 0f to -step
                    Key.DirectionDown -> 0f to step
                    Key.DirectionLeft -> -step to 0f
                    Key.DirectionRight -> step to 0f
                    else -> return@onPreviewKeyEvent false
                }
                val updated = nudgeDocumentQuad(
                    rawQuad = latestRawQuad,
                    rotationDeg = activeRotation,
                    handle = handle,
                    dxNorm = dx,
                    dyNorm = dy,
                )
                if (updated != null) {
                    isKeyboardNudging = true
                    keyboardNudgePulse++
                    latestOnQuadChange(updated)
                }
                true
            }
            .pointerInput(imageRect, activeRotation) {
                if (imageRect.width <= 1f || imageRect.height <= 1f) return@pointerInput
                detectDragGestures(
                    onDragStart = { start ->
                        val canvasW = containerSize.width.toFloat()
                        val canvasH = containerSize.height.toFloat()
                        val handleInset = 12.dp.toPx()
                        val normPts = latestDisplayQuad.points()
                        val handlePts = normPts.map { p ->
                            visibleCropHandleOffset(p, imageRect, canvasW, canvasH, handleInset)
                        }
                        val hitRadius = 44.dp.toPx()
                        var bestCorner = -1
                        var bestDist = hitRadius
                        handlePts.forEachIndexed { idx, pt ->
                            val d = hypot(start.x - pt.x, start.y - pt.y)
                            if (d < bestDist) {
                                bestDist = d
                                bestCorner = idx
                            }
                        }
                        if (bestCorner >= 0) {
                            activeCorner = bestCorner
                            activeEdge = -1
                            latestOnSelectedHandleChange?.invoke(
                                CropHandle.forCorner(rawToVisualQuadIndex(bestCorner, activeRotation)),
                            )
                        } else {
                            // Check edge midpoints
                            var bestEdge = -1
                            var bestEdgeDist = hitRadius
                            for (e in 0 until 4) {
                                val a = normPts[e]
                                val b = normPts[(e + 1) % 4]
                                val mid = visibleCropHandleOffset(
                                    NormalizedPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f),
                                    imageRect,
                                    canvasW,
                                    canvasH,
                                    handleInset,
                                )
                                val d = hypot(start.x - mid.x, start.y - mid.y)
                                if (d < bestEdgeDist) {
                                    bestEdgeDist = d
                                    bestEdge = e
                                }
                            }
                            activeCorner = -1
                            activeEdge = bestEdge
                            if (bestEdge >= 0) {
                                latestOnSelectedHandleChange?.invoke(
                                    CropHandle.forEdge(rawToVisualQuadIndex(bestEdge, activeRotation)),
                                )
                            }
                        }
                    },
                    onDragEnd = {
                        activeCorner = -1
                        activeEdge = -1
                    },
                    onDragCancel = {
                        activeCorner = -1
                        activeEdge = -1
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val dxNorm = dragAmount.x / imageRect.width
                        val dyNorm = dragAmount.y / imageRect.height
                        val dragHandle = when {
                            activeCorner in 0..3 -> CropHandle.forCorner(
                                rawToVisualQuadIndex(activeCorner, activeRotation),
                            )
                            activeEdge in 0..3 -> CropHandle.forEdge(
                                rawToVisualQuadIndex(activeEdge, activeRotation),
                            )
                            else -> null
                        }
                        if (dragHandle != null) {
                            val updated = nudgeDocumentQuad(
                                rawQuad = latestRawQuad,
                                rotationDeg = activeRotation,
                                handle = dragHandle,
                                dxNorm = dxNorm,
                                dyNorm = dyNorm,
                            )
                            if (updated != null) {
                                latestOnQuadChange(updated)
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null && !displayBitmap.isRecycled) {
            Image(
                bitmap = imageBitmap,
                contentDescription = stringResource(R.string.scanner_crop_edges_cd),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }

        val quadPath = remember { Path() }
        val outerPath = remember { Path() }
        val scrimPath = remember { Path() }
        val loupePath = remember { Path() }

        Canvas(modifier = Modifier.fillMaxSize()) {
            if (imageRect.width <= 1f || imageRect.height <= 1f) return@Canvas
            val normPts = displayQuad.points()
            val pts = normPts.map { p ->
                Offset(imageRect.left + p.x * imageRect.width, imageRect.top + p.y * imageRect.height)
            }
            val handleInset = 12.dp.toPx()
            val handlePts = normPts.map { p ->
                visibleCropHandleOffset(p, imageRect, size.width, size.height, handleInset)
            }

            quadPath.reset()
            quadPath.moveTo(pts[0].x, pts[0].y)
            quadPath.lineTo(pts[1].x, pts[1].y)
            quadPath.lineTo(pts[2].x, pts[2].y)
            quadPath.lineTo(pts[3].x, pts[3].y)
            quadPath.close()
            clipRect(imageRect.left, imageRect.top, imageRect.right, imageRect.bottom) {
                outerPath.reset()
                outerPath.addRect(imageRect)
                scrimPath.reset()
                scrimPath.op(outerPath, quadPath, PathOperation.Difference)
                drawPath(scrimPath, color = Color.Black.copy(alpha = 0.52f))

                // Perspective grid lines inside the quad (3x3)
                for (k in 1..2) {
                    val t = k / 3f
                    val topPt = Offset(pts[0].x + (pts[1].x - pts[0].x) * t, pts[0].y + (pts[1].y - pts[0].y) * t)
                    val botPt = Offset(pts[3].x + (pts[2].x - pts[3].x) * t, pts[3].y + (pts[2].y - pts[3].y) * t)
                    drawLine(Color.White.copy(alpha = 0.25f), topPt, botPt, 1.dp.toPx())

                    val leftPt = Offset(pts[0].x + (pts[3].x - pts[0].x) * t, pts[0].y + (pts[3].y - pts[0].y) * t)
                    val rightPt = Offset(pts[1].x + (pts[2].x - pts[1].x) * t, pts[1].y + (pts[2].y - pts[1].y) * t)
                    drawLine(Color.White.copy(alpha = 0.25f), leftPt, rightPt, 1.dp.toPx())
                }

                // Border
                drawPath(
                    quadPath,
                    color = primaryColor,
                    style = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round),
                )
            }

            // Edge midpoint pills (kept reachable inside visible canvas)
            for (e in 0 until 4) {
                val a = normPts[e]
                val b = normPts[(e + 1) % 4]
                val mid = visibleCropHandleOffset(
                    NormalizedPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f),
                    imageRect,
                    size.width,
                    size.height,
                    handleInset,
                )
                val isSel = highlightedEdge == e
                drawCircle(
                    color = if (isSel) primaryColor else Color.White,
                    radius = if (isSel) 7.dp.toPx() else 5.dp.toPx(),
                    center = mid,
                )
                drawCircle(
                    color = primaryColor,
                    radius = if (isSel) 7.dp.toPx() else 5.dp.toPx(),
                    center = mid,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }

            // Corner handles (kept reachable inside visible canvas)
            handlePts.forEachIndexed { idx, pt ->
                val isSel = highlightedCorner == idx
                val r = if (isSel) 15.dp.toPx() else 12.dp.toPx()
                drawCircle(color = primaryColor.copy(alpha = 0.24f), radius = r + 5.dp.toPx(), center = pt)
                drawCircle(color = if (isSel) primaryColor else onPrimaryColor, radius = r, center = pt)
                drawCircle(
                    color = primaryColor,
                    radius = r,
                    center = pt,
                    style = Stroke(width = 3.dp.toPx()),
                )
            }

            // Live circular magnifier loupe strictly while dragging or actively nudging a corner
            if (loupeCorner in 0..3 && imageBitmap != null && !displayBitmap.isRecycled) {
                val pt = handlePts[loupeCorner]
                val normPt = normPts[loupeCorner]
                val loupeRadius = 46.dp.toPx()
                val loupePad = loupeRadius + 8.dp.toPx()
                val loupeCenter = Offset(
                    x = pt.x.coerceIn(loupePad, (size.width - loupePad).coerceAtLeast(loupePad)),
                    y = (if (pt.y > loupeRadius * 2.4f) pt.y - loupeRadius * 1.9f else pt.y + loupeRadius * 1.9f)
                        .coerceIn(loupePad, (size.height - loupePad).coerceAtLeast(loupePad)),
                )
                loupePath.reset()
                loupePath.addOval(
                    Rect(
                        loupeCenter.x - loupeRadius,
                        loupeCenter.y - loupeRadius,
                        loupeCenter.x + loupeRadius,
                        loupeCenter.y + loupeRadius,
                    ),
                )
                val srcSampleRadius = (min(displayBitmap.width, displayBitmap.height) * 0.08f).roundToInt().coerceAtLeast(24)
                val srcCx = (normPt.x.coerceIn(0f, 1f) * displayBitmap.width).roundToInt()
                val srcCy = (normPt.y.coerceIn(0f, 1f) * displayBitmap.height).roundToInt()
                val sx = (srcCx - srcSampleRadius).coerceIn(0, max(0, displayBitmap.width - 1))
                val sy = (srcCy - srcSampleRadius).coerceIn(0, max(0, displayBitmap.height - 1))
                val sw = (srcSampleRadius * 2).coerceAtMost(displayBitmap.width - sx).coerceAtLeast(1)
                val sh = (srcSampleRadius * 2).coerceAtMost(displayBitmap.height - sy).coerceAtLeast(1)

                clipPath(loupePath) {
                    drawCircle(Color.Black, radius = loupeRadius, center = loupeCenter)
                    drawImage(
                        image = imageBitmap,
                        srcOffset = IntOffset(sx, sy),
                        srcSize = IntSize(sw, sh),
                        dstOffset = IntOffset(
                            (loupeCenter.x - loupeRadius).roundToInt(),
                            (loupeCenter.y - loupeRadius).roundToInt(),
                        ),
                        dstSize = IntSize((loupeRadius * 2).roundToInt(), (loupeRadius * 2).roundToInt()),
                    )
                    // Crosshair inside loupe
                    val crossLen = 10.dp.toPx()
                    drawLine(
                        primaryColor,
                        Offset(loupeCenter.x - crossLen, loupeCenter.y),
                        Offset(loupeCenter.x + crossLen, loupeCenter.y),
                        1.8.dp.toPx(),
                    )
                    drawLine(
                        primaryColor,
                        Offset(loupeCenter.x, loupeCenter.y - crossLen),
                        Offset(loupeCenter.x, loupeCenter.y + crossLen),
                        1.8.dp.toPx(),
                    )
                }
                drawCircle(
                    color = primaryColor,
                    radius = loupeRadius,
                    center = loupeCenter,
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
        }
    }
}
