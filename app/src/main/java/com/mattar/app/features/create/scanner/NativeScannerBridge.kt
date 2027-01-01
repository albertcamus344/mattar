package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.mattar.app.features.create.DewarpStatus
import com.mattar.app.features.create.ScanFilterPreset
import uniffi.mattar_ffi.FfiNeuralDewarpGrid
import uniffi.mattar_ffi.FfiPageDetectResult
import uniffi.mattar_ffi.FfiScanFilterKind
import uniffi.mattar_ffi.FfiScannerOptions
import uniffi.mattar_ffi.FfiScannerQuad
import uniffi.mattar_ffi.scannerApplyToneAndFilter
import uniffi.mattar_ffi.scannerDetectPageQuadWithSharpness
import uniffi.mattar_ffi.scannerProcessPage
import uniffi.mattar_ffi.scannerRefineQuadHighres
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bridge from Android Kotlin to the native Rust CV scanner engine (`mattar-core::scanner`)
 * exposed via UniFFI (`libmattar_ffi.so`).
 *
 * Automatically falls back to the JVM [DocumentImageProcessor] only when the native library
 * cannot be loaded (host-only Robolectric tests). Any other engine failure is logged and
 * rethrown instead of being silently downgraded.
 */
object NativeScannerBridge {
    private const val TAG = "NativeScannerBridge"

    data class NativeProcessOutcome(
        val bitmap: Bitmap,
        val fingerReport: FingerRemovalReport,
        val dewarpStatus: DewarpStatus,
    )

    data class ToneFilterOutcome(
        val bitmap: Bitmap,
    )

    /**
     * Serializes blocking full-page UniFFI calls (`scannerProcessPage` / `scannerApplyToneAndFilter`)
     * so at most one native full-page RGBA pass runs on background threads at any time.
     */
    private val nativePageProcessingLock = Any()

    /**
     * Unified live-frame native call that computes Laplacian sharpness and page/spine quad
     * detection in a single UniFFI invocation on one luma buffer copy.
     */
    fun detectPageQuadWithSharpness(
        luma: ByteArray,
        width: Int,
        height: Int,
        mlQuad: DocumentQuad? = null,
        mlConfidence: Float = 0f,
        sharpnessQuad: DocumentQuad = mlQuad ?: DocumentQuad.DEFAULT_INSET,
        uprightWidth: Int = width,
        uprightHeight: Int = height,
    ): PageDetectionResult? {
        return runCatching {
            val res = scannerDetectPageQuadWithSharpness(
                luma = luma,
                width = width.toUInt(),
                height = height.toUInt(),
                mlQuad = mlQuad?.toFfi(),
                mlConfidence = mlConfidence,
                sharpnessQuad = sharpnessQuad.toFfi(),
            )
            res.detect.toPageDetectionResult(
                sharpness = res.sharpness,
                uprightWidth = uprightWidth,
                uprightHeight = uprightHeight,
            )
        }.getOrNull()
    }

    private fun FfiPageDetectResult.toPageDetectionResult(
        sharpness: Float,
        uprightWidth: Int,
        uprightHeight: Int,
    ): PageDetectionResult {
        val quad = quad.toDomain()
        val secondaryQuad = secondaryQuad?.toDomain()
        val isDouble = isDoublePage && secondaryQuad != null
        val area = quad.area() + (secondaryQuad?.area() ?: 0f)
        val hintKind = when {
            !detected -> ScannerStatusHint.POSITION_PAGE
            area < 0.16f -> ScannerStatusHint.MOVE_CLOSER_PAGE
            isDouble -> ScannerStatusHint.SCANNING_TWO_PAGES
            isBookPage -> ScannerStatusHint.SCANNING
            else -> ScannerStatusHint.SCANNING
        }
        return PageDetectionResult(
            quad = quad,
            confidence = confidence,
            detected = detected,
            edgeStrength = confidence,
            statusHint = hintKind.fallbackText,
            sharpness = sharpness,
            uprightWidth = uprightWidth,
            uprightHeight = uprightHeight,
            secondaryQuad = secondaryQuad,
            isDoublePage = isDouble,
            isBookPage = isBookPage,
            statusHintKind = hintKind,
        )
    }

    /**
     * Reusable ~640 px grayscale luma pyramid extracted once from a captured [Bitmap] so
     * post-capture detection and both spread-half Huber edge refinements never rescale or
     * re-convert RGB to luma more than once.
     */
    class PreparedBitmapLuma internal constructor(
        val luma: ByteArray,
        val width: Int,
        val height: Int,
    )

    internal class PreparedBitmapPyramid(
        val luma: PreparedBitmapLuma,
        val rgbPixels256: IntArray?,
    )

    @Volatile
    internal var bitmapScaleCountForTest: Int = 0

    /**
     * Scales [bitmap] once to [maxLongEdge] (default 640 px), extracts grayscale luma into a
     * reusable [PreparedBitmapLuma], and recycles the temporary scaled bitmap.
     */
    fun prepareBitmapLuma(
        bitmap: Bitmap,
        maxLongEdge: Int = 640,
    ): PreparedBitmapLuma? = prepareBitmapPyramid(
        bitmap = bitmap,
        maxLongEdge = maxLongEdge,
        rgbInputSize = 0,
    )?.luma

    /**
     * Builds a shared [PreparedBitmapLuma] from a single scale of [bitmap] to [maxLongEdge],
     * optionally deriving a [rgbInputSize]x[rgbInputSize] ARGB pixel array from that same 640 px
     * intermediate so the full-resolution source bitmap is scaled at most once.
     */
    internal fun prepareBitmapPyramid(
        bitmap: Bitmap,
        maxLongEdge: Int = 640,
        rgbInputSize: Int = 0,
    ): PreparedBitmapPyramid? {
        return runCatching {
            val srcW = bitmap.width
            val srcH = bitmap.height
            if (srcW < 32 || srcH < 32) return null
            val longEdge = maxOf(srcW, srcH)
            val scale = if (longEdge > maxLongEdge) maxLongEdge.toFloat() / longEdge else 1f
            val minTarget = minOf(srcW, 64)
            val minTargetH = minOf(srcH, 64)
            val dstW = (srcW * scale).toInt().coerceAtLeast(minTarget)
            val dstH = (srcH * scale).toInt().coerceAtLeast(minTargetH)
            val scaled = if (dstW == srcW && dstH == srcH) {
                bitmap
            } else {
                bitmapScaleCountForTest += 1
                bitmap.scale(dstW, dstH)
            }
            try {
                val pixels = IntArray(dstW * dstH)
                scaled.getPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
                val luma = ByteArray(dstW * dstH)
                for (i in pixels.indices) {
                    val px = pixels[i]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    luma[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
                }
                val rgbPixels = if (rgbInputSize > 0) {
                    val rgbBmp = if (scaled.width == rgbInputSize && scaled.height == rgbInputSize) {
                        scaled
                    } else {
                        scaled.scale(rgbInputSize, rgbInputSize)
                    }
                    try {
                        IntArray(rgbInputSize * rgbInputSize).also { out ->
                            rgbBmp.getPixels(out, 0, rgbInputSize, 0, 0, rgbInputSize, rgbInputSize)
                        }
                    } finally {
                        if (rgbBmp !== scaled && rgbBmp !== bitmap && !rgbBmp.isRecycled) {
                            rgbBmp.recycle()
                        }
                    }
                } else {
                    null
                }
                PreparedBitmapPyramid(
                    luma = PreparedBitmapLuma(luma = luma, width = dstW, height = dstH),
                    rgbPixels256 = rgbPixels,
                )
            } finally {
                if (scaled !== bitmap && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        }.getOrNull()
    }

    /**
     * High-resolution post-capture Huber edge and spine-valley refinement using a
     * pre-extracted [PreparedBitmapLuma] with zero additional bitmap scaling or RGB conversion.
     */
    fun refineQuadHighResFromLuma(
        prepared: PreparedBitmapLuma,
        initQuad: DocumentQuad,
    ): DocumentQuad {
        if (prepared.width < 64 || prepared.height < 64) return initQuad
        return runCatching {
            scannerRefineQuadHighres(
                luma = prepared.luma,
                width = prepared.width.toUInt(),
                height = prepared.height.toUInt(),
                initQuad = initQuad.toFfi(),
            ).toDomain()
        }.getOrDefault(initQuad)
    }

    /**
     * High-resolution post-capture Huber edge and spine-valley refinement.
     * Extracts a ~640 px long-edge grayscale grid from [bitmap] and snaps each of the
     * 4 quad sides to exact sub-pixel page borders before perspective warping.
     */
    fun refineQuadHighRes(
        bitmap: Bitmap,
        initQuad: DocumentQuad,
        maxLongEdge: Int = 640,
    ): DocumentQuad {
        if (bitmap.width < 64 || bitmap.height < 64) return initQuad
        val prepared = prepareBitmapLuma(bitmap, maxLongEdge = maxLongEdge) ?: return initQuad
        return refineQuadHighResFromLuma(prepared, initQuad)
    }

    @Volatile
    internal var nativeProcessPageCallCountForTest: Int = 0

    @Volatile
    internal var nativeApplyToneAndFilterCallCountForTest: Int = 0

    @Volatile
    internal var alphaFlattenCallCountForTest: Int = 0

    fun processPage(
        rawBitmap: Bitmap,
        quad: DocumentQuad,
        rotationDeg: Int,
        filter: ScanFilterPreset,
        cleanPage: Boolean,
        cleanStrength: Float,
        flattenPage: Boolean,
        flattenStrength: Float,
        removeFingers: Boolean,
        maxOutputLongEdge: Int = 2048,
        cachedNeuralGrid: LitertUvdocDewarper.PredictedGrid? = null,
        neuralGridProvider: ((Bitmap) -> LitertUvdocDewarper.PredictedGrid?)? = null,
    ): NativeProcessOutcome {
        val nativeResult = try {
            processPageWithNativeEngine(
                rawBitmap = rawBitmap,
                quad = quad,
                rotationDeg = rotationDeg,
                filter = filter,
                cleanPage = cleanPage,
                cleanStrength = cleanStrength,
                flattenPage = flattenPage,
                flattenStrength = flattenStrength,
                removeFingers = removeFingers,
                maxOutputLongEdge = maxOutputLongEdge,
                cachedNeuralGrid = cachedNeuralGrid,
                neuralGridProvider = neuralGridProvider,
            )
        } catch (error: Throwable) {
            if (!isNativeLibraryUnavailable(error)) {
                // FFI failures (FfiPdfException, NPE, OOM, ...) must surface instead of being
                // silently downgraded to a lower-quality JVM render.
                Log.e(TAG, "Native scannerProcessPage failed", error)
                throw error
            }
            Log.w(
                TAG,
                "libmattar_ffi.so unavailable; using JVM DocumentImageProcessor fallback: ${error.message}",
            )
            null
        }

        if (nativeResult != null) return nativeResult

        // Fallback for host JVM tests without native library loaded
        val fallback = DocumentImageProcessor.processPage(
            rawBitmap = rawBitmap,
            quad = quad,
            rotationDeg = rotationDeg,
            filter = filter,
            cleanPage = cleanPage,
            cleanStrength = cleanStrength,
            flattenPage = flattenPage,
            flattenStrength = flattenStrength,
            removeFingers = removeFingers,
            maxOutputLongEdge = maxOutputLongEdge,
        )
        return NativeProcessOutcome(
            bitmap = fallback.bitmap,
            fingerReport = fallback.fingerReport,
            dewarpStatus = if (flattenPage) DewarpStatus.UNAVAILABLE else DewarpStatus.NOT_REQUESTED,
        )
    }

    /**
     * Full-resolution native geometry pass. Any failure other than a missing native library
     * propagates to the caller so real engine faults are never masked by the JVM fallback.
     */
    private fun processPageWithNativeEngine(
        rawBitmap: Bitmap,
        quad: DocumentQuad,
        rotationDeg: Int,
        filter: ScanFilterPreset,
        cleanPage: Boolean,
        cleanStrength: Float,
        flattenPage: Boolean,
        flattenStrength: Float,
        removeFingers: Boolean,
        maxOutputLongEdge: Int,
        cachedNeuralGrid: LitertUvdocDewarper.PredictedGrid?,
        neuralGridProvider: ((Bitmap) -> LitertUvdocDewarper.PredictedGrid?)?,
    ): NativeProcessOutcome {
        // 1. Run the neural dewarp provider on the small (<= 720 px) preview crop BEFORE the
        //    full-resolution RGBA buffer is allocated, so both never coexist on the JVM heap.
        val ffiNeuralGrid: FfiNeuralDewarpGrid? = if (flattenPage && flattenStrength > 0.02f) {
            val predicted = cachedNeuralGrid ?: neuralGridProvider?.let { provider ->
                val previewCrop = createDownsampledPerspectiveCrop(
                    rawBitmap = rawBitmap,
                    quad = quad,
                    rotationDeg = rotationDeg,
                    maxLongEdge = LitertUvdocDewarper.INPUT_H,
                )
                try {
                    provider(previewCrop)
                } finally {
                    if (previewCrop !== rawBitmap && !previewCrop.isRecycled) {
                        previewCrop.recycle()
                    }
                }
            }
            if (predicted != null &&
                predicted.gridW >= 4 &&
                predicted.gridH >= 4 &&
                predicted.coords.size == predicted.gridW * predicted.gridH * 2
            ) {
                FfiNeuralDewarpGrid(
                    gridW = predicted.gridW.toUInt(),
                    gridH = predicted.gridH.toUInt(),
                    coordsLeBytes = packFloatArrayLe(predicted.coords),
                )
            } else {
                null
            }
        } else {
            null
        }

        // 2. Serialize RGBA extraction and UniFFI execution under nativePageProcessingLock so
        //    blocked threads hold zero full-resolution RGBA buffers and the input ByteArray
        //    reference is released before outBmp is allocated.
        val ffiOpts = FfiScannerOptions(
            quad = quad.toFfi(),
            rotationDeg = rotationDeg,
            filter = filter.toFfi(),
            cleanPage = cleanPage,
            cleanStrength = cleanStrength,
            flattenPage = flattenPage,
            flattenStrength = if (flattenPage) flattenStrength else 0f,
            removeFingers = removeFingers,
            maxOutputLongEdge = maxOutputLongEdge.toUInt(),
        )
        val res = synchronized(nativePageProcessingLock) {
            val rgba = extractOpaqueRgba(rawBitmap)
            nativeProcessPageCallCountForTest += 1
            scannerProcessPage(
                rgba = rgba.bytes,
                width = rgba.width.toUInt(),
                height = rgba.height.toUInt(),
                options = ffiOpts,
                neuralGrid = ffiNeuralGrid,
            )
        }
        val outW = res.width.toInt().coerceAtLeast(1)
        val outH = res.height.toInt().coerceAtLeast(1)
        val outBmp = createBitmap(outW, outH)
        outBmp.copyPixelsFromBuffer(ByteBuffer.wrap(res.rgba))
        outBmp.setHasAlpha(false)

        val dewarpStatus = when {
            !flattenPage || flattenStrength <= 0.02f -> DewarpStatus.NOT_REQUESTED
            res.dewarpStats.applied -> DewarpStatus.APPLIED
            else -> DewarpStatus.ALREADY_FLAT
        }
        return NativeProcessOutcome(
            bitmap = outBmp,
            fingerReport = FingerRemovalReport(
                fingersDetected = res.fingerStats.fingersDetected,
                removedAreaPct = res.fingerStats.removedAreaPct,
            ),
            dewarpStatus = dewarpStatus,
        )
    }

    private data class OpaqueRgba(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
    )

    /**
     * Copies [bitmap] into premultiplied RGBA bytes, compositing any translucent pixels onto
     * opaque white first so the Rust engine never darkens alpha < 255 edges (e.g. imported PNGs).
     */
    private fun extractOpaqueRgba(bitmap: Bitmap): OpaqueRgba {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Cannot extract RGBA from recycled or empty bitmap"
        }
        val argbBmp = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: error("Bitmap.copy(ARGB_8888) returned null")
        }
        return try {
            val bytes = ByteArray(argbBmp.width * argbBmp.height * 4)
            argbBmp.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
            if (argbBmp.hasAlpha()) {
                compositePremultipliedRgbaOnWhite(bytes)
            }
            OpaqueRgba(bytes = bytes, width = argbBmp.width, height = argbBmp.height)
        } finally {
            if (argbBmp !== bitmap && !argbBmp.isRecycled) {
                argbBmp.recycle()
            }
        }
    }

    /**
     * In-place `dst = src + white * (1 - alpha)` on premultiplied ARGB_8888 pixel bytes
     * (Android memory order keeps alpha as every 4th byte, RGB order aside) so translucent
     * source pixels end up fully opaque white-backed.
     *
     * @return true when at least one translucent pixel was flattened.
     */
    internal fun compositePremultipliedRgbaOnWhite(rgba: ByteArray): Boolean {
        alphaFlattenCallCountForTest += 1
        var changed = false
        var idx = 0
        val limit = rgba.size - 3
        while (idx < limit) {
            val alpha = rgba[idx + 3].toInt() and 0xFF
            if (alpha != 0xFF) {
                changed = true
                val white = 0xFF - alpha
                for (channel in 0 until 3) {
                    val blended = (rgba[idx + channel].toInt() and 0xFF) + white
                    rgba[idx + channel] = blended.coerceAtMost(0xFF).toByte()
                }
                rgba[idx + 3] = 0xFF.toByte()
            }
            idx += 4
        }
        return changed
    }

    /**
     * True only for failures caused by the native library being absent (host-only Robolectric
     * runs), which is the sole condition that may downgrade to [DocumentImageProcessor].
     */
    internal fun isNativeLibraryUnavailable(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is UnsatisfiedLinkError ||
                current is NoClassDefFoundError ||
                current is ExceptionInInitializerError
            ) {
                return true
            }
            val cause = current.cause
            current = if (cause === current) null else cause
            depth += 1
        }
        return false
    }

    /**
     * Lightweight native tone-and-filter pass running only CIE LAB cleaning and adaptive
     * document filters on an already warped, rotated, dewarped, and finger-removed bitmap.
     */
    fun applyToneAndFilter(
        geometryBitmap: Bitmap,
        filter: ScanFilterPreset,
        cleanPage: Boolean,
        cleanStrength: Float,
    ): ToneFilterOutcome {
        val nativeResult = try {
            var outW = 0
            var outH = 0
            val outRgba = synchronized(nativePageProcessingLock) {
                val rgba = extractOpaqueRgba(geometryBitmap)
                outW = rgba.width
                outH = rgba.height
                nativeApplyToneAndFilterCallCountForTest += 1
                scannerApplyToneAndFilter(
                    rgba = rgba.bytes,
                    width = outW.toUInt(),
                    height = outH.toUInt(),
                    cleanPage = cleanPage,
                    cleanStrength = cleanStrength,
                    filter = filter.toFfi(),
                )
            }
            val outBmp = createBitmap(outW, outH)
            outBmp.copyPixelsFromBuffer(ByteBuffer.wrap(outRgba))
            outBmp.setHasAlpha(false)
            ToneFilterOutcome(
                bitmap = outBmp,
            )
        } catch (error: Throwable) {
            if (!isNativeLibraryUnavailable(error)) {
                Log.e(TAG, "Native scannerApplyToneAndFilter failed", error)
                throw error
            }
            Log.w(
                TAG,
                "libmattar_ffi.so unavailable; using JVM DocumentImageProcessor fallback: ${error.message}",
            )
            null
        }

        if (nativeResult != null) return nativeResult

        val fallbackBmp = DocumentImageProcessor.applyToneAndFilter(
            geometryBitmap = geometryBitmap,
            filter = filter,
            cleanPage = cleanPage,
            cleanStrength = cleanStrength,
        )
        return ToneFilterOutcome(
            bitmap = fallbackBmp,
        )
    }

    /**
     * Generates a compact downsampled perspective-cropped and rotated preview bitmap
     * (long edge capped at [maxLongEdge], default 720 px for UVDoc) directly from [rawBitmap]
     * without crossing the UniFFI boundary at full resolution.
     */
    internal fun createDownsampledPerspectiveCrop(
        rawBitmap: Bitmap,
        quad: DocumentQuad,
        rotationDeg: Int,
        maxLongEdge: Int = LitertUvdocDewarper.INPUT_H,
    ): Bitmap {
        val sw = rawBitmap.width.toFloat()
        val sh = rawBitmap.height.toFloat()
        if (sw < 32f || sh < 32f) return rawBitmap

        val q = if (quad.isConvex() && quad.area() > 0.02f) quad else DocumentQuad.FULL_FRAME
        val tlX = q.topLeft.x * sw
        val tlY = q.topLeft.y * sh
        val trX = q.topRight.x * sw
        val trY = q.topRight.y * sh
        val brX = q.bottomRight.x * sw
        val brY = q.bottomRight.y * sh
        val blX = q.bottomLeft.x * sw
        val blY = q.bottomLeft.y * sh

        val isFullFrame = abs(q.topLeft.x) <= 1e-4f &&
            abs(q.topLeft.y) <= 1e-4f &&
            abs(q.topRight.x - 1f) <= 1e-4f &&
            abs(q.topRight.y) <= 1e-4f &&
            abs(q.bottomRight.x - 1f) <= 1e-4f &&
            abs(q.bottomRight.y - 1f) <= 1e-4f &&
            abs(q.bottomLeft.x) <= 1e-4f &&
            abs(q.bottomLeft.y - 1f) <= 1e-4f

        var warpW = if (isFullFrame) {
            rawBitmap.width
        } else {
            val topW = hypot(trX - tlX, trY - tlY)
            val botW = hypot(brX - blX, brY - blY)
            max(topW, botW).roundToInt().coerceAtLeast(64)
        }
        var warpH = if (isFullFrame) {
            rawBitmap.height
        } else {
            val leftH = hypot(blX - tlX, blY - tlY)
            val rightH = hypot(brX - trX, brY - trY)
            max(leftH, rightH).roundToInt().coerceAtLeast(64)
        }

        val longEdge = max(warpW, warpH)
        if (longEdge > maxLongEdge) {
            val scale = maxLongEdge.toFloat() / longEdge.toFloat()
            warpW = (warpW * scale).roundToInt().coerceAtLeast(64)
            warpH = (warpH * scale).roundToInt().coerceAtLeast(64)
        }

        val steps = (((rotationDeg % 360) + 360) % 360) / 90
        val outW = if (steps % 2 == 1) warpH else warpW
        val outH = if (steps % 2 == 1) warpW else warpH

        val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val wF = outW.toFloat()
        val hF = outH.toFloat()
        val dstPts = when (steps) {
            1 -> floatArrayOf(wF, 0f, wF, hF, 0f, hF, 0f, 0f)
            2 -> floatArrayOf(wF, hF, 0f, hF, 0f, 0f, wF, 0f)
            3 -> floatArrayOf(0f, hF, 0f, 0f, wF, 0f, wF, hF)
            else -> floatArrayOf(0f, 0f, wF, 0f, wF, hF, 0f, hF)
        }

        val matrix = Matrix()
        if (!matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
            val scaledFallback = rawBitmap.scale(warpW, warpH)
            if (steps == 0) return scaledFallback
            val rotMatrix = Matrix().apply { postRotate((steps * 90).toFloat()) }
            val rotated = Bitmap.createBitmap(
                scaledFallback,
                0,
                0,
                scaledFallback.width,
                scaledFallback.height,
                rotMatrix,
                true,
            )
            if (rotated !== scaledFallback && scaledFallback !== rawBitmap && !scaledFallback.isRecycled) {
                scaledFallback.recycle()
            }
            return rotated
        }
        val out = createBitmap(outW, outH)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(rawBitmap, matrix, paint)
        return out
    }

    internal fun packFloatArrayLe(coords: FloatArray): ByteArray {
        val bytes = ByteArray(coords.size * 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(coords)
        return bytes
    }

    private fun DocumentQuad.toFfi(): FfiScannerQuad = FfiScannerQuad(
        tlX = topLeft.x,
        tlY = topLeft.y,
        trX = topRight.x,
        trY = topRight.y,
        brX = bottomRight.x,
        brY = bottomRight.y,
        blX = bottomLeft.x,
        blY = bottomLeft.y,
    )

    private fun FfiScannerQuad.toDomain(): DocumentQuad = DocumentQuad(
        topLeft = NormalizedPoint(tlX, tlY),
        topRight = NormalizedPoint(trX, trY),
        bottomRight = NormalizedPoint(brX, brY),
        bottomLeft = NormalizedPoint(blX, blY),
    )

    private fun ScanFilterPreset.toFfi(): FfiScanFilterKind = when (this) {
        ScanFilterPreset.ORIGINAL -> FfiScanFilterKind.ORIGINAL
        ScanFilterPreset.ENHANCED_COLOR -> FfiScanFilterKind.ENHANCED_COLOR
        ScanFilterPreset.BW_DOCUMENT -> FfiScanFilterKind.BW_DOCUMENT
        ScanFilterPreset.GRAYSCALE -> FfiScanFilterKind.GRAYSCALE
        ScanFilterPreset.WHITEBOARD -> FfiScanFilterKind.WHITEBOARD
        ScanFilterPreset.WARM_PAPER -> FfiScanFilterKind.WARM_PAPER
    }
}
