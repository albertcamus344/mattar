package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin real-time document page & edge detector.
 *
 * Works directly on CameraX Y-plane luminance buffers (zero JPEG/RGB conversion) as well as
 * captured [Bitmap]s for automatic perspective autocrop.
 */
object DocumentEdgeDetector {
    internal const val WORK_MAX_DIM = 160

    private class SampledLumaGrid(
        val luma: IntArray,
        val width: Int,
        val height: Int,
        val uprightWidth: Int,
        val uprightHeight: Int,
    )

    private fun extractLumaGridFromBitmap(bitmap: Bitmap): SampledLumaGrid? {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 32 || srcH < 32) return null
        val scale = WORK_MAX_DIM.toFloat() / max(srcW, srcH).toFloat()
        val w = (srcW * scale).toInt().coerceIn(48, WORK_MAX_DIM)
        val h = (srcH * scale).toInt().coerceIn(48, WORK_MAX_DIM)

        val luma = IntArray(w * h)
        val stepX = srcW.toFloat() / w
        val stepY = srcH.toFloat() / h
        val rowBuf = IntArray(srcW)
        for (y in 0 until h) {
            val sy = (y * stepY).toInt().coerceIn(0, srcH - 1)
            bitmap.getPixels(rowBuf, 0, srcW, 0, sy, srcW, 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val sx = (x * stepX).toInt().coerceIn(0, srcW - 1)
                val px = rowBuf[sx]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                luma[rowOff + x] = (r * 77 + g * 150 + b * 29) shr 8
            }
        }
        return SampledLumaGrid(luma = luma, width = w, height = h, uprightWidth = srcW, uprightHeight = srcH)
    }

    private fun extractLumaGridFromImageProxy(image: ImageProxy): SampledLumaGrid? {
        val plane = image.planes.firstOrNull() ?: return null
        val srcW = image.width
        val srcH = image.height
        if (srcW < 32 || srcH < 32) return null

        val crop = LitertDocumentDetector.resolveCropRect(srcW, srcH, image.cropRect)
        val cropW = crop.width()
        val cropH = crop.height()
        if (cropW < 32 || cropH < 32) return null

        val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
        val rotatedDims = (rotation == 90 || rotation == 270)
        val uprightW = if (rotatedDims) cropH else cropW
        val uprightH = if (rotatedDims) cropW else cropH

        val scale = WORK_MAX_DIM.toFloat() / max(uprightW, uprightH).toFloat()
        val w = (uprightW * scale).toInt().coerceIn(48, WORK_MAX_DIM)
        val h = (uprightH * scale).toInt().coerceIn(48, WORK_MAX_DIM)

        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buffer.limit()
        val luma = IntArray(w * h)

        for (uy in 0 until h) {
            val ny = (uy + 0.5f) / h
            for (ux in 0 until w) {
                val nx = (ux + 0.5f) / w
                // Map upright normalized (nx, ny) back to cropped sensor coordinates
                val (sxNorm, syNorm) = when (rotation) {
                    90 -> ny to (1f - nx)
                    180 -> (1f - nx) to (1f - ny)
                    270 -> (1f - ny) to nx
                    else -> nx to ny
                }
                val sx = (crop.left + (sxNorm * cropW).toInt()).coerceIn(crop.left, crop.right - 1)
                val sy = (crop.top + (syNorm * cropH).toInt()).coerceIn(crop.top, crop.bottom - 1)
                val idx = sy * rowStride + sx * pixelStride
                luma[uy * w + ux] = if (idx in 0 until limit) buffer.get(idx).toInt() and 0xFF else 0
            }
        }
        return SampledLumaGrid(luma = luma, width = w, height = h, uprightWidth = uprightW, uprightHeight = uprightH)
    }

    private fun enrichDetectionResult(grid: SampledLumaGrid, result: PageDetectionResult): PageDetectionResult {
        val sharp = computeLumaSharpness(grid.luma, grid.width, grid.height, result.quad)
        val contrast = computeInteriorContrast(grid.luma, grid.width, grid.height, result.quad)
        return result.copy(
            sharpness = sharp,
            uprightWidth = grid.uprightWidth,
            uprightHeight = grid.uprightHeight,
            interiorContrast = contrast,
        )
    }

    /**
     * Runs standard document detection followed by single-page book detection on an already
     * extracted upright luminance grid, enriching the first passing candidate with sharpness
     * and interior contrast.
     */
    internal fun detectFallbackFromUprightLumaGrid(
        luma: IntArray,
        width: Int,
        height: Int,
        uprightWidth: Int,
        uprightHeight: Int,
        minDocumentConfidence: Float = 0.52f,
        minBookConfidence: Float = 0.54f,
    ): PageDetectionResult? {
        if (width < 8 || height < 8 || luma.size < width * height) return null
        val grid = SampledLumaGrid(
            luma = luma,
            width = width,
            height = height,
            uprightWidth = uprightWidth,
            uprightHeight = uprightHeight,
        )
        val fallback = detectFromLumaGrid(luma, width, height)
        if (fallback.detected && fallback.confidence >= minDocumentConfidence) {
            return enrichDetectionResult(grid, fallback)
        }
        val bookFallback = detectBookFromLumaGrid(luma, width, height, twoPageSpread = false)
        if (bookFallback.detected && bookFallback.confidence >= minBookConfidence) {
            return enrichDetectionResult(grid, bookFallback)
        }
        return null
    }

    /**
     * Detects the most probable document quadrilateral from a captured [Bitmap].
     */
    fun detectFromBitmap(bitmap: Bitmap): PageDetectionResult {
        val grid = extractLumaGridFromBitmap(bitmap)
            ?: return PageDetectionResult(
                quad = DocumentQuad.DEFAULT_INSET,
                confidence = 0f,
                detected = false,
                edgeStrength = 0f,
                statusHint = ScannerStatusHint.POSITION_PAGE.fallbackText,
                statusHintKind = ScannerStatusHint.POSITION_PAGE,
            )
        return enrichDetectionResult(grid, detectFromLumaGrid(grid.luma, grid.width, grid.height))
    }

    /**
     * Detects document boundaries directly from a CameraX [ImageProxy] Y-plane, accounting for
     * `cropRect` and sensor rotation so the returned normalized quad aligns with the upright viewfinder.
     */
    fun detectFromImageProxy(image: ImageProxy): PageDetectionResult {
        val grid = extractLumaGridFromImageProxy(image)
            ?: return PageDetectionResult(DocumentQuad.DEFAULT_INSET, 0f, false)
        return enrichDetectionResult(grid, detectFromLumaGrid(grid.luma, grid.width, grid.height))
    }

    /**
     * Book-aware page & 2-page spread detector from a [Bitmap].
     * Handles open books filling 70-98% of the frame, dark binding spine valleys, and
     * facing pages where standard paper-on-desk corner detectors struggle.
     */
    fun detectBookFromBitmap(bitmap: Bitmap, twoPageSpread: Boolean): PageDetectionResult {
        val grid = extractLumaGridFromBitmap(bitmap)
            ?: return PageDetectionResult(DocumentQuad.DEFAULT_INSET, 0f, false)
        return enrichDetectionResult(grid, detectBookFromLumaGrid(grid.luma, grid.width, grid.height, twoPageSpread))
    }

    /**
     * Detects an open book page or 2-page spread from a downsampled luminance grid by locating
     * outer page boundaries + vertical binding-spine shadow valleys.
     */
    internal fun detectBookFromLumaGrid(
        rawLuma: IntArray,
        w: Int,
        h: Int,
        twoPageSpread: Boolean,
    ): PageDetectionResult {
        val smoothed = gaussianBlur3x3(rawLuma, w, h)
        val sobel = computeSobelMagnitude(smoothed, w, h)

        // Compute column-mean and row-mean luminance across the inner 70% to detect paper extent & spine valley
        val colMean = FloatArray(w)
        val y0 = h / 8
        val y1 = (h * 7) / 8
        val ySpan = (y1 - y0).coerceAtLeast(1)
        for (x in 0 until w) {
            var sum = 0L
            for (y in y0 until y1) sum += smoothed[y * w + x]
            colMean[x] = sum.toFloat() / ySpan.toFloat()
        }

        val rowMean = FloatArray(h)
        val x0 = w / 8
        val x1 = (w * 7) / 8
        val xSpan = (x1 - x0).coerceAtLeast(1)
        for (y in 0 until h) {
            var sum = 0L
            val row = y * w
            for (x in x0 until x1) sum += smoothed[row + x]
            rowMean[y] = sum.toFloat() / xSpan.toFloat()
        }

        // Check if the frame actually contains bright paper content (not a dark empty desk)
        val sortedCols = colMean.sortedArray()
        val paperLuma = sortedCols[(w * 3) / 4]
        val darkLuma = sortedCols[w / 10]
        if (paperLuma < 85f) {
            val hintKind = if (twoPageSpread) ScannerStatusHint.CENTER_OPEN_BOOK else ScannerStatusHint.FRAME_BOOK_PAGE
            return PageDetectionResult(
                quad = DocumentQuad.DEFAULT_INSET,
                confidence = 0f,
                detected = false,
                statusHint = hintKind.fallbackText,
                statusHintKind = hintKind,
            )
        }

        // Detect outer paper boundaries using brightness transition (72% of paperLuma) or edge projection
        val paperThresh = (paperLuma * 0.72f).coerceAtLeast(darkLuma + 16f)
        var leftIdx = 0
        while (leftIdx < w / 3 && colMean[leftIdx] < paperThresh) leftIdx++
        var rightIdx = w - 1
        while (rightIdx > (w * 2) / 3 && colMean[rightIdx] < paperThresh) rightIdx--
        var topIdx = 0
        while (topIdx < h / 3 && rowMean[topIdx] < paperThresh) topIdx++
        var botIdx = h - 1
        while (botIdx > (h * 2) / 3 && rowMean[botIdx] < paperThresh) botIdx--

        // Refine outer borders with strong Sobel edge peaks near the transition
        val baseDoc = detectFromLumaGrid(rawLuma, w, h)
        var leftN = (leftIdx.toFloat() / (w - 1).coerceAtLeast(1)).coerceIn(0.01f, 0.35f)
        var rightN = (rightIdx.toFloat() / (w - 1).coerceAtLeast(1)).coerceIn(0.65f, 0.99f)
        var topN = (topIdx.toFloat() / (h - 1).coerceAtLeast(1)).coerceIn(0.01f, 0.35f)
        var botN = (botIdx.toFloat() / (h - 1).coerceAtLeast(1)).coerceIn(0.65f, 0.99f)

        // Locate central spine valley in [34% .. 66%] of width
        val spStart = (w * 34) / 100
        val spEnd = (w * 66) / 100
        var minColVal = Float.MAX_VALUE
        var minColIdx = w / 2
        for (x in spStart..spEnd) {
            if (colMean[x] < minColVal) {
                minColVal = colMean[x]
                minColIdx = x
            }
        }
        val spineValleyDepth = (paperLuma - minColVal).coerceAtLeast(0f)
        val hasCentralSpine = spineValleyDepth >= 14f && minColIdx in (w * 36 / 100)..(w * 64 / 100)
        val spineNorm = minColIdx.toFloat() / (w - 1).coerceAtLeast(1)

        if (twoPageSpread) {
            val spreadQuad = if (baseDoc.detected && baseDoc.quad.area() >= 0.35f) {
                baseDoc.quad
            } else {
                DocumentQuad.fromRectPct(leftN, topN, rightN, botN)
            }
            val edgeSupport = measureEdgeSupport(spreadQuad, sobel, w, h)
            val spineScore = (spineValleyDepth / 36f).coerceIn(0f, 1f)
            val conf = (0.48f + edgeSupport * 0.27f + spineScore * 0.25f).coerceIn(0f, 0.95f)
            val hintKind = if (hasCentralSpine) {
                ScannerStatusHint.TWO_PAGE_SPREAD_ALIGNED
            } else {
                ScannerStatusHint.ALIGN_BOOK_SPINE
            }
            return PageDetectionResult(
                quad = spreadQuad,
                confidence = conf,
                detected = conf >= 0.48f,
                edgeStrength = edgeSupport,
                statusHint = hintKind.fallbackText,
                spineX = if (hasCentralSpine) spineNorm else 0.5f,
                statusHintKind = hintKind,
            )
        }

        // Single book-page mode: if a clear binding valley sits near one side (8%..32% or 68%..92%),
        // snap that inner edge to the gutter so the facing page is automatically excluded!
        var leftGutterIdx = -1
        var leftGutterMin = Float.MAX_VALUE
        for (x in (w * 8 / 100)..(w * 30 / 100)) {
            if (colMean[x] < leftGutterMin) {
                leftGutterMin = colMean[x]
                leftGutterIdx = x
            }
        }
        var hasSideGutter = false
        if (leftGutterIdx > 0 && paperLuma - leftGutterMin >= 18f) {
            val gN = leftGutterIdx.toFloat() / (w - 1).coerceAtLeast(1)
            if (gN > leftN) {
                leftN = gN
                hasSideGutter = true
            }
        }

        var rightGutterIdx = -1
        var rightGutterMin = Float.MAX_VALUE
        for (x in (w * 70 / 100)..(w * 92 / 100)) {
            if (colMean[x] < rightGutterMin) {
                rightGutterMin = colMean[x]
                rightGutterIdx = x
            }
        }
        if (rightGutterIdx > 0 && paperLuma - rightGutterMin >= 18f) {
            val gN = rightGutterIdx.toFloat() / (w - 1).coerceAtLeast(1)
            if (gN < rightN) {
                rightN = gN
                hasSideGutter = true
            }
        }

        val bookQuad = if (baseDoc.detected && baseDoc.confidence >= 0.62f && !hasCentralSpine && !hasSideGutter) {
            baseDoc.quad
        } else {
            DocumentQuad.fromRectPct(leftN, topN, rightN, botN)
        }
        val edgeSupport = measureEdgeSupport(bookQuad, sobel, w, h)
        val conf = max(baseDoc.confidence, (0.50f + edgeSupport * 0.35f).coerceIn(0f, 0.92f))
        val hintKind = if (conf >= 0.55f) {
            ScannerStatusHint.BOOK_PAGE_ALIGNED
        } else {
            ScannerStatusHint.FRAME_SINGLE_BOOK_PAGE
        }
        return PageDetectionResult(
            quad = bookQuad,
            confidence = conf,
            detected = bookQuad.isPlausiblePage(minArea = 0.14f, maxArea = 0.992f) && conf >= 0.45f,
            edgeStrength = edgeSupport,
            statusHint = hintKind.fallbackText,
            statusHintKind = hintKind,
        )
    }

    /**
     * Core page-edge detection pipeline on a downsampled luminance grid [0..255].
     */
    internal fun detectFromLumaGrid(rawLuma: IntArray, w: Int, h: Int): PageDetectionResult {
        val smoothed = gaussianBlur3x3(rawLuma, w, h)
        val sobel = computeSobelMagnitude(smoothed, w, h)

        // Strategy 1: Bright paper foreground segmentation (Otsu + largest component + convex hull)
        val brightCandidate = detectViaPaperMask(smoothed, sobel, w, h)

        // Strategy 2: Gradient projection fallback (works for colored pages / light desks)
        val edgeCandidate = detectViaEdgeProjections(sobel, w, h)

        val best = when {
            brightCandidate != null && edgeCandidate != null -> {
                if (brightCandidate.confidence >= edgeCandidate.confidence - 0.05f) brightCandidate else edgeCandidate
            }
            brightCandidate != null -> brightCandidate
            edgeCandidate != null -> edgeCandidate
            else -> null
        }

        if (best == null || !best.detected) {
            return PageDetectionResult(
                quad = DocumentQuad.DEFAULT_INSET,
                confidence = best?.confidence ?: 0f,
                detected = false,
                edgeStrength = best?.edgeStrength ?: 0f,
                statusHint = ScannerStatusHint.POSITION_PAGE.fallbackText,
                statusHintKind = ScannerStatusHint.POSITION_PAGE,
            )
        }

        val area = best.quad.area()
        val hintKind = when {
            area < 0.16f -> ScannerStatusHint.MOVE_CLOSER_DOCUMENT
            best.confidence < 0.55f -> ScannerStatusHint.ALIGN_FOUR_CORNERS
            else -> ScannerStatusHint.PAGE_DETECTED_HOLD_STEADY
        }
        return best.copy(statusHint = hintKind.fallbackText, statusHintKind = hintKind)
    }

    private fun detectViaPaperMask(
        luma: IntArray,
        sobel: IntArray,
        w: Int,
        h: Int,
    ): PageDetectionResult? {
        val threshold = computeOtsuThreshold(luma)
        // Check that there is meaningful luminance separation between page and background
        var sumHigh = 0L
        var cntHigh = 0
        var sumLow = 0L
        var cntLow = 0
        for (v in luma) {
            if (v >= threshold) {
                sumHigh += v
                cntHigh++
            } else {
                sumLow += v
                cntLow++
            }
        }
        if (cntHigh < (w * h * 0.08f) || cntLow < (w * h * 0.04f)) return null
        val contrastGap = (sumHigh / cntHigh) - (sumLow / cntLow)
        if (contrastGap < 24) return null

        val mask = BooleanArray(w * h) { luma[it] >= threshold }
        // Fast morphological clean: 1 pass erosion then 1 pass dilation to remove speckles
        val cleaned = morphOpen(mask, w, h)

        // Find largest 4-connected foreground component
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var bestComponent = IntArray(0)
        var bestCount = 0

        for (i in 0 until w * h) {
            if (!cleaned[i] || visited[i]) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                if (cx > 0 && cleaned[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true
                    queue[tail++] = cur - 1
                }
                if (cx + 1 < w && cleaned[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true
                    queue[tail++] = cur + 1
                }
                if (cy > 0 && cleaned[cur - w] && !visited[cur - w]) {
                    visited[cur - w] = true
                    queue[tail++] = cur - w
                }
                if (cy + 1 < h && cleaned[cur + w] && !visited[cur + w]) {
                    visited[cur + w] = true
                    queue[tail++] = cur + w
                }
            }
            if (tail > bestCount) {
                bestCount = tail
                bestComponent = queue.copyOf(tail)
            }
        }

        val areaFraction = bestCount.toFloat() / (w * h).toFloat()
        if (areaFraction < 0.08f || areaFraction > 0.985f) return null

        // Collect boundary pixels of the largest component
        val compMask = BooleanArray(w * h)
        for (idx in bestComponent) compMask[idx] = true
        val boundaryPts = ArrayList<NormalizedPoint>(min(bestCount, 2000))
        for (idx in bestComponent) {
            val x = idx % w
            val y = idx / w
            val isEdge = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                !compMask[idx - 1] || !compMask[idx + 1] || !compMask[idx - w] || !compMask[idx + w]
            if (isEdge) {
                boundaryPts.add(NormalizedPoint(x.toFloat() / (w - 1), y.toFloat() / (h - 1)))
            }
        }
        if (boundaryPts.size < 12) return null

        val hull = convexHull(boundaryPts)
        if (hull.size < 4) return null

        val quad = extractBestQuadFromHull(hull) ?: return null
        if (!quad.isPlausiblePage()) return null

        val edgeSupport = measureEdgeSupport(quad, sobel, w, h)
        val fillRatio = (areaFraction / quad.area().coerceAtLeast(1e-4f)).coerceIn(0f, 1.2f)
        val rectConsistency = (1f - abs(1f - fillRatio)).coerceIn(0f, 1f)
        val contrastScore = ((contrastGap - 20f) / 90f).coerceIn(0f, 1f)
        val confidence = (edgeSupport * 0.45f + rectConsistency * 0.35f + contrastScore * 0.20f).coerceIn(0f, 1f)

        return PageDetectionResult(
            quad = quad,
            confidence = confidence,
            detected = confidence >= 0.42f,
            edgeStrength = edgeSupport,
        )
    }

    private fun detectViaEdgeProjections(sobel: IntArray, w: Int, h: Int): PageDetectionResult? {
        val rowEnergy = FloatArray(h)
        val colEnergy = FloatArray(w)
        var maxSobel = 1
        for (v in sobel) if (v > maxSobel) maxSobel = v
        val edgeThresh = (maxSobel * 0.28f).toInt().coerceAtLeast(24)

        for (y in 2 until h - 2) {
            var sum = 0f
            val rowOff = y * w
            for (x in 2 until w - 2) {
                val m = sobel[rowOff + x]
                if (m >= edgeThresh) {
                    sum += m
                    colEnergy[x] += m
                }
            }
            rowEnergy[y] = sum
        }

        val topY = findStrongestBandIndex(rowEnergy, 2, h / 2 - 2) ?: return null
        val botY = findStrongestBandIndex(rowEnergy, h / 2 + 2, h - 3) ?: return null
        val leftX = findStrongestBandIndex(colEnergy, 2, w / 2 - 2) ?: return null
        val rightX = findStrongestBandIndex(colEnergy, w / 2 + 2, w - 3) ?: return null

        val quad = DocumentQuad.fromRectPct(
            left = leftX.toFloat() / (w - 1),
            top = topY.toFloat() / (h - 1),
            right = rightX.toFloat() / (w - 1),
            bottom = botY.toFloat() / (h - 1),
        )
        if (!quad.isPlausiblePage(minArea = 0.14f, maxArea = 0.94f)) return null

        val edgeSupport = measureEdgeSupport(quad, sobel, w, h)
        val confidence = (edgeSupport * 0.85f).coerceIn(0f, 1f)
        return PageDetectionResult(
            quad = quad,
            confidence = confidence,
            detected = confidence >= 0.48f,
            edgeStrength = edgeSupport,
        )
    }

    private fun findStrongestBandIndex(profile: FloatArray, start: Int, end: Int): Int? {
        if (end <= start) return null
        var bestIdx = -1
        var bestVal = 0f
        var sum = 0f
        for (i in start..end) {
            sum += profile[i]
            if (profile[i] > bestVal) {
                bestVal = profile[i]
                bestIdx = i
            }
        }
        val mean = sum / (end - start + 1).coerceAtLeast(1)
        return if (bestIdx >= 0 && bestVal > mean * 1.9f && bestVal > 400f) bestIdx else null
    }

    /**
     * Samples the Sobel gradient magnitude along the 4 edges of [quad] and returns a [0..1] score.
     */
    private fun measureEdgeSupport(quad: DocumentQuad, sobel: IntArray, w: Int, h: Int): Float {
        val pts = quad.points()
        var totalHits = 0
        var totalSamples = 0
        val samplesPerEdge = 28

        for (e in 0 until 4) {
            val a = pts[e]
            val b = pts[(e + 1) % 4]
            for (s in 1 until samplesPerEdge) {
                val t = s.toFloat() / samplesPerEdge
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).toInt().coerceIn(1, w - 2)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).toInt().coerceIn(1, h - 2)
                // Look in a 3x3 neighborhood for the strongest edge response
                var localMax = 0
                for (dy in -1..1) {
                    val row = (py + dy) * w
                    for (dx in -1..1) {
                        val v = sobel[row + px + dx]
                        if (v > localMax) localMax = v
                    }
                }
                if (localMax >= 26) totalHits++
                totalSamples++
            }
        }
        return if (totalSamples == 0) 0f else (totalHits.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Extracts the best 4 corners from a convex hull by initializing with diagonal extrema
     * (TL, TR, BR, BL) and iteratively maximizing the enclosed quadrilateral area on hull vertices.
     */
    private fun extractBestQuadFromHull(hull: List<NormalizedPoint>): DocumentQuad? {
        if (hull.size < 4) return null
        val n = hull.size
        if (n == 4) return DocumentQuad.orderCorners(hull)

        val idx = IntArray(4)
        idx[0] = hull.indices.minByOrNull { hull[it].x + hull[it].y } ?: 0
        idx[1] = hull.indices.maxByOrNull { hull[it].x - hull[it].y } ?: (n / 4)
        idx[2] = hull.indices.maxByOrNull { hull[it].x + hull[it].y } ?: (n / 2)
        idx[3] = hull.indices.minByOrNull { hull[it].x - hull[it].y } ?: (3 * n / 4)

        // Coordinate-ascent refinement on hull vertices to maximize quad area (up to 3 passes)
        for (pass in 0 until 3) {
            var improved = false
            for (c in 0 until 4) {
                var bestI = idx[c]
                var bestArea = quadArea(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]])
                for (k in 0 until n) {
                    if (k == idx[(c + 1) % 4] || k == idx[(c + 2) % 4] || k == idx[(c + 3) % 4]) continue
                    val prev = idx[c]
                    idx[c] = k
                    val a = quadArea(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]])
                    if (a > bestArea + 1e-5f) {
                        bestArea = a
                        bestI = k
                        improved = true
                    }
                    idx[c] = prev
                }
                idx[c] = bestI
            }
            if (!improved) break
        }

        val distinct = idx.distinct()
        if (distinct.size < 4) return null
        return DocumentQuad.orderCorners(listOf(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]]))
    }

    private fun quadArea(
        a: NormalizedPoint,
        b: NormalizedPoint,
        c: NormalizedPoint,
        d: NormalizedPoint,
    ): Float {
        val s = (a.x * b.y - b.x * a.y) +
            (b.x * c.y - c.x * b.y) +
            (c.x * d.y - d.x * c.y) +
            (d.x * a.y - a.x * d.y)
        return abs(s) * 0.5f
    }

    /**
     * Monotone chain convex hull in O(N log N).
     */
    private fun convexHull(points: List<NormalizedPoint>): List<NormalizedPoint> {
        val sorted = points.sortedWith(compareBy<NormalizedPoint> { it.x }.thenBy { it.y })
        if (sorted.size <= 3) return sorted

        fun cross(o: NormalizedPoint, a: NormalizedPoint, b: NormalizedPoint): Float =
            (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

        val lower = ArrayList<NormalizedPoint>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = ArrayList<NormalizedPoint>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    private fun gaussianBlur3x3(src: IntArray, w: Int, h: Int): IntArray {
        val dst = src.copyOf()
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                val sum = src[up + x - 1] + 2 * src[up + x] + src[up + x + 1] +
                    2 * src[row + x - 1] + 4 * src[row + x] + 2 * src[row + x + 1] +
                    src[dn + x - 1] + 2 * src[dn + x] + src[dn + x + 1]
                dst[row + x] = sum shr 4
            }
        }
        return dst
    }

    private fun computeSobelMagnitude(src: IntArray, w: Int, h: Int): IntArray {
        val mag = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val dn = row + w
            for (x in 1 until w - 1) {
                val gx = -src[up + x - 1] + src[up + x + 1] -
                    2 * src[row + x - 1] + 2 * src[row + x + 1] -
                    src[dn + x - 1] + src[dn + x + 1]
                val gy = -src[up + x - 1] - 2 * src[up + x] - src[up + x + 1] +
                    src[dn + x - 1] + 2 * src[dn + x] + src[dn + x + 1]
                mag[row + x] = (abs(gx) + abs(gy)) shr 2
            }
        }
        return mag
    }

    private fun computeOtsuThreshold(luma: IntArray): Int {
        val hist = IntArray(256)
        for (v in luma) hist[v.coerceIn(0, 255)]++
        val total = luma.size
        var sumAll = 0L
        for (i in 0..255) sumAll += i.toLong() * hist[i]

        var sumB = 0L
        var wB = 0
        var maxVar = -1.0
        var bestT = 128

        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toLong() * hist[t]
            val mB = sumB.toDouble() / wB
            val mF = (sumAll - sumB).toDouble() / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxVar) {
                maxVar = between
                bestT = t
            }
        }
        return bestT.coerceIn(45, 225)
    }

    private fun morphOpen(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val eroded = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val r = y * w
            for (x in 1 until w - 1) {
                if (src[r + x] && src[r + x - 1] && src[r + x + 1] && src[r - w + x] && src[r + w + x]) {
                    eroded[r + x] = true
                }
            }
        }
        val dilated = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val r = y * w
            for (x in 1 until w - 1) {
                if (eroded[r + x] || eroded[r + x - 1] || eroded[r + x + 1] || eroded[r - w + x] || eroded[r + w + x]) {
                    dilated[r + x] = true
                }
            }
        }
        return dilated
    }

    internal fun computeLumaSharpness(luma: IntArray, w: Int, h: Int, quad: DocumentQuad): Float =
        ScannerMlUtils.computeLumaSharpness(luma, w, h, quad)

    internal fun computeInteriorContrast(luma: IntArray, w: Int, h: Int, quad: DocumentQuad): Float =
        ScannerMlUtils.computeInteriorContrast(luma, w, h, quad)
}

/**
 * Temporal stabilizer & autoscan trigger controller.
 *
 * Smooths detected quadrilateral corners across frames and triggers auto-capture once a valid
 * page remains steady for [holdDurationMs] with cooldown protection between pages.
 */
class AutoScanTracker(
    private val holdDurationMs: Long = 850L,
    private val cooldownMs: Long = 1400L,
    private val maxJitterDelta: Float = 0.036f,
    private val minConfidence: Float = 0.48f,
    private val maxGraceFrames: Int = 2,
    private val inFlightTimeoutMs: Long = DEFAULT_IN_FLIGHT_TIMEOUT_MS,
    private val maxTrackedFingerprints: Int = DEFAULT_MAX_TRACKED_FINGERPRINTS,
) {
    data class Snapshot(
        val quad: DocumentQuad,
        val detected: Boolean,
        val confidence: Float,
        val phase: AutoScanPhase,
        val stabilityProgress: Float,
        val shouldAutoCapture: Boolean,
        val statusHint: String,
        val secondaryQuad: DocumentQuad? = null,
        val isDoublePage: Boolean = false,
        val isDuplicatePage: Boolean = false,
        val captureToken: Long? = null,
        val statusHintKind: ScannerStatusHint = ScannerStatusHint.POSITION_PAGE,
    )

    private class CommittedFingerprint(
        val key: String,
        val normalized: FloatArray?,
    )

    private class ZnccMatch(
        val score: Float,
        val key: String?,
    )

    private val stateLock = Any()

    private var smoothedQuad: DocumentQuad? = null
    private var smoothedSecondaryQuad: DocumentQuad? = null
    private var steadyStartMs: Long = 0L
    private var lastCaptureMs: Long = 0L
    private var missedFrames: Int = 0
    private var lastGoodConfidence: Float = 0f

    // Bounded keyed collection of normalized high-pass page-interior fingerprints + continuous
    // scene lock so holding the camera over an already-scanned page NEVER re-captures it, while
    // flipping to a new page or deleting a page in Studio unlocks cleanly without false locks.
    private val committedFingerprints = LinkedHashMap<String, CommittedFingerprint>()
    private var lockedOnCapturedPage: Boolean = false
    private var isDuplicateLocked: Boolean = false
    private var activeLockKey: String? = null
    private var differentPageFrames: Int = 0
    private var capturedCenterX: Float = 0.5f
    private var capturedCenterY: Float = 0.5f

    // Separate in-flight capture protection with bounded timeout so failed or dropped captures
    // never poison committed duplicate fingerprints or stall auto-scan permanently.
    private var nextCaptureToken: Long = 0L
    private var inFlightCaptureToken: Long? = null
    private var inFlightCaptureStartedMs: Long = 0L

    fun reset(nowMs: Long = System.currentTimeMillis()) {
        synchronized(stateLock) {
            steadyStartMs = 0L
            missedFrames = 0
            lastGoodConfidence = 0f
            lastCaptureMs = nowMs
        }
    }

    fun beginInFlightCapture(nowMs: Long = System.currentTimeMillis()): Long = synchronized(stateLock) {
        val token = ++nextCaptureToken
        inFlightCaptureToken = token
        inFlightCaptureStartedMs = nowMs
        steadyStartMs = 0L
        token
    }

    fun cancelInFlightCapture(
        captureToken: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(stateLock) {
            if (captureToken == null || inFlightCaptureToken == captureToken) {
                inFlightCaptureToken = null
                inFlightCaptureStartedMs = 0L
            }
            steadyStartMs = 0L
            missedFrames = 0
            lastGoodConfidence = 0f
            lastCaptureMs = nowMs
        }
    }

    fun commitCapturedFingerprint(
        pageKey: String,
        fp: FloatArray?,
        captureToken: Long? = null,
        nowMs: Long? = null,
        lockCurrentScene: Boolean = true,
    ) {
        synchronized(stateLock) {
            if (captureToken == null || inFlightCaptureToken == captureToken) {
                inFlightCaptureToken = null
                inFlightCaptureStartedMs = 0L
            }
            steadyStartMs = 0L
            missedFrames = 0
            lastGoodConfidence = 0f
            if (nowMs != null) {
                lastCaptureMs = nowMs
            }

            if (lockCurrentScene) {
                lockedOnCapturedPage = true
                isDuplicateLocked = true
                activeLockKey = pageKey
                differentPageFrames = 0
                smoothedQuad?.let { q ->
                    capturedCenterX = 0.25f * (q.topLeft.x + q.topRight.x + q.bottomRight.x + q.bottomLeft.x)
                    capturedCenterY = 0.25f * (q.topLeft.y + q.topRight.y + q.bottomRight.y + q.bottomLeft.y)
                }
            }

            val norm = normalizeFingerprint(fp)
            committedFingerprints.remove(pageKey)
            val capacity = maxTrackedFingerprints.coerceAtLeast(1)
            while (committedFingerprints.size >= capacity) {
                val oldestKey = committedFingerprints.keys.firstOrNull() ?: break
                committedFingerprints.remove(oldestKey)
            }
            committedFingerprints[pageKey] = CommittedFingerprint(
                key = pageKey,
                normalized = norm,
            )
        }
    }

    fun removeCapturedFingerprint(pageKey: String): FloatArray? = synchronized(stateLock) {
        val removed = committedFingerprints.remove(pageKey)
        if (activeLockKey == pageKey || committedFingerprints.isEmpty()) {
            lockedOnCapturedPage = false
            isDuplicateLocked = false
            activeLockKey = null
            differentPageFrames = 0
        }
        removed?.normalized?.copyOf()
    }

    fun releaseFingerprintIfUnreferenced(
        removedRawCacheKey: String?,
        remainingRawCacheKeys: Iterable<String?>,
    ): FloatArray? {
        if (removedRawCacheKey == null) return null
        val stillReferenced = remainingRawCacheKeys.any { it == removedRawCacheKey }
        if (stillReferenced) return null
        return removeCapturedFingerprint(removedRawCacheKey)
    }

    fun clearDuplicateGuard() {
        synchronized(stateLock) {
            committedFingerprints.clear()
            lockedOnCapturedPage = false
            isDuplicateLocked = false
            activeLockKey = null
            differentPageFrames = 0
            inFlightCaptureToken = null
            inFlightCaptureStartedMs = 0L
        }
    }

    private fun normalizeFingerprint(fp: FloatArray?): FloatArray? {
        if (fp == null || fp.isEmpty()) return null
        var sum = 0.0
        for (v in fp) sum += v.toDouble()
        val mean = (sum / fp.size).toFloat()
        var normSq = 0.0
        val out = FloatArray(fp.size)
        for (i in fp.indices) {
            val d = fp[i] - mean
            out[i] = d
            normSq += (d * d).toDouble()
        }
        if (normSq < 1e-6) return null
        val inv = (1.0 / kotlin.math.sqrt(normSq)).toFloat()
        for (i in out.indices) out[i] *= inv
        return out
    }

    /**
     * Shift-tolerant (`dx, dy in {-1, 0, +1}`) 2D ZNCC against all saved high-pass page-interior
     * fingerprints in the bounded keyed collection. Tolerates natural handheld micro-jitter while
     * preserving a ~60x separation between same page (`0.65..0.95`) and different pages (`0.01..0.22`).
     */
    private fun maxFingerprintZncc(curFp: FloatArray?): ZnccMatch {
        val normCur = normalizeFingerprint(curFp) ?: return ZnccMatch(Float.NaN, null)
        val n = kotlin.math.sqrt(normCur.size.toDouble()).toInt()
        val isSquare2D = n >= 8 && n * n == normCur.size

        var best = Float.NaN
        var bestKey: String? = null
        for (entry in committedFingerprints.values) {
            val saved = entry.normalized ?: continue
            if (saved.size != normCur.size) continue
            val score = if (isSquare2D) {
                var bestShift = -1f
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        var dot = 0.0
                        var normA = 0.0
                        var normB = 0.0
                        for (y in 1 until (n - 1)) {
                            val rowA = y * n
                            val rowB = (y + dy) * n
                            for (x in 1 until (n - 1)) {
                                val a = saved[rowA + x].toDouble()
                                val b = normCur[rowB + (x + dx)].toDouble()
                                dot += a * b
                                normA += a * a
                                normB += b * b
                            }
                        }
                        val denom = kotlin.math.sqrt(normA * normB)
                        val corr = if (denom > 1e-8) (dot / denom).toFloat() else 0f
                        if (corr > bestShift) bestShift = corr
                    }
                }
                bestShift
            } else {
                var dot = 0f
                for (i in saved.indices) dot += saved[i] * normCur[i]
                dot
            }
            if (best.isNaN() || score > best) {
                best = score
                bestKey = entry.key
            }
        }
        return ZnccMatch(best, bestKey)
    }

    fun update(
        detection: PageDetectionResult,
        autoScanEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        isFocusLocked: Boolean = true,
        isGyroSteady: Boolean = true,
        minSharpness: Float = DEFAULT_MIN_SHARPNESS,
    ): Snapshot = synchronized(stateLock) {
        if (inFlightCaptureToken != null && (nowMs - inFlightCaptureStartedMs).coerceAtLeast(0L) >= inFlightTimeoutMs) {
            inFlightCaptureToken = null
            inFlightCaptureStartedMs = 0L
        }

        if (!detection.detected || detection.confidence < 0.36f) {
            missedFrames++
            val prev = smoothedQuad
            if (
                prev != null &&
                inFlightCaptureToken == null &&
                missedFrames <= maxGraceFrames &&
                steadyStartMs > 0L &&
                autoScanEnabled &&
                isFocusLocked &&
                isGyroSteady
            ) {
                val elapsed = (nowMs - steadyStartMs).coerceAtLeast(0L)
                val progress = (elapsed.toFloat() / holdDurationMs.toFloat()).coerceIn(0f, 0.95f)
                val hintKind = if (smoothedSecondaryQuad != null) {
                    ScannerStatusHint.SCANNING_TWO_PAGES
                } else {
                    ScannerStatusHint.SCANNING
                }
                return Snapshot(
                    quad = prev,
                    detected = true,
                    confidence = lastGoodConfidence,
                    phase = AutoScanPhase.HOLD_STEADY,
                    stabilityProgress = progress,
                    shouldAutoCapture = false,
                    statusHint = hintKind.fallbackText,
                    secondaryQuad = smoothedSecondaryQuad,
                    isDoublePage = smoothedSecondaryQuad != null,
                    statusHintKind = hintKind,
                )
            }
            if (missedFrames >= 4) {
                smoothedQuad = null
                smoothedSecondaryQuad = null
                steadyStartMs = 0L
                lastGoodConfidence = 0f
                lockedOnCapturedPage = false
                isDuplicateLocked = false
                activeLockKey = null
                differentPageFrames = 0
            }
            return Snapshot(
                quad = smoothedQuad ?: DocumentQuad.DEFAULT_INSET,
                detected = smoothedQuad != null && missedFrames < 5,
                confidence = if (missedFrames < 5) lastGoodConfidence else 0f,
                phase = AutoScanPhase.SEARCHING,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = detection.statusHint,
                secondaryQuad = if (missedFrames < 5) smoothedSecondaryQuad else null,
                isDoublePage = missedFrames < 5 && smoothedSecondaryQuad != null,
                statusHintKind = detection.statusHintKind,
            )
        }

        missedFrames = 0
        lastGoodConfidence = detection.confidence
        val prev = smoothedQuad
        val rawDelta = prev?.maxCornerDelta(detection.quad) ?: 1f
        val adaptiveAlpha = when {
            prev == null -> 1f
            rawDelta < 0.014f -> 0.15f
            rawDelta < 0.040f -> 0.28f
            rawDelta < 0.090f -> 0.45f
            else -> 0.62f
        }
        val nextQuad = if (prev == null) detection.quad else prev.lerp(detection.quad, adaptiveAlpha)
        smoothedQuad = nextQuad

        val nextSecondary = if (detection.isDoublePage && detection.secondaryQuad != null) {
            val prevSec = smoothedSecondaryQuad
            if (prevSec == null) detection.secondaryQuad else prevSec.lerp(detection.secondaryQuad, adaptiveAlpha)
        } else {
            null
        }
        smoothedSecondaryQuad = nextSecondary
        val isDouble = nextSecondary != null

        // Shift-tolerant high-pass interior ZNCC + continuous page-turn state machine:
        // - Same page (even with handheld jitter or slight corner shift): ZNCC ~ 0.65..0.95 >= 0.48 -> LOCKED
        // - Different page of same textbook: ZNCC ~ 0.01..0.22 < 0.32 -> unlocks cleanly in 3 frames
        // - Blank/low-texture page: stays locked on current scene until page disappears or moves away
        val znccMatch = maxFingerprintZncc(detection.lumaFingerprint)
        val zncc = znccMatch.score
        val curCx = 0.25f * (nextQuad.topLeft.x + nextQuad.topRight.x + nextQuad.bottomRight.x + nextQuad.bottomLeft.x)
        val curCy = 0.25f * (nextQuad.topLeft.y + nextQuad.topRight.y + nextQuad.bottomRight.y + nextQuad.bottomLeft.y)
        val centerShift = hypot(curCx - capturedCenterX, curCy - capturedCenterY)

        if (!zncc.isNaN() && zncc >= 0.48f) {
            isDuplicateLocked = true
            lockedOnCapturedPage = true
            activeLockKey = znccMatch.key
            differentPageFrames = 0
        } else if (isDuplicateLocked || lockedOnCapturedPage) {
            val clearlyDifferent = (!zncc.isNaN() && zncc < 0.32f) || (zncc.isNaN() && centerShift >= 0.14f)
            if (clearlyDifferent) {
                differentPageFrames++
                if (differentPageFrames >= 3) {
                    isDuplicateLocked = false
                    lockedOnCapturedPage = false
                    activeLockKey = null
                    differentPageFrames = 0
                }
            } else {
                differentPageFrames = 0
            }
        }

        if (isDuplicateLocked || lockedOnCapturedPage) {
            steadyStartMs = 0L
            return Snapshot(
                quad = nextQuad,
                detected = true,
                confidence = detection.confidence,
                phase = AutoScanPhase.ALREADY_SCANNED,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = ScannerStatusHint.PAGE_ALREADY_SCANNED.fallbackText,
                secondaryQuad = nextSecondary,
                isDoublePage = isDouble,
                isDuplicatePage = true,
                statusHintKind = ScannerStatusHint.PAGE_ALREADY_SCANNED,
            )
        }

        if (inFlightCaptureToken != null) {
            steadyStartMs = 0L
            return Snapshot(
                quad = nextQuad,
                detected = true,
                confidence = detection.confidence,
                phase = AutoScanPhase.CAPTURING,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = ScannerStatusHint.CAPTURING.fallbackText,
                secondaryQuad = nextSecondary,
                isDoublePage = isDouble,
                isDuplicatePage = false,
                statusHintKind = ScannerStatusHint.CAPTURING,
            )
        }

        val inCooldown = (nowMs - lastCaptureMs) < cooldownMs
        if (!autoScanEnabled) {
            steadyStartMs = 0L
            val hintKind = if (isDouble) ScannerStatusHint.TWO_PAGES_LOCKED else ScannerStatusHint.PAGE_LOCKED
            return Snapshot(
                quad = nextQuad,
                detected = true,
                confidence = detection.confidence,
                phase = AutoScanPhase.ALIGNING,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = hintKind.fallbackText,
                secondaryQuad = nextSecondary,
                isDoublePage = isDouble,
                statusHintKind = hintKind,
            )
        }

        if (inCooldown) {
            steadyStartMs = 0L
            val hintKind = if (isDouble) ScannerStatusHint.SCANNING_TWO_PAGES else ScannerStatusHint.SCANNING
            return Snapshot(
                quad = nextQuad,
                detected = true,
                confidence = detection.confidence,
                phase = AutoScanPhase.ALIGNING,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = hintKind.fallbackText,
                secondaryQuad = nextSecondary,
                isDoublePage = isDouble,
                isDuplicatePage = false,
                statusHintKind = hintKind,
            )
        }

        val totalArea = nextQuad.area() + (nextSecondary?.area() ?: 0f)
        val effectiveMinSharpness = computeAdaptiveMinSharpness(
            detection = detection,
            isFocusLocked = isFocusLocked,
            isGyroSteady = isGyroSteady,
            baseMinSharpness = minSharpness,
        )
        val isSharp = detection.sharpness >= effectiveMinSharpness
        val isSteady = detection.confidence >= minConfidence &&
            rawDelta <= maxJitterDelta &&
            totalArea >= 0.15f &&
            isFocusLocked &&
            isGyroSteady &&
            isSharp
        if (!isSteady) {
            steadyStartMs = 0L
            val hintKind = when {
                totalArea < 0.15f -> ScannerStatusHint.MOVE_CLOSER
                !isFocusLocked -> ScannerStatusHint.FOCUSING
                !isGyroSteady -> ScannerStatusHint.HOLD_PHONE_STEADY
                !isSharp -> ScannerStatusHint.IMAGE_BLURRY
                isDouble -> ScannerStatusHint.SCANNING_TWO_PAGES
                else -> ScannerStatusHint.SCANNING
            }
            return Snapshot(
                quad = nextQuad,
                detected = true,
                confidence = detection.confidence,
                phase = AutoScanPhase.ALIGNING,
                stabilityProgress = 0f,
                shouldAutoCapture = false,
                statusHint = hintKind.fallbackText,
                secondaryQuad = nextSecondary,
                isDoublePage = isDouble,
                statusHintKind = hintKind,
            )
        }

        if (steadyStartMs == 0L) {
            steadyStartMs = nowMs
        }
        val elapsed = (nowMs - steadyStartMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / holdDurationMs.toFloat()).coerceIn(0f, 1f)
        val trigger = progress >= 1f
        val issuedToken = if (trigger) {
            val token = ++nextCaptureToken
            inFlightCaptureToken = token
            inFlightCaptureStartedMs = nowMs
            lastCaptureMs = nowMs
            steadyStartMs = 0L
            token
        } else {
            null
        }

        val steadyHintKind = if (trigger) {
            ScannerStatusHint.CAPTURING
        } else if (isDouble) {
            ScannerStatusHint.SCANNING_TWO_PAGES
        } else {
            ScannerStatusHint.SCANNING
        }
        return Snapshot(
            quad = nextQuad,
            detected = true,
            confidence = detection.confidence,
            phase = if (trigger) AutoScanPhase.CAPTURING else AutoScanPhase.HOLD_STEADY,
            stabilityProgress = progress,
            shouldAutoCapture = trigger,
            statusHint = steadyHintKind.fallbackText,
            secondaryQuad = nextSecondary,
            isDoublePage = isDouble,
            captureToken = issuedToken,
            statusHintKind = steadyHintKind,
        )
    }

    companion object {
        const val DEFAULT_MIN_SHARPNESS = 28f
        const val LOW_CONTRAST_SHARPNESS_FLOOR = 3.5f
        const val LOW_CONTRAST_STDDEV = 6f
        const val HIGH_CONTRAST_STDDEV = 32f
        const val DEFAULT_IN_FLIGHT_TIMEOUT_MS = 8_000L
        const val DEFAULT_MAX_TRACKED_FINGERPRINTS = 12

        internal fun computeAdaptiveMinSharpness(
            detection: PageDetectionResult,
            isFocusLocked: Boolean,
            isGyroSteady: Boolean,
            baseMinSharpness: Float = DEFAULT_MIN_SHARPNESS,
        ): Float {
            val contrast = detection.interiorContrast
            if (!isFocusLocked || !isGyroSteady || contrast.isNaN() || contrast < 0f) {
                return baseMinSharpness
            }
            val floor = min(baseMinSharpness, LOW_CONTRAST_SHARPNESS_FLOOR)
            val contrastFactor = ((contrast - LOW_CONTRAST_STDDEV) / (HIGH_CONTRAST_STDDEV - LOW_CONTRAST_STDDEV))
                .coerceIn(0f, 1f)
            return floor + (baseMinSharpness - floor) * contrastFactor
        }
    }
}
