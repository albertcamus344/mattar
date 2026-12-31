package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mattar.app.R
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRenderBounds
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfPageRasterizer
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

data class OcrLineBox(
    val text: String,
    val boundsPt: RectF,
    val confidence: Float = 0.96f,
)

data class OcrPageResult(
    val pageIndex: Int,
    val text: String,
    val lines: List<OcrLineBox>,
    val wordCount: Int,
    val charCount: Int,
    val wasRasterScanned: Boolean,
)

data class OcrDocumentResult(
    val pages: List<OcrPageResult>,
    val totalWords: Int,
    val totalChars: Int,
    val scannedPagesCount: Int,
) {
    val nativePagesCount: Int
        get() = (pages.size - scannedPagesCount).coerceAtLeast(0)
}

/**
 * Pluggable on-device OCR engine abstraction so tests can inject a deterministic fake
 * while production uses bundled offline ML Kit text recognition.
 */
interface OcrEngine : Closeable {
    suspend fun recognize(bitmap: Bitmap, pageWidthPt: Float, pageHeightPt: Float): List<OcrLineBox>

    override fun close() = Unit
}

private class MlKitOcrEngine : OcrEngine {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun recognize(
        bitmap: Bitmap,
        pageWidthPt: Float,
        pageHeightPt: Float,
    ): List<OcrLineBox> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()

        val scaleX = pageWidthPt / w.toFloat()
        val scaleY = pageHeightPt / h.toFloat()
        val visionText = recognizer.process(InputImage.fromBitmap(bitmap, 0)).awaitResult()

        val lines = mutableListOf<OcrLineBox>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val cleaned = line.text.trim()
                if (cleaned.isEmpty()) continue
                val box = line.boundingBox
                val boundsPt = if (box != null) {
                    RectF(
                        (box.left * scaleX).coerceIn(0f, pageWidthPt),
                        (box.top * scaleY).coerceIn(0f, pageHeightPt),
                        (box.right * scaleX).coerceIn(0f, pageWidthPt),
                        (box.bottom * scaleY).coerceIn(0f, pageHeightPt),
                    )
                } else {
                    RectF(0f, 0f, pageWidthPt, 12f)
                }
                lines.add(
                    OcrLineBox(
                        text = cleaned,
                        boundsPt = boundsPt,
                        confidence = line.confidence ?: 0.9f,
                    ),
                )
            }
        }
        return lines
    }

    override fun close() {
        runCatching { recognizer.close() }
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { error ->
        if (cont.isActive) cont.resumeWithException(error)
    }
    addOnCanceledListener {
        cont.cancel()
    }
}

/**
 * Hybrid On-Device OCR & Text Recognition Pipeline:
 * 1. Extracts high-precision layout lines and spatial coordinates from PDF streams & Form XObjects.
 * 2. Runs bundled offline ML Kit text recognition on raster/scanned pages at 216 DPI.
 * 3. Supports injecting an invisible searchable PDF text layer (RenderingMode.NEITHER / Tr 3) into scanned pages.
 */
class OcrPipeline(
    private val context: Context? = null,
    private val textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
    private val ocrEngineFactory: () -> OcrEngine = { MlKitOcrEngine() },
) {
    internal var rasterizerBackendOverride: PdfNativeBackend? = null

    suspend fun recognizeDocument(
        pdfFile: File,
        onProgress: ((currentPage: Int, totalPages: Int) -> Unit)? = null,
        password: String? = null,
    ): Result<OcrDocumentResult> = withContext(Dispatchers.IO) {
        runCatching {
            PdfBoxRuntime.ensureInitialized(context)
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }

            val tempDir = context?.cacheDir ?: pdfFile.parentFile ?: File(".")
            val rustExtraction = textBackend?.let { rb ->
                runCatching {
                    PdfPasswordHelper.withDecryptedTempFile(pdfFile, password, tempDir) { readableFile ->
                        rb.extractDocumentTextBlocksIsolated(readableFile, readingOrder = true)
                    }
                }.getOrNull()
            }
            val blocksByPage: Map<Int, List<PdfTextBlock>> = rustExtraction?.blocks
                ?.asSequence()
                ?.filter { it.text.isNotBlank() }
                ?.groupBy { it.pageIndex }
                .orEmpty()
            val rustPageCount: Int? = rustExtraction?.pageCount

            val pageResults = mutableListOf<OcrPageResult>()
            var lazyDoc: PDDocument? = null
            var lazyRasterizer: PdfPageRasterizer? = null
            var lazyStripper: PDFTextStripper? = null
            var lazyOcrEngine: OcrEngine? = null
            var scratchDir: File? = null

            fun ensurePdfBoxLoaded(): PDDocument {
                lazyDoc?.let { return it }
                val dir = createScratchDir("ocr_recognize", pdfFile.parentFile)
                scratchDir = dir
                return PdfBoxMemory.load(pdfFile, password, tempDir = dir).also { lazyDoc = it }
            }

            fun ensureStripper(): PDFTextStripper {
                return lazyStripper ?: PDFTextStripper().also { lazyStripper = it }
            }

            fun ensureRasterizer(): PdfPageRasterizer {
                lazyRasterizer?.let { return it }
                return PdfPageRasterizer.open(
                    context = context,
                    file = pdfFile,
                    password = password,
                    backendOverride = rasterizerBackendOverride,
                    existingPdfBoxDocument = lazyDoc,
                    maxWidthPx = PdfBoxRenderBounds.OCR_MAX_WIDTH,
                    maxHeightPx = PdfBoxRenderBounds.OCR_MAX_HEIGHT,
                    maxPixels = PdfBoxRenderBounds.OCR_MAX_PIXELS,
                ).also { lazyRasterizer = it }
            }

            try {
                coroutineContext.ensureActive()
                val totalPages = rustPageCount ?: ensurePdfBoxLoaded().numberOfPages
                for (pageIdx in 0 until totalPages) {
                    coroutineContext.ensureActive()
                    val pageBlocks = blocksByPage[pageIdx].orEmpty()

                    val lineBoxes = mutableListOf<OcrLineBox>()
                    var pageText = ""
                    var wasRaster = false

                    if (pageBlocks.isNotEmpty()) {
                        val sortedBlocks = pageBlocks.sortedWith(compareBy({ (it.y / 6f).roundToInt() }, { it.x }))
                        for (blk in sortedBlocks) {
                            if (blk.lines.isNotEmpty()) {
                                for (ln in blk.lines) {
                                    if (ln.text.isNotBlank()) {
                                        lineBoxes.add(
                                            OcrLineBox(
                                                text = ln.text.trim(),
                                                boundsPt = RectF(ln.bounds),
                                                confidence = 0.99f,
                                            ),
                                        )
                                    }
                                }
                            } else {
                                lineBoxes.add(
                                    OcrLineBox(
                                        text = blk.text.trim(),
                                        boundsPt = RectF(blk.x, blk.y, blk.x + blk.width, blk.y + blk.height),
                                        confidence = 0.98f,
                                    ),
                                )
                            }
                        }
                        pageText = lineBoxes.joinToString("\n") { it.text }
                    }

                    if (pageText.isBlank()) {
                        val doc = ensurePdfBoxLoaded()
                        if (pageIdx in 0 until doc.numberOfPages) {
                            val page = doc.getPage(pageIdx)
                            val crop = page.cropBox ?: page.mediaBox
                            val stripper = ensureStripper()
                            val stripped = runCatching {
                                stripper.apply {
                                    startPage = pageIdx + 1
                                    endPage = pageIdx + 1
                                }.getText(doc).trim()
                            }.getOrDefault("")
                            if (stripped.isNotBlank()) {
                                pageText = stripped
                                stripped.lineSequence()
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .forEachIndexed { lineIdx, lineText ->
                                        val top = (36f + lineIdx * 16f).coerceAtMost((crop.height - 16f).coerceAtLeast(0f))
                                        lineBoxes.add(
                                            OcrLineBox(
                                                text = lineText,
                                                boundsPt = RectF(36f, top, (crop.width - 36f).coerceAtLeast(48f), top + 14f),
                                                confidence = 0.99f,
                                            ),
                                        )
                                    }
                            }

                            // If page has no native stream text, render at 216 DPI (bounded) and run on-device OCR.
                            if (pageText.isBlank()) {
                                val rasterizer = ensureRasterizer()
                                if (pageIdx in 0 until rasterizer.pageCount) {
                                    val pageInfo = rasterizer.readPageInfo(pageIdx)
                                    val bitmap = rasterizer.renderPageAtScale(
                                        pageIndex = pageIdx,
                                        requestedScale = RASTER_OCR_SCALE,
                                        maxWidthPx = PdfBoxRenderBounds.OCR_MAX_WIDTH,
                                        maxHeightPx = PdfBoxRenderBounds.OCR_MAX_HEIGHT,
                                        maxPixels = PdfBoxRenderBounds.OCR_MAX_PIXELS,
                                    )
                                    if (bitmap != null) {
                                        wasRaster = true
                                        val engine = lazyOcrEngine ?: ocrEngineFactory().also { lazyOcrEngine = it }
                                        val scannedLines = try {
                                            engine.recognize(bitmap, pageInfo.widthPt, pageInfo.heightPt)
                                        } finally {
                                            if (!bitmap.isRecycled) {
                                                bitmap.recycle()
                                            }
                                        }
                                        lineBoxes.addAll(scannedLines)
                                        pageText = scannedLines.joinToString("\n") { it.text }
                                    }
                                }
                            }
                        }
                    }

                    val words = pageText.split(WHITESPACE_REGEX).count { it.isNotEmpty() }
                    pageResults.add(
                        OcrPageResult(
                            pageIndex = pageIdx,
                            text = pageText,
                            lines = lineBoxes,
                            wordCount = words,
                            charCount = pageText.length,
                            wasRasterScanned = wasRaster,
                        ),
                    )
                    onProgress?.invoke(pageIdx + 1, totalPages)
                }
            } finally {
                runCatching { lazyOcrEngine?.close() }
                runCatching { lazyRasterizer?.close() }
                runCatching { lazyDoc?.close() }
                scratchDir?.let { dir ->
                    if (dir.exists()) runCatching { dir.deleteRecursively() }
                }
            }

            OcrDocumentResult(
                pages = pageResults,
                totalWords = pageResults.sumOf { it.wordCount },
                totalChars = pageResults.sumOf { it.charCount },
                scannedPagesCount = pageResults.count { it.wasRasterScanned },
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Injects an invisible searchable text layer (RenderingMode.NEITHER / Tr 3)
     * into scanned pages so raster PDFs become searchable and selectable.
     */
    suspend fun injectSearchableTextLayer(
        pdfFile: File,
        outputFile: File,
        ocrResult: OcrDocumentResult,
        password: String? = null,
        encryptionConfig: EncryptionConfig? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            coroutineContext.ensureActive()
            PdfBoxRuntime.ensureInitialized(context)
            val scratchDir = createScratchDir("ocr_inject", outputFile.parentFile ?: pdfFile.parentFile)
            try {
                PdfBoxMemory.load(pdfFile, password, tempDir = scratchDir).use { doc ->
                    injectSearchableTextLayer(
                        doc = doc,
                        outputFile = outputFile,
                        ocrResult = ocrResult,
                        password = password,
                        encryptionConfig = encryptionConfig,
                        onProgress = onProgress,
                    )
                }
            } finally {
                if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
    }

    /**
     * Injects an invisible searchable text layer (RenderingMode.NEITHER / Tr 3)
     * into an already-loaded [doc] so callers running recognition and layer injection
     * together can reuse the open [PDDocument] without a second PDFBox load.
     */
    internal suspend fun injectSearchableTextLayer(
        doc: PDDocument,
        outputFile: File,
        ocrResult: OcrDocumentResult,
        password: String? = null,
        encryptionConfig: EncryptionConfig? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            coroutineContext.ensureActive()
            PdfBoxRuntime.ensureInitialized(context)
            outputFile.parentFile?.mkdirs()
            val temp = File(outputFile.parentFile, "${outputFile.name}.ocr_tmp")
            val reencrypted = File(outputFile.parentFile, "${outputFile.name}.ocr_reenc")
            try {
                onProgress?.invoke(0.1f)
                var wasEncrypted = encryptionConfig != null
                var effectiveEncConfig = encryptionConfig
                if (doc.isEncrypted) {
                    wasEncrypted = true
                    if (effectiveEncConfig == null && !password.isNullOrEmpty()) {
                        effectiveEncConfig = PdfPasswordHelper.extractEncryptionConfig(doc, password)
                    }
                }
                var embeddedUnicodeFont: PDFont? = null
                var attemptedUnicodeFont = false
                val fallbackFont: PDFont = PDType1Font.HELVETICA
                val totalPages = ocrResult.pages.size.coerceAtLeast(1)

                ocrResult.pages.forEachIndexed { idx, pageResult ->
                    coroutineContext.ensureActive()
                    if (pageResult.pageIndex !in 0 until doc.numberOfPages) {
                        onProgress?.invoke(0.1f + 0.7f * ((idx + 1).toFloat() / totalPages.toFloat()))
                        return@forEachIndexed
                    }
                    if (!pageResult.wasRasterScanned || pageResult.lines.isEmpty()) {
                        onProgress?.invoke(0.1f + 0.7f * ((idx + 1).toFloat() / totalPages.toFloat()))
                        return@forEachIndexed
                    }
                    if (!attemptedUnicodeFont) {
                        attemptedUnicodeFont = true
                        embeddedUnicodeFont = loadUnicodeOcrFont(doc)
                    }

                    val page = doc.getPage(pageResult.pageIndex)
                    val crop = page.cropBox ?: page.mediaBox
                    val pageH = crop.height
                    val cropX = crop.lowerLeftX
                    val cropY = crop.lowerLeftY

                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        cs.saveGraphicsState()
                        for (line in pageResult.lines) {
                            val cleaned = line.text.trim().replace(LINE_CONTROL_CHARS_REGEX, " ")
                            if (cleaned.isBlank()) continue
                            val fontSize = line.boundsPt.height().coerceIn(8f, 24f)
                            val pdfX = cropX + line.boundsPt.left
                            val pdfY = cropY + pageH - line.boundsPt.bottom

                            val wroteUnicode = if (embeddedUnicodeFont != null) {
                                runCatching {
                                    cs.beginText()
                                    cs.setFont(embeddedUnicodeFont, fontSize)
                                    cs.setRenderingMode(RenderingMode.NEITHER)
                                    cs.newLineAtOffset(pdfX, pdfY)
                                    cs.showText(cleaned)
                                    cs.endText()
                                    true
                                }.getOrDefault(false)
                            } else {
                                false
                            }

                            if (!wroteUnicode) {
                                val asciiFallback = cleaned.filter { it.code in 32..126 }
                                if (asciiFallback.isNotBlank()) {
                                    runCatching {
                                        cs.beginText()
                                        cs.setFont(fallbackFont, fontSize)
                                        cs.setRenderingMode(RenderingMode.NEITHER)
                                        cs.newLineAtOffset(pdfX, pdfY)
                                        cs.showText(asciiFallback)
                                        cs.endText()
                                    }
                                }
                            }
                        }
                        cs.restoreGraphicsState()
                    }
                    onProgress?.invoke(0.1f + 0.7f * ((idx + 1).toFloat() / totalPages.toFloat()))
                }

                coroutineContext.ensureActive()
                onProgress?.invoke(0.85f)
                if (doc.isEncrypted) {
                    doc.isAllSecurityToBeRemoved = true
                }
                doc.save(temp)

                coroutineContext.ensureActive()
                val finalSource = if (wasEncrypted) {
                    val encCfg = effectiveEncConfig ?: return@runCatching false
                    val reencOk = PdfPasswordHelper.encryptFile(
                        source = temp,
                        destination = reencrypted,
                        config = encCfg,
                    )
                    runCatching { temp.delete() }
                    if (!reencOk || !reencrypted.exists()) {
                        return@runCatching false
                    }
                    reencrypted
                } else {
                    temp
                }

                coroutineContext.ensureActive()
                if (outputFile.exists()) outputFile.delete()
                if (!finalSource.renameTo(outputFile)) {
                    finalSource.copyTo(outputFile, overwrite = true)
                    finalSource.delete()
                }
                onProgress?.invoke(1.0f)
                true
            } finally {
                if (temp.exists()) runCatching { temp.delete() }
                if (reencrypted.exists()) runCatching { reencrypted.delete() }
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
    }

    private fun createScratchDir(prefix: String, fallbackDir: File?): File {
        val base = context?.cacheDir
            ?: fallbackDir
            ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        return File(base, ".tmp_${prefix}_scratch_${java.util.UUID.randomUUID()}").apply { mkdirs() }
    }

    private fun loadUnicodeOcrFont(doc: PDDocument): PDType0Font? {
        val ctx = context ?: return null
        val fontResCandidates = listOf(R.font.plus_jakarta_sans, R.font.inter_variable)
        for (resId in fontResCandidates) {
            val loaded = runCatching {
                ctx.resources.openRawResource(resId).use { stream ->
                    PDType0Font.load(doc, stream, true)
                }
            }.getOrNull()
            if (loaded != null) return loaded
        }
        return null
    }

    companion object {
        private const val RASTER_OCR_SCALE = 216f / 72f
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val LINE_CONTROL_CHARS_REGEX = Regex("""[\r\n\t]+""")
    }
}
