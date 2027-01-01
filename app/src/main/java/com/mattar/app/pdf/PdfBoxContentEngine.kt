package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.mattar.app.model.PdfImageBlock
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Logcat tag for text/content engine diagnostics. */
internal const val EDIT_LOG_TAG = "MattarEdit"

/**
 * PDFBox-backed non-text utility engine for image extraction and manipulation,
 * page tree mutations (delegated to [PdfBoxPageOps]), and page bitmap rendering.
 *
 * All PDF text extraction, hit-testing, live glyph layout, text insertion, reflow,
 * and text saves run in native Rust (`RustPdfEditingBackend`).
 */
class PdfBoxContentEngine(private val context: Context? = null) {
    init {
        PdfBoxRuntime.registerContext(context)
    }

    fun extractImageBlocks(file: File): List<PdfImageBlock> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            extractImageBlocks(doc)
        }
    }

    fun extractImageBlocks(doc: PDDocument): List<PdfImageBlock> =
        extractImageBlocks(doc, (0 until doc.numberOfPages).toSet())

    fun extractImageBlocks(doc: PDDocument, pageIndices: Set<Int>): List<PdfImageBlock> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfImageBlock>()
            val totalPages = doc.numberOfPages
            for (index in pageIndices.sorted()) {
                if (index !in 0 until totalPages) continue
                val page = doc.getPage(index)
                val collector = ImageCollector(page)
                runCatching { collector.processPage(page) }
                collector.images.forEachIndexed { pageLocalIndex, image ->
                    if (image.bounds.width() > 4f && image.bounds.height() > 4f) {
                        result += PdfImageBlock(
                            id = "i${index}_$pageLocalIndex",
                            pageIndex = index,
                            resourceName = image.resourceName,
                            x = image.bounds.left,
                            y = image.bounds.top,
                            width = image.bounds.width(),
                            height = image.bounds.height(),
                            occurrence = image.occurrence,
                        )
                    }
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    /**
     * Renders [pageIndex] of [file] at [targetWidthPx] (aligned to 4-pixel width).
     * Prefers native PDFium ([PdfDocumentSession]) on Android devices when [context] is
     * available and falls back to PDFBox's [PDFRenderer] when PDFium is unavailable or returns
     * `null` (returning `null` for [android.graphics.Color.TRANSPARENT] backgrounds on fallback).
     */
    fun renderPageBitmap(
        file: File,
        pageIndex: Int,
        targetWidthPx: Int,
        backgroundColor: Int = android.graphics.Color.WHITE,
    ): Bitmap? {
        val requested = targetWidthPx.coerceIn(
            PdfDocumentSession.MIN_RENDER_WIDTH,
            PdfDocumentSession.MAX_RENDER_WIDTH,
        )
        val alignedWidth = (requested + 3) and 3.inv()
        val isAndroidDeviceRuntime = android.os.Build.FINGERPRINT != null &&
            !android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) &&
            System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) == true
        if (isAndroidDeviceRuntime) {
            val pdfiumBitmap = runCatching {
                val ctx = context ?: return@runCatching null
                PdfDocumentSession(ctx, file, preloadPages = setOf(pageIndex), textBackend = null).use { session ->
                    session.renderPage(pageIndex, alignedWidth, renderAnnot = true, backgroundColor = backgroundColor)
                }
            }.getOrNull()
            if (pdfiumBitmap != null) return pdfiumBitmap
        }
        if (backgroundColor == android.graphics.Color.TRANSPARENT) return null

        return PdfBoxMemory.withDocument<Bitmap?>(file, null) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@withDocument null
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: return@withDocument null
            val rot = ((page.rotation % 360) + 360) % 360
            val visualWidthPt = if (rot == 90 || rot == 270) crop.height else crop.width
            if (!visualWidthPt.isFinite() || visualWidthPt <= 0f) return@withDocument null
            val requestedScale = alignedWidth.toFloat() / visualWidthPt
            val safeScale = PdfBoxRenderBounds.computeSafeScale(
                pageWidthPt = crop.width,
                pageHeightPt = crop.height,
                rotationDegrees = page.rotation,
                requestedScale = requestedScale,
                maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
                maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
                maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
            ) ?: return@withDocument null
            PDFRenderer(doc).renderImage(pageIndex, safeScale)
        }
    }

    fun moveImage(file: File, block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float): Boolean {
        if (abs(deltaXPt) < 0.01f && abs(deltaYPt) < 0.01f) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            if (block.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(block.pageIndex)
            val pageBox = page.cropBox ?: page.mediaBox
            val pageW = (pageBox?.width ?: 612f).coerceAtLeast(1f)
            val pageH = (pageBox?.height ?: 792f).coerceAtLeast(1f)
            val maxX = (pageW - block.width).coerceAtLeast(0f)
            val maxY = (pageH - block.height).coerceAtLeast(0f)
            val clampedX = (block.x + deltaXPt).coerceIn(0f, maxX)
            val clampedY = (block.y + deltaYPt).coerceIn(0f, maxY)
            val clampedDx = clampedX - block.x
            val clampedDy = clampedY - block.y
            if (abs(clampedDx) < 0.01f && abs(clampedDy) < 0.01f) return@editDocument false
            val editor = PdfImageTransformEditor(doc, page, block.resourceName, block.occurrence)
            editor.rewrite(newResourceName = null, deltaX = clampedDx, deltaY = clampedDy)
        }
    }

    fun resizeImage(
        file: File,
        block: PdfImageBlock,
        newX: Float,
        newY: Float,
        newWidth: Float,
        newHeight: Float,
    ): Boolean {
        if (newWidth <= 2f || newHeight <= 2f) return false
        return editImage(file, block) { editor ->
            editor.rewrite(
                newResourceName = null,
                newBounds = RectF(newX, newY, newX + newWidth, newY + newHeight),
            )
        }
    }

    fun flipImage(
        file: File,
        block: PdfImageBlock,
        horizontal: Boolean,
        vertical: Boolean,
    ): Boolean {
        if (!horizontal && !vertical) return true
        return editImage(file, block) { editor ->
            editor.rewrite(
                newResourceName = null,
                flipHorizontal = horizontal,
                flipVertical = vertical,
            )
        }
    }

    fun rotateImage(
        file: File,
        block: PdfImageBlock,
        deltaDegrees: Float,
    ): Boolean {
        if (abs(deltaDegrees) < 0.05f) return true
        return editImage(file, block) { editor ->
            editor.rewrite(
                newResourceName = null,
                rotateDegrees = deltaDegrees,
            )
        }
    }

    fun cropImage(
        file: File,
        block: PdfImageBlock,
        cropX: Float,
        cropY: Float,
        cropWidth: Float,
        cropHeight: Float,
    ): Boolean {
        if (cropWidth <= 1f || cropHeight <= 1f) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            if (block.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(block.pageIndex)
            val collector = ImageCollector(page)
            runCatching { collector.processPage(page) }
            val matched = collector.images.firstOrNull {
                it.resourceName == block.resourceName && it.occurrence == block.occurrence
            } ?: collector.images.firstOrNull {
                it.resourceName == block.resourceName
            }
            val imgBounds = matched?.bounds ?: RectF(
                block.x,
                block.y,
                block.x + block.width,
                block.y + block.height,
            )
            val clampedLeft = cropX.coerceIn(imgBounds.left, (imgBounds.right - 1f).coerceAtLeast(imgBounds.left))
            val clampedTop = cropY.coerceIn(imgBounds.top, (imgBounds.bottom - 1f).coerceAtLeast(imgBounds.top))
            val clampedRight = (cropX + cropWidth).coerceIn((clampedLeft + 1f).coerceAtMost(imgBounds.right), imgBounds.right)
            val clampedBottom = (cropY + cropHeight).coerceIn((clampedTop + 1f).coerceAtMost(imgBounds.bottom), imgBounds.bottom)
            val targetRect = RectF(clampedLeft, clampedTop, clampedRight, clampedBottom)

            val xobj = runCatching {
                page.resources?.getXObject(COSName.getPDFName(block.resourceName))
            }.getOrNull() as? PDImageXObject

            val croppedBitmap = xobj?.let { pdImg ->
                runCatching {
                    val src = PdfBoxMemory.decodeImageSafely(pdImg) ?: return@runCatching null
                    var cropped: Bitmap? = null
                    try {
                        val pageCrop = page.cropBox ?: page.mediaBox
                        cropped = cropBitmapForVisualRect(
                            src = src,
                            imgBounds = imgBounds,
                            targetRect = targetRect,
                            pageCropLowerLeftX = pageCrop.lowerLeftX,
                            pageCropLowerLeftY = pageCrop.lowerLeftY,
                            pageCropHeight = pageCrop.height,
                            ctm = matched?.ctm,
                            pageCropWidth = pageCrop.width,
                            pageRotation = page.rotation,
                        )
                        cropped
                    } finally {
                        if (cropped !== src && !src.isRecycled) {
                            src.recycle()
                        }
                    }
                }.getOrNull()
            }

            val editor = PdfImageTransformEditor(doc, page, block.resourceName, block.occurrence)
            if (croppedBitmap != null) {
                val newImage = try {
                    LosslessFactory.createFromImage(doc, croppedBitmap)
                } finally {
                    if (!croppedBitmap.isRecycled) {
                        croppedBitmap.recycle()
                    }
                }
                val newResName = page.resources.add(newImage).name
                editor.rewrite(
                    newResourceName = newResName,
                    newBounds = targetRect,
                    resetToUprightBounds = true,
                )
            } else {
                editor.rewrite(newResourceName = null, clipBounds = targetRect)
            }
        }
    }

    fun deleteImage(file: File, block: PdfImageBlock): Boolean {
        return editImage(file, block) { editor ->
            editor.rewrite(newResourceName = null)
        }
    }

    fun replaceImage(file: File, block: PdfImageBlock, bitmap: Bitmap): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (block.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(block.pageIndex)
            val image = LosslessFactory.createFromImage(doc, bitmap)
            val resourceName = page.resources.add(image).name
            val editor = PdfImageTransformEditor(doc, page, block.resourceName, block.occurrence)
            editor.rewrite(newResourceName = resourceName)
        }
    }

    private fun editImage(
        file: File,
        block: PdfImageBlock,
        operation: (PdfImageTransformEditor) -> Boolean,
    ): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (block.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(block.pageIndex)
            val editor = PdfImageTransformEditor(doc, page, block.resourceName, block.occurrence)
            operation(editor)
        }
    }

    fun addImage(
        file: File,
        pageIndex: Int,
        bitmap: Bitmap,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): Boolean {
        if (width <= 0f || height <= 0f) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: return@editDocument false
            val placement = visualRectToPdfAffine(
                visualRect = RectF(x, y, x + width, y + height),
                crop = crop,
                rotationDegrees = page.rotation,
            )
            val image = LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                cs.saveGraphicsState()
                cs.transform(
                    com.tom_roush.pdfbox.util.Matrix(
                        placement.a,
                        placement.b,
                        placement.c,
                        placement.d,
                        placement.e,
                        placement.f,
                    ),
                )
                cs.drawImage(image, 0f, 0f, 1f, 1f)
                cs.restoreGraphicsState()
            }
            true
        }
    }

    fun rotatePage(file: File, pageIndex: Int, deltaDegrees: Int): Boolean =
        PdfBoxPageOps.rotatePage(file, pageIndex, deltaDegrees)

    fun rotatePages(file: File, pageIndices: Collection<Int>, deltaDegrees: Int): Boolean =
        PdfBoxPageOps.rotatePages(file, pageIndices, deltaDegrees)

    fun deletePage(file: File, pageIndex: Int): Boolean =
        PdfBoxPageOps.deletePage(file, pageIndex)

    fun deletePages(file: File, pageIndices: Collection<Int>): Boolean =
        PdfBoxPageOps.deletePages(file, pageIndices)

    fun duplicatePage(file: File, pageIndex: Int): Boolean =
        PdfBoxPageOps.duplicatePage(file, pageIndex)

    fun duplicatePages(file: File, pageIndices: Collection<Int>): Boolean =
        PdfBoxPageOps.duplicatePages(file, pageIndices)

    fun reorderPages(file: File, newOrder: List<Int>): Boolean =
        PdfBoxPageOps.reorderPages(file, newOrder)

    private class ImageCollector(page: PDPage) : PDFGraphicsStreamEngine(page) {
        data class FoundImage(
            val resourceName: String,
            val occurrence: Int,
            val bounds: RectF,
            val ctm: com.tom_roush.pdfbox.util.Matrix,
        )

        val images = mutableListOf<FoundImage>()
        private val occurrences = HashMap<String, Int>()
        private var pendingName: String? = null
        private var depth = 0

        override fun showForm(form: PDFormXObject) {
            depth++
            try {
                super.showForm(form)
            } finally {
                depth--
            }
        }

        override fun showTransparencyGroup(form: PDTransparencyGroup) {
            depth++
            try {
                super.showTransparencyGroup(form)
            } finally {
                depth--
            }
        }

        override fun processOperator(operator: Operator, operands: List<COSBase>) {
            if (operator.name == "Do") {
                pendingName = (operands.lastOrNull() as? COSName)?.name
            }
            try {
                super.processOperator(operator, operands)
            } finally {
                pendingName = null
            }
        }

        override fun drawImage(pdImage: PDImage) {
            if (depth > 0) return
            val name = pendingName ?: "Im${images.size}"
            val occurrence = occurrences.getOrDefault(name, 0)
            occurrences[name] = occurrence + 1
            val ctm = graphicsState.currentTransformationMatrix
            val points = listOf(
                ctm.transformPoint(0f, 0f),
                ctm.transformPoint(1f, 0f),
                ctm.transformPoint(0f, 1f),
                ctm.transformPoint(1f, 1f),
            )
            val crop = page.cropBox ?: page.mediaBox ?: return
            val rot = normalizePageRotation(page.rotation)
            val visualPoints = points.map { pt -> pdfToVisualPoint(pt.x, pt.y, crop, rot) }
            val minX = visualPoints.minOf { it.first }
            val maxX = visualPoints.maxOf { it.first }
            val minY = visualPoints.minOf { it.second }
            val maxY = visualPoints.maxOf { it.second }
            images += FoundImage(
                resourceName = name,
                occurrence = occurrence,
                bounds = RectF(minX, minY, maxX, maxY),
                ctm = ctm.clone(),
            )
        }

        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) = Unit

        override fun clip(windingRule: android.graphics.Path.FillType) = Unit

        override fun moveTo(x: Float, y: Float) = Unit

        override fun lineTo(x: Float, y: Float) = Unit

        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = Unit

        override fun getCurrentPoint(): PointF = PointF()

        override fun closePath() = Unit

        override fun endPath() = Unit

        override fun strokePath() = Unit

        override fun fillPath(windingRule: android.graphics.Path.FillType) = Unit

        override fun fillAndStrokePath(windingRule: android.graphics.Path.FillType) = Unit

        override fun shadingFill(shadingName: COSName) = Unit
    }
}

/**
 * Crops [src] to visual PDF [targetRect], respecting general PDF CTM orientation (rotation, flip, skew).
 */
internal fun cropBitmapForVisualRect(
    src: Bitmap,
    imgBounds: RectF,
    targetRect: RectF,
    pageCropLowerLeftX: Float,
    pageCropLowerLeftY: Float,
    pageCropHeight: Float,
    ctm: com.tom_roush.pdfbox.util.Matrix?,
    pageCropWidth: Float = 0f,
    pageRotation: Int = 0,
): Bitmap? {
    val srcW = src.width
    val srcH = src.height
    if (srcW <= 0 || srcH <= 0) return null

    val rot = normalizePageRotation(pageRotation)
    val isStandardUpright = rot == 0 && (
        ctm == null || (
            ctm.scaleX > 1e-3f &&
                ctm.scaleY > 1e-3f &&
                abs(ctm.shearX) <= 1e-3f &&
                abs(ctm.shearY) <= 1e-3f
        )
    )
    if (isStandardUpright) {
        val bw = imgBounds.width().coerceAtLeast(1f)
        val bh = imgBounds.height().coerceAtLeast(1f)
        val u0 = ((targetRect.left - imgBounds.left) / bw).coerceIn(0f, 1f)
        val v0 = ((targetRect.top - imgBounds.top) / bh).coerceIn(0f, 1f)
        val u1 = ((targetRect.right - imgBounds.left) / bw).coerceIn(u0, 1f)
        val v1 = ((targetRect.bottom - imgBounds.top) / bh).coerceIn(v0, 1f)
        val pxLeft = (u0 * srcW).roundToInt().coerceIn(0, (srcW - 1).coerceAtLeast(0))
        val pxTop = (v0 * srcH).roundToInt().coerceIn(0, (srcH - 1).coerceAtLeast(0))
        val pxW = ((u1 - u0) * srcW).roundToInt().coerceIn(1, (srcW - pxLeft).coerceAtLeast(1))
        val pxH = ((v1 - v0) * srcH).roundToInt().coerceIn(1, (srcH - pxTop).coerceAtLeast(1))
        return Bitmap.createBitmap(src, pxLeft, pxTop, pxW, pxH)
    }

    val matrix = ctm ?: return null
    val a = matrix.scaleX
    val b = matrix.shearY
    val c = matrix.shearX
    val d = matrix.scaleY
    val e = matrix.translateX
    val f = matrix.translateY
    val det = a * d - b * c
    if (abs(det) < 1e-8f) return null

    fun mapVisualCornerToSrc(vx: Float, vy: Float): Pair<Float, Float> {
        val (pdfX, pdfY) = visualToPdfCoords(
            visualX = vx,
            visualY = vy,
            cropLowerLeftX = pageCropLowerLeftX,
            cropLowerLeftY = pageCropLowerLeftY,
            cropWidth = pageCropWidth,
            cropHeight = pageCropHeight,
            rotationDegrees = rot,
        )
        val dx = pdfX - e
        val dy = pdfY - f
        val u = (d * dx - c * dy) / det
        val v = (-b * dx + a * dy) / det
        val bx = (u * srcW).coerceIn(0f, srcW.toFloat())
        val by = ((1f - v) * srcH).coerceIn(0f, srcH.toFloat())
        return bx to by
    }

    val (tlX, tlY) = mapVisualCornerToSrc(targetRect.left, targetRect.top)
    val (trX, trY) = mapVisualCornerToSrc(targetRect.right, targetRect.top)
    val (blX, blY) = mapVisualCornerToSrc(targetRect.left, targetRect.bottom)
    val outW = hypot(trX - tlX, trY - tlY).roundToInt().coerceIn(1, 4096)
    val outH = hypot(blX - tlX, blY - tlY).roundToInt().coerceIn(1, 4096)

    val srcPixels = IntArray(srcW * srcH)
    src.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
    val outPixels = IntArray(outW * outH)
    val ux = trX - tlX
    val uy = trY - tlY
    val vxVec = blX - tlX
    val vyVec = blY - tlY
    for (dy in 0 until outH) {
        val vFrac = (dy + 0.5f) / outH.toFloat()
        val rowBaseX = tlX + vFrac * vxVec - 0.5f
        val rowBaseY = tlY + vFrac * vyVec - 0.5f
        val rowOffset = dy * outW
        for (dx in 0 until outW) {
            val uFrac = (dx + 0.5f) / outW.toFloat()
            val sx = (rowBaseX + uFrac * ux).roundToInt().coerceIn(0, srcW - 1)
            val sy = (rowBaseY + uFrac * uy).roundToInt().coerceIn(0, srcH - 1)
            outPixels[rowOffset + dx] = srcPixels[sy * srcW + sx]
        }
    }
    return Bitmap.createBitmap(outPixels, outW, outH, Bitmap.Config.ARGB_8888)
}
