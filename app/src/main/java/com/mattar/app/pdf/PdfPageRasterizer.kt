package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import com.mattar.app.model.PdfPageInfo
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dedicated uncached native PDF rasterizer for batch pipelines (image export, scanned-page OCR)
 * and single-page previews (watermark/Bates preview).
 *
 * Prefers native PDFium ([PdfiumNativeBackend]) on Android device runtimes and falls back to
 * [PdfBoxNativeBackend] when [Context] is null, on JVM/Robolectric, or when PDFium fails to open
 * the document/password. Never caches bitmaps in an LRU cache — callers own and recycle every
 * returned [Bitmap].
 */
class PdfPageRasterizer internal constructor(
    private val document: PdfNativeDocument,
    private val bitmapFactory: (width: Int, height: Int, backgroundColor: Int) -> Bitmap = { w, h, bg ->
        createBitmap(w, h).apply { eraseColor(bg) }
    },
) : AutoCloseable {
    val pageCount: Int
        get() = document.getPageCount()

    fun readPageInfo(pageIndex: Int): PdfPageInfo {
        require(pageIndex in 0 until pageCount) { "Page index $pageIndex out of bounds (pageCount=$pageCount)" }
        return document.readPageInfo(pageIndex)
    }

    /**
     * Renders [pageIndex] at [requestedScale] bounded by [maxWidthPx], [maxHeightPx], and
     * [maxPixels] with 4-pixel width alignment for 16 KB page-size kernels.
     *
     * Returns a fresh uncached `ARGB_8888` [Bitmap] owned by the caller, or `null` if [pageIndex]
     * is out of bounds or the page dimensions/scale/limits are invalid.
     */
    fun renderPageAtScale(
        pageIndex: Int,
        requestedScale: Float,
        maxWidthPx: Int,
        maxHeightPx: Int,
        maxPixels: Long,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap? {
        if (pageIndex !in 0 until pageCount) return null
        val info = document.readPageInfo(pageIndex)
        val (renderW, renderH) = computeAlignedRenderDimensions(
            pageWidthPt = info.widthPt,
            pageHeightPt = info.heightPt,
            requestedScale = requestedScale,
            maxWidthPx = maxWidthPx,
            maxHeightPx = maxHeightPx,
            maxPixels = maxPixels,
        ) ?: return null

        val bitmap = bitmapFactory(renderW, renderH, backgroundColor)
        return try {
            document.renderPageBitmap(
                index = pageIndex,
                bitmap = bitmap,
                renderWidth = renderW,
                renderHeight = renderH,
                renderAnnot = renderAnnot,
                backgroundColor = backgroundColor,
            )
            bitmap
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
            throw t
        }
    }

    override fun close() {
        runCatching { document.close() }
    }

    companion object {
        /**
         * Opens a [PdfPageRasterizer] for [file], preferring [PdfiumNativeBackend] on Android
         * device runtimes when [context] is non-null, and falling back to [PdfBoxNativeBackend]
         * on JVM/Robolectric, null context, or PDFium open errors.
         */
        internal fun open(
            context: Context?,
            file: File,
            password: String? = null,
            backendOverride: PdfNativeBackend? = null,
            existingPdfBoxDocument: PDDocument? = null,
            maxWidthPx: Int = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
            maxHeightPx: Int = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
            maxPixels: Long = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
            bitmapFactory: (width: Int, height: Int, backgroundColor: Int) -> Bitmap = { w, h, bg ->
                createBitmap(w, h).apply { eraseColor(bg) }
            },
        ): PdfPageRasterizer {
            if (backendOverride != null) {
                return PdfPageRasterizer(
                    document = backendOverride.openDocument(file, password),
                    bitmapFactory = bitmapFactory,
                )
            }
            if (context != null) {
                PdfBoxRuntime.registerContext(context)
                if (PdfDocumentSession.isAndroidDeviceRuntime()) {
                    val pdfiumDoc = runCatching {
                        PdfiumNativeBackend(context).openDocument(file, password)
                    }.getOrNull()
                    if (pdfiumDoc != null) {
                        return PdfPageRasterizer(
                            document = pdfiumDoc,
                            bitmapFactory = bitmapFactory,
                        )
                    }
                }
            }
            val fallbackBackend = PdfBoxNativeBackend(
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                maxPixels = maxPixels,
            )
            val fallbackDoc = if (existingPdfBoxDocument != null) {
                fallbackBackend.wrapExistingDocument(existingPdfBoxDocument)
            } else {
                PdfBoxRuntime.ensureInitialized(context)
                fallbackBackend.openDocument(file, password)
            }
            return PdfPageRasterizer(
                document = fallbackDoc,
                bitmapFactory = bitmapFactory,
            )
        }

        internal fun computeAlignedRenderDimensions(
            pageWidthPt: Float,
            pageHeightPt: Float,
            requestedScale: Float,
            maxWidthPx: Int,
            maxHeightPx: Int,
            maxPixels: Long,
        ): Pair<Int, Int>? {
            val safeScale = PdfBoxRenderBounds.computeSafeScale(
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                rotationDegrees = 0,
                requestedScale = requestedScale,
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                maxPixels = maxPixels,
            ) ?: return null

            val rawW = max(1, (pageWidthPt.toDouble() * safeScale.toDouble()).roundToInt())
            var renderW = if (maxWidthPx >= 4) {
                val roundedUp = ((rawW + 3) and 3.inv()).coerceAtLeast(4)
                if (roundedUp <= maxWidthPx) roundedUp else (maxWidthPx and 3.inv()).coerceAtLeast(4)
            } else {
                rawW.coerceIn(1, maxWidthPx)
            }

            val aspect = pageHeightPt.toDouble() / pageWidthPt.toDouble()
            var renderH = (renderW.toDouble() * aspect).roundToInt().coerceIn(1, maxHeightPx)
            if (renderW.toLong() * renderH.toLong() > maxPixels) {
                val maxHForPixels = (maxPixels / renderW.toLong()).toInt()
                if (maxHForPixels >= 1) {
                    renderH = maxHForPixels.coerceAtMost(maxHeightPx)
                } else {
                    renderW = if (maxPixels >= 4L) {
                        (maxPixels.toInt() and 3.inv()).coerceIn(4, maxWidthPx)
                    } else {
                        maxPixels.toInt().coerceIn(1, maxWidthPx)
                    }
                    renderH = 1
                }
            }
            return renderW to renderH
        }
    }
}
