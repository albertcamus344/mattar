package com.mattar.app.features.create.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * On-device LiteRT (TFLite) document corner detector powered by DocAligner FastViT-T8 BiFPN (FP32, pure XNNPACK).
 *
 * Model I/O contract (verified against assets/models/docaligner_fastvit_t8.tflite):
 * - Input:  [1, 256, 256, 3] NHWC float32, RGB normalized to [0, 1] (`pixel / 255f`).
 * - Output: [1, 128, 128, 4] NHWC float32, 4 corner heatmaps in clockwise order (TL, TR, BR, BL).
 *
 * Corner decoding uses per-channel argmax + 5x5 local soft-argmax (weighted centroid) for
 * sub-pixel accuracy without thresholding on raw peak magnitude alone. Falls back
 * to [DocumentEdgeDetector] if the LiteRT native runtime is unavailable (e.g., host JVM tests).
 */
class LitertDocumentDetector(
    private val context: Context,
    private val assetPath: String = DEFAULT_MODEL_ASSET_PATH,
    private val numThreads: Int = 4,
) : AutoCloseable {
    data class HeatmapDecodeResult(
        val quad: DocumentQuad,
        val confidence: Float,
        val minPeak: Float,
        val meanPeak: Float,
        val valid: Boolean,
    )

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private var loadAttempted = false
    private var closed = false

    @Volatile
    var isModelReady: Boolean = false
        private set

    // Reusable buffers guarded by [lock] to avoid per-frame GC churn during live ImageAnalysis.
    private val inputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(1 * INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())
    private val inputFloatBuffer = inputBuffer.asFloatBuffer()
    private val inputFloats = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
    private val outputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(1 * HEATMAP_SIZE * HEATMAP_SIZE * 4 * 4)
            .order(ByteOrder.nativeOrder())
    private val heatmapFloats = FloatArray(HEATMAP_SIZE * HEATMAP_SIZE * 4)
    private val lumaGrid = ByteArray(LUMA_MAX_DIM * LUMA_MAX_DIM)
    private var lumaGridW: Int = HEATMAP_SIZE
    private var lumaGridH: Int = HEATMAP_SIZE
    private val inputSxLut = IntArray(INPUT_SIZE)
    private val inputSyLut = IntArray(INPUT_SIZE)
    private val lumaSxLut = IntArray(LUMA_MAX_DIM)
    private val lumaSyLut = IntArray(LUMA_MAX_DIM)

    private fun ensureInterpreterLocked(): Interpreter? {
        if (closed) return null
        if (loadAttempted) return interpreter
        loadAttempted = true
        try {
            val interp = ScannerMlUtils.createLitertInterpreter(context, assetPath, numThreads, TAG) ?: return null
            interpreter = interp
            isModelReady = true
            Log.i(TAG, "Loaded LiteRT DocAligner model from $assetPath (threads=$numThreads)")
            return interp
        } catch (t: Throwable) {
            // Expected on Robolectric/JVM host unit tests where LiteRT JNI libs are absent.
            Log.w(TAG, "LiteRT DocAligner unavailable; falling back to heuristic detector: ${t.message}")
            isModelReady = false
            return null
        }
    }

    /**
     * Detects document corners directly from a CameraX [ImageProxy] (YUV_420_888), accounting for
     * sensor rotation so the returned normalized quad aligns with the upright viewfinder.
     */
    fun detectFromImageProxy(image: ImageProxy): PageDetectionResult =
        detectFromImageProxyInternal(
            image = image,
            useNativeFusion = true,
            inferenceOverride = null,
        )

    internal fun detectFromImageProxyForTest(
        image: ImageProxy,
        decodedOverride: HeatmapDecodeResult?,
        useNativeFusion: Boolean = false,
    ): PageDetectionResult = detectFromImageProxyInternal(
        image = image,
        useNativeFusion = useNativeFusion,
        inferenceOverride = { decodedOverride },
    )

    private fun detectFromImageProxyInternal(
        image: ImageProxy,
        useNativeFusion: Boolean,
        inferenceOverride: (() -> HeatmapDecodeResult?)?,
    ): PageDetectionResult {
        val srcW = image.width
        val srcH = image.height
        if (srcW < 32 || srcH < 32 || image.planes.isEmpty()) {
            return PageDetectionResult(DocumentQuad.DEFAULT_INSET, 0f, false)
        }

        val crop = resolveCropRect(srcW, srcH, image.cropRect)
        val cropW = crop.width()
        val cropH = crop.height()
        if (cropW < 32 || cropH < 32) {
            return PageDetectionResult(DocumentQuad.DEFAULT_INSET, 0f, false)
        }

        val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
        val rotatedDims = (rotation == 90 || rotation == 270)
        val uprightW = if (rotatedDims) cropH else cropW
        val uprightH = if (rotatedDims) cropW else cropH

        val decoded: HeatmapDecodeResult?
        val nativeLuma: ByteArray
        val lw: Int
        val lh: Int
        synchronized(lock) {
            if (closed && inferenceOverride == null) {
                return DocumentEdgeDetector.detectFromImageProxy(image)
            }
            val interp = if (inferenceOverride == null) ensureInterpreterLocked() else null
            if (inferenceOverride != null) {
                fillInputFromImageProxyLocked(image, srcW, srcH, crop, rotation, uprightW, uprightH)
                decoded = inferenceOverride()
            } else if (interp != null) {
                fillInputFromImageProxyLocked(image, srcW, srcH, crop, rotation, uprightW, uprightH)
                decoded = runInferenceLocked(interp)
            } else {
                fillLumaOnlyFromImageProxyLocked(image, srcW, srcH, crop, rotation, uprightW, uprightH)
                decoded = null
            }
            lw = lumaGridW
            lh = lumaGridH
            // Copy only the compact <= 57.6 KB luma grid before releasing [lock] so live fusion,
            // sharpness, contrast, and fingerprinting run lock-free without aliasing [lumaGrid].
            nativeLuma = lumaGrid.copyOf(lw * lh)
        }

        val mlQuad = decoded?.takeIf { it.valid }?.quad
        val mlConf = decoded?.takeIf { it.valid }?.confidence ?: 0f
        val quadForSharpness = mlQuad ?: DocumentQuad.DEFAULT_INSET
        val nativeFusion = if (useNativeFusion) {
            NativeScannerBridge.detectPageQuadWithSharpness(
                luma = nativeLuma,
                width = lw,
                height = lh,
                mlQuad = mlQuad,
                mlConfidence = mlConf,
                sharpnessQuad = quadForSharpness,
                uprightWidth = uprightW,
                uprightHeight = uprightH,
            )
        } else {
            null
        }
        val sharpness = nativeFusion?.sharpness
            ?: measureSharpnessJvm(nativeLuma, lw, lh, quadForSharpness)
        val fpPrimary = when {
            nativeFusion != null && nativeFusion.detected -> nativeFusion.quad
            mlQuad != null -> mlQuad
            else -> null
        }
        val fpSecondary = nativeFusion?.takeIf { it.detected && it.isDoublePage }?.secondaryQuad
        val interiorContrast = combineInteriorContrast(
            primary = measureInteriorContrast(
                nativeLuma,
                lw,
                lh,
                fpPrimary ?: quadForSharpness,
            ),
            secondary = fpSecondary?.let { sq ->
                measureInteriorContrast(nativeLuma, lw, lh, sq)
            },
        )
        val fingerprint = if (fpPrimary != null) {
            computePageInteriorFingerprint(nativeLuma, lw, lh, fpPrimary, fpSecondary)
        } else {
            null
        }

        if (nativeFusion != null) {
            if (nativeFusion.detected) {
                return nativeFusion.copy(
                    lumaFingerprint = fingerprint,
                    interiorContrast = interiorContrast,
                )
            }
            if (decoded != null && decoded.valid && decoded.confidence >= 0.62f) {
                return PageDetectionResult(
                    quad = decoded.quad,
                    confidence = decoded.confidence,
                    detected = true,
                    edgeStrength = (decoded.meanPeak * 6f).coerceIn(0f, 1f),
                    statusHint = ScannerStatusHint.SCANNING.fallbackText,
                    sharpness = sharpness,
                    uprightWidth = uprightW,
                    uprightHeight = uprightH,
                    lumaFingerprint = fingerprint,
                    interiorContrast = interiorContrast,
                    statusHintKind = ScannerStatusHint.SCANNING,
                )
            }
            return nativeFusion.copy(
                lumaFingerprint = fingerprint,
                interiorContrast = interiorContrast,
            )
        }

        if (decoded == null || !decoded.valid || decoded.confidence < MIN_LIVE_CONFIDENCE) {
            // Unified mode-free fallback on the already-extracted upright luma snapshot
            val (snapLuma, fallbackLumaW, fallbackLumaH) = downsampleLumaToIntGrid(
                src = nativeLuma,
                srcW = lw,
                srcH = lh,
                maxDim = DocumentEdgeDetector.WORK_MAX_DIM,
            )
            val fallback = DocumentEdgeDetector.detectFallbackFromUprightLumaGrid(
                luma = snapLuma,
                width = fallbackLumaW,
                height = fallbackLumaH,
                uprightWidth = uprightW,
                uprightHeight = uprightH,
            )
            if (fallback != null) {
                val fallbackFp = if (fallback.detected && fallback.lumaFingerprint == null) {
                    computePageInteriorFingerprint(
                        luma = nativeLuma,
                        w = lw,
                        h = lh,
                        primaryQuad = fallback.quad,
                        secondaryQuad = fallback.takeIf { it.isDoublePage }?.secondaryQuad,
                    )
                } else {
                    fallback.lumaFingerprint
                }
                return fallback.copy(lumaFingerprint = fallbackFp)
            }
            return PageDetectionResult(
                quad = DocumentQuad.DEFAULT_INSET,
                confidence = decoded?.confidence ?: 0f,
                detected = false,
                edgeStrength = decoded?.meanPeak ?: 0f,
                statusHint = ScannerStatusHint.POSITION_PAGE.fallbackText,
                sharpness = sharpness,
                uprightWidth = uprightW,
                uprightHeight = uprightH,
                interiorContrast = interiorContrast,
                statusHintKind = ScannerStatusHint.POSITION_PAGE,
            )
        }

        val area = decoded.quad.area()
        val hintKind = when {
            area < 0.16f -> ScannerStatusHint.MOVE_CLOSER_DOCUMENT
            decoded.confidence < 0.55f -> ScannerStatusHint.ALIGN_FOUR_CORNERS
            else -> ScannerStatusHint.PAGE_DETECTED_HOLD_STEADY
        }
        return PageDetectionResult(
            quad = decoded.quad,
            confidence = decoded.confidence,
            detected = true,
            edgeStrength = (decoded.meanPeak * 6f).coerceIn(0f, 1f),
            statusHint = hintKind.fallbackText,
            sharpness = sharpness,
            uprightWidth = uprightW,
            uprightHeight = uprightH,
            lumaFingerprint = fingerprint,
            interiorContrast = interiorContrast,
            statusHintKind = hintKind,
        )
    }

    /**
     * Detects document corners on a captured or imported [Bitmap].
     * Falls back to [DocumentEdgeDetector.detectFromBitmap] if LiteRT is unavailable or
     * returns an invalid quad (e.g., synthetic test bitmaps).
     */
    fun detectFromBitmap(bitmap: Bitmap): PageDetectionResult {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 32 || srcH < 32) {
            return PageDetectionResult(DocumentQuad.DEFAULT_INSET, 0f, false)
        }

        val hasInterpreter = synchronized(lock) {
            if (closed) {
                val docFallback = DocumentEdgeDetector.detectFromBitmap(bitmap)
                if (docFallback.detected) return docFallback
                return DocumentEdgeDetector.detectBookFromBitmap(bitmap, twoPageSpread = false)
            }
            ensureInterpreterLocked() != null
        }

        // Build one 640 px luma pyramid (and 256x256 RGB pixels when TFLite is loaded) outside
        // [lock] so live ImageAnalysis never stalls while post-capture bitmaps are scaled.
        val pyramid = NativeScannerBridge.prepareBitmapPyramid(
            bitmap = bitmap,
            maxLongEdge = 640,
            rgbInputSize = if (hasInterpreter) INPUT_SIZE else 0,
        ) ?: run {
            val docFallback = DocumentEdgeDetector.detectFromBitmap(bitmap)
            if (docFallback.detected) return docFallback
            return DocumentEdgeDetector.detectBookFromBitmap(bitmap, twoPageSpread = false)
        }
        val preparedLuma = pyramid.luma
        val (nativeLuma, lw, lh) = downsampleLumaByteGrid(
            src = preparedLuma.luma,
            srcW = preparedLuma.width,
            srcH = preparedLuma.height,
            maxDim = LUMA_MAX_DIM,
        )
        val localRgbFloats = pyramid.rgbPixels256?.let { rgbPixels ->
            FloatArray(INPUT_SIZE * INPUT_SIZE * 3).also { out ->
                val inv255 = 1f / 255f
                var dst = 0
                for (i in 0 until INPUT_SIZE * INPUT_SIZE) {
                    val px = rgbPixels[i]
                    out[dst++] = ((px shr 16) and 0xFF) * inv255
                    out[dst++] = ((px shr 8) and 0xFF) * inv255
                    out[dst++] = (px and 0xFF) * inv255
                }
            }
        }

        val decoded: HeatmapDecodeResult? = if (localRgbFloats != null) {
            synchronized(lock) {
                if (closed) {
                    null
                } else {
                    val interp = ensureInterpreterLocked()
                    if (interp != null) {
                        inputFloatBuffer.rewind()
                        inputFloatBuffer.put(localRgbFloats)
                        inputBuffer.rewind()
                        runInferenceLocked(interp)
                    } else {
                        null
                    }
                }
            }
        } else {
            null
        }

        val mlQuad = decoded?.takeIf { it.valid }?.quad
        val mlConf = decoded?.takeIf { it.valid }?.confidence ?: 0f
        val quadForSharpness = mlQuad ?: DocumentQuad.DEFAULT_INSET
        val nativeFusion = NativeScannerBridge.detectPageQuadWithSharpness(
            luma = nativeLuma,
            width = lw,
            height = lh,
            mlQuad = mlQuad,
            mlConfidence = mlConf,
            sharpnessQuad = quadForSharpness,
            uprightWidth = srcW,
            uprightHeight = srcH,
        )
        val sharpness = nativeFusion?.sharpness
            ?: measureSharpnessJvm(nativeLuma, lw, lh, quadForSharpness)
        val fpPrimary = when {
            nativeFusion != null && nativeFusion.detected -> nativeFusion.quad
            mlQuad != null -> mlQuad
            else -> null
        }
        val fpSecondary = nativeFusion?.takeIf { it.detected && it.isDoublePage }?.secondaryQuad
        val interiorContrast = combineInteriorContrast(
            primary = measureInteriorContrast(
                nativeLuma,
                lw,
                lh,
                fpPrimary ?: quadForSharpness,
            ),
            secondary = fpSecondary?.let { sq ->
                measureInteriorContrast(nativeLuma, lw, lh, sq)
            },
        )

        if (nativeFusion != null && nativeFusion.detected) {
            val refinedPrimary = NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, nativeFusion.quad)
            val refinedSecondary = nativeFusion.secondaryQuad?.let { sq ->
                NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, sq)
            }
            return nativeFusion.copy(
                quad = refinedPrimary,
                secondaryQuad = refinedSecondary,
                isDoublePage = nativeFusion.isDoublePage && refinedSecondary != null,
                interiorContrast = interiorContrast,
            )
        }

        if (decoded != null && decoded.valid && decoded.confidence >= MIN_STILL_CONFIDENCE) {
            val refined = NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, decoded.quad)
            return PageDetectionResult(
                quad = refined,
                confidence = decoded.confidence,
                detected = true,
                edgeStrength = (decoded.meanPeak * 6f).coerceIn(0f, 1f),
                statusHint = ScannerStatusHint.PAGE_DETECTED.fallbackText,
                sharpness = sharpness,
                uprightWidth = srcW,
                uprightHeight = srcH,
                interiorContrast = interiorContrast,
                statusHintKind = ScannerStatusHint.PAGE_DETECTED,
            )
        }
        val docFallback = DocumentEdgeDetector.detectFromBitmap(bitmap)
        if (docFallback.detected) {
            val refined = NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, docFallback.quad)
            return docFallback.copy(quad = refined)
        }
        val bookFallback = DocumentEdgeDetector.detectBookFromBitmap(bitmap, twoPageSpread = false)
        if (bookFallback.detected) {
            val refinedPrimary = NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, bookFallback.quad)
            val refinedSecondary = bookFallback.secondaryQuad?.let { sq ->
                NativeScannerBridge.refineQuadHighResFromLuma(preparedLuma, sq)
            }
            return bookFallback.copy(
                quad = refinedPrimary,
                secondaryQuad = refinedSecondary,
                isDoublePage = bookFallback.isDoublePage && refinedSecondary != null,
            )
        }
        return bookFallback
    }

    private fun runInferenceLocked(interp: Interpreter): HeatmapDecodeResult? {
        return try {
            inputBuffer.rewind()
            outputBuffer.rewind()
            interp.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            outputBuffer.asFloatBuffer().get(heatmapFloats)
            decodeCornerHeatmaps(heatmapFloats, HEATMAP_SIZE, HEATMAP_SIZE, REFINE_RADIUS)
        } catch (t: Throwable) {
            Log.e(TAG, "DocAligner inference error: ${t.message}")
            null
        }
    }

    internal fun sampleCroppedLumaForTest(image: ImageProxy): Triple<ByteArray, Int, Int>? {
        val srcW = image.width
        val srcH = image.height
        if (srcW < 32 || srcH < 32 || image.planes.isEmpty()) return null
        val crop = resolveCropRect(srcW, srcH, image.cropRect)
        val cropW = crop.width()
        val cropH = crop.height()
        if (cropW < 32 || cropH < 32) return null
        val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
        val rotatedDims = (rotation == 90 || rotation == 270)
        val uprightW = if (rotatedDims) cropH else cropW
        val uprightH = if (rotatedDims) cropW else cropH
        synchronized(lock) {
            fillInputFromImageProxyLocked(image, srcW, srcH, crop, rotation, uprightW, uprightH)
            return Triple(lumaGrid.copyOf(lumaGridW * lumaGridH), lumaGridW, lumaGridH)
        }
    }

    private fun fillInputFromImageProxyLocked(
        image: ImageProxy,
        srcW: Int,
        srcH: Int,
        crop: Rect,
        rotation: Int,
        uprightW: Int,
        uprightH: Int,
    ) {
        val planes = image.planes
        val yPlane = planes[0]
        val yBuf = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yLimit = yBuf.limit()

        val hasChromaPlanes = planes.size >= 3
        val uPlane = if (hasChromaPlanes) planes[1] else null
        val vPlane = if (hasChromaPlanes) planes[2] else null
        val uBuf = uPlane?.buffer
        val vBuf = vPlane?.buffer
        val uRowStride = uPlane?.rowStride ?: 0
        val uPixelStride = uPlane?.pixelStride ?: 0
        val vRowStride = vPlane?.rowStride ?: 0
        val vPixelStride = vPlane?.pixelStride ?: 0
        val uLimit = uBuf?.limit() ?: 0
        val vLimit = vBuf?.limit() ?: 0
        val hasChroma = hasChromaPlanes && uBuf != null && vBuf != null && uLimit > 0 && vLimit > 0

        val scale = LUMA_MAX_DIM.toFloat() / max(uprightW, uprightH).toFloat()
        val lw = (uprightW * scale).toInt().coerceIn(64, LUMA_MAX_DIM)
        val lh = (uprightH * scale).toInt().coerceIn(64, LUMA_MAX_DIM)
        lumaGridW = lw
        lumaGridH = lh

        extractYuvToRgbFloatsAndLuma(
            yBuffer = yBuf,
            yLimit = yLimit,
            yRowStride = yRowStride,
            yPixelStride = yPixelStride,
            uBuffer = if (hasChroma) uBuf else null,
            uLimit = uLimit,
            uRowStride = uRowStride,
            uPixelStride = uPixelStride,
            vBuffer = if (hasChroma) vBuf else null,
            vLimit = vLimit,
            vRowStride = vRowStride,
            vPixelStride = vPixelStride,
            srcW = srcW,
            srcH = srcH,
            rotation = rotation,
            outRgbFloats = inputFloats,
            outLuma = lumaGrid,
            lumaW = lw,
            lumaH = lh,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropRight = crop.right,
            cropBottom = crop.bottom,
            inputSxLut = inputSxLut,
            inputSyLut = inputSyLut,
            lumaSxLut = lumaSxLut,
            lumaSyLut = lumaSyLut,
        )

        inputFloatBuffer.rewind()
        inputFloatBuffer.put(inputFloats)
        inputBuffer.rewind()
    }

    private fun fillLumaOnlyFromImageProxyLocked(
        image: ImageProxy,
        srcW: Int,
        srcH: Int,
        crop: Rect,
        rotation: Int,
        uprightW: Int,
        uprightH: Int,
    ) {
        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yLimit = yBuf.limit()

        val scale = LUMA_MAX_DIM.toFloat() / max(uprightW, uprightH).toFloat()
        val lw = (uprightW * scale).toInt().coerceIn(64, LUMA_MAX_DIM)
        val lh = (uprightH * scale).toInt().coerceIn(64, LUMA_MAX_DIM)
        lumaGridW = lw
        lumaGridH = lh

        extractUprightLumaGrid(
            yBuffer = yBuf,
            yLimit = yLimit,
            yRowStride = yRowStride,
            yPixelStride = yPixelStride,
            srcW = srcW,
            srcH = srcH,
            rotation = rotation,
            outLuma = lumaGrid,
            lumaW = lw,
            lumaH = lh,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropRight = crop.right,
            cropBottom = crop.bottom,
            lumaSxLut = lumaSxLut,
            lumaSyLut = lumaSyLut,
        )
    }

    private fun measureInteriorContrast(luma: ByteArray, w: Int, h: Int, quad: DocumentQuad): Float =
        ScannerMlUtils.computeInteriorContrast(luma, w, h, quad)

    /**
     * Combines primary-page and second-book-page interior contrast with a max so a faint
     * facing page can never drag the auto-capture contrast gate below its threshold.
     */
    private fun combineInteriorContrast(primary: Float, secondary: Float?): Float {
        val primaryValue = primary.takeIf { it.isFinite() }
        val secondaryValue = secondary?.takeIf { it.isFinite() }
        return when {
            primaryValue != null && secondaryValue != null -> max(primaryValue, secondaryValue)
            primaryValue != null -> primaryValue
            secondaryValue != null -> secondaryValue
            else -> Float.NaN
        }
    }

    private fun measureSharpnessJvm(luma: ByteArray, w: Int, h: Int, quad: DocumentQuad): Float =
        ScannerMlUtils.computeLumaSharpness(luma, w, h, quad)

    override fun close() {
        synchronized(lock) {
            closed = true
            isModelReady = false
            try {
                interpreter?.close()
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "Failed to close document detector interpreter", e) }
            }
            interpreter = null
        }
    }

    /**
     * Computes a 20x20 high-pass interior ink fingerprint (`x - mean3x3(x)`) sampled strictly
     * inside `[0.14..0.86]^2` of the detected page quad(s).
     *
     * High-pass filtering removes the shared low-frequency book-page template (white margins,
     * illumination gradient, header band) so different pages of the same textbook correlate near
     * `0.0..0.20`, while the same page correlates at `0.65..0.95` under ±1 cell shift-tolerant ZNCC.
     */
    private fun computePageInteriorFingerprint(
        luma: ByteArray,
        w: Int,
        h: Int,
        primaryQuad: DocumentQuad,
        secondaryQuad: DocumentQuad?,
    ): FloatArray? {
        val sampleGrid = FP_GRID + 2 // 22x22 -> 3x3 high-pass -> 20x20 interior
        val raw = FloatArray(sampleGrid * sampleGrid)

        fun sampleBilinear(nx: Float, ny: Float): Float {
            val fx = (nx.coerceIn(0f, 1f) * (w - 1))
            val fy = (ny.coerceIn(0f, 1f) * (h - 1))
            val x0 = fx.toInt().coerceIn(0, w - 1)
            val y0 = fy.toInt().coerceIn(0, h - 1)
            val x1 = (x0 + 1).coerceAtMost(w - 1)
            val y1 = (y0 + 1).coerceAtMost(h - 1)
            val wx = fx - x0
            val wy = fy - y0
            val v00 = (luma[y0 * w + x0].toInt() and 0xFF).toFloat()
            val v10 = (luma[y0 * w + x1].toInt() and 0xFF).toFloat()
            val v01 = (luma[y1 * w + x0].toInt() and 0xFF).toFloat()
            val v11 = (luma[y1 * w + x1].toInt() and 0xFF).toFloat()
            val top = v00 + (v10 - v00) * wx
            val bot = v01 + (v11 - v01) * wx
            return top + (bot - top) * wy
        }

        fun sampleInQuad(q: DocumentQuad, u: Float, v: Float): Float {
            val lx = q.topLeft.x + (q.bottomLeft.x - q.topLeft.x) * v
            val ly = q.topLeft.y + (q.bottomLeft.y - q.topLeft.y) * v
            val rx = q.topRight.x + (q.bottomRight.x - q.topRight.x) * v
            val ry = q.topRight.y + (q.bottomRight.y - q.topRight.y) * v
            return sampleBilinear(lx + (rx - lx) * u, ly + (ry - ly) * u)
        }

        for (gy in 0 until sampleGrid) {
            val v = 0.14f + 0.72f * (gy.toFloat() / (sampleGrid - 1))
            for (gx in 0 until sampleGrid) {
                val sample = if (secondaryQuad != null) {
                    val half = sampleGrid / 2
                    if (gx < half) {
                        val u = 0.14f + 0.72f * (gx.toFloat() / (half - 1))
                        sampleInQuad(primaryQuad, u, v)
                    } else {
                        val u = 0.14f + 0.72f * ((gx - half).toFloat() / (half - 1))
                        sampleInQuad(secondaryQuad, u, v)
                    }
                } else {
                    val u = 0.14f + 0.72f * (gx.toFloat() / (sampleGrid - 1))
                    sampleInQuad(primaryQuad, u, v)
                }
                raw[gy * sampleGrid + gx] = sample
            }
        }

        val fp = FloatArray(FP_GRID * FP_GRID)
        var sum = 0.0
        for (y in 0 until FP_GRID) {
            val ry = y + 1
            for (x in 0 until FP_GRID) {
                val rx = x + 1
                val mean3 = (
                    raw[(ry - 1) * sampleGrid + (rx - 1)] +
                        raw[(ry - 1) * sampleGrid + rx] +
                        raw[(ry - 1) * sampleGrid + (rx + 1)] +
                        raw[ry * sampleGrid + (rx - 1)] +
                        raw[ry * sampleGrid + rx] +
                        raw[ry * sampleGrid + (rx + 1)] +
                        raw[(ry + 1) * sampleGrid + (rx - 1)] +
                        raw[(ry + 1) * sampleGrid + rx] +
                        raw[(ry + 1) * sampleGrid + (rx + 1)]
                ) / 9f
                val hp = raw[ry * sampleGrid + rx] - mean3
                fp[y * FP_GRID + x] = hp
                sum += hp.toDouble()
            }
        }

        val mean = (sum / fp.size).toFloat()
        var normSq = 0.0
        for (i in fp.indices) {
            val d = fp[i] - mean
            fp[i] = d
            normSq += (d * d).toDouble()
        }
        val std = kotlin.math.sqrt(normSq / fp.size).toFloat()
        if (std < 1.2f) return null
        val invNorm = (1.0 / kotlin.math.sqrt(normSq)).toFloat()
        for (i in fp.indices) {
            fp[i] *= invNorm
        }
        return fp
    }

    companion object {
        private const val TAG = "LitertDocumentDetector"
        const val DEFAULT_MODEL_ASSET_PATH = "models/docaligner_fastvit_t8.tflite"
        const val INPUT_SIZE = 256
        const val HEATMAP_SIZE = 128
        const val LUMA_MAX_DIM = 240
        const val FP_GRID = 20
        const val REFINE_RADIUS = 2

        private const val MIN_PEAK_VALUE = 0.0055f
        private const val MIN_LIVE_CONFIDENCE = 0.34f
        private const val MIN_STILL_CONFIDENCE = 0.32f

        internal fun downsampleLumaByteGrid(
            src: ByteArray,
            srcW: Int,
            srcH: Int,
            maxDim: Int = LUMA_MAX_DIM,
        ): Triple<ByteArray, Int, Int> {
            val longEdge = max(srcW, srcH)
            val scale = if (longEdge > maxDim) maxDim.toFloat() / longEdge.toFloat() else 1f
            val minW = min(srcW, 64)
            val minH = min(srcH, 64)
            val dstW = (srcW * scale).toInt().coerceIn(minW, maxDim)
            val dstH = (srcH * scale).toInt().coerceIn(minH, maxDim)
            if (dstW == srcW && dstH == srcH) {
                return Triple(src, dstW, dstH)
            }
            val out = ByteArray(dstW * dstH)
            val sxLut = IntArray(dstW) { x ->
                (((x + 0.5f) / dstW) * srcW).toInt().coerceIn(0, srcW - 1)
            }
            for (y in 0 until dstH) {
                val sy = (((y + 0.5f) / dstH) * srcH).toInt().coerceIn(0, srcH - 1)
                val srcRow = sy * srcW
                val dstRow = y * dstW
                for (x in 0 until dstW) {
                    out[dstRow + x] = src[srcRow + sxLut[x]]
                }
            }
            return Triple(out, dstW, dstH)
        }

        internal fun downsampleLumaToIntGrid(
            src: ByteArray,
            srcW: Int,
            srcH: Int,
            maxDim: Int = DocumentEdgeDetector.WORK_MAX_DIM,
        ): Triple<IntArray, Int, Int> {
            val scale = maxDim.toFloat() / max(srcW, srcH).toFloat()
            val dstW = (srcW * scale).toInt().coerceIn(48, maxDim)
            val dstH = (srcH * scale).toInt().coerceIn(48, maxDim)
            val out = IntArray(dstW * dstH)
            if (dstW == srcW && dstH == srcH) {
                for (i in out.indices) {
                    out[i] = src[i].toInt() and 0xFF
                }
                return Triple(out, dstW, dstH)
            }
            val sxLut = IntArray(dstW) { x ->
                (((x + 0.5f) / dstW) * srcW).toInt().coerceIn(0, srcW - 1)
            }
            for (y in 0 until dstH) {
                val sy = (((y + 0.5f) / dstH) * srcH).toInt().coerceIn(0, srcH - 1)
                val srcRow = sy * srcW
                val dstRow = y * dstW
                for (x in 0 until dstW) {
                    out[dstRow + x] = src[srcRow + sxLut[x]].toInt() and 0xFF
                }
            }
            return Triple(out, dstW, dstH)
        }

        internal fun resolveCropRect(srcW: Int, srcH: Int, rawCrop: Rect?): Rect {
            if (srcW <= 0 || srcH <= 0) return Rect(0, 0, 0, 0)
            if (rawCrop == null || rawCrop.isEmpty) return Rect(0, 0, srcW, srcH)
            val left = rawCrop.left.coerceIn(0, srcW - 1)
            val top = rawCrop.top.coerceIn(0, srcH - 1)
            val right = rawCrop.right.coerceIn(left + 1, srcW)
            val bottom = rawCrop.bottom.coerceIn(top + 1, srcH)
            return Rect(left, top, right, bottom)
        }

        /**
         * Direct [ByteBuffer]-backed YUV_420_888 to normalized RGB [FloatArray]
         * (`[INPUT_SIZE, INPUT_SIZE, 3]`) and upright luma grid (`[lumaW * lumaH]`) converter
         * with hoisted 1D rotation LUTs and zero full-plane heap copies.
         */
        internal fun extractYuvToRgbFloatsAndLuma(
            yBuffer: ByteBuffer,
            yLimit: Int,
            yRowStride: Int,
            yPixelStride: Int,
            uBuffer: ByteBuffer?,
            uLimit: Int,
            uRowStride: Int,
            uPixelStride: Int,
            vBuffer: ByteBuffer?,
            vLimit: Int,
            vRowStride: Int,
            vPixelStride: Int,
            srcW: Int,
            srcH: Int,
            rotation: Int,
            outRgbFloats: FloatArray,
            outLuma: ByteArray,
            lumaW: Int,
            lumaH: Int,
            cropLeft: Int = 0,
            cropTop: Int = 0,
            cropRight: Int = srcW,
            cropBottom: Int = srcH,
            inputSxLut: IntArray = IntArray(INPUT_SIZE),
            inputSyLut: IntArray = IntArray(INPUT_SIZE),
            lumaSxLut: IntArray = IntArray(max(lumaW, lumaH)),
            lumaSyLut: IntArray = IntArray(max(lumaW, lumaH)),
        ) {
            val effYLimit = yLimit.coerceIn(0, yBuffer.limit())
            val effULimit = if (uBuffer != null) uLimit.coerceIn(0, uBuffer.limit()) else 0
            val effVLimit = if (vBuffer != null) vLimit.coerceIn(0, vBuffer.limit()) else 0
            val cropW = (cropRight - cropLeft).coerceAtLeast(1)
            val cropH = (cropBottom - cropTop).coerceAtLeast(1)
            val maxCropX = (cropRight - 1).coerceAtLeast(cropLeft)
            val maxCropY = (cropBottom - 1).coerceAtLeast(cropTop)
            val halfSrcW = (srcW + 1) / 2
            val halfSrcH = (srcH + 1) / 2
            val hasChroma = uBuffer != null && vBuffer != null && effULimit > 0 && effVLimit > 0
            val inv255 = 1f / 255f
            val rotated90or270 = (rotation == 90 || rotation == 270)

            // Hoist 1D rotation coordinate transforms for the 256x256 ML input tensor.
            when (rotation) {
                90 -> {
                    for (uy in 0 until INPUT_SIZE) {
                        inputSxLut[uy] = (cropLeft + (((uy + 0.5f) / INPUT_SIZE) * cropW).toInt()).coerceIn(cropLeft, maxCropX)
                    }
                    for (ux in 0 until INPUT_SIZE) {
                        inputSyLut[ux] = (cropTop + ((1f - (ux + 0.5f) / INPUT_SIZE) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                    }
                }
                180 -> {
                    for (ux in 0 until INPUT_SIZE) {
                        inputSxLut[ux] = (cropLeft + ((1f - (ux + 0.5f) / INPUT_SIZE) * cropW).toInt()).coerceIn(cropLeft, maxCropX)
                    }
                    for (uy in 0 until INPUT_SIZE) {
                        inputSyLut[uy] = (cropTop + ((1f - (uy + 0.5f) / INPUT_SIZE) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                    }
                }
                270 -> {
                    for (uy in 0 until INPUT_SIZE) {
                        inputSxLut[uy] = (cropLeft + ((1f - (uy + 0.5f) / INPUT_SIZE) * cropW).toInt()).coerceIn(cropLeft, maxCropX)
                    }
                    for (ux in 0 until INPUT_SIZE) {
                        inputSyLut[ux] = (cropTop + (((ux + 0.5f) / INPUT_SIZE) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                    }
                }
                else -> {
                    for (ux in 0 until INPUT_SIZE) {
                        inputSxLut[ux] = (cropLeft + (((ux + 0.5f) / INPUT_SIZE) * cropW).toInt()).coerceIn(cropLeft, maxCropX)
                    }
                    for (uy in 0 until INPUT_SIZE) {
                        inputSyLut[uy] = (cropTop + (((uy + 0.5f) / INPUT_SIZE) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                    }
                }
            }

            var outIdx = 0
            if (rotated90or270) {
                for (uy in 0 until INPUT_SIZE) {
                    val sx = inputSxLut[uy]
                    val sxYOff = sx * yPixelStride
                    val cx = (sx shr 1).coerceAtMost(halfSrcW - 1)
                    val cxUOff = cx * uPixelStride
                    val cxVOff = cx * vPixelStride
                    if (hasChroma) {
                        val uBuf = uBuffer
                        val vBuf = vBuffer
                        for (ux in 0 until INPUT_SIZE) {
                            val sy = inputSyLut[ux]
                            val yIdx = sy * yRowStride + sxYOff
                            val yVal = if (yIdx in 0 until effYLimit) (yBuffer.get(yIdx).toInt() and 0xFF) else 0
                            val cy = (sy shr 1).coerceAtMost(halfSrcH - 1)
                            val uIdx = cy * uRowStride + cxUOff
                            val vIdx = cy * vRowStride + cxVOff
                            val uVal = if (uIdx in 0 until effULimit) (uBuf.get(uIdx).toInt() and 0xFF) - 128 else 0
                            val vVal = if (vIdx in 0 until effVLimit) (vBuf.get(vIdx).toInt() and 0xFF) - 128 else 0

                            val r = (yVal + ((359 * vVal) shr 8)).coerceIn(0, 255)
                            val g = (yVal - ((88 * uVal + 183 * vVal) shr 8)).coerceIn(0, 255)
                            val b = (yVal + ((454 * uVal) shr 8)).coerceIn(0, 255)
                            outRgbFloats[outIdx++] = r * inv255
                            outRgbFloats[outIdx++] = g * inv255
                            outRgbFloats[outIdx++] = b * inv255
                        }
                    } else {
                        for (ux in 0 until INPUT_SIZE) {
                            val sy = inputSyLut[ux]
                            val yIdx = sy * yRowStride + sxYOff
                            val yVal = if (yIdx in 0 until effYLimit) (yBuffer.get(yIdx).toInt() and 0xFF) else 0
                            val yf = yVal * inv255
                            outRgbFloats[outIdx++] = yf
                            outRgbFloats[outIdx++] = yf
                            outRgbFloats[outIdx++] = yf
                        }
                    }
                }
            } else {
                for (uy in 0 until INPUT_SIZE) {
                    val sy = inputSyLut[uy]
                    val syYBase = sy * yRowStride
                    val cy = (sy shr 1).coerceAtMost(halfSrcH - 1)
                    val cyUBase = cy * uRowStride
                    val cyVBase = cy * vRowStride
                    if (hasChroma) {
                        val uBuf = uBuffer
                        val vBuf = vBuffer
                        for (ux in 0 until INPUT_SIZE) {
                            val sx = inputSxLut[ux]
                            val yIdx = syYBase + sx * yPixelStride
                            val yVal = if (yIdx in 0 until effYLimit) (yBuffer.get(yIdx).toInt() and 0xFF) else 0
                            val cx = (sx shr 1).coerceAtMost(halfSrcW - 1)
                            val uIdx = cyUBase + cx * uPixelStride
                            val vIdx = cyVBase + cx * vPixelStride
                            val uVal = if (uIdx in 0 until effULimit) (uBuf.get(uIdx).toInt() and 0xFF) - 128 else 0
                            val vVal = if (vIdx in 0 until effVLimit) (vBuf.get(vIdx).toInt() and 0xFF) - 128 else 0

                            val r = (yVal + ((359 * vVal) shr 8)).coerceIn(0, 255)
                            val g = (yVal - ((88 * uVal + 183 * vVal) shr 8)).coerceIn(0, 255)
                            val b = (yVal + ((454 * uVal) shr 8)).coerceIn(0, 255)
                            outRgbFloats[outIdx++] = r * inv255
                            outRgbFloats[outIdx++] = g * inv255
                            outRgbFloats[outIdx++] = b * inv255
                        }
                    } else {
                        for (ux in 0 until INPUT_SIZE) {
                            val sx = inputSxLut[ux]
                            val yIdx = syYBase + sx * yPixelStride
                            val yVal = if (yIdx in 0 until effYLimit) (yBuffer.get(yIdx).toInt() and 0xFF) else 0
                            val yf = yVal * inv255
                            outRgbFloats[outIdx++] = yf
                            outRgbFloats[outIdx++] = yf
                            outRgbFloats[outIdx++] = yf
                        }
                    }
                }
            }

            extractUprightLumaGrid(
                yBuffer = yBuffer,
                yLimit = effYLimit,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outLuma = outLuma,
                lumaW = lumaW,
                lumaH = lumaH,
                cropLeft = cropLeft,
                cropTop = cropTop,
                cropRight = cropRight,
                cropBottom = cropBottom,
                lumaSxLut = lumaSxLut,
                lumaSyLut = lumaSyLut,
            )
        }

        /**
         * Array-backed YUV_420_888 convenience overload delegating to the [ByteBuffer] implementation.
         */
        internal fun extractYuvToRgbFloatsAndLuma(
            yBytes: ByteArray,
            yLimit: Int,
            yRowStride: Int,
            yPixelStride: Int,
            uBytes: ByteArray?,
            uLimit: Int,
            uRowStride: Int,
            uPixelStride: Int,
            vBytes: ByteArray?,
            vLimit: Int,
            vRowStride: Int,
            vPixelStride: Int,
            srcW: Int,
            srcH: Int,
            rotation: Int,
            outRgbFloats: FloatArray,
            outLuma: ByteArray,
            lumaW: Int,
            lumaH: Int,
            cropLeft: Int = 0,
            cropTop: Int = 0,
            cropRight: Int = srcW,
            cropBottom: Int = srcH,
            inputSxLut: IntArray = IntArray(INPUT_SIZE),
            inputSyLut: IntArray = IntArray(INPUT_SIZE),
            lumaSxLut: IntArray = IntArray(max(lumaW, lumaH)),
            lumaSyLut: IntArray = IntArray(max(lumaW, lumaH)),
        ) {
            extractYuvToRgbFloatsAndLuma(
                yBuffer = ByteBuffer.wrap(yBytes),
                yLimit = yLimit,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                uBuffer = uBytes?.let { ByteBuffer.wrap(it) },
                uLimit = uLimit,
                uRowStride = uRowStride,
                uPixelStride = uPixelStride,
                vBuffer = vBytes?.let { ByteBuffer.wrap(it) },
                vLimit = vLimit,
                vRowStride = vRowStride,
                vPixelStride = vPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outRgbFloats = outRgbFloats,
                outLuma = outLuma,
                lumaW = lumaW,
                lumaH = lumaH,
                cropLeft = cropLeft,
                cropTop = cropTop,
                cropRight = cropRight,
                cropBottom = cropBottom,
                inputSxLut = inputSxLut,
                inputSyLut = inputSyLut,
                lumaSxLut = lumaSxLut,
                lumaSyLut = lumaSyLut,
            )
        }

        internal fun extractUprightLumaGrid(
            yBuffer: ByteBuffer,
            yLimit: Int,
            yRowStride: Int,
            yPixelStride: Int,
            srcW: Int,
            srcH: Int,
            rotation: Int,
            outLuma: ByteArray,
            lumaW: Int,
            lumaH: Int,
            cropLeft: Int = 0,
            cropTop: Int = 0,
            cropRight: Int = srcW,
            cropBottom: Int = srcH,
            lumaSxLut: IntArray = IntArray(LUMA_MAX_DIM),
            lumaSyLut: IntArray = IntArray(LUMA_MAX_DIM),
        ) {
            val effYLimit = yLimit.coerceIn(0, yBuffer.limit())
            val cropW = (cropRight - cropLeft).coerceAtLeast(1)
            val cropH = (cropBottom - cropTop).coerceAtLeast(1)
            val maxCropX = (cropRight - 1).coerceIn(cropLeft, (srcW - 1).coerceAtLeast(0))
            val maxCropY = (cropBottom - 1).coerceIn(cropTop, (srcH - 1).coerceAtLeast(0))
            val rotated90or270 = (rotation == 90 || rotation == 270)

            // Hoist 1D rotation coordinate transforms for the aspect-preserving luma grid.
            when (rotation) {
                90 -> {
                    for (uy in 0 until lumaH) {
                        lumaSxLut[uy] = (cropLeft + (((uy + 0.5f) / lumaH) * cropW).toInt()).coerceIn(cropLeft, maxCropX) * yPixelStride
                    }
                    for (ux in 0 until lumaW) {
                        lumaSyLut[ux] = (cropTop + ((1f - (ux + 0.5f) / lumaW) * cropH).toInt()).coerceIn(cropTop, maxCropY) * yRowStride
                    }
                }
                180 -> {
                    for (ux in 0 until lumaW) {
                        lumaSxLut[ux] = (cropLeft + ((1f - (ux + 0.5f) / lumaW) * cropW).toInt()).coerceIn(cropLeft, maxCropX) * yPixelStride
                    }
                    for (uy in 0 until lumaH) {
                        lumaSyLut[uy] = (cropTop + ((1f - (uy + 0.5f) / lumaH) * cropH).toInt()).coerceIn(cropTop, maxCropY) * yRowStride
                    }
                }
                270 -> {
                    for (uy in 0 until lumaH) {
                        lumaSxLut[uy] = (cropLeft + ((1f - (uy + 0.5f) / lumaH) * cropW).toInt()).coerceIn(cropLeft, maxCropX) * yPixelStride
                    }
                    for (ux in 0 until lumaW) {
                        lumaSyLut[ux] = (cropTop + (((ux + 0.5f) / lumaW) * cropH).toInt()).coerceIn(cropTop, maxCropY) * yRowStride
                    }
                }
                else -> {
                    for (ux in 0 until lumaW) {
                        lumaSxLut[ux] = (cropLeft + (((ux + 0.5f) / lumaW) * cropW).toInt()).coerceIn(cropLeft, maxCropX) * yPixelStride
                    }
                    for (uy in 0 until lumaH) {
                        lumaSyLut[uy] = (cropTop + (((uy + 0.5f) / lumaH) * cropH).toInt()).coerceIn(cropTop, maxCropY) * yRowStride
                    }
                }
            }

            if (rotated90or270) {
                for (uy in 0 until lumaH) {
                    val sxOff = lumaSxLut[uy]
                    val rowOff = uy * lumaW
                    for (ux in 0 until lumaW) {
                        val yIdx = lumaSyLut[ux] + sxOff
                        outLuma[rowOff + ux] = if (yIdx in 0 until effYLimit) yBuffer.get(yIdx) else 0
                    }
                }
            } else {
                for (uy in 0 until lumaH) {
                    val syBase = lumaSyLut[uy]
                    val rowOff = uy * lumaW
                    for (ux in 0 until lumaW) {
                        val yIdx = syBase + lumaSxLut[ux]
                        outLuma[rowOff + ux] = if (yIdx in 0 until effYLimit) yBuffer.get(yIdx) else 0
                    }
                }
            }
        }

        internal fun extractUprightLumaGrid(
            yBytes: ByteArray,
            yLimit: Int,
            yRowStride: Int,
            yPixelStride: Int,
            srcW: Int,
            srcH: Int,
            rotation: Int,
            outLuma: ByteArray,
            lumaW: Int,
            lumaH: Int,
            cropLeft: Int = 0,
            cropTop: Int = 0,
            cropRight: Int = srcW,
            cropBottom: Int = srcH,
            lumaSxLut: IntArray = IntArray(LUMA_MAX_DIM),
            lumaSyLut: IntArray = IntArray(LUMA_MAX_DIM),
        ) {
            extractUprightLumaGrid(
                yBuffer = ByteBuffer.wrap(yBytes),
                yLimit = yLimit,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outLuma = outLuma,
                lumaW = lumaW,
                lumaH = lumaH,
                cropLeft = cropLeft,
                cropTop = cropTop,
                cropRight = cropRight,
                cropBottom = cropBottom,
                lumaSxLut = lumaSxLut,
                lumaSyLut = lumaSyLut,
            )
        }

        /**
         * Decodes a 4-channel NHWC corner heatmap (`[height, width, 4]`, channel order TL/TR/BR/BL)
         * into a sub-pixel [DocumentQuad] using per-channel argmax + local soft-argmax over a
         * `(2 * refineRadius + 1)^2` window.
         */
        fun decodeCornerHeatmaps(
            heatmaps: FloatArray,
            width: Int = HEATMAP_SIZE,
            height: Int = HEATMAP_SIZE,
            refineRadius: Int = REFINE_RADIUS,
        ): HeatmapDecodeResult {
            val expectedSize = width * height * 4
            if (width < 8 || height < 8 || heatmaps.size < expectedSize) {
                return HeatmapDecodeResult(DocumentQuad.DEFAULT_INSET, 0f, 0f, 0f, false)
            }

            val corners = ArrayList<NormalizedPoint>(4)
            var minPeak = Float.MAX_VALUE
            var peakSum = 0f
            var snrSum = 0f

            for (ch in 0 until 4) {
                var bestX = 0
                var bestY = 0
                var maxVal = Float.NEGATIVE_INFINITY
                var posSum = 0.0
                var posCount = 0

                for (y in 0 until height) {
                    val rowBase = y * width * 4
                    for (x in 0 until width) {
                        val v = heatmaps[rowBase + x * 4 + ch]
                        if (v > maxVal) {
                            maxVal = v
                            bestX = x
                            bestY = y
                        }
                        if (v > 0f) {
                            posSum += v
                            posCount++
                        }
                    }
                }

                if (maxVal < MIN_PEAK_VALUE) {
                    return HeatmapDecodeResult(
                        quad = DocumentQuad.DEFAULT_INSET,
                        confidence = 0f,
                        minPeak = max(0f, maxVal),
                        meanPeak = peakSum / 4f,
                        valid = false,
                    )
                }

                minPeak = min(minPeak, maxVal)
                peakSum += maxVal
                val posMean = if (posCount > 0) (posSum / posCount).toFloat() else maxVal
                val snr = (maxVal / posMean.coerceAtLeast(1e-5f)).coerceIn(1f, 30f)
                snrSum += snr

                // Local soft-argmax (weighted centroid) around argmax for sub-pixel precision.
                val localFloor = maxVal * 0.25f
                val xMin = max(0, bestX - refineRadius)
                val xMax = min(width - 1, bestX + refineRadius)
                val yMin = max(0, bestY - refineRadius)
                val yMax = min(height - 1, bestY + refineRadius)

                var wSum = 0f
                var wxSum = 0f
                var wySum = 0f
                for (y in yMin..yMax) {
                    val rowBase = y * width * 4
                    for (x in xMin..xMax) {
                        val v = heatmaps[rowBase + x * 4 + ch]
                        if (v >= localFloor && v > 0f) {
                            wSum += v
                            wxSum += x * v
                            wySum += y * v
                        }
                    }
                }

                val subX = if (wSum > 1e-6f) wxSum / wSum else bestX.toFloat()
                val subY = if (wSum > 1e-6f) wySum / wSum else bestY.toFloat()
                val nx = ((subX + 0.5f) / width.toFloat()).coerceIn(0f, 1f)
                val ny = ((subY + 0.5f) / height.toFloat()).coerceIn(0f, 1f)
                corners.add(NormalizedPoint(nx, ny))
            }

            val meanPeak = peakSum / 4f
            val meanSnr = snrSum / 4f

            // DocAligner channel order is TL, TR, BR, BL; normalize via orderCorners to guarantee CW order.
            val rawQuad = DocumentQuad(
                topLeft = corners[0],
                topRight = corners[1],
                bottomRight = corners[2],
                bottomLeft = corners[3],
            )
            val quad = if (rawQuad.isConvex()) rawQuad else DocumentQuad.orderCorners(corners)

            if (!quad.isPlausiblePage(minArea = 0.06f, maxArea = 0.994f)) {
                return HeatmapDecodeResult(
                    quad = quad,
                    confidence = 0f,
                    minPeak = minPeak,
                    meanPeak = meanPeak,
                    valid = false,
                )
            }

            // Calibrate confidence from peak magnitude (DocAligner FP16 peaks are ~0.02..0.17)
            // and peak-to-background sharpness (SNR).
            val minPeakScore = ((minPeak - MIN_PEAK_VALUE) / 0.045f).coerceIn(0f, 1f)
            val meanPeakScore = ((meanPeak - MIN_PEAK_VALUE) / 0.070f).coerceIn(0f, 1f)
            val snrScore = ((meanSnr - 2.0f) / 10.0f).coerceIn(0f, 1f)
            val confidence = (
                minPeakScore * 0.45f +
                    meanPeakScore * 0.30f +
                    snrScore * 0.25f
            ).coerceIn(0f, 1f)

            return HeatmapDecodeResult(
                quad = quad,
                confidence = confidence,
                minPeak = minPeak,
                meanPeak = meanPeak,
                valid = true,
            )
        }
    }
}
