package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.annotation.StringRes
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognizerOptionsInterface
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mattar.app.R
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRenderBounds
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfPageRasterizer
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.fontbox.ttf.TrueTypeCollection
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

enum class OcrScript(
    val key: String,
    @param:StringRes val labelRes: Int,
) {
    LATIN("LATIN", R.string.ocr_script_latin),
    CHINESE("CHINESE", R.string.ocr_script_chinese),
    JAPANESE("JAPANESE", R.string.ocr_script_japanese),
    KOREAN("KOREAN", R.string.ocr_script_korean),
    DEVANAGARI("DEVANAGARI", R.string.ocr_script_devanagari),
    ;

    companion object {
        fun fromKey(key: String?): OcrScript =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: LATIN
    }
}

/**
 * Shared offline ML Kit recognizer factory mapping [OcrScript] to its bundled recognizer options.
 */
object OcrRecognizerFactory {
    fun createOptions(script: OcrScript): TextRecognizerOptionsInterface = when (script) {
        OcrScript.LATIN -> TextRecognizerOptions.DEFAULT_OPTIONS
        OcrScript.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
        OcrScript.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
        OcrScript.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
        OcrScript.DEVANAGARI -> DevanagariTextRecognizerOptions.Builder().build()
    }

    fun createClient(script: OcrScript): TextRecognizer =
        TextRecognition.getClient(createOptions(script))
}

/**
 * Resolves a script-appropriate Unicode [PDType0Font] (subset-embedded) from Android system fonts
 * or bundled app font resources, falling back cleanly when a font file is unavailable.
 */
object OcrUnicodeFontResolver {
    private val SYSTEM_FONT_DIR = File("/system/fonts")

    fun candidateSystemFontNames(script: OcrScript): List<String> = when (script) {
        OcrScript.CHINESE, OcrScript.JAPANESE, OcrScript.KOREAN -> listOf(
            "NotoSansCJK-Regular.ttc",
            "NotoSerifCJK-Regular.ttc",
            "DroidSansFallback.ttf",
            "NotoSansSC-Regular.otf",
            "NotoSansJP-Regular.otf",
            "NotoSansKR-Regular.otf",
        )
        OcrScript.DEVANAGARI -> listOf(
            "NotoSansDevanagari-Regular.ttf",
            "NotoSerifDevanagari-Regular.ttf",
            "NotoSansDevanagariUI-Regular.ttf",
            "DroidSansFallback.ttf",
        )
        OcrScript.LATIN -> listOf(
            "Roboto-Regular.ttf",
            "NotoSans-Regular.ttf",
            "DroidSans.ttf",
        )
    }

    fun loadFont(
        doc: PDDocument,
        context: Context?,
        script: OcrScript = OcrScript.LATIN,
        systemFontDirs: List<File> = listOf(SYSTEM_FONT_DIR),
    ): PDType0Font? {
        if (script == OcrScript.LATIN) {
            loadBundledAppFont(doc, context)?.let { return it }
        }
        val candidates = candidateSystemFontNames(script)
        for (dir in systemFontDirs) {
            if (!dir.isDirectory) continue
            for (fileName in candidates) {
                val fontFile = File(dir, fileName)
                if (!fontFile.isFile || !fontFile.canRead()) continue
                loadFromFile(doc, fontFile)?.let { return it }
            }
        }
        if (script != OcrScript.LATIN) {
            loadBundledAppFont(doc, context)?.let { return it }
        }
        return null
    }

    private fun loadFromFile(doc: PDDocument, fontFile: File): PDType0Font? {
        return if (fontFile.name.endsWith(".ttc", ignoreCase = true)) {
            runCatching {
                var selectedFont: TrueTypeFont? = null
                val collection = TrueTypeCollection(fontFile)
                collection.processAllFonts { ttf ->
                    if (selectedFont == null) {
                        selectedFont = ttf
                    }
                }
                val ttf = selectedFont
                if (ttf != null) {
                    PDType0Font.load(doc, ttf, true)
                } else {
                    collection.close()
                    null
                }
            }.getOrNull()
        } else {
            runCatching {
                fontFile.inputStream().use { stream ->
                    PDType0Font.load(doc, stream, true)
                }
            }.getOrNull()
        }
    }

    private fun loadBundledAppFont(doc: PDDocument, context: Context?): PDType0Font? {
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
}

data class SearchableTextSpan(
    val text: String,
    val pdfX: Float,
    val pdfBaselineY: Float,
    val fontSize: Float,
    val targetWidthPt: Float? = null,
)

/**
 * Shared invisible searchable PDF text-layer writer (`RenderingMode.NEITHER` / `Tr 3`)
 * used by both [OcrPipeline] and [com.mattar.app.data.DocumentStore].
 */
object OcrSearchableTextLayerWriter {
    private val CONTROL_CHARS_REGEX = Regex("""[\r\n\t]+""")

    fun sanitizeControlChars(input: String): String =
        input.trim().replace(CONTROL_CHARS_REGEX, " ")

    /**
     * Writes [spans] onto [page] using [unicodeFont] when available, falling back to [fallbackFont]
     * for ASCII-compatible strings. Returns `false` if [strictUnicodeFailure] is true and a line
     * cannot be encoded with either font.
     */
    fun writeSpans(
        doc: PDDocument,
        page: PDPage,
        spans: List<SearchableTextSpan>,
        unicodeFont: PDFont?,
        fallbackFont: PDFont = PDType1Font.HELVETICA,
        strictUnicodeFailure: Boolean = false,
    ): Boolean = writeSpansWithCount(
        doc = doc,
        page = page,
        spans = spans,
        unicodeFont = unicodeFont,
        fallbackFont = fallbackFont,
        strictUnicodeFailure = strictUnicodeFailure,
    ) >= 0

    /**
     * Writes [spans] onto [page] and returns the number of spans actually embedded, or `-1` if
     * [strictUnicodeFailure] is true and a span could not be encoded with either font.
     */
    fun writeSpansWithCount(
        doc: PDDocument,
        page: PDPage,
        spans: List<SearchableTextSpan>,
        unicodeFont: PDFont?,
        fallbackFont: PDFont = PDType1Font.HELVETICA,
        strictUnicodeFailure: Boolean = false,
    ): Int {
        if (spans.isEmpty()) return 0
        var encodingFailed = false
        var writtenCount = 0
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            for (span in spans) {
                val cleaned = sanitizeControlChars(span.text)
                if (cleaned.isBlank()) continue
                val fontSize = span.fontSize.coerceIn(2f, 96f)

                val wroteUnicode = if (unicodeFont != null) {
                    writeSingleSpan(cs, unicodeFont, cleaned, span.pdfX, span.pdfBaselineY, fontSize, span.targetWidthPt) ||
                        (
                            !strictUnicodeFailure &&
                                filterEncodable(unicodeFont, cleaned).takeIf { it.isNotEmpty() }?.let { safeUnicode ->
                                    writeSingleSpan(
                                        cs,
                                        unicodeFont,
                                        safeUnicode,
                                        span.pdfX,
                                        span.pdfBaselineY,
                                        fontSize,
                                        span.targetWidthPt,
                                    )
                                } == true
                        )
                } else {
                    false
                }

                if (wroteUnicode) {
                    writtenCount++
                } else {
                    val hasNonAscii = cleaned.any { it.code !in 32..126 }
                    if (hasNonAscii && strictUnicodeFailure) {
                        encodingFailed = true
                        break
                    }
                    val asciiFallback = if (hasNonAscii) cleaned.filter { it.code in 32..126 }.trim() else cleaned
                    if (asciiFallback.isEmpty()) {
                        continue
                    }
                    val wroteAscii = writeSingleSpan(
                        cs,
                        fallbackFont,
                        asciiFallback,
                        span.pdfX,
                        span.pdfBaselineY,
                        fontSize,
                        span.targetWidthPt,
                    )
                    if (wroteAscii) {
                        writtenCount++
                    } else if (strictUnicodeFailure) {
                        encodingFailed = true
                        break
                    }
                }
            }
            cs.restoreGraphicsState()
        }
        return if (encodingFailed) -1 else writtenCount
    }

    private fun filterEncodable(font: PDFont, text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            if (runCatching { font.encode(charStr) }.isSuccess) {
                sb.append(charStr)
            } else if (sb.isNotEmpty() && sb.last() != ' ') {
                sb.append(' ')
            }
            i += Character.charCount(cp)
        }
        return sb.toString().trim()
    }

    private fun writeSingleSpan(
        cs: PDPageContentStream,
        font: PDFont,
        text: String,
        pdfX: Float,
        pdfBaselineY: Float,
        fontSize: Float,
        targetWidthPt: Float?,
    ): Boolean = runCatching {
        // Validate encoding before opening BT so a missing glyph never leaves the content stream
        // in an unclosed text block.
        font.encode(text)
        val naturalWidth = runCatching { font.getStringWidth(text) }
            .getOrNull()
            ?.let { width -> width / 1000f * fontSize }
            ?: 0f
        cs.beginText()
        try {
            cs.setFont(font, fontSize)
            cs.setRenderingMode(RenderingMode.NEITHER)
            cs.newLineAtOffset(pdfX, pdfBaselineY)
            if (targetWidthPt != null && naturalWidth > 0f && targetWidthPt > 1f) {
                cs.setHorizontalScaling((targetWidthPt / naturalWidth * 100f).coerceIn(20f, 400f))
            }
            cs.showText(text)
        } finally {
            cs.endText()
        }
        true
    }.getOrDefault(false)
}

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
    val script: OcrScript = OcrScript.LATIN,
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

private class MlKitOcrEngine(
    script: OcrScript = OcrScript.LATIN,
) : OcrEngine {
    private val recognizer = OcrRecognizerFactory.createClient(script)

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
    private val scriptOcrEngineFactory: (OcrScript) -> OcrEngine = { script -> MlKitOcrEngine(script) },
) {
    constructor(
        context: Context? = null,
        textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
        ocrEngineFactory: () -> OcrEngine,
    ) : this(
        context = context,
        textBackend = textBackend,
        scriptOcrEngineFactory = { ocrEngineFactory() },
    )

    internal var rasterizerBackendOverride: PdfNativeBackend? = null

    suspend fun recognizeDocument(
        pdfFile: File,
        onProgress: ((currentPage: Int, totalPages: Int) -> Unit)? = null,
        password: String? = null,
        script: OcrScript = OcrScript.LATIN,
    ): Result<OcrDocumentResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            PdfBoxRuntime.ensureInitialized(context)
            require(pdfFile.exists()) { "PDF file does not exist: ${pdfFile.absolutePath}" }

            val tempDir = context?.cacheDir ?: pdfFile.parentFile ?: File(".")
            val rustExtraction = textBackend?.let { rb ->
                runSuspendCatching {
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
            var lazyOcrEngine: OcrEngine? = null
            var scratchDir: File? = null

            fun ensurePdfBoxLoaded(): PDDocument {
                lazyDoc?.let { return it }
                val dir = createScratchDir("ocr_recognize", pdfFile.parentFile)
                scratchDir = dir
                return PdfBoxMemory.load(pdfFile, password, tempDir = dir).also { lazyDoc = it }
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
                        // If page has no native stream text, render at 216 DPI (bounded) and run on-device OCR.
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
                                val engine = lazyOcrEngine ?: scriptOcrEngineFactory(script).also { lazyOcrEngine = it }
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
                    runCatching { dir.deleteRecursively() }
                }
            }

            OcrDocumentResult(
                pages = pageResults,
                totalWords = pageResults.sumOf { it.wordCount },
                totalChars = pageResults.sumOf { it.charCount },
                scannedPagesCount = pageResults.count { it.wasRasterScanned },
                script = script,
            )
        }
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
        runSuspendCatching {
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
                runCatching { scratchDir.deleteRecursively() }
            }
        }.getOrDefault(false)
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
        runSuspendCatching {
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
                        embeddedUnicodeFont = loadUnicodeOcrFont(doc, ocrResult.script)
                    }

                    val page = doc.getPage(pageResult.pageIndex)
                    val crop = page.cropBox ?: page.mediaBox
                    val pageH = crop.height
                    val cropX = crop.lowerLeftX
                    val cropY = crop.lowerLeftY

                    val spans = pageResult.lines.mapNotNull { line ->
                        val cleaned = OcrSearchableTextLayerWriter.sanitizeControlChars(line.text)
                        if (cleaned.isBlank()) {
                            null
                        } else {
                            SearchableTextSpan(
                                text = cleaned,
                                pdfX = cropX + line.boundsPt.left,
                                pdfBaselineY = cropY + pageH - line.boundsPt.bottom,
                                fontSize = line.boundsPt.height().coerceIn(8f, 24f),
                            )
                        }
                    }
                    val wrotePage = OcrSearchableTextLayerWriter.writeSpans(
                        doc = doc,
                        page = page,
                        spans = spans,
                        unicodeFont = embeddedUnicodeFont,
                        fallbackFont = fallbackFont,
                        strictUnicodeFailure = true,
                    )
                    if (!wrotePage) {
                        return@runSuspendCatching false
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
                    val encCfg = effectiveEncConfig ?: return@runSuspendCatching false
                    val reencOk = PdfPasswordHelper.encryptFile(
                        source = temp,
                        destination = reencrypted,
                        config = encCfg,
                    )
                    runCatching { temp.delete() }
                    if (!reencOk || !reencrypted.exists()) {
                        return@runSuspendCatching false
                    }
                    reencrypted
                } else {
                    temp
                }

                coroutineContext.ensureActive()
                outputFile.delete()
                if (!finalSource.renameTo(outputFile)) {
                    finalSource.copyTo(outputFile, overwrite = true)
                    finalSource.delete()
                }
                onProgress?.invoke(1.0f)
                true
            } finally {
                runCatching { temp.delete() }
                runCatching { reencrypted.delete() }
            }
        }.getOrDefault(false)
    }

    private fun createScratchDir(prefix: String, fallbackDir: File?): File {
        val base = context?.cacheDir
            ?: fallbackDir
            ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        return File(base, ".tmp_${prefix}_scratch_${java.util.UUID.randomUUID()}").apply { mkdirs() }
    }

    private fun loadUnicodeOcrFont(doc: PDDocument, script: OcrScript = OcrScript.LATIN): PDType0Font? =
        OcrUnicodeFontResolver.loadFont(doc, context, script)

    companion object {
        private const val RASTER_OCR_SCALE = 216f / 72f
        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
