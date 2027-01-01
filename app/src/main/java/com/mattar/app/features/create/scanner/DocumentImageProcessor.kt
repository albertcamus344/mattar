package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import com.mattar.app.features.create.ScanFilterPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin high-quality document imaging pipeline:
 * 1. 4-corner perspective autocrop (homography via [Matrix.setPolyToPoly])
 * 2. Rotation
 * 3. Book-curve & skew flattening (cylindrical mesh dewarp + gutter lift)
 * 4. Border-connected thumb & finger auto-removal (YCbCr skin/intrusion flood-fill + local paper inpaint)
 * 5. Illumination-normalized page cleaning (shadow removal, background whitening, despeckle)
 * 6. Document enhancement filters (Enhanced Color, Adaptive B&W Document, Grayscale, Whiteboard, Warm Paper)
 */
object DocumentImageProcessor {
    internal const val MAX_OUTPUT_LONG_EDGE = 2400

    /**
     * Composites processed front and back ID card bitmaps vertically onto a single portrait
     * white-margin canvas within [maxOutputLongEdge], scaling both sides to equal width and
     * centering them with balanced white margins.
     */
    fun compositeIdCardSides(
        front: Bitmap,
        back: Bitmap,
        maxOutputLongEdge: Int = MAX_OUTPUT_LONG_EDGE,
    ): Bitmap {
        val safeMaxEdge = maxOutputLongEdge.coerceAtLeast(128)
        val frontW = front.width.coerceAtLeast(1)
        val frontH = front.height.coerceAtLeast(1)
        val backW = back.width.coerceAtLeast(1)
        val backH = back.height.coerceAtLeast(1)

        val baseCardW = max(frontW, backW).toFloat()
        val baseFrontH = baseCardW * (frontH.toFloat() / frontW.toFloat())
        val baseBackH = baseCardW * (backH.toFloat() / backW.toFloat())
        val baseMarginX = max(baseCardW * 0.12f, 16f)
        val baseGapY = max(baseCardW * 0.08f, 16f)
        val rawW = baseCardW + 2f * baseMarginX
        val minMarginY = max(baseCardW * 0.14f, 24f)
        val contentH = baseFrontH + baseGapY + baseBackH
        val desiredPortraitH = max(contentH + 2f * minMarginY, rawW * 1.28f)

        val longEdge = max(rawW, desiredPortraitH).coerceAtLeast(1f)
        val scale = if (longEdge > safeMaxEdge) safeMaxEdge.toFloat() / longEdge else 1f

        val outW = (rawW * scale).roundToInt().coerceIn(1, safeMaxEdge)
        val outH = (desiredPortraitH * scale).roundToInt().coerceIn(1, safeMaxEdge)
        val scaledCardW = (baseCardW * scale).roundToInt().coerceIn(1, outW)
        val scaledFrontH = (baseFrontH * scale).roundToInt().coerceAtLeast(1)
        val scaledBackH = (baseBackH * scale).roundToInt().coerceAtLeast(1)
        val scaledGapY = (baseGapY * scale).roundToInt().coerceAtLeast(4)

        val totalStackH = scaledFrontH + scaledGapY + scaledBackH
        val left = ((outW - scaledCardW) / 2).coerceAtLeast(0)
        val topFront = ((outH - totalStackH) / 2).coerceAtLeast(0)
        val topBack = (topFront + scaledFrontH + scaledGapY).coerceAtMost((outH - scaledBackH).coerceAtLeast(0))

        val output = createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            front,
            null,
            android.graphics.Rect(left, topFront, left + scaledCardW, topFront + scaledFrontH),
            paint,
        )
        canvas.drawBitmap(
            back,
            null,
            android.graphics.Rect(left, topBack, left + scaledCardW, topBack + scaledBackH),
            paint,
        )
        return output
    }

    data class ProcessOutput(
        val bitmap: Bitmap,
        val fingerReport: FingerRemovalReport = FingerRemovalReport(),
    )

    /**
     * Automatic post-capture filter selection based on interior page chromaticity.
     * Picks [ScanFilterPreset.BW_DOCUMENT] for pure monochrome printed text pages and
     * [ScanFilterPreset.ENHANCED_COLOR] when colored diagrams, highlights, stamps, or photos are present.
     */
    fun recommendFilterPreset(
        bitmap: Bitmap,
        quad: DocumentQuad = DocumentQuad.FULL_FRAME,
    ): ScanFilterPreset {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 32 || h < 32) return ScanFilterPreset.ENHANCED_COLOR
        val grid = 40
        var total = 0
        var chromatic = 0
        var vivid = 0
        var darkInk = 0
        for (iy in 2 until grid - 2) {
            val v = iy.toFloat() / (grid - 1)
            val lx = quad.topLeft.x + (quad.bottomLeft.x - quad.topLeft.x) * v
            val ly = quad.topLeft.y + (quad.bottomLeft.y - quad.topLeft.y) * v
            val rx = quad.topRight.x + (quad.bottomRight.x - quad.topRight.x) * v
            val ry = quad.topRight.y + (quad.bottomRight.y - quad.topRight.y) * v
            for (ix in 2 until grid - 2) {
                val u = ix.toFloat() / (grid - 1)
                val px = ((lx + (rx - lx) * u) * (w - 1)).toInt().coerceIn(0, w - 1)
                val py = ((ly + (ry - ly) * u) * (h - 1)).toInt().coerceIn(0, h - 1)
                val c = bitmap[px, py]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val chroma = maxC - minC
                val luma = (r * 77 + g * 150 + b * 29) shr 8
                if (chroma >= 34) chromatic++
                if (chroma >= 64) vivid++
                if (luma < 95 && chroma < 28) darkInk++
                total++
            }
        }
        if (total < 64) return ScanFilterPreset.ENHANCED_COLOR
        val chromaticRatio = chromatic.toFloat() / total
        val vividRatio = vivid.toFloat() / total
        val inkRatio = darkInk.toFloat() / total
        return if (chromaticRatio < 0.015f && vividRatio < 0.005f && inkRatio >= 0.012f) {
            ScanFilterPreset.BW_DOCUMENT
        } else {
            ScanFilterPreset.ENHANCED_COLOR
        }
    }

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
        maxOutputLongEdge: Int = MAX_OUTPUT_LONG_EDGE,
    ): ProcessOutput {
        // 1. Perspective unwarping / autocrop
        var current = warpPerspective(rawBitmap, quad, maxOutputLongEdge)

        // 2. Rotation (90-degree increments)
        val normRot = ((rotationDeg % 360) + 360) % 360
        if (normRot != 0) {
            val m = Matrix().apply { postRotate(normRot.toFloat()) }
            current = runCatching {
                Bitmap.createBitmap(current, 0, 0, current.width, current.height, m, true)
            }.getOrDefault(current)
        }

        // 3. Page flattening (book-curve dewarp + spine illumination correction)
        if (flattenPage && flattenStrength > 0.02f) {
            current = flattenCurvedPage(current, flattenStrength.coerceIn(0f, 1f))
        }

        // 4. Thumb & finger auto-removal along page borders
        var fingerReport = FingerRemovalReport()
        if (removeFingers) {
            val (cleanedBmp, report) = removeFingersAndThumbs(current)
            current = cleanedBmp
            fingerReport = report
        }

        // 5. Page cleaning (shadow removal, uneven lighting normalization & despeckle)
        if (cleanPage && cleanStrength > 0.02f) {
            current = cleanDocumentPage(current, cleanStrength.coerceIn(0f, 1f))
        }

        // 6. Document filter preset
        current = applyScanFilter(current, filter)

        return ProcessOutput(bitmap = current, fingerReport = fingerReport)
    }

    /**
     * Applies only stages 5-6 (page cleaning and document filter preset) to an already
     * warped, rotated, dewarped, and finger-removed intermediate bitmap.
     */
    fun applyToneAndFilter(
        geometryBitmap: Bitmap,
        filter: ScanFilterPreset,
        cleanPage: Boolean,
        cleanStrength: Float,
    ): Bitmap {
        var current = geometryBitmap
        if (cleanPage && cleanStrength > 0.02f) {
            current = cleanDocumentPage(current, cleanStrength.coerceIn(0f, 1f))
        }
        val filtered = applyScanFilter(current, filter)
        return if (filtered === geometryBitmap) {
            geometryBitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            filtered
        }
    }

    /**
     * Performs 4-point perspective unwarping from [quad] in normalized coordinates into a
     * flat rectangular document bitmap preserving the natural page aspect ratio.
     */
    fun warpPerspective(
        src: Bitmap,
        quad: DocumentQuad,
        maxOutputLongEdge: Int = MAX_OUTPUT_LONG_EDGE,
    ): Bitmap {
        val sw = src.width.toFloat()
        val sh = src.height.toFloat()
        if (sw < 32f || sh < 32f) return src

        val q = if (quad.isConvex() && quad.area() > 0.02f) quad else DocumentQuad.FULL_FRAME
        val tlX = q.topLeft.x * sw
        val tlY = q.topLeft.y * sh
        val trX = q.topRight.x * sw
        val trY = q.topRight.y * sh
        val brX = q.bottomRight.x * sw
        val brY = q.bottomRight.y * sh
        val blX = q.bottomLeft.x * sw
        val blY = q.bottomLeft.y * sh

        val topW = hypot(trX - tlX, trY - tlY)
        val botW = hypot(brX - blX, brY - blY)
        val leftH = hypot(blX - tlX, blY - tlY)
        val rightH = hypot(brX - trX, brY - trY)

        var dstW = max(topW, botW).roundToInt().coerceAtLeast(64)
        var dstH = max(leftH, rightH).roundToInt().coerceAtLeast(64)

        val longEdge = max(dstW, dstH)
        if (longEdge > maxOutputLongEdge) {
            val scale = maxOutputLongEdge.toFloat() / longEdge.toFloat()
            dstW = (dstW * scale).roundToInt().coerceAtLeast(64)
            dstH = (dstH * scale).roundToInt().coerceAtLeast(64)
        }

        val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val dstPts = floatArrayOf(0f, 0f, dstW.toFloat(), 0f, dstW.toFloat(), dstH.toFloat(), 0f, dstH.toFloat())

        val matrix = Matrix()
        val ok = matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        if (!ok) return src

        val out = createBitmap(dstW, dstH)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    /**
     * Flattens cylindrical book-page curvature and subtle bow distortion using a 24x24 mesh warp,
     * plus gentle luminance compensation near curved left/right spine margins.
     */
    fun flattenCurvedPage(src: Bitmap, strength: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 64 || h < 64) return src

        val s = strength.coerceIn(0f, 1f)
        val meshW = 24
        val meshH = 24
        val verts = FloatArray((meshW + 1) * (meshH + 1) * 2)

        // Estimate whether left or right edge is darker (book spine side) to bias curvature correction
        val spineBias = estimateSpineBias(src)
        val maxArcY = h * 0.032f * s
        val maxStretchX = w * 0.022f * s

        var idx = 0
        for (j in 0..meshH) {
            val v = j.toFloat() / meshH.toFloat() // 0..1 top to bottom
            val vCentered = (v - 0.5f) * 2f // -1..1
            for (i in 0..meshW) {
                val u = i.toFloat() / meshW.toFloat() // 0..1 left to right
                // Smooth cylindrical arch: edges curl inward toward vertical center
                val edgeCurve = sin(u * PI).toFloat() // 0 at left/right edges, 1 at center
                // Pull top/bottom edges outward near left/right margins to straighten bowed lines
                val dy = vCentered * (1f - edgeCurve) * maxArcY

                // Compensate horizontal foreshortening near curved margins (stronger on spine side)
                val uCentered = (u - 0.5f) * 2f // -1..1
                val spineWeight = if (u < 0.5f) 1f + spineBias * 0.45f else 1f - spineBias * 0.45f
                val dx = -uCentered * (1f - abs(uCentered)) * maxStretchX * spineWeight

                verts[idx++] = (u * w + dx).coerceIn(0f, w.toFloat())
                verts[idx++] = (v * h + dy).coerceIn(0f, h.toFloat())
            }
        }

        val out = createBitmap(w, h)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmapMesh(src, meshW, meshH, verts, 0, null, 0, paint)

        // Gentle gutter brightness compensation if strong spine shadow was detected
        if (abs(spineBias) > 0.15f) {
            val pixels = IntArray(w * h)
            out.getPixels(pixels, 0, w, 0, 0, w, h)
            val gutterWidth = (w * 0.18f).toInt().coerceAtLeast(1)
            val fromLeft = spineBias > 0f
            for (y in 0 until h) {
                val row = y * w
                for (d in 0 until gutterWidth) {
                    val t = 1f - (d.toFloat() / gutterWidth.toFloat())
                    val boost = 1f + t * t * 0.22f * s
                    val x = if (fromLeft) d else (w - 1 - d)
                    val px = pixels[row + x]
                    val r = (((px shr 16) and 0xFF) * boost).toInt().coerceIn(0, 255)
                    val g = (((px shr 8) and 0xFF) * boost).toInt().coerceIn(0, 255)
                    val b = ((px and 0xFF) * boost).toInt().coerceIn(0, 255)
                    pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            out.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        return out
    }

    /**
     * Returns +1 if left margin is darker than right (book spine on left), -1 if right is darker.
     */
    private fun estimateSpineBias(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        val band = (w * 0.10f).toInt().coerceAtLeast(4)
        var leftSum = 0L
        var rightSum = 0L
        var count = 0
        val stepY = max(1, h / 40)
        val stepX = max(1, band / 8)
        for (y in (h / 8) until (h * 7 / 8) step stepY) {
            for (dx in 0 until band step stepX) {
                val lp = bmp[dx, y]
                val rp = bmp[w - 1 - dx, y]
                leftSum += (((lp shr 16) and 0xFF) * 77 + ((lp shr 8) and 0xFF) * 150 + (lp and 0xFF) * 29) shr 8
                rightSum += (((rp shr 16) and 0xFF) * 77 + ((rp shr 8) and 0xFF) * 150 + (rp and 0xFF) * 29) shr 8
                count++
            }
        }
        if (count == 0) return 0f
        val diff = (rightSum - leftSum).toFloat() / count.toFloat()
        return (diff / 35f).coerceIn(-1f, 1f)
    }

    /**
     * Detects thumbs/fingers encroaching from the page borders via YCbCr skin-tone classification
     * constrained to 4-connected border components, then smoothly inpaints them with the local
     * clean paper background color.
     */
    fun removeFingersAndThumbs(src: Bitmap): Pair<Bitmap, FingerRemovalReport> {
        val w = src.width
        val h = src.height
        if (w < 64 || h < 64) return src to FingerRemovalReport()

        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        // Work on a 1/2-scale mask for fast flood-fill & dilation
        val mw = (w + 1) / 2
        val mh = (h + 1) / 2
        val candidate = BooleanArray(mw * mh)

        val marginX = (mw * 0.20f).toInt().coerceAtLeast(8)
        val marginY = (mh * 0.14f).toInt().coerceAtLeast(8)

        // Classify skin-tone pixels strictly inside the outer border band
        for (my in 0 until mh) {
            val sy = (my * 2).coerceAtMost(h - 1)
            val inTopBot = my < marginY || my >= mh - marginY
            for (mx in 0 until mw) {
                if (!inTopBot && mx >= marginX && mx < mw - marginX) continue
                val sx = (mx * 2).coerceAtMost(w - 1)
                val px = pixels[sy * w + sx]
                if (isSkinToneRgb(px)) {
                    candidate[my * mw + mx] = true
                }
            }
        }

        // Flood-fill ONLY from border pixels (within 3px of page perimeter) so interior skin tones
        // (e.g., ID photos or portraits) are never touched.
        val fingerMask = BooleanArray(mw * mh)
        val queue = IntArray(mw * mh)
        var head = 0
        var tail = 0

        fun seed(mx: Int, my: Int) {
            val idx = my * mw + mx
            if (candidate[idx] && !fingerMask[idx]) {
                fingerMask[idx] = true
                queue[tail++] = idx
            }
        }

        val borderSeed = 3
        for (x in 0 until mw) {
            for (d in 0 until min(borderSeed, mh)) {
                seed(x, d)
                seed(x, mh - 1 - d)
            }
        }
        for (y in 0 until mh) {
            for (d in 0 until min(borderSeed, mw)) {
                seed(d, y)
                seed(mw - 1 - d, y)
            }
        }

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % mw
            val cy = cur / mw
            if (cx > 0 && candidate[cur - 1] && !fingerMask[cur - 1]) {
                fingerMask[cur - 1] = true
                queue[tail++] = cur - 1
            }
            if (cx + 1 < mw && candidate[cur + 1] && !fingerMask[cur + 1]) {
                fingerMask[cur + 1] = true
                queue[tail++] = cur + 1
            }
            if (cy > 0 && candidate[cur - mw] && !fingerMask[cur - mw]) {
                fingerMask[cur - mw] = true
                queue[tail++] = cur - mw
            }
            if (cy + 1 < mh && candidate[cur + mw] && !fingerMask[cur + mw]) {
                fingerMask[cur + mw] = true
                queue[tail++] = cur + mw
            }
        }

        // Require at least a small meaningful thumb/finger patch (> 0.12% of page)
        val rawMaskRatio = tail.toFloat() / (mw * mh).toFloat()
        if (rawMaskRatio < 0.0012f) {
            return src to FingerRemovalReport(fingersDetected = false, removedAreaPct = 0f)
        }

        // Dilate mask by 3 half-res pixels (~6 full-res px) to cover finger shadow fringe
        var dilated = fingerMask
        repeat(3) {
            val next = dilated.copyOf()
            for (y in 1 until mh - 1) {
                val r = y * mw
                for (x in 1 until mw - 1) {
                    if (dilated[r + x] || dilated[r + x - 1] || dilated[r + x + 1] ||
                        dilated[r - mw + x] || dilated[r + mw + x]
                    ) {
                        next[r + x] = true
                    }
                }
            }
            dilated = next
        }

        // Estimate clean paper background RGB from bright non-masked interior margin pixels
        val paperRgb = estimatePaperBackgroundColor(pixels, w, h, dilated, mw, mh)
        val pR = (paperRgb shr 16) and 0xFF
        val pG = (paperRgb shr 8) and 0xFF
        val pB = paperRgb and 0xFF

        // Soft feather distance mask (2 passes of box smoothing on mask alpha)
        val alphaMask = FloatArray(mw * mh) { if (dilated[it]) 1f else 0f }
        val smoothAlpha = boxBlurFloat(boxBlurFloat(alphaMask, mw, mh, 2), mw, mh, 2)

        var removedCount = 0
        for (y in 0 until h) {
            val my = (y / 2).coerceAtMost(mh - 1)
            val row = y * w
            val mRow = my * mw
            for (x in 0 until w) {
                val mx = (x / 2).coerceAtMost(mw - 1)
                val a = smoothAlpha[mRow + mx]
                if (a <= 0.01f) continue
                if (a > 0.5f) removedCount++
                val px = pixels[row + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val outR = (r + (pR - r) * a).roundToInt().coerceIn(0, 255)
                val outG = (g + (pG - g) * a).roundToInt().coerceIn(0, 255)
                val outB = (b + (pB - b) * a).roundToInt().coerceIn(0, 255)
                pixels[row + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }

        val out = createBitmap(w, h)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        val removedPct = (removedCount.toFloat() / (w * h).toFloat()) * 100f
        return out to FingerRemovalReport(fingersDetected = true, removedAreaPct = removedPct)
    }

    /**
     * YCbCr skin-tone classifier tuned to detect fingers/thumbs across diverse skin tones
     * while rejecting neutral white/gray paper and black text.
     */
    private fun isSkinToneRgb(px: Int): Boolean {
        val r = (px shr 16) and 0xFF
        val g = (px shr 8) and 0xFF
        val b = px and 0xFF
        // Reject near-neutral paper/gray pixels immediately
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        if (maxC - minC < 16) return false
        if (r < g || r < b) return false

        val y = (0.299f * r + 0.587f * g + 0.114f * b)
        val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
        return y in 42f..242f && cb in 75f..128f && cr in 132f..178f
    }

    private fun estimatePaperBackgroundColor(
        pixels: IntArray,
        w: Int,
        h: Int,
        mask: BooleanArray,
        mw: Int,
        mh: Int,
    ): Int {
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var count = 0
        val stepY = max(1, h / 48)
        val stepX = max(1, w / 48)
        for (y in stepY until h - stepY step stepY) {
            val my = (y / 2).coerceAtMost(mh - 1)
            for (x in stepX until w - stepX step stepX) {
                val mx = (x / 2).coerceAtMost(mw - 1)
                if (mask[my * mw + mx]) continue
                val px = pixels[y * w + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                if (lum >= 165) {
                    sumR += r
                    sumG += g
                    sumB += b
                    count++
                }
            }
        }
        return if (count > 0) {
            Color.rgb((sumR / count).toInt(), (sumG / count).toInt(), (sumB / count).toInt())
        } else {
            Color.rgb(248, 248, 246)
        }
    }

    /**
     * Removes uneven lighting, cast shadows, and background discoloration by estimating the local
     * bright-envelope illumination map and normalizing each pixel against it, followed by gentle
     * background despeckling.
     */
    fun cleanDocumentPage(src: Bitmap, strength: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 32 || h < 32) return src

        val s = strength.coerceIn(0f, 1f)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        // Downsample to 1/8th scale to build the background illumination surface
        val bw = (w / 8).coerceIn(16, 180)
        val bh = (h / 8).coerceIn(16, 240)
        val bgR = FloatArray(bw * bh)
        val bgG = FloatArray(bw * bh)
        val bgB = FloatArray(bw * bh)

        // Sample the brightest pixel in each 8x8 block (morphological dilation / bright envelope)
        for (by in 0 until bh) {
            val y0 = (by * h) / bh
            val y1 = min(h, ((by + 1) * h) / bh)
            for (bx in 0 until bw) {
                val x0 = (bx * w) / bw
                val x1 = min(w, ((bx + 1) * w) / bw)
                var maxLum = -1
                var bestR = 240
                var bestG = 240
                var bestB = 240
                for (y in y0 until y1 step max(1, (y1 - y0) / 3)) {
                    val row = y * w
                    for (x in x0 until x1 step max(1, (x1 - x0) / 3)) {
                        val px = pixels[row + x]
                        val r = (px shr 16) and 0xFF
                        val g = (px shr 8) and 0xFF
                        val b = px and 0xFF
                        val lum = (r * 77 + g * 150 + b * 29) shr 8
                        if (lum > maxLum) {
                            maxLum = lum
                            bestR = r
                            bestG = g
                            bestB = b
                        }
                    }
                }
                val idx = by * bw + bx
                bgR[idx] = bestR.toFloat()
                bgG[idx] = bestG.toFloat()
                bgB[idx] = bestB.toFloat()
            }
        }

        // Dilate once more + smooth twice so dark headers/stamps never create halos
        val sR = boxBlurFloat(boxBlurFloat(dilateFloat3x3(bgR, bw, bh), bw, bh, 3), bw, bh, 3)
        val sG = boxBlurFloat(boxBlurFloat(dilateFloat3x3(bgG, bw, bh), bw, bh, 3), bw, bh, 3)
        val sB = boxBlurFloat(boxBlurFloat(dilateFloat3x3(bgB, bw, bh), bw, bh, 3), bw, bh, 3)

        val targetWhite = 250f
        for (y in 0 until h) {
            val fy = (y.toFloat() / h) * (bh - 1)
            val by0 = fy.toInt().coerceIn(0, bh - 1)
            val by1 = min(bh - 1, by0 + 1)
            val wy = fy - by0
            val row = y * w

            for (x in 0 until w) {
                val fx = (x.toFloat() / w) * (bw - 1)
                val bx0 = fx.toInt().coerceIn(0, bw - 1)
                val bx1 = min(bw - 1, bx0 + 1)
                val wx = fx - bx0

                val i00 = by0 * bw + bx0
                val i10 = by0 * bw + bx1
                val i01 = by1 * bw + bx0
                val i11 = by1 * bw + bx1

                val lr = bilerp(sR[i00], sR[i10], sR[i01], sR[i11], wx, wy).coerceAtLeast(42f)
                val lg = bilerp(sG[i00], sG[i10], sG[i01], sG[i11], wx, wy).coerceAtLeast(42f)
                val lb = bilerp(sB[i00], sB[i10], sB[i01], sB[i11], wx, wy).coerceAtLeast(42f)

                val px = pixels[row + x]
                val r = ((px shr 16) and 0xFF).toFloat()
                val g = ((px shr 8) and 0xFF).toFloat()
                val b = (px and 0xFF).toFloat()

                // Illumination division
                var nr = (r / lr * targetWhite).coerceIn(0f, 255f)
                var ng = (g / lg * targetWhite).coerceIn(0f, 255f)
                var nb = (b / lb * targetWhite).coerceIn(0f, 255f)

                // Softly snap near-white paper speckles to clean white
                if (nr > 226f && ng > 226f && nb > 226f) {
                    val push = ((min(nr, min(ng, nb)) - 226f) / 29f).coerceIn(0f, 1f)
                    nr += (255f - nr) * push * 0.85f
                    ng += (255f - ng) * push * 0.85f
                    nb += (255f - nb) * push * 0.85f
                }

                val outR = (r + (nr - r) * s).roundToInt().coerceIn(0, 255)
                val outG = (g + (ng - g) * s).roundToInt().coerceIn(0, 255)
                val outB = (b + (nb - b) * s).roundToInt().coerceIn(0, 255)
                pixels[row + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }

        val out = createBitmap(w, h)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Applies the chosen [ScanFilterPreset] to [src].
     * Uses fast local adaptive thresholding (integral image) for [ScanFilterPreset.BW_DOCUMENT]
     * so text stays crisp even under uneven lighting.
     */
    fun applyScanFilter(src: Bitmap, preset: ScanFilterPreset): Bitmap {
        if (preset == ScanFilterPreset.ORIGINAL) return src
        if (preset == ScanFilterPreset.BW_DOCUMENT) {
            return applyAdaptiveBwDocument(src)
        }

        val out = createBitmap(src.width, src.height)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val colorMatrix = when (preset) {
            ScanFilterPreset.ORIGINAL -> ColorMatrix()
            ScanFilterPreset.ENHANCED_COLOR -> {
                val contrast = 1.32f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 10f
                val cm = ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                val sat = ColorMatrix().apply { setSaturation(1.24f) }
                cm.preConcat(sat)
                cm
            }
            ScanFilterPreset.GRAYSCALE -> {
                val cm = ColorMatrix().apply { setSaturation(0f) }
                val contrast = 1.28f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 10f
                cm.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            contrast, 0f, 0f, 0f, translate,
                            0f, contrast, 0f, 0f, translate,
                            0f, 0f, contrast, 0f, translate,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
                cm
            }
            ScanFilterPreset.WHITEBOARD -> {
                val contrast = 1.48f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 22f
                val cm = ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                val sat = ColorMatrix().apply { setSaturation(1.42f) }
                cm.preConcat(sat)
                cm
            }
            ScanFilterPreset.WARM_PAPER -> {
                val contrast = 1.16f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 6f
                ColorMatrix(
                    floatArrayOf(
                        contrast * 1.03f, 0f, 0f, 0f, translate + 4f,
                        0f, contrast * 1.01f, 0f, 0f, translate + 2f,
                        0f, 0f, contrast * 0.94f, 0f, translate - 2f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
            }
            ScanFilterPreset.BW_DOCUMENT -> ColorMatrix()
        }

        paint.colorFilter = ColorMatrixColorFilter(colorMatrix)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    /**
     * Integral-image (summed-area table) local adaptive thresholding with soft anti-aliased
     * text edges for crisp B&W document scans.
     */
    private fun applyAdaptiveBwDocument(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val luma = IntArray(w * h)
        for (i in pixels.indices) {
            val px = pixels[i]
            luma[i] = (((px shr 16) and 0xFF) * 77 + ((px shr 8) and 0xFF) * 150 + (px and 0xFF) * 29) shr 8
        }

        // Build integral image with 1-pixel padding: size (w+1) x (h+1)
        val stride = w + 1
        val integral = LongArray(stride * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            val srcOff = y * w
            val dstOff = (y + 1) * stride
            val prevOff = y * stride
            for (x in 0 until w) {
                rowSum += luma[srcOff + x]
                integral[dstOff + x + 1] = integral[prevOff + x + 1] + rowSum
            }
        }

        val radius = (min(w, h) / 28).coerceIn(10, 32)
        for (y in 0 until h) {
            val y0 = (y - radius).coerceAtLeast(0)
            val y1 = (y + radius).coerceAtMost(h - 1)
            val rowOff = y * w
            val topOff = y0 * stride
            val botOff = (y1 + 1) * stride
            for (x in 0 until w) {
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(w - 1)
                val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                val sum = integral[botOff + x1 + 1] - integral[topOff + x1 + 1] -
                    integral[botOff + x0] + integral[topOff + x0]
                val localMean = (sum / area).toInt()
                val v = luma[rowOff + x]
                // Soft ramp around (localMean - 18) for smooth anti-aliased glyphs
                val threshold = (localMean - 18).coerceIn(32, 228)
                val diff = v - threshold
                val outVal = when {
                    diff >= 12 -> 255
                    diff <= -18 -> 12
                    else -> (((diff + 18).toFloat() / 30f) * 243f + 12f).roundToInt().coerceIn(12, 255)
                }
                pixels[rowOff + x] = (0xFF shl 24) or (outVal shl 16) or (outVal shl 8) or outVal
            }
        }

        val out = createBitmap(w, h)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun dilateFloat3x3(src: FloatArray, w: Int, h: Int): FloatArray {
        val dst = src.copyOf()
        for (y in 1 until h - 1) {
            val r = y * w
            for (x in 1 until w - 1) {
                var m = src[r + x]
                for (dy in -1..1) {
                    val rr = (y + dy) * w
                    for (dx in -1..1) {
                        val v = src[rr + x + dx]
                        if (v > m) m = v
                    }
                }
                dst[r + x] = m
            }
        }
        return dst
    }

    private fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                var cnt = 0
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                for (k in x0..x1) {
                    sum += src[row + k]
                    cnt++
                }
                tmp[row + x] = sum / cnt
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) {
                var sum = 0f
                var cnt = 0
                val y0 = max(0, y - radius)
                val y1 = min(h - 1, y + radius)
                for (k in y0..y1) {
                    sum += tmp[k * w + x]
                    cnt++
                }
                dst[y * w + x] = sum / cnt
            }
        }
        return dst
    }

    private fun bilerp(c00: Float, c10: Float, c01: Float, c11: Float, wx: Float, wy: Float): Float {
        val top = c00 + (c10 - c00) * wx
        val bot = c01 + (c11 - c01) * wx
        return top + (bot - top) * wy
    }
}
