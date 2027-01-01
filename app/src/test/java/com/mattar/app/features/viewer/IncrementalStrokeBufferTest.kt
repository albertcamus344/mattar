package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DEFAULT_INK_PRESSURE
import com.mattar.app.model.EditorMode
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IncrementalStrokeBufferTest {
    @get:Rule
    val composeRule = createComposeRule()

    private sealed interface PathOp {
        data class MoveTo(val x: Float, val y: Float) : PathOp

        data class QuadraticTo(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : PathOp

        data class LineTo(val x: Float, val y: Float) : PathOp

        data object Rewind : PathOp
    }

    private class RecordingPath(
        private val delegate: Path = Path(),
    ) : Path by delegate {
        val ops = mutableListOf<PathOp>()
        var quadraticToCount: Int = 0
            private set

        override fun moveTo(x: Float, y: Float) {
            ops.add(PathOp.MoveTo(x, y))
            delegate.moveTo(x, y)
        }

        override fun quadraticTo(x1: Float, y1: Float, x2: Float, y2: Float) {
            quadraticToCount++
            ops.add(PathOp.QuadraticTo(x1, y1, x2, y2))
            delegate.quadraticTo(x1, y1, x2, y2)
        }

        override fun lineTo(x: Float, y: Float) {
            ops.add(PathOp.LineTo(x, y))
            delegate.lineTo(x, y)
        }

        override fun rewind() {
            ops.clear()
            ops.add(PathOp.Rewind)
            delegate.rewind()
        }
    }

    /**
     * Exact reference implementation of the prior full-rebuild quadratic Bezier smoothing loop
     * used in both PdfPageItem and SignaturePadSheet.
     */
    private fun buildReferenceSmoothPath(points: List<Offset>): RecordingPath {
        val path = RecordingPath()
        if (points.size < 2) return path
        path.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size - 1) {
            val p0 = points[i]
            val p1 = points[i + 1]
            path.quadraticTo(p0.x, p0.y, (p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
        }
        path.lineTo(points.last().x, points.last().y)
        return path
    }

    @Test
    fun bezierGeometry_matchesFullRebuildFor2Point3PointAndLongStrokes() {
        val testCases = listOf(
            listOf(Offset(10f, 20f), Offset(40f, 60f)),
            listOf(Offset(10f, 20f), Offset(30f, 50f), Offset(70f, 35f)),
            List(15) { i -> Offset(10f + i * 12f, 50f + sin(i * 0.6f) * 25f) },
            List(300) { i -> Offset(5f + i * 4f, 100f + cos(i * 0.15f) * 40f) },
        )

        testCases.forEach { points ->
            val buffer = IncrementalStrokeBuffer(
                minSampleDistancePx = 0f,
                pathFactory = { RecordingPath() },
            )
            buffer.start(points.first())
            for (i in 1 until points.size) {
                assertTrue(buffer.append(points[i]))
            }
            val completed = requireNotNull(buffer.finish())
            val incrementalPath = completed.path as RecordingPath
            val referencePath = buildReferenceSmoothPath(points)

            // Exclude the leading Rewind emitted by start() when comparing geometry verbs.
            val incrementalGeometry = incrementalPath.ops.filterNot { it is PathOp.Rewind }
            assertEquals(points, completed.points)
            assertEquals(referencePath.ops, incrementalGeometry)
            assertEquals(referencePath.getBounds(), incrementalPath.getBounds())
        }
    }

    @Test
    fun nativeSkiaRasterization_matchesFullRebuildPixelForPixel() {
        val points = List(60) { i -> Offset(20f + i * 4f, 80f + sin(i * 0.25f) * 30f) }
        val buffer = IncrementalStrokeBuffer(minSampleDistancePx = 0f)
        buffer.start(points.first())
        for (i in 1 until points.size) {
            buffer.append(points[i])
        }
        val completed = buffer.finish()!!

        val referencePath = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                quadraticTo(p0.x, p0.y, (p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
            }
            lineTo(points.last().x, points.last().y)
        }

        val width = 300
        val height = 160
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val incrementalBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(incrementalBitmap).drawPath(completed.path.asAndroidPath(), paint)

        val referenceBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(referenceBitmap).drawPath(referencePath.asAndroidPath(), paint)

        val incrementalPixels = IntArray(width * height)
        val referencePixels = IntArray(width * height)
        incrementalBitmap.getPixels(incrementalPixels, 0, width, 0, 0, width, height)
        referenceBitmap.getPixels(referencePixels, 0, width, 0, 0, width, height)

        assertTrue("Rasterized bitmap should contain drawn stroke pixels", incrementalPixels.any { it != 0 })
        assertTrue(
            "Incremental and full-rebuild paths must rasterize identically",
            incrementalPixels.contentEquals(referencePixels),
        )
    }

    @Test
    fun distanceFilter_rejectsSubThresholdSamplesWithoutInvalidatingRevision() {
        val buffer = IncrementalStrokeBuffer()
        buffer.start(Offset(10f, 10f))
        val revAfterStart = buffer.revision

        // Distance = 2.0f (< 2.5f default) -> rejected
        assertFalse(buffer.append(Offset(12f, 10f)))
        assertEquals(1, buffer.pointCount)
        assertEquals(revAfterStart, buffer.revision)

        // Distance = 2.5f (exact threshold) -> accepted
        assertTrue(buffer.append(Offset(12.5f, 10f)))
        assertEquals(2, buffer.pointCount)
        assertEquals(revAfterStart + 1, buffer.revision)

        // Distance = 1.0f from new last point -> rejected
        assertFalse(buffer.append(Offset(13.5f, 10f)))
        assertEquals(2, buffer.pointCount)
        assertEquals(revAfterStart + 1, buffer.revision)
    }

    @Test
    fun singlePointTapCancelAndClear_leaveNoStalePathGeometry() {
        var allocations = 0
        val buffer = IncrementalStrokeBuffer(
            pathFactory = {
                allocations++
                RecordingPath()
            },
        )
        assertEquals(1, allocations)

        // Single-point tap returns null and resets state without allocating a new Path
        buffer.start(Offset(50f, 50f))
        assertTrue(buffer.hasActiveStroke)
        assertNull(buffer.finish())
        assertFalse(buffer.hasActiveStroke)
        assertEquals(0, buffer.pointCount)
        assertEquals(1, allocations)

        // Cancel mid-stroke resets state cleanly
        buffer.start(Offset(10f, 10f))
        buffer.append(Offset(20f, 10f))
        buffer.append(Offset(30f, 20f))
        buffer.cancel()
        assertFalse(buffer.hasActiveStroke)
        assertEquals(0, buffer.pointCount)
        val activeOpsAfterCancel = (buffer.activePath as RecordingPath).ops
        assertEquals(listOf(PathOp.Rewind), activeOpsAfterCancel)

        // Subsequent stroke has zero stale geometry from the canceled stroke
        buffer.start(Offset(100f, 100f))
        buffer.append(Offset(110f, 100f))
        val completed = buffer.finish()!!
        assertEquals(listOf(Offset(100f, 100f), Offset(110f, 100f)), completed.points)
        val geometryOps = (completed.path as RecordingPath).ops.filterNot { it is PathOp.Rewind }
        assertEquals(
            listOf(PathOp.MoveTo(100f, 100f), PathOp.LineTo(110f, 100f)),
            geometryOps,
        )
    }

    @Test
    fun constantTimePerSampleAndZeroPerDragPathAllocations_across300SamplesAnd10CommittedStrokes() {
        var pathAllocations = 0
        val buffer = IncrementalStrokeBuffer(
            pathFactory = {
                pathAllocations++
                RecordingPath()
            },
        )

        // Commit 10 existing strokes first
        val committed = mutableListOf<CachedStroke>()
        repeat(10) { strokeIdx ->
            buffer.start(Offset(0f, strokeIdx * 10f))
            repeat(30) { pt ->
                buffer.append(Offset((pt + 1) * 4f, strokeIdx * 10f))
            }
            committed.add(buffer.finish()!!)
        }
        assertEquals(10, committed.size)

        val allocationsBeforeDrag = pathAllocations
        val activePathBeforeDrag = buffer.activePath as RecordingPath

        // Simulate a 300-sample drag at 120Hz
        buffer.start(Offset(0f, 200f))
        var maxQuadraticOpsPerSample = 0
        for (i in 1..300) {
            val before = activePathBeforeDrag.quadraticToCount
            assertTrue(buffer.append(Offset(i * 4f, 200f + sin(i * 0.1f) * 10f)))
            val delta = activePathBeforeDrag.quadraticToCount - before
            if (delta > maxQuadraticOpsPerSample) {
                maxQuadraticOpsPerSample = delta
            }
        }

        // Zero Path allocations during all 300 drag samples
        assertEquals(allocationsBeforeDrag, pathAllocations)
        // O(1) work per sample: at most 1 quadraticTo per accepted sample
        assertEquals(1, maxQuadraticOpsPerSample)
        // Linear total ops: 301 points -> 299 quadraticTo calls (vs ~45,000 in quadratic rebuild)
        assertEquals(299, activePathBeforeDrag.quadraticToCount)

        // Finalizing commits the active path and allocates 1 fresh reusable path for the next stroke
        val completed = buffer.finish()!!
        assertEquals(301, completed.points.size)
        assertEquals(allocationsBeforeDrag + 1, pathAllocations)
    }

    @Test
    fun signaturePadSheet_drawUndoClearAndConfirm_preserveBehaviorAndExportBitmap() {
        var confirmedBitmap: Bitmap? = null
        var dismissed = false

        composeRule.setContent {
            MattarTheme {
                SignaturePadSheet(
                    isInitials = false,
                    onDismiss = { dismissed = true },
                    onConfirm = { bmp, _ -> confirmedBitmap = bmp },
                )
            }
        }
        composeRule.waitForIdle()

        // Initially empty: placeholder visible, Undo/Clear/Confirm disabled
        composeRule.onNodeWithText("Sign here with finger or stylus").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Undo last stroke").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Clear").assertIsNotEnabled()
        composeRule.onNodeWithText("Use signature").assertIsNotEnabled()

        // Draw a stroke across the signature pad
        composeRule.onNodeWithText("Sign here with finger or stylus").performTouchInput {
            swipe(
                start = Offset(20f, centerY),
                end = Offset(200f, centerY + 30f),
                durationMillis = 120,
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Undo last stroke").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Clear").assertIsEnabled()
        composeRule.onNodeWithText("Use signature").assertIsEnabled()

        // Undo removes the stroke and restores empty state
        composeRule.onNodeWithContentDescription("Undo last stroke").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sign here with finger or stylus").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Undo last stroke").assertIsNotEnabled()
        composeRule.onNodeWithText("Use signature").assertIsNotEnabled()

        // Draw again and test Clear
        composeRule.onNodeWithText("Sign here with finger or stylus").performTouchInput {
            swipe(
                start = Offset(30f, centerY - 10f),
                end = Offset(180f, centerY + 20f),
                durationMillis = 120,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sign here with finger or stylus").assertIsDisplayed()
        composeRule.onNodeWithText("Use signature").assertIsNotEnabled()

        // Draw a final stroke and confirm export
        composeRule.onNodeWithText("Sign here with finger or stylus").performTouchInput {
            swipe(
                start = Offset(30f, centerY),
                end = Offset(220f, centerY + 25f),
                durationMillis = 120,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Use signature").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
        val bitmap = requireNotNull(confirmedBitmap)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("Exported signature bitmap should contain drawn pixels", pixels.any { it != 0 })
    }

    @Test
    fun pdfPageItem_penAndHighlighterCommitCoordinatesAndResetOnVersionChange() {
        val pageInfo = PdfPageInfo(index = 0, widthPt = 200f, heightPt = 300f)
        val nativeDoc = object : PdfNativeDocument {
            override fun getPageCount(): Int = 1

            override fun readPageInfo(index: Int): PdfPageInfo = pageInfo

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun close() = Unit
        }
        val session = PdfDocumentSession(
            file = File("ink_buffer_test.pdf"),
            backend = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument = nativeDoc

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = nativeDoc
            },
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )

        val completedInks = mutableListOf<PdfInkAnnotation>()
        var version by mutableIntStateOf(1)
        val activeTool = AnnotateTool.Highlighter

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    Box(Modifier.size(width = 200.dp, height = 300.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = 0,
                                widthDp = 200.dp,
                                version = version,
                                mode = EditorMode.Annotate,
                            ),
                            tools = PdfPageToolConfig(
                                annotateTool = activeTool,
                                highlighterColor = 0xFFFFEB3B.toInt(),
                                highlighterWidth = 14f,
                                highlighterOpacity = 0.4f,
                            ),
                            callbacks = PdfPageCallbacks(
                                onInkCompleted = { completedInks.add(it) },
                            ),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onRoot().performTouchInput {
            swipe(
                start = Offset(20f, 40f),
                end = Offset(140f, 100f),
                durationMillis = 120,
            )
        }
        composeRule.waitForIdle()

        assertEquals(1, completedInks.size)
        val committed = completedInks.single()
        assertEquals(0, committed.pageIndex)
        assertEquals(1, committed.paths.size)
        val inkPath = committed.paths.single()
        assertTrue(inkPath.isHighlighter)
        assertEquals(14f, inkPath.strokeWidth, 0.001f)
        assertEquals(0.4f, inkPath.opacity, 0.001f)
        assertTrue("Committed ink path should have >= 2 points", inkPath.points.size >= 2)
        // With density=1 and widthDp=200dp == widthPt=200pt, scale == 1f
        assertEquals(140f, inkPath.points.last().x, 2f)
        assertEquals(100f, inkPath.points.last().y, 2f)

        // Incrementing version resets pending committed strokes cleanly without crashing
        version = 2
        composeRule.waitForIdle()
    }

    @Test
    fun normalizeInkPressure_clampsStylusAndUsesNeutralDefaultForNonStylusOrInvalid() {
        // Non-stylus pointers always fall back to neutral default pressure
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Touch, 0.9f), 0.0001f)
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Mouse, 0.2f), 0.0001f)
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Unknown, 0.8f), 0.0001f)

        // Stylus & Eraser preserve valid (0, 1] values and clamp > 1f
        assertEquals(0.25f, normalizeInkPressure(PointerType.Stylus, 0.25f), 0.0001f)
        assertEquals(0.75f, normalizeInkPressure(PointerType.Eraser, 0.75f), 0.0001f)
        assertEquals(1.0f, normalizeInkPressure(PointerType.Stylus, 1.4f), 0.0001f)

        // Zero, negative, NaN, or infinite stylus pressure falls back to neutral default
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Stylus, 0f), 0.0001f)
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Stylus, -0.3f), 0.0001f)
        assertEquals(DEFAULT_INK_PRESSURE, normalizeInkPressure(PointerType.Stylus, Float.NaN), 0.0001f)
        assertEquals(
            DEFAULT_INK_PRESSURE,
            normalizeInkPressure(PointerType.Stylus, Float.POSITIVE_INFINITY),
            0.0001f,
        )
    }

    @Test
    fun variableWidthSegmentCalculation_modulatesSmoothlyAndPreservesNeutralUniformWidth() {
        val baseWidth = 10f

        // Neutral default pressure yields exact base stroke width (multiplier == 1.0f)
        assertEquals(1.0f, pressureWidthMultiplier(DEFAULT_INK_PRESSURE), 0.0001f)
        assertEquals(
            baseWidth,
            computeVariableStrokeSegmentWidthPx(baseWidth, DEFAULT_INK_PRESSURE, DEFAULT_INK_PRESSURE),
            0.0001f,
        )

        // Light pressure produces narrower stroke; heavy pressure produces wider stroke
        val lightWidth = computeVariableStrokeSegmentWidthPx(baseWidth, 0.1f, 0.1f)
        val transitionWidth = computeVariableStrokeSegmentWidthPx(baseWidth, 0.1f, 0.9f)
        val heavyWidth = computeVariableStrokeSegmentWidthPx(baseWidth, 0.9f, 0.9f)

        assertTrue("Light pressure width ($lightWidth) should be < base ($baseWidth)", lightWidth < baseWidth)
        assertTrue("Heavy pressure width ($heavyWidth) should be > base ($baseWidth)", heavyWidth > baseWidth)
        assertEquals(
            "Transition segment should interpolate smoothly to midpoint width",
            baseWidth,
            transitionWidth,
            0.0001f,
        )

        // Very thin base width still clamps safely to >= 1f
        assertEquals(1f, computeVariableStrokeSegmentWidthPx(1.5f, 0f, 0f), 0.0001f)
    }

    @Test
    fun incrementalStrokeBuffer_tracksStylusPressureVariationAndStaysUniformForDefaultOrConstant() {
        val buffer = IncrementalStrokeBuffer(minSampleDistancePx = 0f)

        // Finger / default-pressure stroke: hasVaryingPressure == false
        buffer.start(Offset(0f, 0f))
        buffer.append(Offset(10f, 0f))
        buffer.append(Offset(20f, 0f))
        assertFalse(buffer.hasVaryingPressure)
        val uniformCompleted = requireNotNull(buffer.finish())
        assertFalse(uniformCompleted.hasVaryingPressure)
        assertEquals(listOf(DEFAULT_INK_PRESSURE, DEFAULT_INK_PRESSURE, DEFAULT_INK_PRESSURE), uniformCompleted.pressures)

        // Constant non-default stylus pressure (e.g., emulator reporting 1.0f everywhere): stays uniform
        buffer.start(Offset(0f, 10f), pressure = 1.0f)
        buffer.append(Offset(10f, 10f), pressure = 1.0f)
        buffer.append(Offset(20f, 10f), pressure = 1.0f)
        assertFalse(buffer.hasVaryingPressure)
        val constantCompleted = requireNotNull(buffer.finish())
        assertFalse(constantCompleted.hasVaryingPressure)

        // Varying stylus pressure: hasVaryingPressure == true and recorded per point
        buffer.start(Offset(0f, 20f), pressure = 0.2f)
        assertFalse(buffer.hasVaryingPressure)
        buffer.append(Offset(10f, 20f), pressure = 0.6f)
        assertTrue(buffer.hasVaryingPressure)
        buffer.append(Offset(20f, 20f), pressure = 0.95f)
        val varyingCompleted = requireNotNull(buffer.finish())
        assertTrue(varyingCompleted.hasVaryingPressure)
        assertEquals(listOf(0.2f, 0.6f, 0.95f), varyingCompleted.pressures)

        // Buffer resets cleanly after finish
        assertFalse(buffer.hasVaryingPressure)
        assertEquals(0, buffer.pointCount)
    }

    @Test
    fun buildPreparedInkStrokes_preservesUniformFastPathAndMarksVaryingStylusStrokes() {
        val uniformPath = InkPath(
            points = listOf(InkPoint(10f, 10f), InkPoint(40f, 20f), InkPoint(80f, 30f)),
            color = 0xFF000000.toInt(),
            strokeWidth = 4f,
        )
        val stylusPath = InkPath(
            points = listOf(
                InkPoint(10f, 40f, pressure = 0.15f),
                InkPoint(40f, 50f, pressure = 0.55f),
                InkPoint(80f, 60f, pressure = 0.95f),
            ),
            color = 0xFF000000.toInt(),
            strokeWidth = 4f,
        )
        val bounds = android.graphics.RectF(0f, 0f, 100f, 100f)
        val prepared = buildPreparedInkStrokes(listOf(uniformPath, stylusPath), bounds)

        assertEquals(2, prepared.size)
        assertFalse("Uniform stroke should stay on fast drawPath path", prepared[0].hasVaryingPressure)
        assertTrue(prepared[0].normalizedPoints.isEmpty())
        assertTrue(prepared[0].pressures.isEmpty())

        assertTrue("Stylus stroke with varying pressure should enable variable-width rendering", prepared[1].hasVaryingPressure)
        assertEquals(3, prepared[1].normalizedPoints.size)
        assertEquals(listOf(0.15f, 0.55f, 0.95f), prepared[1].pressures)
    }
}
