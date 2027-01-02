package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import android.net.Uri
import androidx.core.graphics.scale
import com.mattar.app.data.BoundedBitmapDecoder
import com.mattar.app.data.ImportUriValidator
import com.mattar.app.data.SafeFilePaths
import com.mattar.app.data.SharedImageImportStaging
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRenderBounds
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfPageRasterizer
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ExportImageFormat(val extension: String, val mimeType: String, val compressFormat: Bitmap.CompressFormat) {
    PNG("png", "image/png", Bitmap.CompressFormat.PNG),
    JPEG("jpg", "image/jpeg", Bitmap.CompressFormat.JPEG),
}

enum class PageSizePreset(val label: String, val rectangle: PDRectangle?) {
    A4("A4", PDRectangle.A4),
    LETTER("US Letter", PDRectangle.LETTER),
    FIT_IMAGE("Fit image", null),
}

enum class ImagePdfOrientation {
    AUTO,
    PORTRAIT,
    LANDSCAPE,
}

enum class ImagePdfQuality(
    val jpegQuality: Float,
    val maxLongEdge: Int,
) {
    COMPACT(jpegQuality = 0.72f, maxLongEdge = 1600),
    STANDARD(jpegQuality = 0.88f, maxLongEdge = 2400),
    ORIGINAL(jpegQuality = 0.98f, maxLongEdge = BoundedBitmapDecoder.PDF_IMAGE_MAX_LONG_EDGE),
}

data class CreatedImagePdfResult(
    val file: File,
    val pageCount: Int,
)

/**
 * Format converter pipeline providing:
 * - PDF pages to image sequence (PNG/JPEG)
 * - Embedded image asset extraction from PDF resources
 * - PDF document to Plain Text (.txt)
 * - PDF document to native OpenXML Word (.docx) preserving headings, styles, and tables
 * - PDF document to Excel CSV (.csv) using spatial row/column clustering
 * - Image files to structured PDF document
 */
class FormatConverter(
    private val context: Context? = null,
    private val textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
) {
    internal var onBitmapRecycledForTest: ((Bitmap) -> Unit)? = null
    internal var rasterizerBackendOverride: PdfNativeBackend? = null

    private fun recycleBitmap(bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
        onBitmapRecycledForTest?.invoke(bitmap)
    }

    suspend fun exportPagesToImages(
        pdfFile: File,
        outputDirectory: File,
        format: ExportImageFormat = ExportImageFormat.PNG,
        dpi: Float = 150f,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        password: String? = null,
        pageIndices: List<Int>? = null,
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }
            outputDirectory.mkdirs()

            val exportedFiles = mutableListOf<File>()
            val baseName = pdfFile.nameWithoutExtension
            val requestedScale = dpi / 72f

            PdfPageRasterizer.open(
                context = context,
                file = pdfFile,
                password = password,
                backendOverride = rasterizerBackendOverride,
                maxWidthPx = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
                maxHeightPx = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
                maxPixels = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
            ).use { rasterizer ->
                val totalPages = rasterizer.pageCount
                val targetPages = if (pageIndices == null) {
                    (0 until totalPages).toList()
                } else {
                    pageIndices.filter { it in 0 until totalPages }.distinct().sorted()
                }
                val totalToExport = targetPages.size
                try {
                    targetPages.forEachIndexed { exportedIdx, pageIndex ->
                        coroutineContext.ensureActive()
                        val bitmap = rasterizer.renderPageAtScale(
                            pageIndex = pageIndex,
                            requestedScale = requestedScale,
                            maxWidthPx = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
                            maxHeightPx = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
                            maxPixels = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
                        ) ?: throw IllegalArgumentException("Page ${pageIndex + 1} has invalid dimensions or export DPI")
                        val outFile = File(outputDirectory, "${baseName}_page_${pageIndex + 1}.${format.extension}")

                        try {
                            FileOutputStream(outFile).use { fos ->
                                bitmap.compress(format.compressFormat, 92, fos)
                            }
                        } finally {
                            recycleBitmap(bitmap)
                        }
                        exportedFiles.add(outFile)
                        onProgress?.invoke(exportedIdx + 1, totalToExport)
                    }
                } catch (ce: CancellationException) {
                    exportedFiles.forEach { if (it.exists()) runCatching { it.delete() } }
                    throw ce
                }
            }

            exportedFiles
        }
    }

    suspend fun extractEmbeddedImages(
        pdfFile: File,
        outputDirectory: File,
        format: ExportImageFormat = ExportImageFormat.PNG,
        password: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            PdfBoxRuntime.ensureInitialized(context)
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }
            outputDirectory.mkdirs()

            val extracted = mutableListOf<File>()
            val baseName = pdfFile.nameWithoutExtension
            var counter = 1
            val visitedImages = Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())
            val shallowestFormDepth = IdentityHashMap<COSStream, Int>()
            var skippedOversizedImage = false

            fun extractFromResources(resources: PDResources?, depth: Int) {
                if (resources == null || depth > 4) return
                for (name in resources.xObjectNames) {
                    coroutineContext.ensureActive()
                    runSuspendCatching {
                        val xObj = resources.getXObject(name)
                        when (xObj) {
                            is PDImageXObject -> {
                                if (!visitedImages.add(xObj.cosObject)) return@runSuspendCatching
                                if (xObj.width < 8 || xObj.height < 8) return@runSuspendCatching
                                val bmp = PdfBoxMemory.decodeImageSafely(xObj)
                                if (bmp == null) {
                                    skippedOversizedImage = true
                                    return@runSuspendCatching
                                }
                                try {
                                    if (bmp.width >= 8 && bmp.height >= 8) {
                                        val outFile = File(outputDirectory, "${baseName}_asset_${counter++}.${format.extension}")
                                        FileOutputStream(outFile).use { fos ->
                                            bmp.compress(format.compressFormat, 92, fos)
                                        }
                                        extracted.add(outFile)
                                    }
                                } finally {
                                    recycleBitmap(bmp)
                                }
                            }
                            is PDFormXObject -> {
                                // A shallower visit can reach descendants skipped at the depth limit.
                                val stream = xObj.cosObject
                                if (depth < (shallowestFormDepth[stream] ?: 4)) {
                                    shallowestFormDepth[stream] = depth
                                    extractFromResources(xObj.resources, depth + 1)
                                }
                            }
                        }
                    }
                }
            }

            val scratchDir = createScratchDir("extract_images", pdfFile.parentFile)
            try {
                PdfBoxMemory.load(pdfFile, password, tempDir = scratchDir).use { doc ->
                    val pageCount = doc.numberOfPages.coerceAtLeast(1)
                    for (i in 0 until doc.numberOfPages) {
                        coroutineContext.ensureActive()
                        extractFromResources(doc.getPage(i).resources, 0)
                        onProgress?.invoke(((i + 1).toFloat() / pageCount.toFloat()).coerceIn(0f, 0.95f))
                    }
                }
            } catch (ce: CancellationException) {
                extracted.forEach { if (it.exists()) runCatching { it.delete() } }
                throw ce
            } finally {
                if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
            }

            if (extracted.isEmpty() && !skippedOversizedImage) {
                // Fallback to page rendering if the PDF has no standalone embedded raster XObjects
                return@runSuspendCatching exportPagesToImages(
                    pdfFile = pdfFile,
                    outputDirectory = outputDirectory,
                    format = format,
                    dpi = 150f,
                    onProgress = { cur, tot ->
                        onProgress?.invoke((cur.toFloat() / tot.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f))
                    },
                    password = password,
                ).getOrThrow()
            }

            onProgress?.invoke(1.0f)
            extracted
        }
    }

    suspend fun exportToPlainText(
        pdfFile: File,
        outputFile: File,
        includePageHeaders: Boolean = true,
        password: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }
            validateOutputFile(outputFile)
            outputFile.parentFile?.mkdirs()
            onProgress?.invoke(0.15f)

            val backend = checkNotNull(textBackend) { "Native Rust PDF engine is unavailable" }
            val tempDir = context?.cacheDir ?: outputFile.parentFile ?: pdfFile.parentFile ?: File(".")
            val pages = PdfPasswordHelper.withDecryptedTempFile(pdfFile, password, tempDir) { readableFile ->
                backend.openIsolatedSession(readableFile).use { it.extractAllText() }
            }
            val totalPages = pages.size.coerceAtLeast(1)
            val text = buildString {
                pages.forEachIndexed { index, page ->
                    coroutineContext.ensureActive()
                    if (includePageHeaders) {
                        append("--- Page ${index + 1} of ${pages.size} ---\n\n")
                    }
                    append(page.trim())
                    append("\n\n")
                    onProgress?.invoke(0.2f + 0.7f * ((index + 1).toFloat() / totalPages.toFloat()))
                }
            }
            coroutineContext.ensureActive()
            outputFile.writeText(text)
            onProgress?.invoke(1.0f)

            outputFile
        }
    }

    private data class DocxMediaEntry(
        val relId: String,
        val fileName: String,
        val extension: String,
        val bytes: ByteArray,
    )

    private data class DocxPlacedImage(
        val topY: Float,
        val widthPt: Float,
        val heightPt: Float,
        val pixelWidth: Int,
        val pixelHeight: Int,
        val media: DocxMediaEntry,
    )

    private data class DocxFlowElement(
        val sortY: Float,
        val orderIndex: Int,
        val xml: String,
    )

    /**
     * Generates a standards-compliant OpenXML Word (.docx) file preserving:
     * - Heading hierarchy inferred from font sizes
     * - Bold and Italic styling from font names
     * - Multi-column tabular rows rendered as native Word tables (<w:tbl>)
     * - Embedded PDF images/photos/diagrams inline in vertical reading order
     * - Rendered page images for scanned or image-only pages without extractable text
     * - Page breaks between pages
     */
    suspend fun exportToDocx(
        pdfFile: File,
        outputFile: File,
        password: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            PdfBoxRuntime.ensureInitialized(context)
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }
            validateOutputFile(outputFile)
            outputFile.parentFile?.mkdirs()
            onProgress?.invoke(0.1f)

            val tempDir = context?.cacheDir ?: outputFile.parentFile ?: pdfFile.parentFile ?: File(".")
            val extractedText = textBackend?.let { backend ->
                runSuspendCatching {
                    PdfPasswordHelper.withDecryptedTempFile(pdfFile, password, tempDir) { readableFile ->
                        val extracted = backend.extractDocumentTextBlocksIsolated(readableFile, readingOrder = true)
                        val grouped = extracted.blocks
                            .filter { it.text.isNotBlank() }
                            .groupBy { it.pageIndex }
                        extracted.pageCount to grouped
                    }
                }.getOrNull()
            }

            val bodyXml = StringBuilder()
            val mediaEntries = mutableListOf<DocxMediaEntry>()
            var nextRelNum = 2 // rId1 is word/styles.xml
            var nextImageId = 1
            var nextDrawingId = 1

            fun encodeBitmapToMedia(rawBitmap: Bitmap): Triple<DocxMediaEntry, Int, Int>? {
                val srcW = rawBitmap.width.coerceAtLeast(1)
                val srcH = rawBitmap.height.coerceAtLeast(1)
                val maxDim = maxOf(srcW, srcH)
                val scaled = if (maxDim > MAX_DOCX_IMAGE_DIMENSION_PX) {
                    val scale = MAX_DOCX_IMAGE_DIMENSION_PX.toFloat() / maxDim.toFloat()
                    val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
                    rawBitmap.scale(dstW, dstH, true)
                } else {
                    rawBitmap
                }
                return try {
                    val usePng = scaled.hasAlpha()
                    val ext = if (usePng) "png" else "jpeg"
                    val format = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    val quality = if (usePng) 100 else 85
                    val baos = ByteArrayOutputStream()
                    scaled.compress(format, quality, baos)
                    val bytes = baos.toByteArray()
                    if (bytes.isEmpty()) return null
                    val relId = "rId${nextRelNum++}"
                    val fileName = "image${nextImageId++}.$ext"
                    val entry = DocxMediaEntry(relId = relId, fileName = fileName, extension = ext, bytes = bytes)
                    mediaEntries.add(entry)
                    Triple(entry, scaled.width, scaled.height)
                } finally {
                    if (scaled !== rawBitmap) {
                        recycleBitmap(scaled)
                    }
                }
            }

            val scratchDir = createScratchDir("docx_images", pdfFile.parentFile)
            var rasterizer: PdfPageRasterizer? = null
            try {
                val loadedPdDoc = runSuspendCatching {
                    PdfBoxMemory.load(pdfFile, password, tempDir = scratchDir)
                }.getOrNull()
                if (loadedPdDoc == null && extractedText == null) {
                    throw IllegalStateException("Unable to read PDF document for Word export")
                }
                try {
                    val totalPages = extractedText?.first ?: loadedPdDoc?.numberOfPages ?: 0
                    val blocksByPage = extractedText?.second.orEmpty()
                    val pdfRenderer = lazy { loadedPdDoc?.let { PDFRenderer(it) } }
                    val mediaByStream = java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSStream, Triple<DocxMediaEntry, Int, Int>>()

                    for (pageIdx in 0 until totalPages) {
                        coroutineContext.ensureActive()
                        val pageBlocks = blocksByPage[pageIdx].orEmpty()
                        val page = if (loadedPdDoc != null && pageIdx in 0 until loadedPdDoc.numberOfPages) loadedPdDoc.getPage(pageIdx) else null
                        val pageImages = if (page != null) {
                            extractPlacedPageImagesForDocx(page, mediaByStream, ::encodeBitmapToMedia)
                        } else {
                            emptyList()
                        }

                        val flowElements = mutableListOf<DocxFlowElement>()
                        var orderSeq = 0

                        if (pageBlocks.isNotEmpty()) {
                            // Cluster blocks by vertical band to detect tabular rows vs paragraphs
                            val rows = clusterBlocksIntoRows(pageBlocks)
                            var idx = 0
                            while (idx < rows.size) {
                                val row = rows[idx]
                                if (row.size >= 2) {
                                    // Gather consecutive multi-column rows into a Word table
                                    val tableRows = mutableListOf<List<PdfTextBlock>>()
                                    while (idx < rows.size && rows[idx].size >= 2) {
                                        tableRows.add(rows[idx])
                                        idx++
                                    }
                                    val tableY = tableRows.firstOrNull()?.minOfOrNull { it.y } ?: 0f
                                    flowElements.add(
                                        DocxFlowElement(
                                            sortY = tableY,
                                            orderIndex = orderSeq++,
                                            xml = buildWordTableXml(tableRows),
                                        ),
                                    )
                                } else {
                                    val block = row.first()
                                    val halfPts = (block.fontSize * 2f).roundToInt().coerceIn(16, 72)
                                    val isBold = block.fontName.contains("Bold", ignoreCase = true) || block.fontSize >= 15f
                                    val isItalic = block.fontName.contains("Italic", ignoreCase = true) ||
                                        block.fontName.contains("Oblique", ignoreCase = true)
                                    val paraXml = buildString {
                                        block.text.lines().filter { it.isNotBlank() }.forEach { paraLine ->
                                            append(
                                                buildWordParagraphXml(
                                                    text = paraLine.trim(),
                                                    halfPointSize = halfPts,
                                                    bold = isBold,
                                                    italic = isItalic,
                                                ),
                                            )
                                        }
                                    }
                                    if (paraXml.isNotEmpty()) {
                                        flowElements.add(
                                            DocxFlowElement(
                                                sortY = block.y,
                                                orderIndex = orderSeq++,
                                                xml = paraXml,
                                            ),
                                        )
                                    }
                                    idx++
                                }
                            }
                        }

                        if (pageImages.isNotEmpty()) {
                            pageImages.forEach { img ->
                                val (cxEmu, cyEmu) = computeDocxImageEmu(
                                    widthPt = img.widthPt,
                                    heightPt = img.heightPt,
                                    pixelWidth = img.pixelWidth,
                                    pixelHeight = img.pixelHeight,
                                )
                                flowElements.add(
                                    DocxFlowElement(
                                        sortY = img.topY,
                                        orderIndex = orderSeq++,
                                        xml = buildWordImageParagraphXml(
                                            relId = img.media.relId,
                                            drawingId = nextDrawingId++,
                                            name = img.media.fileName,
                                            cxEmu = cxEmu,
                                            cyEmu = cyEmu,
                                        ),
                                    ),
                                )
                            }
                        } else if (pageBlocks.isEmpty() && page != null) {
                            // Scanned or image-only page with no extractable text layer: render full page image
                            val renderedBitmap = runSuspendCatching {
                                if (rasterizer == null) {
                                    rasterizer = runSuspendCatching {
                                        PdfPageRasterizer.open(
                                            context = context,
                                            file = pdfFile,
                                            password = password,
                                            backendOverride = rasterizerBackendOverride,
                                            existingPdfBoxDocument = loadedPdDoc,
                                            maxWidthPx = MAX_DOCX_IMAGE_DIMENSION_PX,
                                            maxHeightPx = MAX_DOCX_IMAGE_DIMENSION_PX,
                                            maxPixels = MAX_DOCX_IMAGE_DIMENSION_PX.toLong() * MAX_DOCX_IMAGE_DIMENSION_PX.toLong(),
                                        )
                                    }.getOrNull()
                                }
                                rasterizer?.renderPageAtScale(
                                    pageIndex = pageIdx,
                                    requestedScale = 150f / 72f,
                                    maxWidthPx = MAX_DOCX_IMAGE_DIMENSION_PX,
                                    maxHeightPx = MAX_DOCX_IMAGE_DIMENSION_PX,
                                    maxPixels = MAX_DOCX_IMAGE_DIMENSION_PX.toLong() * MAX_DOCX_IMAGE_DIMENSION_PX.toLong(),
                                ) ?: pdfRenderer.value?.renderImageWithDPI(pageIdx, 120f)
                            }.getOrNull()
                            if (renderedBitmap != null) {
                                try {
                                    val encoded = encodeBitmapToMedia(renderedBitmap)
                                    if (encoded != null) {
                                        val (media, pw, ph) = encoded
                                        val box = page.cropBox ?: page.mediaBox
                                        val (cxEmu, cyEmu) = computeDocxImageEmu(
                                            widthPt = box.width,
                                            heightPt = box.height,
                                            pixelWidth = pw,
                                            pixelHeight = ph,
                                        )
                                        flowElements.add(
                                            DocxFlowElement(
                                                sortY = 0f,
                                                orderIndex = orderSeq++,
                                                xml = buildWordImageParagraphXml(
                                                    relId = media.relId,
                                                    drawingId = nextDrawingId++,
                                                    name = media.fileName,
                                                    cxEmu = cxEmu,
                                                    cyEmu = cyEmu,
                                                ),
                                            ),
                                        )
                                    }
                                } finally {
                                    recycleBitmap(renderedBitmap)
                                }
                            }
                        }

                        flowElements
                            .sortedWith(compareBy<DocxFlowElement> { it.sortY }.thenBy { it.orderIndex })
                            .forEach { bodyXml.append(it.xml) }

                        if (pageIdx < totalPages - 1) {
                            bodyXml.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
                        }
                        onProgress?.invoke(0.15f + 0.75f * ((pageIdx + 1).toFloat() / totalPages.coerceAtLeast(1).toFloat()))
                    }
                } finally {
                    runCatching { loadedPdDoc?.close() }
                }
            } finally {
                runCatching { rasterizer?.close() }
                if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
            }

            coroutineContext.ensureActive()
            writeOpenXmlDocxZip(outputFile, bodyXml.toString(), mediaEntries)
            onProgress?.invoke(1.0f)
            outputFile
        }
    }

    private fun extractPlacedPageImagesForDocx(
        page: PDPage,
        mediaByStream: java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSStream, Triple<DocxMediaEntry, Int, Int>>,
        encodeBitmap: (Bitmap) -> Triple<DocxMediaEntry, Int, Int>?,
    ): List<DocxPlacedImage> {
        val box = page.cropBox ?: page.mediaBox
        val pageTopPdfY = box.upperRightY
        val placed = mutableListOf<DocxPlacedImage>()
        val engine = object : PDFGraphicsStreamEngine(page) {
            override fun drawImage(pdImage: PDImage) {
                if (placed.size >= MAX_DOCX_IMAGES_PER_PAGE) return
                val imgObj = pdImage as? PDImageXObject ?: return
                if (imgObj.width < 12 || imgObj.height < 12) return
                val ctm = graphicsState.currentTransformationMatrix
                val p00 = ctm.transformPoint(0f, 0f)
                val p10 = ctm.transformPoint(1f, 0f)
                val p01 = ctm.transformPoint(0f, 1f)
                val p11 = ctm.transformPoint(1f, 1f)
                val minX = minOf(p00.x, p10.x, p01.x, p11.x)
                val maxX = maxOf(p00.x, p10.x, p01.x, p11.x)
                val minY = minOf(p00.y, p10.y, p01.y, p11.y)
                val maxY = maxOf(p00.y, p10.y, p01.y, p11.y)
                val displayW = (maxX - minX).coerceAtLeast(1f)
                val displayH = (maxY - minY).coerceAtLeast(1f)
                if (displayW < 8f || displayH < 8f) return
                val topY = (pageTopPdfY - maxY).coerceAtLeast(0f)

                val cosStream = imgObj.cosObject
                val encoded = mediaByStream[cosStream] ?: run {
                    val bmp = PdfBoxMemory.decodeImageSafely(
                        imgObj,
                        targetMaxLongEdge = MAX_DOCX_IMAGE_DIMENSION_PX,
                    ) ?: return
                    try {
                        if (bmp.width < 12 || bmp.height < 12) return
                        encodeBitmap(bmp)?.also { mediaByStream[cosStream] = it } ?: return
                    } finally {
                        recycleBitmap(bmp)
                    }
                }
                val (media, pw, ph) = encoded
                placed.add(
                    DocxPlacedImage(
                        topY = topY,
                        widthPt = displayW,
                        heightPt = displayH,
                        pixelWidth = pw,
                        pixelHeight = ph,
                        media = media,
                    ),
                )
            }

            override fun appendRectangle(p0: PointF?, p1: PointF?, p2: PointF?, p3: PointF?) = Unit

            override fun clip(windingRule: Path.FillType?) = Unit

            override fun moveTo(x: Float, y: Float) = Unit

            override fun lineTo(x: Float, y: Float) = Unit

            override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = Unit

            override fun getCurrentPoint(): PointF = PointF(0f, 0f)

            override fun closePath() = Unit

            override fun endPath() = Unit

            override fun strokePath() = Unit

            override fun fillPath(windingRule: Path.FillType?) = Unit

            override fun fillAndStrokePath(windingRule: Path.FillType?) = Unit

            override fun shadingFill(shadingName: COSName?) = Unit
        }
        runSuspendCatching { engine.processPage(page) }
        return placed
    }

    suspend fun exportOcrResultToPlainText(
        ocrResult: OcrDocumentResult,
        outputFile: File,
        includePageHeaders: Boolean = true,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            validateOutputFile(outputFile)
            outputFile.parentFile?.mkdirs()
            val totalPages = ocrResult.pages.size.coerceAtLeast(1)
            val text = buildString {
                ocrResult.pages.forEachIndexed { index, page ->
                    coroutineContext.ensureActive()
                    if (includePageHeaders) {
                        append("--- Page ${page.pageIndex + 1} of ${ocrResult.pages.size} ---\n\n")
                    }
                    append(page.text.trim())
                    append("\n\n")
                    onProgress?.invoke(0.1f + 0.8f * ((index + 1).toFloat() / totalPages.toFloat()))
                }
            }
            coroutineContext.ensureActive()
            outputFile.writeText(text, Charsets.UTF_8)
            onProgress?.invoke(1.0f)
            outputFile
        }
    }

    suspend fun exportOcrResultToDocx(
        ocrResult: OcrDocumentResult,
        outputFile: File,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            validateOutputFile(outputFile)
            outputFile.parentFile?.mkdirs()
            val totalPages = ocrResult.pages.size.coerceAtLeast(1)
            val bodyXml = StringBuilder()
            ocrResult.pages.forEachIndexed { idx, page ->
                coroutineContext.ensureActive()
                val lines = if (page.lines.isNotEmpty()) {
                    page.lines.map { it.text }
                } else {
                    page.text.lines()
                }
                lines.map { it.trim() }.filter { it.isNotEmpty() }.forEach { paraLine ->
                    bodyXml.append(
                        buildWordParagraphXml(
                            text = paraLine,
                            halfPointSize = 22,
                            bold = false,
                            italic = false,
                        ),
                    )
                }
                if (idx < ocrResult.pages.lastIndex) {
                    bodyXml.append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
                }
                onProgress?.invoke(0.1f + 0.8f * ((idx + 1).toFloat() / totalPages.toFloat()))
            }
            coroutineContext.ensureActive()
            writeOpenXmlDocxZip(outputFile, bodyXml.toString())
            onProgress?.invoke(1.0f)
            outputFile
        }
    }

    /**
     * Exports PDF content into an Excel-compatible CSV file (.csv) by clustering
     * text blocks/lines into horizontal rows and sorting columns left-to-right.
     */
    suspend fun exportToCsv(
        pdfFile: File,
        outputFile: File,
        password: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            coroutineContext.ensureActive()
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }
            validateOutputFile(outputFile)
            outputFile.parentFile?.mkdirs()
            onProgress?.invoke(0.15f)

            val backend = checkNotNull(textBackend) { "Native Rust PDF engine is unavailable" }
            val tempDir = context?.cacheDir ?: outputFile.parentFile ?: pdfFile.parentFile ?: File(".")
            val (totalPages, blocksByPage) = PdfPasswordHelper.withDecryptedTempFile(pdfFile, password, tempDir) { readableFile ->
                val extracted = backend.extractDocumentTextBlocksIsolated(readableFile, readingOrder = true)
                val grouped = extracted.blocks
                    .filter { it.text.isNotBlank() }
                    .groupBy { it.pageIndex }
                extracted.pageCount to grouped
            }

            val csvBuilder = StringBuilder()

            for (pageIdx in 0 until totalPages) {
                coroutineContext.ensureActive()
                val pageBlocks = blocksByPage[pageIdx].orEmpty()
                if (pageBlocks.isNotEmpty()) {
                    // Expand individual lines from blocks for fine-grained row clustering
                    val lineItems = mutableListOf<PdfTextBlock>()
                    for (b in pageBlocks) {
                        if (b.lines.isNotEmpty()) {
                            for (l in b.lines) {
                                if (l.text.isNotBlank()) {
                                    lineItems.add(
                                        b.copy(
                                            text = l.text.trim(),
                                            x = l.bounds.left,
                                            y = l.bounds.top,
                                            width = l.bounds.width(),
                                            height = l.bounds.height(),
                                        ),
                                    )
                                }
                            }
                        } else {
                            lineItems.add(b)
                        }
                    }
                    val rows = clusterBlocksIntoRows(lineItems, tolerancePt = 6f)
                    for (row in rows) {
                        val cells = row.flatMap { cell ->
                            // Also split on 2+ spaces or tabs within a line
                            cell.text.split(CSV_CELL_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
                        }
                        if (cells.isNotEmpty()) {
                            csvBuilder.append(cells.joinToString(",") { escapeCsvField(it) }).append("\r\n")
                        }
                    }
                }
                onProgress?.invoke(0.2f + 0.7f * ((pageIdx + 1).toFloat() / totalPages.coerceAtLeast(1).toFloat()))
            }

            coroutineContext.ensureActive()
            outputFile.writeText(csvBuilder.toString())
            onProgress?.invoke(1.0f)
            outputFile
        }
    }

    /**
     * Streams gallery/external image [imageUris] sequentially into a PDF without holding all
     * decoded bitmaps or temp files in storage simultaneously.
     *
     * Each URI is validated via [ImportUriValidator.isAllowedExternalUri], copied in a single
     * [android.content.ContentResolver.openInputStream] pass into one per-item scratch file,
     * embedded via [prepareImageForPdf] (activating zero-decode [JPEGFactory.createFromStream]
     * passthrough for upright JPEGs), and deleted in `finally` so peak temp storage is O(1).
     */
    suspend fun createPdfFromImageUris(
        imageUris: List<Uri>,
        outputFile: File,
        pageSize: PDRectangle? = PDRectangle.A4,
        marginPt: Float = 24f,
        rotationsByIndex: List<Int> = emptyList(),
        orientation: ImagePdfOrientation = ImagePdfOrientation.AUTO,
        quality: ImagePdfQuality = ImagePdfQuality.ORIGINAL,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
    ): Result<CreatedImagePdfResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val ctx = requireNotNull(context) { "Android Context is required to read image URIs" }
            PdfBoxRuntime.ensureInitialized(ctx)
            require(imageUris.isNotEmpty()) { "Image URI list cannot be empty" }
            outputFile.parentFile?.mkdirs()

            val total = imageUris.size
            val scratchDir = createScratchDir("image_uris_to_pdf", outputFile.parentFile)
            var embeddedPages = 0
            try {
                coroutineContext.ensureActive()
                PdfBoxMemory.createDocument(tempDir = scratchDir).use { doc ->
                    val itemScratchFile = File(scratchDir, "uri_item.tmp")
                    for ((index, uri) in imageUris.withIndex()) {
                        coroutineContext.ensureActive()
                        val isAllowedExternal = ImportUriValidator.isAllowedExternalUri(ctx, uri)
                        val isAllowedStaged = !isAllowedExternal &&
                            SharedImageImportStaging.isAllowedStagedImageUri(ctx, uri)
                        if (!isAllowedExternal && !isAllowedStaged) continue
                        try {
                            val copiedBytes = runSuspendCatching {
                                if (isAllowedStaged) {
                                    val stagedFile = uri.path?.let(::File)
                                    if (stagedFile != null && stagedFile.isFile) {
                                        FileInputStream(stagedFile).use { input ->
                                            FileOutputStream(itemScratchFile).use { output ->
                                                input.copyTo(output)
                                            }
                                        }
                                    } else {
                                        0L
                                    }
                                } else {
                                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                                        FileOutputStream(itemScratchFile).use { output ->
                                            input.copyTo(output)
                                        }
                                    } ?: 0L
                                }
                            }.getOrDefault(0L)
                            if (copiedBytes <= 0L || !itemScratchFile.exists() || itemScratchFile.length() <= 0L) {
                                continue
                            }
                            coroutineContext.ensureActive()
                            val userRotation = ((rotationsByIndex.getOrNull(index) ?: 0) % 360 + 360) % 360
                            val prepared = prepareImageForPdf(
                                doc = doc,
                                imgFile = itemScratchFile,
                                userRotationDegrees = userRotation,
                                quality = quality,
                            ) ?: continue
                            embedPreparedImagePage(doc, prepared, pageSize, marginPt, orientation)
                            embeddedPages++
                            onProgress?.invoke(index + 1, total)
                        } finally {
                            if (itemScratchFile.exists()) {
                                runCatching { itemScratchFile.delete() }
                            }
                        }
                    }

                    coroutineContext.ensureActive()
                    require(embeddedPages > 0) { "No valid image URIs found" }
                    doc.save(outputFile)
                }
            } catch (ce: CancellationException) {
                if (outputFile.exists()) runCatching { outputFile.delete() }
                throw ce
            } finally {
                if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
            }

            CreatedImagePdfResult(file = outputFile, pageCount = embeddedPages)
        }
    }

    private fun embedPreparedImagePage(
        doc: PDDocument,
        prepared: PreparedPdfImage,
        pageSize: PDRectangle?,
        marginPt: Float,
        orientation: ImagePdfOrientation = ImagePdfOrientation.AUTO,
    ) {
        val pdImage = prepared.xObject
        val imgW = prepared.width
        val imgH = prepared.height

        val targetRect = if (pageSize == null) {
            PDRectangle(imgW + marginPt * 2f, imgH + marginPt * 2f)
        } else {
            val shortSide = min(pageSize.width, pageSize.height)
            val longSide = max(pageSize.width, pageSize.height)
            val useLandscape = when (orientation) {
                ImagePdfOrientation.AUTO -> imgW > imgH
                ImagePdfOrientation.PORTRAIT -> false
                ImagePdfOrientation.LANDSCAPE -> true
            }
            if (useLandscape) {
                PDRectangle(longSide, shortSide)
            } else {
                PDRectangle(shortSide, longSide)
            }
        }
        val page = PDPage(targetRect)
        doc.addPage(page)

        val pageW = page.cropBox.width
        val pageH = page.cropBox.height

        val availW = (pageW - marginPt * 2f).coerceAtLeast(10f)
        val availH = (pageH - marginPt * 2f).coerceAtLeast(10f)

        val scale = min(availW / imgW, availH / imgH)
        val drawW = imgW * scale
        val drawH = imgH * scale

        val drawX = (pageW - drawW) / 2f
        val drawY = (pageH - drawH) / 2f

        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true, true).use { cs ->
            cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
        }
    }

    private fun createScratchDir(prefix: String, fallbackDir: File?): File {
        val base = context?.cacheDir
            ?: fallbackDir
            ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        return File(base, ".tmp_${prefix}_scratch_${UUID.randomUUID()}").apply { mkdirs() }
    }

    internal fun clusterBlocksIntoRows(
        blocks: List<PdfTextBlock>,
        tolerancePt: Float = 7f,
    ): List<List<PdfTextBlock>> {
        if (blocks.isEmpty()) return emptyList()
        val sorted = blocks.sortedWith(compareBy<PdfTextBlock> { it.y }.thenBy { it.x })
        val rows = ArrayList<List<PdfTextBlock>>()
        var currentRow = ArrayList<PdfTextBlock>()
        var currentSumY = 0.0

        for (blk in sorted) {
            if (currentRow.isEmpty()) {
                currentRow.add(blk)
                currentSumY = blk.y.toDouble()
            } else {
                val avgY = (currentSumY / currentRow.size).toFloat()
                if (abs(blk.y - avgY) <= tolerancePt) {
                    currentRow.add(blk)
                    currentSumY += blk.y.toDouble()
                } else {
                    if (currentRow.size > 1) {
                        currentRow.sortBy { it.x }
                    }
                    rows.add(currentRow)
                    currentRow = ArrayList<PdfTextBlock>().apply { add(blk) }
                    currentSumY = blk.y.toDouble()
                }
            }
        }
        if (currentRow.isNotEmpty()) {
            if (currentRow.size > 1) {
                currentRow.sortBy { it.x }
            }
            rows.add(currentRow)
        }
        return rows
    }

    private fun validateOutputFile(outputFile: File) {
        val rawPath = outputFile.path
        if (rawPath.contains('\u0000')) {
            throw SecurityException("Invalid output file path")
        }
        val segments = rawPath.split('/', '\\')
        if (segments.any { it == ".." }) {
            throw SecurityException("Path traversal detected in output file path: $rawPath")
        }
        val ctx = context ?: return
        val allowedDirs = listOfNotNull(
            runCatching { ctx.cacheDir }.getOrNull(),
            runCatching { ctx.filesDir }.getOrNull(),
        )
        if (allowedDirs.isNotEmpty() && !SafeFilePaths.isWithinAnyDirectory(outputFile, allowedDirs)) {
            throw SecurityException("Output file escapes allowed app storage directories: $rawPath")
        }
    }

    internal fun escapeCsvField(raw: String): String {
        val cleaned = raw.replace("\r", " ").replace("\n", " ").trim()
        val neutralized = if (cleaned.isNotEmpty() && cleaned[0] in FORMULA_TRIGGER_CHARS) {
            "'$cleaned"
        } else {
            cleaned
        }
        return if (neutralized.contains(',') || neutralized.contains('"')) {
            "\"${neutralized.replace("\"", "\"\"")}\""
        } else {
            neutralized
        }
    }

    internal companion object {
        val FORMULA_TRIGGER_CHARS = setOf('=', '+', '-', '@', '\t', '\r')
        val CSV_CELL_SPLIT_REGEX = Regex("""\t+|\s{2,}""")
        const val MAX_DOCX_IMAGE_DIMENSION_PX = 1600
        const val MAX_DOCX_IMAGES_PER_PAGE = 24
        private const val EMU_PER_POINT = 12700L
        const val DOCX_MAX_WIDTH_EMU = 5_900_000L
        const val DOCX_MAX_HEIGHT_EMU = 8_200_000L

        internal fun computeDocxImageEmu(
            widthPt: Float,
            heightPt: Float,
            pixelWidth: Int,
            pixelHeight: Int,
        ): Pair<Long, Long> {
            val safePixelW = pixelWidth.coerceAtLeast(1).toDouble()
            val safePixelH = pixelHeight.coerceAtLeast(1).toDouble()
            val aspect = safePixelW / safePixelH
            val baseW = if (widthPt.isFinite() && widthPt > 1f) {
                widthPt.toDouble() * EMU_PER_POINT
            } else {
                safePixelW * 9525.0
            }
            val baseH = if (heightPt.isFinite() && heightPt > 1f) {
                heightPt.toDouble() * EMU_PER_POINT
            } else {
                baseW / aspect
            }
            val cx = baseW.coerceAtLeast(EMU_PER_POINT.toDouble())
            val cy = if (baseH > 0.0 && abs((baseW / baseH) - aspect) < 0.25) {
                baseH.coerceAtLeast(EMU_PER_POINT.toDouble())
            } else {
                (cx / aspect).coerceAtLeast(EMU_PER_POINT.toDouble())
            }
            val scaleW = if (cx > DOCX_MAX_WIDTH_EMU) DOCX_MAX_WIDTH_EMU / cx else 1.0
            val scaleH = if (cy > DOCX_MAX_HEIGHT_EMU) DOCX_MAX_HEIGHT_EMU / cy else 1.0
            val scale = min(scaleW, scaleH)
            return (cx * scale).toLong().coerceAtLeast(EMU_PER_POINT) to
                (cy * scale).toLong().coerceAtLeast(EMU_PER_POINT)
        }
    }

    private fun escapeXml(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> if (ch.code >= 0x20 || ch == '\t') sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun buildWordParagraphXml(
        text: String,
        halfPointSize: Int,
        bold: Boolean,
        italic: Boolean,
    ): String {
        val escaped = escapeXml(text)
        val bTag = if (bold) "<w:b/>" else ""
        val iTag = if (italic) "<w:i/>" else ""
        return """
            <w:p>
              <w:pPr><w:spacing w:after="120"/></w:pPr>
              <w:r>
                <w:rPr>$bTag$iTag<w:sz w:val="$halfPointSize"/><w:szCs w:val="$halfPointSize"/></w:rPr>
                <w:t xml:space="preserve">$escaped</w:t>
              </w:r>
            </w:p>
            """.trimIndent()
    }

    private fun buildWordTableXml(rows: List<List<PdfTextBlock>>): String {
        val maxCols = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
        val sb = StringBuilder()
        sb.append(
            """
            <w:tbl>
              <w:tblPr>
                <w:tblW w:w="5000" w:type="pct"/>
                <w:tblBorders>
                  <w:top w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                  <w:left w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                  <w:bottom w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                  <w:right w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                  <w:insideH w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                  <w:insideV w:val="single" w:sz="4" w:space="0" w:color="CCCCCC"/>
                </w:tblBorders>
              </w:tblPr>
            """.trimIndent(),
        )
        for (row in rows) {
            sb.append("<w:tr>")
            for (c in 0 until maxCols) {
                val cellText = row.getOrNull(c)?.text?.replace("\n", " ")?.trim() ?: ""
                val isBold = row.getOrNull(c)?.fontName?.contains("Bold", ignoreCase = true) == true
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"${5000 / maxCols}\" w:type=\"pct\"/></w:tcPr>")
                sb.append(buildWordParagraphXml(cellText, 20, bold = isBold, italic = false))
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        return sb.toString()
    }

    private fun buildWordImageParagraphXml(
        relId: String,
        drawingId: Int,
        name: String,
        cxEmu: Long,
        cyEmu: Long,
    ): String {
        val safeName = escapeXml(name)
        return "<w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr><w:r><w:drawing>" +
            "<wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">" +
            "<wp:extent cx=\"$cxEmu\" cy=\"$cyEmu\"/>" +
            "<wp:docPr id=\"$drawingId\" name=\"$safeName\"/>" +
            "<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>" +
            "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic>" +
            "<pic:nvPicPr><pic:cNvPr id=\"$drawingId\" name=\"$safeName\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"$relId\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cxEmu\" cy=\"$cyEmu\"/></a:xfrm>" +
            "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>" +
            "</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
    }

    private fun writeOpenXmlDocxZip(
        outputFile: File,
        bodyContentXml: String,
        mediaEntries: List<DocxMediaEntry> = emptyList(),
    ) {
        ZipOutputStream(FileOutputStream(outputFile)).use { zos ->
            val imageDefaults = buildString {
                if (mediaEntries.any { it.extension == "png" }) {
                    append("\n  <Default Extension=\"png\" ContentType=\"image/png\"/>")
                }
                if (mediaEntries.any { it.extension == "jpeg" || it.extension == "jpg" }) {
                    append("\n  <Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>")
                }
            }
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write(
                (
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
                        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n" +
                        "  <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n" +
                        "  <Default Extension=\"xml\" ContentType=\"application/xml\"/>" + imageDefaults + "\n" +
                        "  <Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>\n" +
                        "  <Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>\n" +
                        "</Types>"
                ).toByteArray(Charsets.UTF_8),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("_rels/.rels"))
            zos.write(
                (
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n" +
                        "  <Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>\n" +
                        "</Relationships>"
                ).toByteArray(Charsets.UTF_8),
            )
            zos.closeEntry()

            val imageRels = buildString {
                mediaEntries.forEach { entry ->
                    append(
                        "\n  <Relationship Id=\"${entry.relId}\" " +
                            "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" " +
                            "Target=\"media/${entry.fileName}\"/>",
                    )
                }
            }
            zos.putNextEntry(ZipEntry("word/_rels/document.xml.rels"))
            zos.write(
                (
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
                        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n" +
                        "  <Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
                        imageRels + "\n</Relationships>"
                ).toByteArray(Charsets.UTF_8),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("word/styles.xml"))
            zos.write(
                (
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
                        "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">\n" +
                        "  <w:docDefaults><w:rPrDefault><w:rPr>" +
                        "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Calibri\"/>" +
                        "<w:sz w:val=\"22\"/>" +
                        "</w:rPr></w:rPrDefault></w:docDefaults>\n" +
                        "</w:styles>"
                ).toByteArray(Charsets.UTF_8),
            )
            zos.closeEntry()

            mediaEntries.forEach { entry ->
                zos.putNextEntry(ZipEntry("word/media/${entry.fileName}"))
                zos.write(entry.bytes)
                zos.closeEntry()
            }

            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(
                (
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
                        "<w:document " +
                        "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
                        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
                        "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" " +
                        "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
                        "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">\n" +
                        "  <w:body>\n    " + bodyContentXml + "\n" +
                        "    <w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/></w:sectPr>\n" +
                        "  </w:body>\n</w:document>"
                ).toByteArray(Charsets.UTF_8),
            )
            zos.closeEntry()
        }
    }

    private data class PreparedPdfImage(
        val xObject: PDImageXObject,
        val width: Float,
        val height: Float,
    )

    private fun prepareImageForPdf(
        doc: PDDocument,
        imgFile: File,
        userRotationDegrees: Int = 0,
        quality: ImagePdfQuality = ImagePdfQuality.ORIGINAL,
    ): PreparedPdfImage? {
        val bounds = BoundedBitmapDecoder.readBounds(imgFile) ?: return null
        if (!BoundedBitmapDecoder.isWithinRawBounds(bounds.width, bounds.height)) return null
        val isJpeg = bounds.mimeType.equals("image/jpeg", ignoreCase = true)
        val exifOrientation = BoundedBitmapDecoder.readExifOrientation(imgFile)
        val normalizedRotation = ((userRotationDegrees % 360) + 360) % 360

        if (
            quality == ImagePdfQuality.ORIGINAL &&
            isJpeg &&
            BoundedBitmapDecoder.isUprightExifOrientation(exifOrientation) &&
            normalizedRotation == 0
        ) {
            val directImage = runSuspendCatching {
                FileInputStream(imgFile).use { fis ->
                    JPEGFactory.createFromStream(doc, fis)
                }
            }.getOrNull()
            if (directImage != null) {
                return PreparedPdfImage(
                    xObject = directImage,
                    width = bounds.width.toFloat().coerceAtLeast(1f),
                    height = bounds.height.toFloat().coerceAtLeast(1f),
                )
            }
        }

        val rawBmp = BoundedBitmapDecoder.decodeFile(
            file = imgFile,
            maxLongEdge = quality.maxLongEdge,
        ) ?: return null
        var fixedBmp: Bitmap? = null
        var rotatedBmp: Bitmap? = null
        return try {
            fixedBmp = BoundedBitmapDecoder.applyExifOrientation(
                bitmap = rawBmp,
                orientation = exifOrientation,
                recycleSource = false,
            )
            val finalBmp = if (normalizedRotation != 0) {
                val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
                rotatedBmp = Bitmap.createBitmap(
                    fixedBmp,
                    0,
                    0,
                    fixedBmp.width,
                    fixedBmp.height,
                    matrix,
                    true,
                )
                rotatedBmp
            } else {
                fixedBmp
            }
            val pdImage = if (quality == ImagePdfQuality.ORIGINAL && !isJpeg) {
                LosslessFactory.createFromImage(doc, finalBmp)
            } else {
                JPEGFactory.createFromImage(doc, finalBmp, quality.jpegQuality)
            }
            PreparedPdfImage(
                xObject = pdImage,
                width = finalBmp.width.toFloat().coerceAtLeast(1f),
                height = finalBmp.height.toFloat().coerceAtLeast(1f),
            )
        } finally {
            if (rotatedBmp != null && rotatedBmp !== fixedBmp && rotatedBmp !== rawBmp) {
                recycleBitmap(rotatedBmp)
            }
            if (fixedBmp != null && fixedBmp !== rawBmp) {
                recycleBitmap(fixedBmp)
            }
            recycleBitmap(rawBmp)
        }
    }
}
