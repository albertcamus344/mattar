package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.graphics.RectF
import androidx.core.graphics.scale
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkAnnotation
import com.mattar.app.model.PdfLinkTarget
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.TextMarkupType
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.model.formatSignatureTimestamp
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.encoding.WinAnsiEncoding
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Calendar
import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class AnnotationDeleteType {
    NOTE,
    MARKUP,
    INK,
    SHAPE,
    STAMP,
    FREE_TEXT,
}

data class AnnotationDeleteRef(
    val pageIndex: Int,
    val id: String,
    val type: AnnotationDeleteType,
)

data class DigitalCertConfig(
    val signerName: String,
    val reason: String = "Document Approval",
    val location: String = "",
    val contactInfo: String = "",
    val pageIndex: Int = 0,
    val visualBounds: RectF? = null,
    val certificateSource: SigningCertificateSource? = null,
)

enum class BatesPosition(val label: String) {
    TopLeft("Top left"),
    TopCenter("Top center"),
    TopRight("Top right"),
    BottomLeft("Bottom left"),
    BottomCenter("Bottom center"),
    BottomRight("Bottom right"),
}

data class PagePreviewResult(
    val bitmap: Bitmap,
    val widthPt: Float,
    val heightPt: Float,
)

data class PatternMatchDetail(
    val pageIndex: Int,
    val matchedText: String,
    val boundsPt: RectF,
)

data class PrecomputedRedactionMatches(
    val matches: List<PatternMatchDetail>,
    val fileLastModified: Long,
    val fileLength: Long,
)

enum class PageNumberingMode {
    STANDARD,
    BATES,
}

enum class StandardPageNumberFormat {
    PLAIN,
    PAGE_OF_TOTAL,
    SLASH_TOTAL,
    ROMAN_LOWER,
    ROMAN_UPPER,
}

fun toRomanNumeral(number: Int, uppercase: Boolean = false): String {
    if (number <= 0) return number.toString()
    val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
    val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
    var remaining = number.coerceAtMost(3999)
    val sb = StringBuilder()
    for (i in values.indices) {
        while (remaining >= values[i]) {
            sb.append(symbols[i])
            remaining -= values[i]
        }
    }
    val upper = sb.toString()
    return if (uppercase) upper else upper.lowercase(Locale.ROOT)
}

fun formatPageNumberText(
    pageIndex: Int,
    totalPages: Int,
    config: BatesNumberingConfig,
): String {
    return when (config.mode) {
        PageNumberingMode.BATES -> {
            val number = (config.startNumber + pageIndex).coerceAtLeast(0)
            val digits = config.numberOfDigits.coerceIn(1, 12)
            val formattedNumber = String.format(Locale.ROOT, "%0${digits}d", number)
            "${config.prefix}$formattedNumber${config.suffix}"
        }
        PageNumberingMode.STANDARD -> {
            val offset = if (config.skipCoverPage) (pageIndex - 1).coerceAtLeast(0) else pageIndex
            val number = (config.startNumber + offset).coerceAtLeast(1)
            val effectiveTotal = if (config.skipCoverPage) {
                (totalPages - 1).coerceAtLeast(1)
            } else {
                totalPages.coerceAtLeast(1)
            }
            when (config.standardFormat) {
                StandardPageNumberFormat.PLAIN -> "$number"
                StandardPageNumberFormat.PAGE_OF_TOTAL -> "Page $number of $effectiveTotal"
                StandardPageNumberFormat.SLASH_TOTAL -> "$number / $effectiveTotal"
                StandardPageNumberFormat.ROMAN_LOWER -> toRomanNumeral(number, uppercase = false)
                StandardPageNumberFormat.ROMAN_UPPER -> toRomanNumeral(number, uppercase = true)
            }
        }
    }
}

data class BatesNumberingConfig(
    val prefix: String = "DOC-",
    val suffix: String = "",
    val startNumber: Int = 1,
    val numberOfDigits: Int = 6,
    val fontSize: Float = 10f,
    val position: BatesPosition = BatesPosition.BottomRight,
    val mode: PageNumberingMode = PageNumberingMode.BATES,
    val standardFormat: StandardPageNumberFormat = StandardPageNumberFormat.PLAIN,
    val colorArgb: Int = 0xFF333333.toInt(),
    val skipCoverPage: Boolean = false,
    val pageIndices: Set<Int>? = null,
)

/**
 * PDFBox-backed document operations providing:
 * - Annotations (Highlight, Underline, Strikeout, Freehand Ink with Bézier smoothing, Shapes, Sticky Notes, Rubber Stamps)
 * - Signatures and Fill & Sign tools
 * - AcroForm inspection and filling
 * - Watermarking
 * - Content-stream redaction (token removal and blackout rectangles)
 * - Document Encryption / Password Protection (AES-256 / AES-128)
 * - Page tree operations (Insert Blank, Duplicate, Rotate, Delete, Reorder, Split, Extract)
 * - Metadata properties
 * - Digital signatures and Bates numbering
 */
class PdfDocumentOperations(
    private val context: Context? = null,
    private val textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
) {
    internal var rasterizerBackendOverride: PdfNativeBackend? = null

    init {
        PdfBoxRuntime.registerContext(context)
    }

    companion object {
        internal fun computeFormMarkBoundsPt(
            markType: String,
            text: String,
            fontSize: Float,
        ): Pair<Float, Float> {
            val sz = fontSize.coerceIn(8f, 72f)
            return when (markType) {
                "check", "cross" -> {
                    val side = (sz * 1.2f).coerceAtLeast(14f)
                    side to side
                }
                "dot" -> {
                    val radius = (sz * 0.32f).coerceAtLeast(3f)
                    val side = (radius * 2f + 4f).coerceAtLeast(12f)
                    side to side
                }
                "circle" -> {
                    val radius = (sz * 0.65f).coerceAtLeast(7f)
                    val side = (radius * 2f + 4f).coerceAtLeast(18f)
                    side to side
                }
                "line" -> {
                    val w = (sz * 3.2f).coerceAtLeast(36f)
                    val h = (sz * 0.8f).coerceAtLeast(12f)
                    w to h
                }
                else -> {
                    val safe = text.ifBlank { "Date" }
                        .map { ch -> if (ch.code in 0x20..0x7E) ch else '?' }
                        .joinToString("")
                    val measuredW = runCatching {
                        PDType1Font.HELVETICA_BOLD.getStringWidth(safe) / 1000f * sz + 8f
                    }.getOrDefault(safe.length * sz * 0.62f + 8f)
                    measuredW.coerceAtLeast(28f) to (sz * 1.35f).coerceAtLeast(16f)
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Markup & Annotations
    // ---------------------------------------------------------------------------------------------

    fun addHighlight(file: File, highlight: PdfHighlightAnnotation): Boolean =
        addHighlights(file, listOf(highlight))

    fun addHighlights(file: File, highlights: List<PdfHighlightAnnotation>): Boolean {
        if (highlights.isEmpty()) return false
        return addTextMarkups(
            file = file,
            items = highlights.map { h ->
                PdfTextMarkupAnnotation(
                    id = h.id,
                    pageIndex = h.pageIndex,
                    type = TextMarkupType.HIGHLIGHT,
                    x = h.x,
                    y = h.y,
                    width = h.width,
                    height = h.height,
                    color = h.color,
                    opacity = h.opacity,
                )
            },
            subtype = PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT,
            markupType = TextMarkupType.HIGHLIGHT,
            padX = 1.5f,
            padY = 1f,
            setConstantOpacity = true,
        )
    }

    fun addUnderline(file: File, underline: PdfUnderlineAnnotation): Boolean =
        addUnderlines(file, listOf(underline))

    fun addUnderlines(file: File, underlines: List<PdfUnderlineAnnotation>): Boolean {
        if (underlines.isEmpty()) return false
        return addTextMarkups(
            file = file,
            items = underlines.map { u ->
                PdfTextMarkupAnnotation(
                    id = u.id,
                    pageIndex = u.pageIndex,
                    type = TextMarkupType.UNDERLINE,
                    x = u.x,
                    y = u.y,
                    width = u.width,
                    height = u.height,
                    color = u.color,
                    opacity = 1f,
                )
            },
            subtype = PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE,
            markupType = TextMarkupType.UNDERLINE,
            padX = 0f,
            padY = 0f,
            setConstantOpacity = false,
        )
    }

    fun addStrikeout(file: File, strikeout: PdfStrikeoutAnnotation): Boolean =
        addStrikeouts(file, listOf(strikeout))

    fun addStrikeouts(file: File, strikeouts: List<PdfStrikeoutAnnotation>): Boolean {
        if (strikeouts.isEmpty()) return false
        return addTextMarkups(
            file = file,
            items = strikeouts.map { s ->
                PdfTextMarkupAnnotation(
                    id = s.id,
                    pageIndex = s.pageIndex,
                    type = TextMarkupType.STRIKEOUT,
                    x = s.x,
                    y = s.y,
                    width = s.width,
                    height = s.height,
                    color = s.color,
                    opacity = 1f,
                )
            },
            subtype = PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT,
            markupType = TextMarkupType.STRIKEOUT,
            padX = 0f,
            padY = 0f,
            setConstantOpacity = false,
        )
    }

    private fun addTextMarkups(
        file: File,
        items: List<PdfTextMarkupAnnotation>,
        subtype: String,
        markupType: TextMarkupType,
        padX: Float,
        padY: Float,
        setConstantOpacity: Boolean,
    ): Boolean {
        if (items.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            var added = false
            items.forEach { item ->
                if (item.pageIndex !in 0 until doc.numberOfPages) return@forEach
                val page = doc.getPage(item.pageIndex)
                val pageH = page.cropBox.height
                val cropX = page.cropBox.lowerLeftX
                val cropY = page.cropBox.lowerLeftY

                val w = (item.width + padX * 2f).coerceAtLeast(2f)
                val h = (item.height + padY * 2f).coerceAtLeast(2f)
                val pdfX = cropX + item.x - padX
                val pdfY = cropY + pageH - item.y - item.height - padY

                val annot = PDAnnotationTextMarkup(subtype)
                annot.rectangle = PDRectangle(pdfX, pdfY, w, h)
                annot.quadPoints = floatArrayOf(
                    pdfX, pdfY + h,
                    pdfX + w, pdfY + h,
                    pdfX, pdfY,
                    pdfX + w, pdfY,
                )

                val color = item.color
                val r = ((color shr 16) and 0xFF) / 255f
                val g = ((color shr 8) and 0xFF) / 255f
                val b = (color and 0xFF) / 255f
                annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
                val appearanceOpacity = if (setConstantOpacity) {
                    val clamped = item.opacity.coerceIn(0.08f, 0.85f)
                    annot.constantOpacity = clamped
                    clamped
                } else {
                    1f
                }
                annot.isPrinted = true
                val markupId = item.id.ifBlank { UUID.randomUUID().toString() }
                annot.cosObject.setString(COS_MATTAR_MARKUP_ID, markupId)
                annot.annotationName = "mattar_markup_$markupId"

                annot.appearance = buildTextMarkupAppearance(doc, markupType, w, h, color, appearanceOpacity)

                page.annotations.add(annot)
                added = true
            }
            added
        }
    }

    private val COS_MATTAR_MARKUP_ID = COSName.getPDFName("MattarMarkupId")
    private val COS_MATTAR_NOTE_ID = COSName.getPDFName("MattarNoteId")

    private fun readMarkupId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_MARKUP_ID)
            ?: annot.annotationName?.removePrefix("mattar_markup_")?.takeIf { it.isNotBlank() }
            ?: "markup_${pageIndex}_$annotIdx"

    private fun readNoteId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_NOTE_ID)
            ?: annot.annotationName?.removePrefix("mattar_note_")?.takeIf { it.isNotBlank() }
            ?: "note_${pageIndex}_$annotIdx"

    private fun buildTextMarkupAppearance(
        doc: PDDocument,
        type: TextMarkupType,
        w: Float,
        h: Float,
        colorArgb: Int,
        opacity: Float,
    ): PDAppearanceDictionary {
        val r = ((colorArgb shr 16) and 0xFF) / 255f
        val g = ((colorArgb shr 8) and 0xFF) / 255f
        val b = (colorArgb and 0xFF) / 255f
        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, w, h)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.saveGraphicsState()
            when (type) {
                TextMarkupType.HIGHLIGHT -> {
                    val safeOpacity = opacity.coerceIn(0.08f, 0.85f)
                    val gState = PDExtendedGraphicsState()
                    gState.nonStrokingAlphaConstant = safeOpacity
                    gState.cosObject.setName(COSName.BM, "Multiply")
                    cs.setGraphicsStateParameters(gState)
                    cs.setNonStrokingColor(r, g, b)
                    cs.addRect(0f, 0f, w, h)
                    cs.fill()
                }
                TextMarkupType.UNDERLINE -> {
                    cs.setStrokingColor(r, g, b)
                    cs.setLineWidth(1.5f)
                    cs.setLineCapStyle(1)
                    cs.moveTo(0f, 1.5f)
                    cs.lineTo(w, 1.5f)
                    cs.stroke()
                }
                TextMarkupType.STRIKEOUT -> {
                    cs.setStrokingColor(r, g, b)
                    cs.setLineWidth(1.5f)
                    cs.setLineCapStyle(1)
                    val strikeY = h * 0.48f
                    cs.moveTo(0f, strikeY)
                    cs.lineTo(w, strikeY)
                    cs.stroke()
                }
            }
            cs.restoreGraphicsState()
        }
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        return appDict
    }

    internal data class UnifiedAnnotationExtraction(
        val annotations: AnnotationMetadataSnapshot = AnnotationMetadataSnapshot(),
        val linkAnnotations: List<PdfLinkAnnotation> = emptyList(),
    )

    /**
     * Extracts all requested annotation domains (ink, shapes, stamps, notes, and text markups)
     * in a single traversal of [pageIndices], reading [PDPage.getAnnotations] at most once per
     * page and isolating exceptions per domain so a failure in one domain returns an empty list
     * for that domain without dropping the others.
     */
    fun extractAnnotations(
        doc: PDDocument,
        pageIndices: Set<Int> = (0 until doc.numberOfPages).toSet(),
        domains: Set<EditorRefreshDomain> = EditorRefreshDomain.ANNOTATION_DOMAINS,
    ): AnnotationMetadataSnapshot = extractAnnotationsWithLinks(
        doc = doc,
        pageIndices = pageIndices,
        domains = domains,
        includeLinks = false,
    ).annotations

    internal fun extractAnnotationsWithLinks(
        doc: PDDocument,
        pageIndices: Set<Int> = (0 until doc.numberOfPages).toSet(),
        domains: Set<EditorRefreshDomain> = EditorRefreshDomain.ANNOTATION_DOMAINS,
        includeLinks: Boolean = true,
    ): UnifiedAnnotationExtraction {
        val requested = domains.intersect(EditorRefreshDomain.ANNOTATION_DOMAINS)
        if (pageIndices.isEmpty() || (requested.isEmpty() && !includeLinks)) {
            return UnifiedAnnotationExtraction()
        }

        val wantInk = EditorRefreshDomain.INK in requested
        val wantShapes = EditorRefreshDomain.SHAPES in requested
        val wantStamps = EditorRefreshDomain.STAMPS in requested
        val wantNotes = EditorRefreshDomain.NOTES in requested
        val wantMarkups = EditorRefreshDomain.MARKUPS in requested
        val wantFreeText = EditorRefreshDomain.FREE_TEXT in requested

        val inks = if (wantInk) mutableListOf<PdfInkAnnotation>() else null
        val shapes = if (wantShapes) mutableListOf<PdfShapeAnnotation>() else null
        val stamps = if (wantStamps) mutableListOf<PdfStampAnnotation>() else null
        val notes = if (wantNotes) mutableListOf<PdfNoteAnnotation>() else null
        val markups = if (wantMarkups) mutableListOf<PdfTextMarkupAnnotation>() else null
        val freeTexts = if (wantFreeText) mutableListOf<PdfFreeTextAnnotation>() else null
        val links = if (includeLinks) mutableListOf<PdfLinkAnnotation>() else null

        var inkFailed = false
        var shapesFailed = false
        var stampsFailed = false
        var notesFailed = false
        var markupsFailed = false
        var freeTextFailed = false
        var linksFailed = false

        val totalPages = doc.numberOfPages
        var pageIndexMap: IdentityHashMap<COSDictionary, Int>? = null

        fun getOrBuildPageIndexMap(): IdentityHashMap<COSDictionary, Int> {
            pageIndexMap?.let { return it }
            val built = IdentityHashMap<COSDictionary, Int>(totalPages)
            for (i in 0 until totalPages) {
                built[doc.getPage(i).cosObject] = i
            }
            pageIndexMap = built
            onLinkPageIndexMapBuilt?.invoke(totalPages)
            return built
        }

        val validPages = pageIndices.filter { it in 0 until totalPages }.sorted()
        for (pageIndex in validPages) {
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: continue
            val pageH = crop.height
            val cropX = crop.lowerLeftX
            val cropY = crop.lowerLeftY
            val needRotation = (wantNotes && !notesFailed) || (wantFreeText && !freeTextFailed) || (includeLinks && !linksFailed)
            val rotation = if (needRotation) ((page.rotation % 360) + 360) % 360 else 0
            val annots = runCatching { page.annotations }.getOrDefault(emptyList())
            annots.forEachIndexed { annotIdx, annot ->
                val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                when {
                    subtype == PDAnnotationMarkup.SUB_TYPE_INK -> {
                        if (wantInk && !inkFailed) {
                            runCatching {
                                parseInkAnnotation(annot, pageIndex, annotIdx, cropX, cropY, pageH)
                            }.onSuccess { parsed ->
                                if (parsed != null) inks?.add(parsed)
                            }.onFailure {
                                inkFailed = true
                                inks?.clear()
                            }
                        }
                    }
                    isShapeSubtype(subtype) -> {
                        if (wantShapes && !shapesFailed) {
                            runCatching {
                                parseShapeAnnotation(annot, subtype, pageIndex, annotIdx, cropX, cropY, pageH)
                            }.onSuccess { parsed ->
                                if (parsed != null) shapes?.add(parsed)
                            }.onFailure {
                                shapesFailed = true
                                shapes?.clear()
                            }
                        }
                    }
                    subtype == PDAnnotationRubberStamp.SUB_TYPE -> {
                        if (wantStamps && !stampsFailed) {
                            runCatching {
                                parseStampAnnotation(annot, pageIndex, annotIdx, cropX, cropY, pageH)
                            }.onSuccess { parsed ->
                                if (parsed != null) stamps?.add(parsed)
                            }.onFailure {
                                stampsFailed = true
                                stamps?.clear()
                            }
                        }
                    }
                    annot is PDAnnotationText || subtype == PDAnnotationText.SUB_TYPE -> {
                        if (wantNotes && !notesFailed) {
                            runCatching {
                                parseNoteAnnotation(annot, pageIndex, annotIdx, crop, rotation)
                            }.onSuccess { parsed ->
                                if (parsed != null) notes?.add(parsed)
                            }.onFailure {
                                notesFailed = true
                                notes?.clear()
                            }
                        }
                    }
                    subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT ||
                        subtype == PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE ||
                        subtype == PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT -> {
                        if (wantMarkups && !markupsFailed) {
                            runCatching {
                                parseTextMarkupAnnotation(annot, subtype, pageIndex, annotIdx, cropX, cropY, pageH)
                            }.onSuccess { parsed ->
                                if (parsed != null) markups?.add(parsed)
                            }.onFailure {
                                markupsFailed = true
                                markups?.clear()
                            }
                        }
                    }
                    subtype == "FreeText" -> {
                        if (wantFreeText && !freeTextFailed) {
                            runCatching {
                                parseFreeTextAnnotation(annot, pageIndex, annotIdx, crop, rotation)
                            }.onSuccess { parsed ->
                                if (parsed != null) freeTexts?.add(parsed)
                            }.onFailure {
                                freeTextFailed = true
                                freeTexts?.clear()
                            }
                        }
                    }
                    annot is PDAnnotationLink || subtype == PDAnnotationLink.SUB_TYPE -> {
                        if (includeLinks && !linksFailed) {
                            runCatching {
                                val link = annot as? PDAnnotationLink ?: return@runCatching null
                                val rect = link.rectangle ?: return@runCatching null
                                val visualRect = pdfRectToVisualRect(rect, crop, rotation) ?: return@runCatching null
                                val target = resolveLinkTarget(doc, link, ::getOrBuildPageIndexMap)
                                    ?: return@runCatching null
                                PdfLinkAnnotation(
                                    pageIndex = pageIndex,
                                    rectPt = visualRect,
                                    target = target,
                                )
                            }.onSuccess { parsed ->
                                if (parsed != null) links?.add(parsed)
                            }.onFailure {
                                linksFailed = true
                                links?.clear()
                            }
                        }
                    }
                }
            }
        }

        return UnifiedAnnotationExtraction(
            annotations = AnnotationMetadataSnapshot(
                inkAnnotations = if (inkFailed) emptyList() else inks.orEmpty(),
                shapeAnnotations = if (shapesFailed) emptyList() else shapes.orEmpty(),
                stampAnnotations = if (stampsFailed) emptyList() else stamps.orEmpty(),
                noteAnnotations = if (notesFailed) emptyList() else notes.orEmpty(),
                markupAnnotations = if (markupsFailed) emptyList() else markups.orEmpty(),
                freeTextAnnotations = if (freeTextFailed) emptyList() else freeTexts.orEmpty(),
            ),
            linkAnnotations = if (linksFailed) emptyList() else links.orEmpty(),
        )
    }

    private fun parseTextMarkupAnnotation(
        annot: PDAnnotation,
        subtype: String,
        pageIndex: Int,
        annotIdx: Int,
        cropX: Float,
        cropY: Float,
        pageH: Float,
    ): PdfTextMarkupAnnotation? {
        val markupType = when (subtype) {
            PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT -> TextMarkupType.HIGHLIGHT
            PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE -> TextMarkupType.UNDERLINE
            PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT -> TextMarkupType.STRIKEOUT
            else -> return null
        }
        val rect = annot.rectangle ?: return null
        val w = rect.width.coerceAtLeast(2f)
        val h = rect.height.coerceAtLeast(2f)
        val x = rect.lowerLeftX - cropX
        val y = cropY + pageH - rect.lowerLeftY - h
        val defaultColor = when (markupType) {
            TextMarkupType.HIGHLIGHT -> 0xFFFFEB3B.toInt()
            TextMarkupType.UNDERLINE -> 0xFF2196F3.toInt()
            TextMarkupType.STRIKEOUT -> 0xFFF44336.toInt()
        }
        val color = pdColorToArgb(annot.color) ?: defaultColor
        val opacity = (annot as? PDAnnotationMarkup)?.constantOpacity?.takeIf { it > 0f }
            ?: if (markupType == TextMarkupType.HIGHLIGHT) 0.45f else 1f
        return PdfTextMarkupAnnotation(
            id = readMarkupId(annot, pageIndex, annotIdx),
            pageIndex = pageIndex,
            type = markupType,
            x = x,
            y = y,
            width = w,
            height = h,
            color = color,
            opacity = opacity,
            contents = annot.contents.orEmpty(),
        )
    }

    fun extractTextMarkupAnnotations(
        doc: PDDocument,
        pageIndices: Set<Int> = (0 until doc.numberOfPages).toSet(),
    ): List<PdfTextMarkupAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        val result = mutableListOf<PdfTextMarkupAnnotation>()
        val validPages = pageIndices.filter { it in 0 until doc.numberOfPages }.sorted()
        for (pageIndex in validPages) {
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: continue
            val pageH = crop.height
            val cropX = crop.lowerLeftX
            val cropY = crop.lowerLeftY
            val annots = runCatching { page.annotations }.getOrDefault(emptyList())
            annots.forEachIndexed { annotIdx, annot ->
                val subtype = annot.subtype ?: return@forEachIndexed
                parseTextMarkupAnnotation(annot, subtype, pageIndex, annotIdx, cropX, cropY, pageH)
                    ?.let(result::add)
            }
        }
        return result
    }

    private fun findTextMarkupIndex(
        annots: List<PDAnnotation>,
        pageIndex: Int,
        markupId: String,
    ): Int = annots.indexOfFirstIndexed(pageIndex) { pIdx, idx, annot ->
        val st = annot.subtype
        (
            st == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT ||
                st == PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE ||
                st == PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
        ) && readMarkupId(annot, pIdx, idx) == markupId
    }

    fun updateTextMarkupColor(
        file: File,
        markupId: String,
        pageIndex: Int,
        newColor: Int,
    ): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val annots = page.annotations
            val targetIdx = findTextMarkupIndex(annots, pageIndex, markupId)
            if (targetIdx < 0) return@editDocument false
            val annot = annots[targetIdx]
            val markupType = when (annot.subtype) {
                PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE -> TextMarkupType.UNDERLINE
                PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT -> TextMarkupType.STRIKEOUT
                else -> TextMarkupType.HIGHLIGHT
            }
            val r = ((newColor shr 16) and 0xFF) / 255f
            val g = ((newColor shr 8) and 0xFF) / 255f
            val b = (newColor and 0xFF) / 255f
            annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
            val rect = annot.rectangle
            if (rect != null) {
                val opacity = (annot as? PDAnnotationMarkup)?.constantOpacity?.takeIf { it > 0f }
                    ?: if (markupType == TextMarkupType.HIGHLIGHT) 0.45f else 1f
                annot.appearance = buildTextMarkupAppearance(
                    doc = doc,
                    type = markupType,
                    w = rect.width.coerceAtLeast(2f),
                    h = rect.height.coerceAtLeast(2f),
                    colorArgb = newColor,
                    opacity = opacity,
                )
            }
            true
        }
    }

    fun updateTextMarkupContents(
        file: File,
        pageIndex: Int,
        markupId: String,
        contents: String,
    ): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val annots = page.annotations
            val targetIdx = findTextMarkupIndex(annots, pageIndex, markupId)
            if (targetIdx < 0) return@editDocument false
            val annot = annots[targetIdx]
            val trimmed = contents.trim()
            annot.contents = trimmed.ifEmpty { null }
            true
        }
    }

    fun deleteTextMarkupAnnotation(file: File, markupId: String, pageIndex: Int): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val annots = page.annotations
            val targetIdx = findTextMarkupIndex(annots, pageIndex, markupId)
            if (targetIdx < 0) return@editDocument false
            annots.removeAt(targetIdx)
            true
        }
    }

    private fun pdColorToArgb(pdColor: PDColor?): Int? {
        val comps = pdColor?.components ?: return null
        return when (comps.size) {
            3 -> {
                val r = (comps[0].coerceIn(0f, 1f) * 255f).toInt()
                val g = (comps[1].coerceIn(0f, 1f) * 255f).toInt()
                val b = (comps[2].coerceIn(0f, 1f) * 255f).toInt()
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            1 -> {
                val v = (comps[0].coerceIn(0f, 1f) * 255f).toInt()
                (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Freehand ink annotations with Bezier path smoothing
    // ---------------------------------------------------------------------------------------------

    private val COS_MATTAR_INK_ID = COSName.getPDFName("MattarInkId")
    private val COS_MATTAR_OPACITY = COSName.getPDFName("MattarOpacity")
    private val COS_MATTAR_HIGHLIGHTER = COSName.getPDFName("MattarIsHighlighter")
    private val COS_MATTAR_STROKE_WIDTH = COSName.getPDFName("MattarStrokeWidth")
    private val COS_MATTAR_COLOR_ARGB = COSName.getPDFName("MattarColorArgb")
    private val COS_MATTAR_ROTATION_DEG = COSName.getPDFName("MattarRotationDeg")

    private fun normalizeAnnotationRotation(deg: Float): Float {
        if (!deg.isFinite()) return 0f
        val mod = ((deg % 360f) + 360f) % 360f
        return if (mod > 180f) mod - 360f else mod
    }

    private fun rotatedAnnotationBoundsSize(width: Float, height: Float, rotationDegrees: Float): Pair<Float, Float> {
        if (abs(rotationDegrees) < 0.01f) return width to height
        val rad = Math.toRadians(rotationDegrees.toDouble())
        val c = abs(kotlin.math.cos(rad)).toFloat()
        val s = abs(kotlin.math.sin(rad)).toFloat()
        return (width * c + height * s) to (width * s + height * c)
    }

    private fun applyAppearanceCenterRotation(
        cs: PDPageContentStream,
        unrotatedW: Float,
        unrotatedH: Float,
        rotatedW: Float,
        rotatedH: Float,
        rotationDegrees: Float,
    ) {
        if (abs(rotationDegrees) < 0.01f) return
        val m = com.tom_roush.pdfbox.util.Matrix.getTranslateInstance(rotatedW / 2f, rotatedH / 2f)
        m.concatenate(
            com.tom_roush.pdfbox.util.Matrix.getRotateInstance(Math.toRadians(-rotationDegrees.toDouble()), 0f, 0f),
        )
        m.concatenate(com.tom_roush.pdfbox.util.Matrix.getTranslateInstance(-unrotatedW / 2f, -unrotatedH / 2f))
        cs.transform(m)
    }

    private fun readInkId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_INK_ID)
            ?: annot.annotationName
                ?.removePrefix("mattar_ink_")
                ?.takeIf { it.isNotBlank() }
            ?: "ink_${pageIndex}_$annotIdx"

    fun addInkAnnotation(file: File, inkAnnotation: PdfInkAnnotation): Boolean {
        if (inkAnnotation.paths.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            if (inkAnnotation.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(inkAnnotation.pageIndex)
            val annot = buildInkAnnotation(doc, page, inkAnnotation) ?: return@editDocument false
            page.annotations.add(annot)
            true
        }
    }

    fun extractInkAnnotations(file: File): List<PdfInkAnnotation> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            extractInkAnnotations(doc)
        }
    }

    fun extractInkAnnotations(doc: PDDocument): List<PdfInkAnnotation> =
        extractInkAnnotations(doc, (0 until doc.numberOfPages).toSet())

    private fun parseInkAnnotation(
        annot: PDAnnotation,
        pageIndex: Int,
        annotIdx: Int,
        cropX: Float,
        cropY: Float,
        pageH: Float,
    ): PdfInkAnnotation? {
        val markup = annot as? PDAnnotationMarkup ?: return null
        val rawList = runCatching { markup.inkList }.getOrNull() ?: return null
        if (rawList.isEmpty()) return null

        val id = readInkId(annot, pageIndex, annotIdx)
        val storedColor = if (annot.cosObject.containsKey(COS_MATTAR_COLOR_ARGB)) {
            annot.cosObject.getInt(COS_MATTAR_COLOR_ARGB)
        } else {
            val comps = annot.color?.components
            if (comps != null && comps.size >= 3) {
                (0xFF shl 24) or
                    ((comps[0] * 255f).toInt().coerceIn(0, 255) shl 16) or
                    ((comps[1] * 255f).toInt().coerceIn(0, 255) shl 8) or
                    (comps[2] * 255f).toInt().coerceIn(0, 255)
            } else {
                0xFF1D4ED8.toInt()
            }
        }
        val isHighlighter = annot.cosObject.getBoolean(COS_MATTAR_HIGHLIGHTER, false)
        val rawStroke = annot.cosObject.getFloat(COS_MATTAR_STROKE_WIDTH)
        val strokeWidth = (
            rawStroke
                .takeIf { !it.isNaN() && it > 0.2f }
                ?: (markup.borderStyle?.width?.takeIf { it > 0.2f } ?: if (isHighlighter) 14f else 3f)
        )
        val rawOpacity = annot.cosObject.getFloat(COS_MATTAR_OPACITY)
        val opacity = rawOpacity
            .takeIf { !it.isNaN() && it > 0.01f }
            ?: markup.constantOpacity.takeIf { it in 0.05f..1f }
            ?: if (isHighlighter) 0.40f else 1f

        val paths = rawList.mapNotNull { coords ->
            if (coords.size < 4) return@mapNotNull null
            val pts = ArrayList<InkPoint>(coords.size / 2)
            var i = 0
            while (i + 1 < coords.size) {
                val vx = coords[i] - cropX
                val vy = pageH - (coords[i + 1] - cropY)
                pts.add(InkPoint(vx, vy))
                i += 2
            }
            InkPath(
                points = pts,
                color = storedColor,
                strokeWidth = strokeWidth,
                isHighlighter = isHighlighter,
                opacity = opacity,
            )
        }
        val rotationDegrees = if (annot.cosObject.containsKey(COS_MATTAR_ROTATION_DEG)) {
            normalizeAnnotationRotation(annot.cosObject.getFloat(COS_MATTAR_ROTATION_DEG))
        } else {
            0f
        }
        return if (paths.isNotEmpty()) {
            PdfInkAnnotation(
                id = id,
                pageIndex = pageIndex,
                paths = paths,
                rotationDegrees = rotationDegrees,
            )
        } else {
            null
        }
    }

    fun extractInkAnnotations(doc: PDDocument, pageIndices: Set<Int>): List<PdfInkAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfInkAnnotation>()
            val totalPages = doc.numberOfPages
            for (pageIndex in pageIndices.sorted()) {
                if (pageIndex !in 0 until totalPages) continue
                val page = doc.getPage(pageIndex)
                val crop = page.cropBox ?: page.mediaBox ?: continue
                val pageH = crop.height
                val cropX = crop.lowerLeftX
                val cropY = crop.lowerLeftY
                page.annotations.forEachIndexed { annotIdx, annot ->
                    val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    if (subtype != PDAnnotationMarkup.SUB_TYPE_INK) return@forEachIndexed
                    parseInkAnnotation(annot, pageIndex, annotIdx, cropX, cropY, pageH)
                        ?.let(result::add)
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun updateInkAnnotation(file: File, updated: PdfInkAnnotation): Boolean {
        if (updated.paths.isEmpty()) return false
        return updatePageAnnotation(
            file = file,
            pageIndex = updated.pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == PDAnnotationMarkup.SUB_TYPE_INK &&
                    readInkId(annot, pi, idx) == updated.id
            },
            rebuild = { doc, page -> buildInkAnnotation(doc, page, updated) },
        )
    }

    fun deleteInkAnnotation(file: File, pageIndex: Int, annotationId: String): Boolean =
        deletePageAnnotation(
            file = file,
            pageIndex = pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == PDAnnotationMarkup.SUB_TYPE_INK &&
                    readInkId(annot, pi, idx) == annotationId
            },
        )

    fun deleteInkAnnotations(file: File, pageIndex: Int, annotationIds: Set<String>): Boolean {
        if (annotationIds.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val annots = page.annotations
            val matchedIndices = mutableListOf<Int>()
            annots.forEachIndexed { idx, annot ->
                if (annot.cosObject.getNameAsString(COSName.SUBTYPE) == PDAnnotationMarkup.SUB_TYPE_INK &&
                    readInkId(annot, pageIndex, idx) in annotationIds
                ) {
                    matchedIndices.add(idx)
                }
            }
            if (matchedIndices.isEmpty()) return@editDocument false
            for (i in matchedIndices.asReversed()) {
                annots.removeAt(i)
            }
            true
        }
    }

    private fun buildInkAnnotation(
        doc: PDDocument,
        page: PDPage,
        inkAnnotation: PdfInkAnnotation,
    ): PDAnnotationMarkup? {
        val pageH = page.cropBox.height
        val cropX = page.cropBox.lowerLeftX
        val cropY = page.cropBox.lowerLeftY

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxStroke = 2f

        inkAnnotation.paths.forEach { path ->
            if (path.strokeWidth > maxStroke) maxStroke = path.strokeWidth
            path.points.forEach { pt ->
                val px = cropX + pt.x
                val py = cropY + pageH - pt.y
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
            }
        }
        if (minX > maxX || minY > maxY) return null

        val pad = (maxStroke * 0.65f + 4f).coerceAtLeast(6f)
        val rectX = minX - pad
        val rectY = minY - pad
        val rectW = (maxX - minX + pad * 2f).coerceAtLeast(8f)
        val rectH = (maxY - minY + pad * 2f).coerceAtLeast(8f)

        val rotDeg = normalizeAnnotationRotation(inkAnnotation.rotationDegrees)
        val (rotW, rotH) = rotatedAnnotationBoundsSize(rectW, rectH, rotDeg)
        val centerPdfX = rectX + rectW / 2f
        val centerPdfY = rectY + rectH / 2f

        val annot = PDAnnotationMarkup()
        annot.cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
        annot.annotationName = "mattar_ink_${inkAnnotation.id}"
        annot.rectangle = PDRectangle(centerPdfX - rotW / 2f, centerPdfY - rotH / 2f, rotW, rotH)
        annot.isPrinted = true

        val inkList = mutableListOf<FloatArray>()
        inkAnnotation.paths.forEach { path ->
            if (path.points.size >= 2) {
                val coords = FloatArray(path.points.size * 2)
                path.points.forEachIndexed { i, pt ->
                    coords[i * 2] = cropX + pt.x
                    coords[i * 2 + 1] = cropY + pageH - pt.y
                }
                inkList.add(coords)
            }
        }
        if (inkList.isEmpty()) return null
        annot.inkList = inkList.toTypedArray()

        val firstPath = inkAnnotation.paths.first()
        val r = ((firstPath.color shr 16) and 0xFF) / 255f
        val g = ((firstPath.color shr 8) and 0xFF) / 255f
        val b = (firstPath.color and 0xFF) / 255f
        val effectiveOpacity = firstPath.opacity.coerceIn(0.05f, 1f)
        annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
        annot.constantOpacity = effectiveOpacity

        val bs = PDBorderStyleDictionary()
        bs.width = firstPath.strokeWidth
        annot.borderStyle = bs

        annot.cosObject.setString(COS_MATTAR_INK_ID, inkAnnotation.id)
        annot.cosObject.setInt(COS_MATTAR_COLOR_ARGB, firstPath.color)
        annot.cosObject.setItem(COS_MATTAR_STROKE_WIDTH, COSFloat(firstPath.strokeWidth))
        annot.cosObject.setItem(COS_MATTAR_OPACITY, COSFloat(effectiveOpacity))
        annot.cosObject.setBoolean(COS_MATTAR_HIGHLIGHTER, firstPath.isHighlighter)
        if (abs(rotDeg) > 0.01f) {
            annot.cosObject.setItem(COS_MATTAR_ROTATION_DEG, COSFloat(rotDeg))
        }

        // Single clean appearance stream in local annotation coordinates (no content stream duplication)
        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, rotW, rotH)
        PDPageContentStream(doc, appStream).use { csApp ->
            csApp.saveGraphicsState()
            applyAppearanceCenterRotation(csApp, rectW, rectH, rotW, rotH, rotDeg)
            csApp.setLineCapStyle(1)
            csApp.setLineJoinStyle(1)
            inkAnnotation.paths.forEach { path ->
                if (path.points.size >= 2) {
                    val pr = ((path.color shr 16) and 0xFF) / 255f
                    val pg = ((path.color shr 8) and 0xFF) / 255f
                    val pb = (path.color and 0xFF) / 255f
                    val pathAlpha = path.opacity.coerceIn(0.05f, 1f)
                    val gState = PDExtendedGraphicsState()
                    gState.strokingAlphaConstant = pathAlpha
                    if (path.isHighlighter) {
                        gState.cosObject.setName(COSName.BM, "Multiply")
                    }
                    csApp.setGraphicsStateParameters(gState)
                    csApp.setStrokingColor(pr, pg, pb)
                    val baseWidth = path.strokeWidth.coerceAtLeast(0.5f)
                    val localPoints = path.points.map { pt ->
                        PointF(cropX + pt.x - rectX, cropY + pageH - pt.y - rectY)
                    }
                    val pressures = path.points.map { it.pressure }
                    if (com.mattar.app.features.viewer.hasVaryingPressure(pressures)) {
                        for (i in 0 until localPoints.size - 1) {
                            val segWidth = com.mattar.app.features.viewer.computeVariableStrokeSegmentWidthPx(
                                baseStrokeWidthPx = baseWidth,
                                startPressure = pressures[i],
                                endPressure = pressures[i + 1],
                            ).coerceAtLeast(0.5f)
                            csApp.setLineWidth(segWidth)
                            csApp.moveTo(localPoints[i].x, localPoints[i].y)
                            csApp.lineTo(localPoints[i + 1].x, localPoints[i + 1].y)
                            csApp.stroke()
                        }
                    } else {
                        csApp.setLineWidth(baseWidth)
                        drawSmoothedPath(csApp, localPoints)
                        csApp.stroke()
                    }
                }
            }
            csApp.restoreGraphicsState()
        }
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        annot.appearance = appDict
        return annot
    }

    /**
     * Draws a series of points smoothed with quadratic Bézier midpoints.
     */
    private fun drawSmoothedPath(cs: PDPageContentStream, pts: List<PointF>) {
        if (pts.size < 2) return
        if (pts.size == 2) {
            cs.moveTo(pts[0].x, pts[0].y)
            cs.lineTo(pts[1].x, pts[1].y)
            return
        }

        cs.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size - 1) {
            val p0 = pts[i]
            val p1 = pts[i + 1]
            val midX = (p0.x + p1.x) / 2f
            val midY = (p0.y + p1.y) / 2f
            // Cubic bezier approximation of quadratic curve
            val c1x = pts[i - 1].x + 2f / 3f * (p0.x - pts[i - 1].x)
            val c1y = pts[i - 1].y + 2f / 3f * (p0.y - pts[i - 1].y)
            val c2x = midX + 2f / 3f * (p0.x - midX)
            val c2y = midY + 2f / 3f * (p0.y - midY)
            cs.curveTo(c1x, c1y, c2x, c2y, midX, midY)
        }
        val last = pts.last()
        cs.lineTo(last.x, last.y)
    }

    // ---------------------------------------------------------------------------------------------
    // Shape Annotations (PDAppearanceStream + Selectable/Movable/Resizable PDF Annotations)
    // ---------------------------------------------------------------------------------------------

    private val COS_MATTAR_SHAPE_ID = COSName.getPDFName("MattarShapeId")
    private val COS_MATTAR_SHAPE_TYPE = COSName.getPDFName("MattarShapeType")
    private val COS_MATTAR_SHAPE_X = COSName.getPDFName("MattarShapeX")
    private val COS_MATTAR_SHAPE_Y = COSName.getPDFName("MattarShapeY")
    private val COS_MATTAR_SHAPE_W = COSName.getPDFName("MattarShapeW")
    private val COS_MATTAR_SHAPE_H = COSName.getPDFName("MattarShapeH")
    private val COS_MATTAR_SHAPE_FILL = COSName.getPDFName("MattarShapeFillArgb")

    private fun readShapeId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_SHAPE_ID)
            ?: annot.annotationName?.removePrefix("mattar_shape_")?.takeIf { it.isNotBlank() }
            ?: "shape_${pageIndex}_$annotIdx"

    fun addShapeAnnotation(file: File, shape: PdfShapeAnnotation): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (shape.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(shape.pageIndex)
            val annot = buildShapeAnnotation(doc, page, shape) ?: return@editDocument false
            page.annotations.add(annot)
            true
        }
    }

    private fun isShapeSubtype(subtype: String?): Boolean =
        subtype == PDAnnotationSquareCircle.SUB_TYPE_SQUARE ||
            subtype == PDAnnotationSquareCircle.SUB_TYPE_CIRCLE ||
            subtype == PDAnnotationLine.SUB_TYPE

    fun extractShapeAnnotations(file: File): List<PdfShapeAnnotation> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            extractShapeAnnotations(doc)
        }
    }

    fun extractShapeAnnotations(doc: PDDocument): List<PdfShapeAnnotation> =
        extractShapeAnnotations(doc, (0 until doc.numberOfPages).toSet())

    private fun parseShapeAnnotation(
        annot: PDAnnotation,
        subtype: String?,
        pageIndex: Int,
        annotIdx: Int,
        cropX: Float,
        cropY: Float,
        pageH: Float,
    ): PdfShapeAnnotation? {
        val storedType = annot.cosObject.getString(COS_MATTAR_SHAPE_TYPE)
            ?.let { name -> runCatching { ShapeType.valueOf(name) }.getOrNull() }
        val shapeType = storedType ?: when (subtype) {
            PDAnnotationSquareCircle.SUB_TYPE_CIRCLE -> ShapeType.Circle
            PDAnnotationLine.SUB_TYPE -> {
                val lineAnnot = annot as? PDAnnotationLine
                val endStyle = lineAnnot?.endPointEndingStyle
                if (endStyle == PDAnnotationLine.LE_OPEN_ARROW || endStyle == PDAnnotationLine.LE_CLOSED_ARROW) {
                    ShapeType.Arrow
                } else {
                    ShapeType.Line
                }
            }
            else -> ShapeType.Rectangle
        }

        val hasStoredGeometry = annot.cosObject.containsKey(COS_MATTAR_SHAPE_X) &&
            annot.cosObject.containsKey(COS_MATTAR_SHAPE_Y) &&
            annot.cosObject.containsKey(COS_MATTAR_SHAPE_W) &&
            annot.cosObject.containsKey(COS_MATTAR_SHAPE_H)
        val vx: Float
        val vy: Float
        val vw: Float
        val vh: Float
        if (hasStoredGeometry) {
            vx = annot.cosObject.getFloat(COS_MATTAR_SHAPE_X)
            vy = annot.cosObject.getFloat(COS_MATTAR_SHAPE_Y)
            vw = annot.cosObject.getFloat(COS_MATTAR_SHAPE_W)
            vh = annot.cosObject.getFloat(COS_MATTAR_SHAPE_H)
        } else if (annot is PDAnnotationLine && (annot.line?.size ?: 0) >= 4) {
            val pts = annot.line
            vx = pts[0] - cropX
            vy = pageH - (pts[1] - cropY)
            vw = (pts[2] - cropX) - vx
            vh = (pageH - (pts[3] - cropY)) - vy
        } else {
            val r = annot.rectangle ?: return null
            vx = r.lowerLeftX - cropX
            vy = pageH - (r.upperRightY - cropY)
            vw = r.width
            vh = r.height
        }
        if (vx.isNaN() || vy.isNaN() || vw.isNaN() || vh.isNaN()) return null
        if (shapeType != ShapeType.Line && shapeType != ShapeType.Arrow && (vw <= 1f || vh <= 1f)) {
            return null
        }

        val strokeColor = if (annot.cosObject.containsKey(COS_MATTAR_COLOR_ARGB)) {
            annot.cosObject.getInt(COS_MATTAR_COLOR_ARGB)
        } else {
            readRgbInt(annot.color?.components, defaultArgb = 0xFF1D4ED8.toInt())
        }
        val fillColor = if (annot.cosObject.containsKey(COS_MATTAR_SHAPE_FILL)) {
            annot.cosObject.getInt(COS_MATTAR_SHAPE_FILL)
        } else {
            (annot as? PDAnnotationSquareCircle)?.interiorColor?.components?.let {
                readRgbInt(it, defaultArgb = 0xFF1D4ED8.toInt())
            }
        }
        val rawStroke = if (annot.cosObject.containsKey(COS_MATTAR_STROKE_WIDTH)) {
            annot.cosObject.getFloat(COS_MATTAR_STROKE_WIDTH)
        } else {
            (annot as? PDAnnotationMarkup)?.borderStyle?.width ?: 2.5f
        }
        val strokeWidth = rawStroke.takeIf { !it.isNaN() && it > 0.2f } ?: 2.5f

        val rawOpacity = when {
            annot.cosObject.containsKey(COS_MATTAR_OPACITY) -> annot.cosObject.getFloat(COS_MATTAR_OPACITY)
            annot.cosObject.containsKey(COSName.CA) -> annot.cosObject.getFloat(COSName.CA)
            else -> 1f
        }
        val opacity = rawOpacity.takeIf { !it.isNaN() && it > 0f }?.coerceIn(0.05f, 1f) ?: 1f

        val rotationDegrees = if (annot.cosObject.containsKey(COS_MATTAR_ROTATION_DEG)) {
            normalizeAnnotationRotation(annot.cosObject.getFloat(COS_MATTAR_ROTATION_DEG))
        } else {
            0f
        }
        return PdfShapeAnnotation(
            id = readShapeId(annot, pageIndex, annotIdx),
            pageIndex = pageIndex,
            type = shapeType,
            x = vx,
            y = vy,
            width = vw,
            height = vh,
            strokeColor = strokeColor,
            fillColor = fillColor,
            strokeWidth = strokeWidth,
            opacity = opacity,
            rotationDegrees = rotationDegrees,
        )
    }

    fun extractShapeAnnotations(doc: PDDocument, pageIndices: Set<Int>): List<PdfShapeAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfShapeAnnotation>()
            val totalPages = doc.numberOfPages
            for (pageIndex in pageIndices.sorted()) {
                if (pageIndex !in 0 until totalPages) continue
                val page = doc.getPage(pageIndex)
                val crop = page.cropBox ?: page.mediaBox ?: continue
                val pageH = crop.height
                val cropX = crop.lowerLeftX
                val cropY = crop.lowerLeftY
                page.annotations.forEachIndexed { annotIdx, annot ->
                    val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    if (!isShapeSubtype(subtype)) {
                        return@forEachIndexed
                    }
                    parseShapeAnnotation(annot, subtype, pageIndex, annotIdx, cropX, cropY, pageH)
                        ?.let(result::add)
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun updateShapeAnnotation(file: File, updated: PdfShapeAnnotation): Boolean =
        updatePageAnnotation(
            file = file,
            pageIndex = updated.pageIndex,
            matches = { pi, idx, annot ->
                isShapeSubtype(annot.cosObject.getNameAsString(COSName.SUBTYPE)) &&
                    readShapeId(annot, pi, idx) == updated.id
            },
            rebuild = { doc, page -> buildShapeAnnotation(doc, page, updated) },
        )

    fun deleteShapeAnnotation(file: File, pageIndex: Int, annotationId: String): Boolean =
        deletePageAnnotation(
            file = file,
            pageIndex = pageIndex,
            matches = { pi, idx, annot ->
                isShapeSubtype(annot.cosObject.getNameAsString(COSName.SUBTYPE)) &&
                    readShapeId(annot, pi, idx) == annotationId
            },
        )

    private fun buildShapeAnnotation(
        doc: PDDocument,
        page: PDPage,
        shape: PdfShapeAnnotation,
    ): PDAnnotation? {
        val crop = page.cropBox ?: page.mediaBox
        val pageH = crop.height
        val cropX = crop.lowerLeftX
        val cropY = crop.lowerLeftY
        val strokeW = shape.strokeWidth.coerceIn(0.5f, 24f)

        val r = ((shape.strokeColor shr 16) and 0xFF) / 255f
        val g = ((shape.strokeColor shr 8) and 0xFF) / 255f
        val b = (shape.strokeColor and 0xFF) / 255f

        val pad = if (shape.type == ShapeType.Arrow) strokeW + 18f else strokeW + 4f
        val vMinX = min(shape.x, shape.x + shape.width)
        val vMaxX = max(shape.x, shape.x + shape.width)
        val vMinY = min(shape.y, shape.y + shape.height)
        val vMaxY = max(shape.y, shape.y + shape.height)
        val rectPdfX = cropX + vMinX - pad
        val rectPdfY = cropY + pageH - (vMaxY + pad)
        val rectW = ((vMaxX - vMinX) + pad * 2f).coerceAtLeast(8f)
        val rectH = ((vMaxY - vMinY) + pad * 2f).coerceAtLeast(8f)

        val startPdfX = cropX + shape.x
        val startPdfY = cropY + pageH - shape.y
        val endPdfX = cropX + shape.x + shape.width
        val endPdfY = cropY + pageH - (shape.y + shape.height)
        val rotDeg = normalizeAnnotationRotation(shape.rotationDegrees)
        val (rotW, rotH) = rotatedAnnotationBoundsSize(rectW, rectH, rotDeg)
        val centerPdfX = rectPdfX + rectW / 2f
        val centerPdfY = rectPdfY + rectH / 2f
        val annotRect = PDRectangle(centerPdfX - rotW / 2f, centerPdfY - rotH / 2f, rotW, rotH)

        val annot: PDAnnotation = when (shape.type) {
            ShapeType.Rectangle, ShapeType.Circle -> {
                val sub = if (shape.type == ShapeType.Rectangle) {
                    PDAnnotationSquareCircle.SUB_TYPE_SQUARE
                } else {
                    PDAnnotationSquareCircle.SUB_TYPE_CIRCLE
                }
                PDAnnotationSquareCircle(sub).apply {
                    rectangle = annotRect
                    color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
                    shape.fillColor?.let { fc ->
                        val fr = ((fc shr 16) and 0xFF) / 255f
                        val fg = ((fc shr 8) and 0xFF) / 255f
                        val fb = (fc and 0xFF) / 255f
                        interiorColor = PDColor(floatArrayOf(fr, fg, fb), PDDeviceRGB.INSTANCE)
                    }
                    borderStyle = PDBorderStyleDictionary().apply { width = strokeW }
                }
            }
            ShapeType.Line, ShapeType.Arrow -> {
                PDAnnotationLine().apply {
                    rectangle = annotRect
                    line = floatArrayOf(startPdfX, startPdfY, endPdfX, endPdfY)
                    color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
                    setStartPointEndingStyle(PDAnnotationLine.LE_NONE)
                    setEndPointEndingStyle(
                        if (shape.type == ShapeType.Arrow) PDAnnotationLine.LE_OPEN_ARROW else PDAnnotationLine.LE_NONE,
                    )
                    borderStyle = PDBorderStyleDictionary().apply { width = strokeW }
                }
            }
        }

        val effectiveOpacity = shape.opacity.coerceIn(0.05f, 1f)
        annot.annotationName = "mattar_shape_${shape.id}"
        annot.isPrinted = true
        (annot as? PDAnnotationMarkup)?.constantOpacity = effectiveOpacity
        annot.cosObject.setItem(COSName.CA, COSFloat(effectiveOpacity))
        annot.cosObject.setString(COS_MATTAR_SHAPE_ID, shape.id)
        annot.cosObject.setString(COS_MATTAR_SHAPE_TYPE, shape.type.name)
        annot.cosObject.setItem(COS_MATTAR_SHAPE_X, COSFloat(shape.x))
        annot.cosObject.setItem(COS_MATTAR_SHAPE_Y, COSFloat(shape.y))
        annot.cosObject.setItem(COS_MATTAR_SHAPE_W, COSFloat(shape.width))
        annot.cosObject.setItem(COS_MATTAR_SHAPE_H, COSFloat(shape.height))
        annot.cosObject.setInt(COS_MATTAR_COLOR_ARGB, shape.strokeColor)
        annot.cosObject.setItem(COS_MATTAR_STROKE_WIDTH, COSFloat(strokeW))
        annot.cosObject.setItem(COS_MATTAR_OPACITY, COSFloat(effectiveOpacity))
        shape.fillColor?.let { annot.cosObject.setInt(COS_MATTAR_SHAPE_FILL, it) }
        if (abs(rotDeg) > 0.01f) {
            annot.cosObject.setItem(COS_MATTAR_ROTATION_DEG, COSFloat(rotDeg))
        }

        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, rotW, rotH)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.saveGraphicsState()
            applyAppearanceCenterRotation(cs, rectW, rectH, rotW, rotH, rotDeg)
            if (effectiveOpacity < 0.999f) {
                val gState = PDExtendedGraphicsState().apply {
                    strokingAlphaConstant = effectiveOpacity
                    nonStrokingAlphaConstant = effectiveOpacity
                }
                cs.setGraphicsStateParameters(gState)
            }
            cs.setStrokingColor(r, g, b)
            cs.setLineWidth(strokeW)
            cs.setLineCapStyle(1)
            cs.setLineJoinStyle(1)
            shape.fillColor?.let { fc ->
                val fr = ((fc shr 16) and 0xFF) / 255f
                val fg = ((fc shr 8) and 0xFF) / 255f
                val fb = (fc and 0xFF) / 255f
                cs.setNonStrokingColor(fr, fg, fb)
            }

            when (shape.type) {
                ShapeType.Rectangle -> {
                    val lw = max(vMaxX - vMinX, 1f)
                    val lh = max(vMaxY - vMinY, 1f)
                    cs.addRect(pad, pad, lw, lh)
                    if (shape.fillColor != null) cs.fillAndStroke() else cs.stroke()
                }
                ShapeType.Circle -> {
                    val lw = max(vMaxX - vMinX, 1f)
                    val lh = max(vMaxY - vMinY, 1f)
                    drawEllipse(cs, pad + lw / 2f, pad + lh / 2f, lw / 2f, lh / 2f)
                    if (shape.fillColor != null) cs.fillAndStroke() else cs.stroke()
                }
                ShapeType.Line -> {
                    cs.moveTo(startPdfX - rectPdfX, startPdfY - rectPdfY)
                    cs.lineTo(endPdfX - rectPdfX, endPdfY - rectPdfY)
                    cs.stroke()
                }
                ShapeType.Arrow -> {
                    val lsx = startPdfX - rectPdfX
                    val lsy = startPdfY - rectPdfY
                    val lex = endPdfX - rectPdfX
                    val ley = endPdfY - rectPdfY
                    cs.moveTo(lsx, lsy)
                    cs.lineTo(lex, ley)
                    cs.stroke()

                    val angle = atan2((ley - lsy).toDouble(), (lex - lsx).toDouble())
                    val arrowLen = (12f + strokeW).coerceIn(10f, 26f)
                    val a1 = angle + Math.toRadians(150.0)
                    val a2 = angle - Math.toRadians(150.0)
                    cs.moveTo(lex, ley)
                    cs.lineTo(lex + arrowLen * cos(a1).toFloat(), ley + arrowLen * sin(a1).toFloat())
                    cs.lineTo(lex + arrowLen * cos(a2).toFloat(), ley + arrowLen * sin(a2).toFloat())
                    cs.closePath()
                    cs.setNonStrokingColor(r, g, b)
                    cs.fill()
                }
            }
            cs.restoreGraphicsState()
        }
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        annot.appearance = appDict
        return annot
    }

    private fun drawEllipse(cs: PDPageContentStream, cx: Float, cy: Float, rx: Float, ry: Float) {
        val circleBezierFactor = 0.552284749831f
        val ox = rx * circleBezierFactor
        val oy = ry * circleBezierFactor
        cs.moveTo(cx - rx, cy)
        cs.curveTo(cx - rx, cy + oy, cx - ox, cy + ry, cx, cy + ry)
        cs.curveTo(cx + ox, cy + ry, cx + rx, cy + oy, cx + rx, cy)
        cs.curveTo(cx + rx, cy - oy, cx + ox, cy - ry, cx, cy - ry)
        cs.curveTo(cx - ox, cy - ry, cx - rx, cy - oy, cx - rx, cy)
    }

    // ---------------------------------------------------------------------------------------------
    // Sticky Notes & Rubber Stamps
    // ---------------------------------------------------------------------------------------------

    private fun pdfPointToVisualPoint(
        pdfX: Float,
        pdfY: Float,
        crop: PDRectangle,
        rotation: Int,
    ): Pair<Float, Float> {
        val w = crop.width
        val h = crop.height
        val px = pdfX - crop.lowerLeftX
        val py = pdfY - crop.lowerLeftY
        return when (((rotation % 360) + 360) % 360) {
            90 -> py to px
            180 -> (w - px) to py
            270 -> (h - py) to (w - px)
            else -> px to (h - py)
        }
    }

    private fun visualPointToPdfPoint(
        visualX: Float,
        visualY: Float,
        crop: PDRectangle,
        rotation: Int,
    ): Pair<Float, Float> {
        val w = crop.width
        val h = crop.height
        val (px, py) = when (((rotation % 360) + 360) % 360) {
            90 -> visualY to visualX
            180 -> (w - visualX) to visualY
            270 -> (w - visualY) to (h - visualX)
            else -> visualX to (h - visualY)
        }
        return (crop.lowerLeftX + px) to (crop.lowerLeftY + py)
    }

    private fun clampedPdfSquareAroundVisualCenter(
        visualX: Float,
        visualY: Float,
        size: Float,
        crop: PDRectangle,
        rotation: Int,
    ): PDRectangle {
        val half = size / 2f
        val (centerPdfX, centerPdfY) = visualPointToPdfPoint(visualX, visualY, crop, rotation)
        val minX = crop.lowerLeftX
        val maxX = (crop.lowerLeftX + crop.width - size).coerceAtLeast(minX)
        val minY = crop.lowerLeftY
        val maxY = (crop.lowerLeftY + crop.height - size).coerceAtLeast(minY)
        val pdfX = (centerPdfX - half).coerceIn(minX, maxX)
        val pdfY = (centerPdfY - half).coerceIn(minY, maxY)
        return PDRectangle(pdfX, pdfY, size, size)
    }

    fun addNoteAnnotation(file: File, note: PdfNoteAnnotation): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (note.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(note.pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: return@editDocument false
            val rotation = ((page.rotation % 360) + 360) % 360

            val annot = PDAnnotationText()
            val noteSize = 24f
            annot.rectangle = clampedPdfSquareAroundVisualCenter(note.x, note.y, noteSize, crop, rotation)
            annot.contents = note.contents
            annot.name = PDAnnotationText.NAME_COMMENT
            annot.isPrinted = true

            val r = ((note.color shr 16) and 0xFF) / 255f
            val g = ((note.color shr 8) and 0xFF) / 255f
            val b = (note.color and 0xFF) / 255f
            annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
            val noteId = note.id.ifBlank { UUID.randomUUID().toString() }
            annot.cosObject.setString(COS_MATTAR_NOTE_ID, noteId)
            annot.annotationName = "mattar_note_$noteId"
            annot.appearance = buildNoteAppearance(doc, note.color, noteSize)

            page.annotations.add(annot)
            true
        }
    }

    private fun buildNoteAppearance(
        doc: PDDocument,
        colorArgb: Int,
        size: Float = 24f,
    ): PDAppearanceDictionary {
        val r = ((colorArgb shr 16) and 0xFF) / 255f
        val g = ((colorArgb shr 8) and 0xFF) / 255f
        val b = (colorArgb and 0xFF) / 255f
        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, size, size)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.saveGraphicsState()
            val inset = 1f
            val box = size - inset * 2f
            cs.setNonStrokingColor(r, g, b)
            cs.addRect(inset, inset, box, box)
            cs.fill()
            cs.setStrokingColor(0.2f, 0.2f, 0.2f)
            cs.setLineWidth(1f)
            cs.addRect(inset, inset, box, box)
            cs.stroke()
            // Folded corner accent
            cs.setNonStrokingColor(r * 0.78f, g * 0.78f, b * 0.78f)
            val fold = 6f
            cs.moveTo(inset + box - fold, inset)
            cs.lineTo(inset + box, inset + fold)
            cs.lineTo(inset + box - fold, inset + fold)
            cs.closePath()
            cs.fill()
            // Subtle text lines inside note icon
            cs.setStrokingColor(0.22f, 0.22f, 0.24f)
            cs.setLineWidth(1.1f)
            cs.moveTo(inset + 4f, inset + box - 6f)
            cs.lineTo(inset + box - 4f, inset + box - 6f)
            cs.moveTo(inset + 4f, inset + box - 11f)
            cs.lineTo(inset + box - 6f, inset + box - 11f)
            cs.stroke()
            cs.restoreGraphicsState()
        }
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        return appDict
    }

    private fun parseNoteAnnotation(
        annot: PDAnnotation,
        pageIndex: Int,
        annotIdx: Int,
        crop: PDRectangle,
        rotation: Int,
    ): PdfNoteAnnotation? {
        val rect = annot.rectangle ?: return null
        val centerPdfX = (rect.lowerLeftX + rect.upperRightX) * 0.5f
        val centerPdfY = (rect.lowerLeftY + rect.upperRightY) * 0.5f
        val (x, y) = pdfPointToVisualPoint(centerPdfX, centerPdfY, crop, rotation)
        val color = pdColorToArgb(annot.color) ?: 0xFFFFD54F.toInt()
        return PdfNoteAnnotation(
            id = readNoteId(annot, pageIndex, annotIdx),
            pageIndex = pageIndex,
            x = x,
            y = y,
            contents = annot.contents.orEmpty(),
            color = color,
        )
    }

    fun extractNoteAnnotations(
        doc: PDDocument,
        pageIndices: Set<Int> = (0 until doc.numberOfPages).toSet(),
    ): List<PdfNoteAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        val result = mutableListOf<PdfNoteAnnotation>()
        val validPages = pageIndices.filter { it in 0 until doc.numberOfPages }.sorted()
        for (pageIndex in validPages) {
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: continue
            val rotation = ((page.rotation % 360) + 360) % 360
            val annots = runCatching { page.annotations }.getOrDefault(emptyList())
            annots.forEachIndexed { annotIdx, annot ->
                if (annot !is PDAnnotationText && annot.subtype != PDAnnotationText.SUB_TYPE) return@forEachIndexed
                parseNoteAnnotation(annot, pageIndex, annotIdx, crop, rotation)?.let(result::add)
            }
        }
        return result
    }

    fun updateNoteAnnotation(file: File, note: PdfNoteAnnotation): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (note.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(note.pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: return@editDocument false
            val rotation = ((page.rotation % 360) + 360) % 360
            val annots = page.annotations
            var targetIdx = -1
            for (idx in annots.indices) {
                val annot = annots[idx]
                if ((annot is PDAnnotationText || annot.subtype == PDAnnotationText.SUB_TYPE) &&
                    readNoteId(annot, note.pageIndex, idx) == note.id
                ) {
                    targetIdx = idx
                    break
                }
            }
            if (targetIdx < 0) return@editDocument false
            val annot = annots[targetIdx]
            annot.contents = note.contents
            val r = ((note.color shr 16) and 0xFF) / 255f
            val g = ((note.color shr 8) and 0xFF) / 255f
            val b = (note.color and 0xFF) / 255f
            annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
            val size = (annot.rectangle?.width ?: 24f).coerceIn(18f, 32f)
            annot.rectangle = clampedPdfSquareAroundVisualCenter(note.x, note.y, size, crop, rotation)
            annot.appearance = buildNoteAppearance(doc, note.color, size)
            true
        }
    }

    fun deleteNoteAnnotation(file: File, noteId: String, pageIndex: Int): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            val annots = page.annotations
            val targetIdx = annots.indexOfFirstIndexed(pageIndex) { pIdx, idx, annot ->
                (annot is PDAnnotationText || annot.subtype == PDAnnotationText.SUB_TYPE) &&
                    readNoteId(annot, pIdx, idx) == noteId
            }
            if (targetIdx < 0) return@editDocument false
            annots.removeAt(targetIdx)
            true
        }
    }

    private val COS_MATTAR_STAMP_ID = COSName.getPDFName("MattarStampId")
    private val COS_MATTAR_STAMP_TYPE = COSName.getPDFName("MattarStampType")
    private val COS_MATTAR_STAMP_TEXT = COSName.getPDFName("MattarStampText")
    private val COS_MATTAR_STAMP_X = COSName.getPDFName("MattarStampX")
    private val COS_MATTAR_STAMP_Y = COSName.getPDFName("MattarStampY")
    private val COS_MATTAR_STAMP_W = COSName.getPDFName("MattarStampW")
    private val COS_MATTAR_STAMP_H = COSName.getPDFName("MattarStampH")

    private fun readStampId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_STAMP_ID)
            ?: annot.annotationName?.removePrefix("mattar_stamp_")?.takeIf { it.isNotBlank() }
            ?: "stamp_${pageIndex}_$annotIdx"

    private fun readRgbInt(comps: FloatArray?, defaultArgb: Int): Int {
        if (comps == null || comps.size < 3) return defaultArgb
        return (0xFF shl 24) or
            ((comps[0] * 255f).toInt().coerceIn(0, 255) shl 16) or
            ((comps[1] * 255f).toInt().coerceIn(0, 255) shl 8) or
            (comps[2] * 255f).toInt().coerceIn(0, 255)
    }

    private inline fun updatePageAnnotation(
        file: File,
        pageIndex: Int,
        crossinline matches: (pageIndex: Int, index: Int, PDAnnotation) -> Boolean,
        crossinline rebuild: (PDDocument, PDPage) -> PDAnnotation?,
    ): Boolean = PdfBoxMemory.editDocument(file) { doc ->
        if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
        val page = doc.getPage(pageIndex)
        val annotations = page.annotations
        val matchIdx = annotations.indexOfFirstIndexed(pageIndex, matches)
        if (matchIdx < 0) return@editDocument false
        val rebuilt = rebuild(doc, page) ?: return@editDocument false
        annotations[matchIdx] = rebuilt
        true
    }

    private inline fun deletePageAnnotation(
        file: File,
        pageIndex: Int,
        crossinline matches: (pageIndex: Int, index: Int, PDAnnotation) -> Boolean,
    ): Boolean = PdfBoxMemory.editDocument(file) { doc ->
        if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
        val page = doc.getPage(pageIndex)
        val annotations = page.annotations
        val matchIdx = annotations.indexOfFirstIndexed(pageIndex, matches)
        if (matchIdx < 0) return@editDocument false
        annotations.removeAt(matchIdx)
        true
    }

    private inline fun <T> List<T>.indexOfFirstIndexed(
        pageIndex: Int,
        predicate: (pageIndex: Int, index: Int, T) -> Boolean,
    ): Int {
        forEachIndexed { idx, item ->
            if (predicate(pageIndex, idx, item)) return idx
        }
        return -1
    }

    fun addStampAnnotation(file: File, stamp: PdfStampAnnotation): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (stamp.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(stamp.pageIndex)
            val annot = buildStampAnnotation(doc, page, stamp)
            page.annotations.add(annot)
            true
        }
    }

    fun extractStampAnnotations(file: File): List<PdfStampAnnotation> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            extractStampAnnotations(doc)
        }
    }

    fun extractStampAnnotations(doc: PDDocument): List<PdfStampAnnotation> =
        extractStampAnnotations(doc, (0 until doc.numberOfPages).toSet())

    private fun parseStampAnnotation(
        annot: PDAnnotation,
        pageIndex: Int,
        annotIdx: Int,
        cropX: Float,
        cropY: Float,
        pageH: Float,
    ): PdfStampAnnotation? {
        val rect = annot.rectangle ?: return null
        val hasStoredStampGeom = annot.cosObject.containsKey(COS_MATTAR_STAMP_X) &&
            annot.cosObject.containsKey(COS_MATTAR_STAMP_Y) &&
            annot.cosObject.containsKey(COS_MATTAR_STAMP_W) &&
            annot.cosObject.containsKey(COS_MATTAR_STAMP_H)
        val vx = if (hasStoredStampGeom) annot.cosObject.getFloat(COS_MATTAR_STAMP_X) else rect.lowerLeftX - cropX
        val vy = if (hasStoredStampGeom) annot.cosObject.getFloat(COS_MATTAR_STAMP_Y) else pageH - (rect.upperRightY - cropY)
        val w = if (hasStoredStampGeom) annot.cosObject.getFloat(COS_MATTAR_STAMP_W) else rect.width
        val h = if (hasStoredStampGeom) annot.cosObject.getFloat(COS_MATTAR_STAMP_H) else rect.height
        if (vx.isNaN() || vy.isNaN() || w.isNaN() || h.isNaN() || w <= 2f || h <= 2f) return null
        val typeName = annot.cosObject.getString(COS_MATTAR_STAMP_TYPE)
            ?: (annot as? PDAnnotationRubberStamp)?.name
        val stampType = StampType.entries.firstOrNull {
            it.name.equals(typeName, ignoreCase = true) ||
                it.label.equals(typeName, ignoreCase = true)
        } ?: StampType.APPROVED
        val customText = annot.cosObject.getString(COS_MATTAR_STAMP_TEXT)
            ?.takeIf { it.isNotBlank() && it != stampType.label }
        val customColorArgb = if (annot.cosObject.containsKey(COS_MATTAR_COLOR_ARGB)) {
            annot.cosObject.getInt(COS_MATTAR_COLOR_ARGB)
        } else {
            null
        }
        val rawOpacity = when {
            annot.cosObject.containsKey(COS_MATTAR_OPACITY) -> annot.cosObject.getFloat(COS_MATTAR_OPACITY)
            annot.cosObject.containsKey(COSName.CA) -> annot.cosObject.getFloat(COSName.CA)
            else -> 1f
        }
        val opacity = rawOpacity.takeIf { !it.isNaN() && it > 0f }?.coerceIn(0.05f, 1f) ?: 1f
        val rotationDegrees = if (annot.cosObject.containsKey(COS_MATTAR_ROTATION_DEG)) {
            normalizeAnnotationRotation(annot.cosObject.getFloat(COS_MATTAR_ROTATION_DEG))
        } else {
            0f
        }
        return PdfStampAnnotation(
            id = readStampId(annot, pageIndex, annotIdx),
            pageIndex = pageIndex,
            x = vx,
            y = vy,
            width = w,
            height = h,
            stampType = stampType,
            customText = customText,
            colorArgb = customColorArgb,
            opacity = opacity,
            rotationDegrees = rotationDegrees,
        )
    }

    fun extractStampAnnotations(doc: PDDocument, pageIndices: Set<Int>): List<PdfStampAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfStampAnnotation>()
            val totalPages = doc.numberOfPages
            for (pageIndex in pageIndices.sorted()) {
                if (pageIndex !in 0 until totalPages) continue
                val page = doc.getPage(pageIndex)
                val crop = page.cropBox ?: page.mediaBox ?: continue
                val pageH = crop.height
                val cropX = crop.lowerLeftX
                val cropY = crop.lowerLeftY
                page.annotations.forEachIndexed { annotIdx, annot ->
                    val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    if (subtype != PDAnnotationRubberStamp.SUB_TYPE) return@forEachIndexed
                    parseStampAnnotation(annot, pageIndex, annotIdx, cropX, cropY, pageH)
                        ?.let(result::add)
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun updateStampAnnotation(file: File, updated: PdfStampAnnotation): Boolean =
        updatePageAnnotation(
            file = file,
            pageIndex = updated.pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == PDAnnotationRubberStamp.SUB_TYPE &&
                    readStampId(annot, pi, idx) == updated.id
            },
            rebuild = { doc, page -> buildStampAnnotation(doc, page, updated) },
        )

    fun deleteStampAnnotation(file: File, pageIndex: Int, annotationId: String): Boolean =
        deletePageAnnotation(
            file = file,
            pageIndex = pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == PDAnnotationRubberStamp.SUB_TYPE &&
                    readStampId(annot, pi, idx) == annotationId
            },
        )

    private fun buildStampAnnotation(
        doc: PDDocument,
        page: PDPage,
        stamp: PdfStampAnnotation,
    ): PDAnnotationRubberStamp {
        val crop = page.cropBox ?: page.mediaBox
        val pageH = crop.height
        val cropX = crop.lowerLeftX
        val cropY = crop.lowerLeftY
        val w = stamp.width.coerceAtLeast(24f)
        val h = stamp.height.coerceAtLeast(16f)

        val pdfX = cropX + stamp.x
        val pdfY = cropY + pageH - stamp.y - h
        val text = (stamp.customText ?: stamp.stampType.label).ifBlank { stamp.stampType.label }
        val colorArgb = stamp.colorArgb ?: stamp.stampType.colorArgb
        val effectiveOpacity = stamp.opacity.coerceIn(0.05f, 1f)
        val r = ((colorArgb shr 16) and 0xFF) / 255f
        val g = ((colorArgb shr 8) and 0xFF) / 255f
        val b = (colorArgb and 0xFF) / 255f

        val rotDeg = normalizeAnnotationRotation(stamp.rotationDegrees)
        val (rotW, rotH) = rotatedAnnotationBoundsSize(w, h, rotDeg)
        val centerPdfX = pdfX + w / 2f
        val centerPdfY = pdfY + h / 2f

        val annot = PDAnnotationRubberStamp()
        annot.rectangle = PDRectangle(centerPdfX - rotW / 2f, centerPdfY - rotH / 2f, rotW, rotH)
        annot.name = stamp.stampType.name
        annot.annotationName = "mattar_stamp_${stamp.id}"
        annot.contents = text
        annot.isPrinted = true
        annot.constantOpacity = effectiveOpacity
        annot.cosObject.setItem(COSName.CA, COSFloat(effectiveOpacity))
        annot.cosObject.setString(COS_MATTAR_STAMP_ID, stamp.id)
        annot.cosObject.setString(COS_MATTAR_STAMP_TYPE, stamp.stampType.name)
        annot.cosObject.setString(COS_MATTAR_STAMP_TEXT, text)
        annot.cosObject.setItem(COS_MATTAR_STAMP_X, COSFloat(stamp.x))
        annot.cosObject.setItem(COS_MATTAR_STAMP_Y, COSFloat(stamp.y))
        annot.cosObject.setItem(COS_MATTAR_STAMP_W, COSFloat(w))
        annot.cosObject.setItem(COS_MATTAR_STAMP_H, COSFloat(h))
        annot.cosObject.setItem(COS_MATTAR_OPACITY, COSFloat(effectiveOpacity))
        stamp.colorArgb?.let { annot.cosObject.setInt(COS_MATTAR_COLOR_ARGB, it) }
        if (abs(rotDeg) > 0.01f) {
            annot.cosObject.setItem(COS_MATTAR_ROTATION_DEG, COSFloat(rotDeg))
        }

        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, rotW, rotH)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.saveGraphicsState()
            applyAppearanceCenterRotation(cs, w, h, rotW, rotH, rotDeg)
            if (effectiveOpacity < 0.999f) {
                val gState = PDExtendedGraphicsState().apply {
                    strokingAlphaConstant = effectiveOpacity
                    nonStrokingAlphaConstant = effectiveOpacity
                }
                cs.setGraphicsStateParameters(gState)
            }
            cs.setStrokingColor(r, g, b)
            cs.setLineWidth(2.2f)
            cs.addRect(1.5f, 1.5f, (w - 3f).coerceAtLeast(4f), (h - 3f).coerceAtLeast(4f))
            cs.stroke()

            cs.setLineWidth(1f)
            cs.setLineDashPattern(floatArrayOf(4f, 3f), 0f)
            cs.addRect(4.5f, 4.5f, (w - 9f).coerceAtLeast(2f), (h - 9f).coerceAtLeast(2f))
            cs.stroke()

            runCatching {
                val font = PDType1Font.HELVETICA_BOLD
                val rawFontSize = (h * 0.44f).coerceIn(8f, 32f)
                val rawW = font.getStringWidth(text) / 1000f * rawFontSize
                val maxTextW = (w - 14f).coerceAtLeast(10f)
                val fontSize = if (rawW > maxTextW && rawW > 0f) (rawFontSize * (maxTextW / rawW)).coerceAtLeast(7f) else rawFontSize
                val textW = font.getStringWidth(text) / 1000f * fontSize
                val tx = (w - textW) / 2f
                val ty = (h - fontSize * 0.72f) / 2f

                cs.setNonStrokingColor(r, g, b)
                cs.beginText()
                try {
                    cs.setFont(font, fontSize)
                    cs.newLineAtOffset(tx, ty)
                    cs.showText(text)
                } finally {
                    cs.endText()
                }
            }
            cs.restoreGraphicsState()
        }
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        annot.appearance = appDict
        return annot
    }

    // ---------------------------------------------------------------------------------------------
    // FreeText Annotations (/Subtype /FreeText)
    // ---------------------------------------------------------------------------------------------

    private val COS_MATTAR_FREETEXT_ID = COSName.getPDFName("MattarFreeTextId")
    private val COS_MATTAR_FREETEXT_X = COSName.getPDFName("MattarFreeTextX")
    private val COS_MATTAR_FREETEXT_Y = COSName.getPDFName("MattarFreeTextY")
    private val COS_MATTAR_FREETEXT_W = COSName.getPDFName("MattarFreeTextW")
    private val COS_MATTAR_FREETEXT_H = COSName.getPDFName("MattarFreeTextH")
    private val COS_MATTAR_FREETEXT_FONT_FAMILY = COSName.getPDFName("MattarFreeTextFontFamily")
    private val COS_MATTAR_FREETEXT_FONT_SIZE = COSName.getPDFName("MattarFreeTextFontSize")
    private val COS_MATTAR_FREETEXT_TEXT_COLOR = COSName.getPDFName("MattarFreeTextTextColor")
    private val COS_MATTAR_FREETEXT_FILL_COLOR = COSName.getPDFName("MattarFreeTextFillColor")
    private val COS_MATTAR_FREETEXT_BORDER_COLOR = COSName.getPDFName("MattarFreeTextBorderColor")
    private val COS_MATTAR_FREETEXT_BORDER_WIDTH = COSName.getPDFName("MattarFreeTextBorderWidth")

    internal data class ParsedFreeTextDa(
        val fontFamily: String? = null,
        val fontSize: Float? = null,
        val textColorArgb: Int? = null,
    )

    private fun readFreeTextId(annot: PDAnnotation, pageIndex: Int, annotIdx: Int): String =
        annot.cosObject.getString(COS_MATTAR_FREETEXT_ID)
            ?: annot.annotationName?.removePrefix("mattar_freetext_")?.takeIf { it.isNotBlank() }
            ?: "freetext_${pageIndex}_$annotIdx"

    internal fun resolveFreeTextType1Font(fontFamily: String): Pair<PDType1Font, String> {
        val norm = fontFamily.lowercase(Locale.US)
        return when {
            norm.contains("times") || norm.contains("serif") || norm == "tiro" ->
                PDType1Font.TIMES_ROMAN to "TiRo"
            norm.contains("cour") || norm.contains("mono") ->
                PDType1Font.COURIER to "Cour"
            else -> PDType1Font.HELVETICA to "Helv"
        }
    }

    internal fun sanitizeWinAnsiText(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when (ch) {
                '\r' -> {
                    if (i + 1 < raw.length && raw[i + 1] == '\n') i++
                    sb.append('\n')
                }
                '\n' -> sb.append('\n')
                '\t' -> sb.append("    ")
                '\u2018', '\u2019' -> sb.append('\'')
                '\u201C', '\u201D' -> sb.append('"')
                '\u2013', '\u2014' -> sb.append('-')
                '\u2026' -> sb.append("...")
                '\u2022' -> sb.append('*')
                '\u00A0' -> sb.append(' ')
                else -> {
                    val code = ch.code
                    if (code in 0x20..0x7E || (code in 0xA0..0xFF && WinAnsiEncoding.INSTANCE.contains(code))) {
                        sb.append(ch)
                    } else if (!ch.isISOControl()) {
                        sb.append('?')
                    }
                }
            }
            i++
        }
        return sb.toString()
    }

    internal fun parseFreeTextDefaultAppearance(da: String?): ParsedFreeTextDa {
        if (da.isNullOrBlank()) return ParsedFreeTextDa()
        var fontFamily: String? = null
        var fontSize: Float? = null
        var textColor: Int? = null

        val tfMatch = Regex("""/([A-Za-z0-9_+.\-]+)\s+([0-9]+(?:\.[0-9]+)?)\s+Tf""").find(da)
        if (tfMatch != null) {
            val rawFont = tfMatch.groupValues[1].lowercase(Locale.US)
            fontFamily = when {
                rawFont.contains("tiro") || rawFont.contains("times") || rawFont.contains("serif") -> "Times"
                rawFont.contains("cour") || rawFont.contains("mono") -> "Courier"
                else -> "Helvetica"
            }
            val parsedSize = tfMatch.groupValues[2].toFloatOrNull()
            if (parsedSize != null && parsedSize > 0.5f) {
                fontSize = parsedSize.coerceIn(6f, 96f)
            }
        }

        val rgMatch = Regex("""([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+rg\b""").find(da)
        if (rgMatch != null) {
            val r = rgMatch.groupValues[1].toFloatOrNull()
            val g = rgMatch.groupValues[2].toFloatOrNull()
            val b = rgMatch.groupValues[3].toFloatOrNull()
            if (r != null && g != null && b != null) {
                textColor = (0xFF shl 24) or
                    ((r * 255f).roundToInt().coerceIn(0, 255) shl 16) or
                    ((g * 255f).roundToInt().coerceIn(0, 255) shl 8) or
                    (b * 255f).roundToInt().coerceIn(0, 255)
            }
        } else {
            val gMatch = Regex("""([0-9]*\.?[0-9]+)\s+g\b""").find(da)
            val gray = gMatch?.groupValues?.get(1)?.toFloatOrNull()
            if (gray != null) {
                val c = (gray * 255f).roundToInt().coerceIn(0, 255)
                textColor = (0xFF shl 24) or (c shl 16) or (c shl 8) or c
            } else {
                val kMatch = Regex("""([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+([0-9]*\.?[0-9]+)\s+k\b""").find(da)
                if (kMatch != null) {
                    val c = kMatch.groupValues[1].toFloatOrNull()
                    val m = kMatch.groupValues[2].toFloatOrNull()
                    val y = kMatch.groupValues[3].toFloatOrNull()
                    val k = kMatch.groupValues[4].toFloatOrNull()
                    if (c != null && m != null && y != null && k != null) {
                        val r = ((1f - c) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        val g = ((1f - m) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        val b = ((1f - y) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        textColor = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }
        return ParsedFreeTextDa(fontFamily = fontFamily, fontSize = fontSize, textColorArgb = textColor)
    }

    private fun visualRectToPdfRect(
        vx: Float,
        vy: Float,
        vw: Float,
        vh: Float,
        crop: PDRectangle,
        rotation: Int,
    ): PDRectangle {
        val c0 = visualPointToPdfPoint(vx, vy, crop, rotation)
        val c1 = visualPointToPdfPoint(vx + vw, vy, crop, rotation)
        val c2 = visualPointToPdfPoint(vx + vw, vy + vh, crop, rotation)
        val c3 = visualPointToPdfPoint(vx, vy + vh, crop, rotation)
        val minX = minOf(c0.first, c1.first, c2.first, c3.first)
        val maxX = maxOf(c0.first, c1.first, c2.first, c3.first)
        val minY = minOf(c0.second, c1.second, c2.second, c3.second)
        val maxY = maxOf(c0.second, c1.second, c2.second, c3.second)
        return PDRectangle(minX, minY, (maxX - minX).coerceAtLeast(1f), (maxY - minY).coerceAtLeast(1f))
    }

    private fun wrapFreeTextLines(
        text: String,
        font: PDType1Font,
        fontSize: Float,
        maxWidthPt: Float,
    ): List<String> {
        val safeMaxW = maxWidthPt.coerceAtLeast(fontSize)
        val out = mutableListOf<String>()
        val paragraphs = text.split('\n')
        for (para in paragraphs) {
            if (para.isEmpty()) {
                out.add("")
                continue
            }
            val words = para.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                out.add("")
                continue
            }
            var current = ""
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                val candW = runCatching { font.getStringWidth(candidate) / 1000f * fontSize }.getOrDefault(candidate.length * fontSize * 0.55f)
                if (candW <= safeMaxW) {
                    current = candidate
                } else {
                    if (current.isNotEmpty()) {
                        out.add(current)
                        current = ""
                    }
                    val wordW = runCatching { font.getStringWidth(word) / 1000f * fontSize }.getOrDefault(word.length * fontSize * 0.55f)
                    if (wordW <= safeMaxW) {
                        current = word
                    } else {
                        var chunk = ""
                        for (ch in word) {
                            val nextChunk = chunk + ch
                            val nextW = runCatching { font.getStringWidth(nextChunk) / 1000f * fontSize }.getOrDefault(nextChunk.length * fontSize * 0.55f)
                            if (nextW <= safeMaxW || chunk.isEmpty()) {
                                chunk = nextChunk
                            } else {
                                out.add(chunk)
                                chunk = ch.toString()
                            }
                        }
                        current = chunk
                    }
                }
            }
            if (current.isNotEmpty()) {
                out.add(current)
            }
        }
        return out
    }

    private fun buildFreeTextAppearanceStream(
        doc: PDDocument,
        freeText: PdfFreeTextAnnotation,
        visualW: Float,
        visualH: Float,
        bboxW: Float,
        bboxH: Float,
        rotDeg: Float,
        pageRotation: Int,
    ): PDAppearanceStream {
        val effectiveOpacity = freeText.opacity.coerceIn(0.05f, 1f)
        val (font, _) = resolveFreeTextType1Font(freeText.fontFamily)
        val fontSize = freeText.fontSize.coerceIn(6f, 96f)
        val borderW = freeText.borderWidth.coerceIn(0.5f, 12f)
        val safeText = sanitizeWinAnsiText(freeText.contents)

        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, bboxW, bboxH)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.saveGraphicsState()
            val totalVisualRotRad = Math.toRadians((pageRotation - rotDeg).toDouble())
            if (abs(pageRotation) > 0 || abs(rotDeg) > 0.01f) {
                cs.transform(Matrix.getTranslateInstance(bboxW / 2f, bboxH / 2f))
                cs.transform(Matrix.getRotateInstance(totalVisualRotRad, 0f, 0f))
                cs.transform(Matrix.getTranslateInstance(-visualW / 2f, -visualH / 2f))
            }
            if (effectiveOpacity < 0.999f) {
                val gState = PDExtendedGraphicsState().apply {
                    strokingAlphaConstant = effectiveOpacity
                    nonStrokingAlphaConstant = effectiveOpacity
                }
                cs.setGraphicsStateParameters(gState)
            }

            val inset = if (freeText.borderColor != null) borderW / 2f else 0f
            val boxW = (visualW - inset * 2f).coerceAtLeast(2f)
            val boxH = (visualH - inset * 2f).coerceAtLeast(2f)

            freeText.fillColor?.let { fc ->
                val fr = ((fc shr 16) and 0xFF) / 255f
                val fg = ((fc shr 8) and 0xFF) / 255f
                val fb = (fc and 0xFF) / 255f
                cs.setNonStrokingColor(fr, fg, fb)
                cs.addRect(inset, inset, boxW, boxH)
                cs.fill()
            }

            freeText.borderColor?.let { bc ->
                val br = ((bc shr 16) and 0xFF) / 255f
                val bg = ((bc shr 8) and 0xFF) / 255f
                val bb = (bc and 0xFF) / 255f
                cs.setStrokingColor(br, bg, bb)
                cs.setLineWidth(borderW)
                cs.addRect(inset, inset, boxW, boxH)
                cs.stroke()
            }

            if (safeText.isNotEmpty()) {
                val pad = (4f + if (freeText.borderColor != null) borderW else 0f).coerceAtMost(visualW * 0.25f)
                val innerW = (visualW - pad * 2f).coerceAtLeast(fontSize)
                val lines = wrapFreeTextLines(safeText, font, fontSize, innerW)
                val lineHeight = fontSize * 1.25f
                val tr = ((freeText.textColor shr 16) and 0xFF) / 255f
                val tg = ((freeText.textColor shr 8) and 0xFF) / 255f
                val tb = (freeText.textColor and 0xFF) / 255f
                cs.setNonStrokingColor(tr, tg, tb)
                var curY = visualH - pad - fontSize * 0.85f
                for (line in lines) {
                    if (curY < pad * 0.25f) break
                    if (line.isNotEmpty()) {
                        val lineW = runCatching { font.getStringWidth(line) / 1000f * fontSize }
                            .getOrDefault(line.length * fontSize * 0.55f)
                        val startX = when (freeText.alignment) {
                            TextAlignment.Center -> pad + ((innerW - lineW) / 2f).coerceAtLeast(0f)
                            TextAlignment.Right -> pad + (innerW - lineW).coerceAtLeast(0f)
                            else -> pad
                        }
                        runCatching {
                            cs.beginText()
                            try {
                                cs.setFont(font, fontSize)
                                cs.newLineAtOffset(startX, curY)
                                cs.showText(line)
                            } finally {
                                cs.endText()
                            }
                        }
                    }
                    curY -= lineHeight
                }
            }
            cs.restoreGraphicsState()
        }
        return appStream
    }

    private fun buildFreeTextAnnotation(
        doc: PDDocument,
        page: PDPage,
        freeText: PdfFreeTextAnnotation,
    ): PDAnnotationMarkup {
        val crop = page.cropBox ?: page.mediaBox
        val rotation = ((page.rotation % 360) + 360) % 360
        val w = freeText.width.coerceAtLeast(32f)
        val h = freeText.height.coerceAtLeast(20f)
        val rotDeg = normalizeAnnotationRotation(freeText.rotationDegrees)
        val effectiveOpacity = freeText.opacity.coerceIn(0.05f, 1f)
        val fontSize = freeText.fontSize.coerceIn(6f, 96f)
        val borderW = freeText.borderWidth.coerceIn(0.5f, 12f)
        val (_, pdfFontName) = resolveFreeTextType1Font(freeText.fontFamily)

        val (rotVisualW, rotVisualH) = rotatedAnnotationBoundsSize(w, h, rotDeg)
        val centerVisualX = freeText.x + w / 2f
        val centerVisualY = freeText.y + h / 2f
        val annotRect = visualRectToPdfRect(
            vx = centerVisualX - rotVisualW / 2f,
            vy = centerVisualY - rotVisualH / 2f,
            vw = rotVisualW,
            vh = rotVisualH,
            crop = crop,
            rotation = rotation,
        )

        val tr = ((freeText.textColor shr 16) and 0xFF) / 255f
        val tg = ((freeText.textColor shr 8) and 0xFF) / 255f
        val tb = (freeText.textColor and 0xFF) / 255f
        val daString = String.format(Locale.US, "/%s %.2f Tf %.4f %.4f %.4f rg", pdfFontName, fontSize, tr, tg, tb)
        val quadding = when (freeText.alignment) {
            TextAlignment.Center -> 1
            TextAlignment.Right -> 2
            else -> 0
        }

        val annot = PDAnnotationMarkup()
        annot.cosObject.setName(COSName.SUBTYPE, "FreeText")
        annot.rectangle = annotRect
        annot.contents = freeText.contents
        annot.annotationName = "mattar_freetext_${freeText.id}"
        annot.isPrinted = true
        annot.constantOpacity = effectiveOpacity
        annot.cosObject.setItem(COSName.CA, COSFloat(effectiveOpacity))
        annot.cosObject.setString(COSName.DA, daString)
        annot.cosObject.setInt(COSName.Q, quadding)
        freeText.fillColor?.let { fc ->
            val fr = ((fc shr 16) and 0xFF) / 255f
            val fg = ((fc shr 8) and 0xFF) / 255f
            val fb = (fc and 0xFF) / 255f
            annot.color = PDColor(floatArrayOf(fr, fg, fb), PDDeviceRGB.INSTANCE)
        }
        annot.borderStyle = PDBorderStyleDictionary().apply {
            width = if (freeText.borderColor != null) borderW else 0f
        }

        annot.cosObject.setString(COS_MATTAR_FREETEXT_ID, freeText.id)
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_X, COSFloat(freeText.x))
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_Y, COSFloat(freeText.y))
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_W, COSFloat(w))
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_H, COSFloat(h))
        annot.cosObject.setString(COS_MATTAR_FREETEXT_FONT_FAMILY, freeText.fontFamily)
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_FONT_SIZE, COSFloat(fontSize))
        annot.cosObject.setInt(COS_MATTAR_FREETEXT_TEXT_COLOR, freeText.textColor)
        freeText.fillColor?.let { annot.cosObject.setInt(COS_MATTAR_FREETEXT_FILL_COLOR, it) }
        freeText.borderColor?.let { annot.cosObject.setInt(COS_MATTAR_FREETEXT_BORDER_COLOR, it) }
        annot.cosObject.setItem(COS_MATTAR_FREETEXT_BORDER_WIDTH, COSFloat(borderW))
        annot.cosObject.setItem(COS_MATTAR_OPACITY, COSFloat(effectiveOpacity))
        if (abs(rotDeg) > 0.01f) {
            annot.cosObject.setItem(COS_MATTAR_ROTATION_DEG, COSFloat(rotDeg))
        }

        val appStream = buildFreeTextAppearanceStream(
            doc = doc,
            freeText = freeText.copy(width = w, height = h, fontSize = fontSize, borderWidth = borderW, opacity = effectiveOpacity),
            visualW = w,
            visualH = h,
            bboxW = annotRect.width,
            bboxH = annotRect.height,
            rotDeg = rotDeg,
            pageRotation = rotation,
        )
        val appDict = PDAppearanceDictionary()
        appDict.setNormalAppearance(appStream)
        annot.appearance = appDict
        return annot
    }

    private fun parseFreeTextAnnotation(
        annot: PDAnnotation,
        pageIndex: Int,
        annotIdx: Int,
        crop: PDRectangle,
        rotation: Int,
    ): PdfFreeTextAnnotation? {
        val hasStoredGeom = annot.cosObject.containsKey(COS_MATTAR_FREETEXT_X) &&
            annot.cosObject.containsKey(COS_MATTAR_FREETEXT_Y) &&
            annot.cosObject.containsKey(COS_MATTAR_FREETEXT_W) &&
            annot.cosObject.containsKey(COS_MATTAR_FREETEXT_H)
        val vx: Float
        val vy: Float
        val vw: Float
        val vh: Float
        if (hasStoredGeom) {
            vx = annot.cosObject.getFloat(COS_MATTAR_FREETEXT_X)
            vy = annot.cosObject.getFloat(COS_MATTAR_FREETEXT_Y)
            vw = annot.cosObject.getFloat(COS_MATTAR_FREETEXT_W)
            vh = annot.cosObject.getFloat(COS_MATTAR_FREETEXT_H)
        } else {
            val rect = annot.rectangle ?: return null
            val visual = pdfRectToVisualRect(rect, crop, rotation) ?: return null
            vx = visual.left
            vy = visual.top
            vw = visual.width()
            vh = visual.height()
        }
        if (vx.isNaN() || vy.isNaN() || vw.isNaN() || vh.isNaN() || vw <= 1f || vh <= 1f) return null

        val parsedDa = parseFreeTextDefaultAppearance(annot.cosObject.getString(COSName.DA))
        val fontFamily = annot.cosObject.getString(COS_MATTAR_FREETEXT_FONT_FAMILY)
            ?.takeIf { it.isNotBlank() }
            ?: parsedDa.fontFamily
            ?: "Helvetica"
        val rawFontSize = if (annot.cosObject.containsKey(COS_MATTAR_FREETEXT_FONT_SIZE)) {
            annot.cosObject.getFloat(COS_MATTAR_FREETEXT_FONT_SIZE)
        } else {
            parsedDa.fontSize ?: 14f
        }
        val fontSize = rawFontSize.takeIf { !it.isNaN() && it > 0.5f }?.coerceIn(6f, 96f) ?: 14f
        val textColor = if (annot.cosObject.containsKey(COS_MATTAR_FREETEXT_TEXT_COLOR)) {
            annot.cosObject.getInt(COS_MATTAR_FREETEXT_TEXT_COLOR)
        } else {
            parsedDa.textColorArgb ?: 0xFF1A1A1E.toInt()
        }
        val quadding = annot.cosObject.getInt(COSName.Q, 0)
        val alignment = when (quadding) {
            1 -> TextAlignment.Center
            2 -> TextAlignment.Right
            else -> TextAlignment.Left
        }
        val fillColor = if (annot.cosObject.containsKey(COS_MATTAR_FREETEXT_FILL_COLOR)) {
            annot.cosObject.getInt(COS_MATTAR_FREETEXT_FILL_COLOR)
        } else {
            pdColorToArgb(annot.color)
        }
        val rawBorderW = if (annot.cosObject.containsKey(COS_MATTAR_FREETEXT_BORDER_WIDTH)) {
            annot.cosObject.getFloat(COS_MATTAR_FREETEXT_BORDER_WIDTH)
        } else {
            (annot as? PDAnnotationMarkup)?.borderStyle?.width ?: 0f
        }
        val borderWidth = rawBorderW.takeIf { !it.isNaN() && it >= 0f }?.coerceIn(0f, 12f) ?: 0f
        val borderColor = if (annot.cosObject.containsKey(COS_MATTAR_FREETEXT_BORDER_COLOR)) {
            annot.cosObject.getInt(COS_MATTAR_FREETEXT_BORDER_COLOR)
        } else if (borderWidth > 0.01f && !annot.cosObject.containsKey(COS_MATTAR_FREETEXT_ID)) {
            textColor
        } else {
            null
        }
        val rawOpacity = when {
            annot.cosObject.containsKey(COS_MATTAR_OPACITY) -> annot.cosObject.getFloat(COS_MATTAR_OPACITY)
            annot.cosObject.containsKey(COSName.CA) -> annot.cosObject.getFloat(COSName.CA)
            else -> 1f
        }
        val opacity = rawOpacity.takeIf { !it.isNaN() && it > 0f }?.coerceIn(0.05f, 1f) ?: 1f
        val rotationDegrees = if (annot.cosObject.containsKey(COS_MATTAR_ROTATION_DEG)) {
            normalizeAnnotationRotation(annot.cosObject.getFloat(COS_MATTAR_ROTATION_DEG))
        } else {
            0f
        }

        return PdfFreeTextAnnotation(
            id = readFreeTextId(annot, pageIndex, annotIdx),
            pageIndex = pageIndex,
            x = vx,
            y = vy,
            width = vw,
            height = vh,
            contents = annot.contents.orEmpty(),
            textColor = textColor,
            fontSize = fontSize,
            fontFamily = fontFamily,
            alignment = alignment,
            fillColor = fillColor,
            borderColor = borderColor,
            borderWidth = if (borderWidth > 0f) borderWidth else 1f,
            opacity = opacity,
            rotationDegrees = rotationDegrees,
        )
    }

    fun addFreeTextAnnotation(file: File, freeText: PdfFreeTextAnnotation): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (freeText.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(freeText.pageIndex)
            val annot = buildFreeTextAnnotation(doc, page, freeText)
            page.annotations.add(annot)
            true
        }
    }

    fun extractFreeTextAnnotations(file: File): List<PdfFreeTextAnnotation> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            extractFreeTextAnnotations(doc)
        }
    }

    fun extractFreeTextAnnotations(doc: PDDocument): List<PdfFreeTextAnnotation> =
        extractFreeTextAnnotations(doc, (0 until doc.numberOfPages).toSet())

    fun extractFreeTextAnnotations(doc: PDDocument, pageIndices: Set<Int>): List<PdfFreeTextAnnotation> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfFreeTextAnnotation>()
            val totalPages = doc.numberOfPages
            for (pageIndex in pageIndices.sorted()) {
                if (pageIndex !in 0 until totalPages) continue
                val page = doc.getPage(pageIndex)
                val crop = page.cropBox ?: page.mediaBox ?: continue
                val rotation = ((page.rotation % 360) + 360) % 360
                page.annotations.forEachIndexed { annotIdx, annot ->
                    val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    if (subtype != "FreeText") return@forEachIndexed
                    parseFreeTextAnnotation(annot, pageIndex, annotIdx, crop, rotation)?.let(result::add)
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun updateFreeTextAnnotation(file: File, updated: PdfFreeTextAnnotation): Boolean =
        updatePageAnnotation(
            file = file,
            pageIndex = updated.pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == "FreeText" &&
                    readFreeTextId(annot, pi, idx) == updated.id
            },
            rebuild = { doc, page -> buildFreeTextAnnotation(doc, page, updated) },
        )

    fun deleteFreeTextAnnotation(file: File, pageIndex: Int, annotationId: String): Boolean =
        deletePageAnnotation(
            file = file,
            pageIndex = pageIndex,
            matches = { pi, idx, annot ->
                annot.cosObject.getNameAsString(COSName.SUBTYPE) == "FreeText" &&
                    readFreeTextId(annot, pi, idx) == annotationId
            },
        )

    fun deleteAnnotationsBatch(file: File, items: Collection<AnnotationDeleteRef>): Int {
        if (items.isEmpty()) return 0
        val byPage = items.groupBy { it.pageIndex }
        var removedCount = 0
        val saved = PdfBoxMemory.editDocument(file) { doc ->
            for ((pageIndex, refs) in byPage) {
                if (pageIndex !in 0 until doc.numberOfPages) continue
                val noteIds = mutableSetOf<String>()
                val markupIds = mutableSetOf<String>()
                val inkIds = mutableSetOf<String>()
                val shapeIds = mutableSetOf<String>()
                val stampIds = mutableSetOf<String>()
                val freeTextIds = mutableSetOf<String>()
                for (ref in refs) {
                    when (ref.type) {
                        AnnotationDeleteType.NOTE -> noteIds.add(ref.id)
                        AnnotationDeleteType.MARKUP -> markupIds.add(ref.id)
                        AnnotationDeleteType.INK -> inkIds.add(ref.id)
                        AnnotationDeleteType.SHAPE -> shapeIds.add(ref.id)
                        AnnotationDeleteType.STAMP -> stampIds.add(ref.id)
                        AnnotationDeleteType.FREE_TEXT -> freeTextIds.add(ref.id)
                    }
                }
                val page = doc.getPage(pageIndex)
                val annots = page.annotations
                val matchedIndices = mutableListOf<Int>()
                annots.forEachIndexed { idx, annot ->
                    val subtype = annot.subtype
                    val cosSubtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    val matched = (
                        noteIds.isNotEmpty() &&
                            (annot is PDAnnotationText || subtype == PDAnnotationText.SUB_TYPE) &&
                            readNoteId(annot, pageIndex, idx) in noteIds
                    ) || (
                        markupIds.isNotEmpty() &&
                            (
                                subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT ||
                                    subtype == PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE ||
                                    subtype == PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                            ) &&
                            readMarkupId(annot, pageIndex, idx) in markupIds
                    ) || (
                        inkIds.isNotEmpty() &&
                            cosSubtype == PDAnnotationMarkup.SUB_TYPE_INK &&
                            readInkId(annot, pageIndex, idx) in inkIds
                    ) || (
                        shapeIds.isNotEmpty() &&
                            isShapeSubtype(cosSubtype) &&
                            readShapeId(annot, pageIndex, idx) in shapeIds
                    ) || (
                        stampIds.isNotEmpty() &&
                            cosSubtype == PDAnnotationRubberStamp.SUB_TYPE &&
                            readStampId(annot, pageIndex, idx) in stampIds
                    ) || (
                        freeTextIds.isNotEmpty() &&
                            cosSubtype == "FreeText" &&
                            readFreeTextId(annot, pageIndex, idx) in freeTextIds
                    )
                    if (matched) {
                        matchedIndices.add(idx)
                    }
                }
                if (matchedIndices.isNotEmpty()) {
                    for (i in matchedIndices.asReversed()) {
                        annots.removeAt(i)
                    }
                    removedCount += matchedIndices.size
                }
            }
            removedCount > 0
        }
        return if (saved) removedCount else 0
    }

    // ---------------------------------------------------------------------------------------------
    // Signatures & Form Filling
    // ---------------------------------------------------------------------------------------------

    fun addSignaturePlacement(
        file: File,
        pageIndex: Int,
        bitmap: Bitmap,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox
            val image = LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                cs.drawImage(
                    image,
                    x + crop.lowerLeftX,
                    crop.lowerLeftY + crop.height - y - height,
                    width,
                    height,
                )
            }
            true
        }
    }

    private val COS_MATTAR_FORM_MARK_TAG = COSName.getPDFName("MattarFM")
    private val COS_MATTAR_FORM_MARK_ID = COSName.getPDFName("MattarFormMarkId")
    private val COS_MATTAR_FORM_MARK_TYPE = COSName.getPDFName("MattarFormMarkType")
    private val COS_MATTAR_FORM_MARK_TEXT = COSName.getPDFName("MattarFormMarkText")
    private val COS_MATTAR_FORM_MARK_X = COSName.getPDFName("MattarFormMarkX")
    private val COS_MATTAR_FORM_MARK_Y = COSName.getPDFName("MattarFormMarkY")
    private val COS_MATTAR_FORM_MARK_W = COSName.getPDFName("MattarFormMarkW")
    private val COS_MATTAR_FORM_MARK_H = COSName.getPDFName("MattarFormMarkH")
    private val COS_MATTAR_FORM_MARK_FONT_SIZE = COSName.getPDFName("MattarFormMarkFontSize")

    private fun buildFormMarkXObject(
        doc: PDDocument,
        mark: PdfTrackedFormMark,
    ): PDFormXObject {
        val form = PDAppearanceStream(doc)
        form.resources = PDResources()
        val w = mark.width.coerceAtLeast(10f)
        val h = mark.height.coerceAtLeast(10f)
        val fontSize = mark.fontSize.coerceIn(8f, 72f)
        form.bBox = PDRectangle(0f, 0f, w, h)
        form.cosObject.setString(COS_MATTAR_FORM_MARK_ID, mark.id)
        form.cosObject.setString(COS_MATTAR_FORM_MARK_TYPE, mark.markType)
        form.cosObject.setString(COS_MATTAR_FORM_MARK_TEXT, mark.text)
        form.cosObject.setItem(COS_MATTAR_FORM_MARK_X, COSFloat(mark.x))
        form.cosObject.setItem(COS_MATTAR_FORM_MARK_Y, COSFloat(mark.y))
        form.cosObject.setItem(COS_MATTAR_FORM_MARK_W, COSFloat(w))
        form.cosObject.setItem(COS_MATTAR_FORM_MARK_H, COSFloat(h))
        form.cosObject.setItem(COS_MATTAR_FORM_MARK_FONT_SIZE, COSFloat(fontSize))
        form.cosObject.setInt(COS_MATTAR_COLOR_ARGB, mark.color)

        val r = ((mark.color shr 16) and 0xFF) / 255f
        val g = ((mark.color shr 8) and 0xFF) / 255f
        val b = (mark.color and 0xFF) / 255f

        PDPageContentStream(doc, form).use { cs ->
            cs.saveGraphicsState()
            when (mark.markType) {
                "check" -> {
                    val pad = 2f
                    val drawW = (w - pad * 2f).coerceAtLeast(4f)
                    val drawH = (h - pad * 2f).coerceAtLeast(4f)
                    cs.setStrokingColor(r, g, b)
                    cs.setLineWidth((fontSize * 0.15f).coerceIn(1.5f, 4.5f))
                    cs.setLineCapStyle(1)
                    cs.setLineJoinStyle(1)
                    cs.moveTo(pad, pad + drawH * 0.45f)
                    cs.lineTo(pad + drawW * 0.38f, pad)
                    cs.lineTo(pad + drawW, pad + drawH * 0.95f)
                    cs.stroke()
                }
                "cross" -> {
                    val pad = 2f
                    val drawW = (w - pad * 2f).coerceAtLeast(4f)
                    val drawH = (h - pad * 2f).coerceAtLeast(4f)
                    cs.setStrokingColor(r, g, b)
                    cs.setLineWidth((fontSize * 0.15f).coerceIn(1.5f, 4.5f))
                    cs.setLineCapStyle(1)
                    cs.moveTo(pad, pad + drawH)
                    cs.lineTo(pad + drawW, pad)
                    cs.moveTo(pad + drawW, pad + drawH)
                    cs.lineTo(pad, pad)
                    cs.stroke()
                }
                "dot" -> {
                    cs.setNonStrokingColor(r, g, b)
                    val radius = (min(w, h) * 0.42f).coerceAtLeast(3f)
                    drawEllipse(cs, w / 2f, h / 2f, radius, radius)
                    cs.fill()
                }
                "circle" -> {
                    cs.setStrokingColor(r, g, b)
                    val strokeW = (fontSize * 0.13f).coerceIn(1.4f, 4f)
                    cs.setLineWidth(strokeW)
                    val rx = (w / 2f - strokeW).coerceAtLeast(3f)
                    val ry = (h / 2f - strokeW).coerceAtLeast(3f)
                    drawEllipse(cs, w / 2f, h / 2f, rx, ry)
                    cs.stroke()
                }
                "line" -> {
                    cs.setStrokingColor(r, g, b)
                    cs.setLineWidth((fontSize * 0.13f).coerceIn(1.4f, 4f))
                    cs.setLineCapStyle(1)
                    cs.moveTo(2f, h / 2f)
                    cs.lineTo((w - 2f).coerceAtLeast(4f), h / 2f)
                    cs.stroke()
                }
                else -> {
                    val safeText = sanitizeWinAnsiText(mark.text)
                    runCatching {
                        cs.setNonStrokingColor(r, g, b)
                        cs.beginText()
                        try {
                            cs.setFont(PDType1Font.HELVETICA_BOLD, fontSize)
                            cs.newLineAtOffset(4f, (h - fontSize * 0.78f) / 2f)
                            cs.showText(safeText)
                        } finally {
                            cs.endText()
                        }
                    }
                }
            }
            cs.restoreGraphicsState()
        }
        return form
    }

    private fun appendTrackedFormMarkToPage(
        doc: PDDocument,
        page: PDPage,
        mark: PdfTrackedFormMark,
    ) {
        val crop = page.cropBox ?: page.mediaBox
        val pageH = crop.height
        val cropX = crop.lowerLeftX
        val cropY = crop.lowerLeftY
        val formXObject = buildFormMarkXObject(doc, mark)
        val propsDict = COSDictionary().apply {
            setString(COS_MATTAR_FORM_MARK_ID, mark.id)
        }
        val pdfX = cropX + mark.x
        val pdfY = cropY + pageH - mark.y - mark.height
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.beginMarkedContent(COS_MATTAR_FORM_MARK_TAG, PDPropertyList.create(propsDict))
            cs.saveGraphicsState()
            cs.transform(Matrix.getTranslateInstance(pdfX, pdfY))
            cs.drawForm(formXObject)
            cs.restoreGraphicsState()
            cs.endMarkedContent()
        }
    }

    private fun stripTrackedFormMarkFromPage(
        doc: PDDocument,
        page: PDPage,
        markId: String,
    ): Boolean {
        val resources = page.resources
        var removedXObject = false
        val xObjDict = resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary
        if (xObjDict != null) {
            val matchingKeys = mutableListOf<COSName>()
            for (name in resources.xObjectNames) {
                val form = runCatching { resources.getXObject(name) as? PDFormXObject }.getOrNull() ?: continue
                if (form.cosObject.getString(COS_MATTAR_FORM_MARK_ID) == markId) {
                    matchingKeys.add(name)
                }
            }
            matchingKeys.forEach { key ->
                xObjDict.removeItem(key)
                removedXObject = true
            }
        }

        val parser = PDFStreamParser(page)
        parser.parse()
        val tokens = parser.tokens
        val output = ArrayList<Any>(tokens.size)
        var removedStreamBlock = false
        var skipDepth = 0
        var idx = 0
        while (idx < tokens.size) {
            val token = tokens[idx]
            if (skipDepth > 0) {
                if (token is Operator) {
                    when (token.name) {
                        "BMC", "BDC" -> skipDepth++
                        "EMC" -> skipDepth--
                    }
                }
                idx++
                continue
            }
            if (token is Operator && token.name == "BDC" && output.size >= 2) {
                val propOperand = output[output.size - 1]
                val tagOperand = output[output.size - 2]
                if (tagOperand is COSName && tagOperand == COS_MATTAR_FORM_MARK_TAG) {
                    val foundId = when (propOperand) {
                        is COSDictionary -> propOperand.getString(COS_MATTAR_FORM_MARK_ID)
                        is COSName -> resources?.getProperties(propOperand)?.cosObject?.getString(COS_MATTAR_FORM_MARK_ID)
                        else -> null
                    }
                    if (foundId == markId) {
                        output.removeAt(output.size - 1)
                        output.removeAt(output.size - 1)
                        skipDepth = 1
                        removedStreamBlock = true
                        idx++
                        continue
                    }
                }
            }
            output.add(token)
            idx++
        }

        if (!removedStreamBlock && !removedXObject) return false

        val newStream = PDStream(doc)
        newStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
            ContentStreamWriter(out).writeTokens(output)
        }
        page.setContents(newStream)
        return true
    }

    fun addTrackedFormMark(
        file: File,
        pageIndex: Int,
        markType: String,
        text: String,
        x: Float,
        y: Float,
        fontSize: Float = 14f,
        color: Int = 0x1A1A1E,
        widthPt: Float? = null,
        heightPt: Float? = null,
        markId: String = "fm_${UUID.randomUUID()}",
    ): PdfTrackedFormMark? {
        val (defaultW, defaultH) = computeFormMarkBoundsPt(markType, text, fontSize)
        val mark = PdfTrackedFormMark(
            id = markId,
            pageIndex = pageIndex,
            markType = markType,
            text = text,
            x = x,
            y = y,
            width = (widthPt ?: defaultW).coerceAtLeast(10f),
            height = (heightPt ?: defaultH).coerceAtLeast(10f),
            fontSize = fontSize.coerceIn(8f, 72f),
            color = color,
        )
        val ok = PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            appendTrackedFormMarkToPage(doc, page, mark)
            true
        }
        return if (ok) mark else null
    }

    fun addFormMark(
        file: File,
        pageIndex: Int,
        markType: String, // "check", "cross", "dot", "circle", "line", "date", "text"
        text: String,
        x: Float,
        y: Float,
        fontSize: Float = 14f,
        color: Int = 0x1A1A1E,
    ): Boolean = addTrackedFormMark(
        file = file,
        pageIndex = pageIndex,
        markType = markType,
        text = text,
        x = x,
        y = y,
        fontSize = fontSize,
        color = color,
    ) != null

    fun extractTrackedFormMarks(file: File): List<PdfTrackedFormMark> =
        PdfBoxMemory.withDocument(file, emptyList()) { doc -> extractTrackedFormMarks(doc) }

    fun extractTrackedFormMarks(doc: PDDocument): List<PdfTrackedFormMark> =
        extractTrackedFormMarks(doc, (0 until doc.numberOfPages).toSet())

    fun extractTrackedFormMarks(doc: PDDocument, pageIndices: Set<Int>): List<PdfTrackedFormMark> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val result = mutableListOf<PdfTrackedFormMark>()
            val totalPages = doc.numberOfPages
            for (pageIndex in pageIndices.sorted()) {
                if (pageIndex !in 0 until totalPages) continue
                val page = doc.getPage(pageIndex)
                val resources = page.resources ?: continue
                for (name in resources.xObjectNames) {
                    val form = runCatching { resources.getXObject(name) as? PDFormXObject }.getOrNull() ?: continue
                    val id = form.cosObject.getString(COS_MATTAR_FORM_MARK_ID) ?: continue
                    val markType = form.cosObject.getString(COS_MATTAR_FORM_MARK_TYPE) ?: continue
                    val text = form.cosObject.getString(COS_MATTAR_FORM_MARK_TEXT).orEmpty()
                    val x = form.cosObject.getFloat(COS_MATTAR_FORM_MARK_X)
                    val y = form.cosObject.getFloat(COS_MATTAR_FORM_MARK_Y)
                    val w = form.cosObject.getFloat(COS_MATTAR_FORM_MARK_W)
                    val h = form.cosObject.getFloat(COS_MATTAR_FORM_MARK_H)
                    val fontSize = form.cosObject.getFloat(COS_MATTAR_FORM_MARK_FONT_SIZE).takeIf { !it.isNaN() && it > 0f } ?: 14f
                    val color = if (form.cosObject.containsKey(COS_MATTAR_COLOR_ARGB)) {
                        form.cosObject.getInt(COS_MATTAR_COLOR_ARGB)
                    } else {
                        0xFF1A1A1E.toInt()
                    }
                    if (x.isNaN() || y.isNaN() || w.isNaN() || h.isNaN()) continue
                    result.add(
                        PdfTrackedFormMark(
                            id = id,
                            pageIndex = pageIndex,
                            markType = markType,
                            text = text,
                            x = x,
                            y = y,
                            width = w,
                            height = h,
                            fontSize = fontSize,
                            color = color,
                        ),
                    )
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun updateTrackedFormMark(file: File, updated: PdfTrackedFormMark): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (updated.pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(updated.pageIndex)
            if (!stripTrackedFormMarkFromPage(doc, page, updated.id)) return@editDocument false
            appendTrackedFormMarkToPage(doc, page, updated)
            true
        }
    }

    fun deleteTrackedFormMark(file: File, pageIndex: Int, markId: String): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@editDocument false
            val page = doc.getPage(pageIndex)
            stripTrackedFormMarkFromPage(doc, page, markId)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // AcroForms
    // ---------------------------------------------------------------------------------------------

    fun getAcroFormFields(file: File): List<AcroFormFieldInfo> {
        return PdfBoxMemory.withDocument(file, emptyList()) { doc ->
            getAcroFormFields(doc)
        }
    }

    fun getAcroFormFields(doc: PDDocument): List<AcroFormFieldInfo> =
        getAcroFormFields(doc, (0 until doc.numberOfPages).toSet())

    fun getAcroFormFields(doc: PDDocument, pageIndices: Set<Int>): List<AcroFormFieldInfo> {
        if (pageIndices.isEmpty()) return emptyList()
        return runCatching {
            val form = runCatching { doc.documentCatalog.getAcroForm(null) }.getOrNull()
                ?: runCatching {
                    val dict = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary
                    if (dict != null) PDAcroForm(doc, dict) else null
                }.getOrNull()
                ?: runCatching { doc.documentCatalog.acroForm }.getOrNull()
                ?: return@runCatching emptyList()

            val list = mutableListOf<AcroFormFieldInfo>()
            val totalPages = doc.numberOfPages
            val validPages = pageIndices.filter { it in 0 until totalPages }.toSet()
            if (validPages.isEmpty()) return@runCatching emptyList()
            val fieldList = runCatching { form.fields }.getOrNull() ?: emptyList()

            // Index all pages once: O(P)
            val pageIndexMap = IdentityHashMap<COSDictionary, Int>(totalPages)
            for (i in 0 until totalPages) {
                pageIndexMap[doc.getPage(i).cosObject] = i
            }

            // Lazily index all page annotations across ALL pages only if a widget omits /P: O(P * A) once
            val annotationPageMap by lazy(LazyThreadSafetyMode.NONE) {
                val map = IdentityHashMap<COSDictionary, Int>()
                for (i in 0 until totalPages) {
                    val annotsBase = doc.getPage(i).cosObject.getDictionaryObject(COSName.ANNOTS)
                    val annotsArray = annotsBase as? COSArray ?: continue
                    for (j in 0 until annotsArray.size()) {
                        val raw = annotsArray.get(j)
                        val resolved = if (raw is COSObject) raw.`object` else raw
                        if (resolved is COSDictionary) {
                            map.putIfAbsent(resolved, i)
                        }
                    }
                }
                map
            }

            fieldList.forEach { field ->
                val widgets = runCatching { field.widgets }.getOrNull() ?: emptyList()
                val fieldValue = runCatching { field.valueAsString }.getOrNull()
                    ?: field.cosObject.getString(COSName.V)
                    ?: ""
                val fieldName = field.partialName ?: field.fullyQualifiedName ?: ""

                // Extract rich choice/radio/date metadata once per field
                val (options, exportValues, isMultiSelect, isEditableCombo) = when (field) {
                    is PDChoice -> {
                        val displayOpts = runCatching { field.optionsDisplayValues }.getOrNull().orEmpty()
                        val exportOpts = runCatching { field.optionsExportValues }.getOrNull().orEmpty()
                        val baseOpts = runCatching { field.options }.getOrNull().orEmpty()
                        val resolvedDisplay = displayOpts.ifEmpty { baseOpts }
                        val resolvedExport = exportOpts.ifEmpty { resolvedDisplay }
                        val editable = field is PDComboBox && runCatching { field.isEdit }.getOrDefault(false)
                        val multi = runCatching { field.isMultiSelect }.getOrDefault(false)
                        Quadruple(resolvedDisplay, resolvedExport, multi, editable)
                    }
                    is PDRadioButton -> {
                        val onValues = runCatching { field.onValues?.toList() }.getOrNull().orEmpty()
                            .filter { it.isNotBlank() && !it.equals("Off", ignoreCase = true) }
                        val fallbackOnValues = if (onValues.isNotEmpty()) {
                            onValues
                        } else {
                            widgets.mapNotNull { w -> extractWidgetOnState(w.cosObject) }.distinct()
                        }
                        Quadruple(fallbackOnValues, fallbackOnValues, false, false)
                    }
                    else -> Quadruple(emptyList(), emptyList(), false, false)
                }

                val dateHint = if (field is PDTextField) {
                    detectDateFormatHint(field.fullyQualifiedName ?: fieldName, field.cosObject)
                } else {
                    null
                }
                val isDateField = dateHint != null
                val fieldKind = resolveAcroFormFieldKind(
                    field = field,
                    isDateField = isDateField,
                    isMultiSelect = isMultiSelect,
                    hasOptions = options.isNotEmpty(),
                )

                if (widgets.isNotEmpty()) {
                    widgets.forEach { widget ->
                        val rect = widget.rectangle
                        var pageIdx = widget.page?.cosObject?.let { pageIndexMap[it] } ?: -1
                        if (pageIdx < 0) {
                            pageIdx = annotationPageMap[widget.cosObject] ?: -1
                        }
                        if (pageIdx < 0) pageIdx = 0
                        if (pageIdx !in validPages) return@forEach
                        val page = doc.getPage(pageIdx)
                        val crop = page.cropBox
                        val pageH = crop.height
                        val cropX = crop.lowerLeftX
                        val cropY = crop.lowerLeftY
                        val x = if (rect != null) rect.lowerLeftX - cropX else 0f
                        val y = if (rect != null) cropY + pageH - rect.lowerLeftY - rect.height else 0f
                        val w = rect?.width ?: 0f
                        val h = rect?.height ?: 0f
                        val widgetExport = if (field is PDRadioButton) {
                            extractWidgetOnState(widget.cosObject)
                        } else {
                            null
                        }

                        list.add(
                            AcroFormFieldInfo(
                                fullyQualifiedName = field.fullyQualifiedName ?: fieldName,
                                partialName = fieldName,
                                fieldType = field.javaClass.simpleName,
                                value = fieldValue,
                                isReadOnly = field.isReadOnly,
                                pageIndex = pageIdx,
                                x = x,
                                y = y,
                                width = w,
                                height = h,
                                options = options,
                                exportValues = exportValues,
                                selectedExportValue = widgetExport,
                                isMultiSelect = isMultiSelect,
                                isEditableCombo = isEditableCombo,
                                isDateField = isDateField,
                                dateFormatHint = dateHint,
                                fieldKind = fieldKind,
                            ),
                        )
                    }
                } else if (0 in validPages) {
                    list.add(
                        AcroFormFieldInfo(
                            fullyQualifiedName = field.fullyQualifiedName ?: fieldName,
                            partialName = fieldName,
                            fieldType = field.javaClass.simpleName,
                            value = fieldValue,
                            isReadOnly = field.isReadOnly,
                            pageIndex = 0,
                            options = options,
                            exportValues = exportValues,
                            isMultiSelect = isMultiSelect,
                            isEditableCombo = isEditableCombo,
                            isDateField = isDateField,
                            dateFormatHint = dateHint,
                            fieldKind = fieldKind,
                        ),
                    )
                }
            }

            // Fallback: if fieldList was empty, inspect page annotations for widget fields
            if (fieldList.isEmpty()) {
                for (pageIdx in validPages.sorted()) {
                    val page = doc.getPage(pageIdx)
                    page.annotations.forEach { annot ->
                        val fieldName = annot.cosObject.getString(COSName.T)
                        if (!fieldName.isNullOrBlank()) {
                            val rect = annot.rectangle
                            val crop = page.cropBox
                            val pageH = crop.height
                            val cropX = crop.lowerLeftX
                            val cropY = crop.lowerLeftY
                            val x = if (rect != null) rect.lowerLeftX - cropX else 0f
                            val y = if (rect != null) cropY + pageH - rect.lowerLeftY - rect.height else 0f
                            val w = rect?.width ?: 0f
                            val h = rect?.height ?: 0f
                            val valStr = annot.cosObject.getString(COSName.V) ?: ""
                            list.add(
                                AcroFormFieldInfo(
                                    fullyQualifiedName = fieldName,
                                    partialName = fieldName,
                                    fieldType = "PDTextField",
                                    value = valStr,
                                    pageIndex = pageIdx,
                                    x = x,
                                    y = y,
                                    width = w,
                                    height = h,
                                    fieldKind = AcroFormFieldKind.TEXT,
                                ),
                            )
                        }
                    }
                }
            }

            list
        }.getOrDefault(emptyList())
    }

    private fun resolveAcroFormFieldKind(
        field: PDField,
        isDateField: Boolean,
        isMultiSelect: Boolean,
        hasOptions: Boolean,
    ): AcroFormFieldKind = when (field) {
        is PDCheckBox -> AcroFormFieldKind.CHECKBOX
        is PDRadioButton -> AcroFormFieldKind.RADIO
        is PDComboBox -> AcroFormFieldKind.DROPDOWN
        is PDListBox -> AcroFormFieldKind.LIST
        is PDChoice -> if (!isMultiSelect && hasOptions) AcroFormFieldKind.DROPDOWN else AcroFormFieldKind.LIST
        is PDSignatureField -> AcroFormFieldKind.SIGNATURE
        is PDPushButton -> AcroFormFieldKind.BUTTON
        is PDTextField -> if (isDateField) AcroFormFieldKind.DATE else AcroFormFieldKind.TEXT
        else -> AcroFormFieldKind.fromLegacyFieldType(
            fieldType = field.javaClass.simpleName,
            isDateField = isDateField,
            isMultiSelect = isMultiSelect,
            hasOptions = hasOptions,
        )
    }

    fun fillAcroFormField(file: File, fieldName: String, value: String): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val form = runCatching { doc.documentCatalog.getAcroForm(null) }.getOrNull()
                ?: runCatching {
                    val dict = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary
                    if (dict != null) PDAcroForm(doc, dict) else null
                }.getOrNull()
                ?: runCatching { doc.documentCatalog.acroForm }.getOrNull()

            val field = form?.getField(fieldName)
            if (field == null) {
                // Check widget annotations in pages
                var found = false
                for (page in doc.pages) {
                    for (annot in page.annotations) {
                        if (annot.cosObject.getString(COSName.T) == fieldName) {
                            val ownFt = annot.cosObject.getNameAsString(COSName.FT)
                            val parentFt = (annot.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary)
                                ?.getNameAsString(COSName.FT)
                            if (ownFt == COSName.SIG.name || parentFt == COSName.SIG.name) {
                                continue
                            }
                            annot.cosObject.setString(COSName.V, value)
                            found = true
                        }
                    }
                }
                return@editDocument found
            }

            if (field is PDSignatureField) {
                return@editDocument false
            }

            when (field) {
                is PDTextField -> {
                    runCatching { field.setValue(value) }.onFailure {
                        field.cosObject.setString(COSName.V, value)
                    }
                }
                is PDCheckBox -> {
                    if (value.equals("true", true) || value.equals("yes", true) || value.equals("on", true)) {
                        runCatching { field.check() }.onFailure {
                            field.cosObject.setName(COSName.V, "Yes")
                        }
                    } else {
                        runCatching { field.unCheck() }.onFailure {
                            field.cosObject.setName(COSName.V, "Off")
                        }
                    }
                }
                is PDRadioButton -> {
                    val target = value.trim().ifEmpty { "Off" }
                    runCatching { field.setValue(target) }.onFailure {
                        field.cosObject.setName(COSName.V, target)
                        field.widgets.forEach { widget ->
                            val onState = extractWidgetOnState(widget.cosObject)
                            val stateName = if (onState != null && onState == target) target else "Off"
                            widget.cosObject.setName(COSName.AS, stateName)
                        }
                    }
                }
                is PDChoice -> {
                    if (runCatching { field.isMultiSelect }.getOrDefault(false) && value.contains("\n")) {
                        val selected = value.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
                        runCatching { field.setValue(selected) }.onFailure {
                            runCatching { field.setValue(selected.firstOrNull().orEmpty()) }.onFailure {
                                field.cosObject.setString(COSName.V, value)
                            }
                        }
                    } else {
                        runCatching { field.setValue(value) }.onFailure {
                            field.cosObject.setString(COSName.V, value)
                        }
                    }
                }
                else -> {
                    runCatching { field.setValue(value) }.onFailure {
                        field.cosObject.setString(COSName.V, value)
                    }
                }
            }
            // Regenerate visual appearance streams so filled values render consistently across PDF viewers.
            runCatching { form.needAppearances = true }
            runCatching {
                if (field !is PDCheckBox && field !is PDRadioButton) {
                    field.widgets.forEach { widget ->
                        widget.cosObject.removeItem(COSName.AP)
                    }
                }
                form.refreshAppearances(listOf(field))
            }
            true
        }
    }

    fun resetAllAcroFormFields(file: File): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val form = runCatching { doc.documentCatalog.getAcroForm(null) }.getOrNull()
                ?: runCatching {
                    val dict = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary
                    if (dict != null) PDAcroForm(doc, dict) else null
                }.getOrNull()
                ?: runCatching { doc.documentCatalog.acroForm }.getOrNull()

            var changed = false
            val modifiedFields = mutableListOf<PDField>()
            val handledWidgets = java.util.Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())

            if (form != null) {
                for (field in form.fieldTree) {
                    if (field !is PDTerminalField) continue
                    field.widgets.forEach { widget -> handledWidgets.add(widget.cosObject) }
                    if (field is PDSignatureField || field is PDPushButton || field.isReadOnly) {
                        continue
                    }

                    val dv = field.cosObject.getDictionaryObject(COSName.DV)
                    val dvStr = when (dv) {
                        is COSString -> dv.string
                        is COSName -> dv.name
                        else -> null
                    }
                    var fieldChanged = false

                    when (field) {
                        is PDTextField -> {
                            val target = dvStr.orEmpty()
                            val current = runCatching { field.value }.getOrNull().orEmpty()
                            if (current != target) {
                                runCatching {
                                    field.setValue(target)
                                }.onFailure {
                                    if (target.isEmpty()) {
                                        field.cosObject.removeItem(COSName.V)
                                    } else {
                                        field.cosObject.setString(COSName.V, target)
                                    }
                                }
                                fieldChanged = true
                            }
                        }

                        is PDCheckBox -> {
                            val target = dvStr?.trim()?.takeIf { it.isNotEmpty() } ?: "Off"
                            val current = runCatching { field.value }.getOrNull()?.trim().orEmpty().ifEmpty { "Off" }
                            val targetOff = target.equals("Off", ignoreCase = true)
                            val currentOff = current.equals("Off", ignoreCase = true) &&
                                !runCatching { field.isChecked }.getOrDefault(false)
                            if (targetOff) {
                                if (!currentOff) {
                                    runCatching { field.unCheck() }.onFailure {
                                        field.cosObject.setName(COSName.V, "Off")
                                        field.widgets.forEach { it.cosObject.setName(COSName.AS, "Off") }
                                    }
                                    fieldChanged = true
                                }
                            } else if (!current.equals(target, ignoreCase = true)) {
                                runCatching { field.setValue(target) }.onFailure {
                                    runCatching { field.check() }.onFailure {
                                        field.cosObject.setName(COSName.V, target)
                                        field.widgets.forEach { it.cosObject.setName(COSName.AS, target) }
                                    }
                                }
                                fieldChanged = true
                            }
                        }

                        is PDRadioButton -> {
                            val target = dvStr?.trim()?.takeIf { it.isNotEmpty() } ?: "Off"
                            val current = runCatching { field.value }.getOrNull()?.trim().orEmpty().ifEmpty { "Off" }
                            if (current != target) {
                                runCatching { field.setValue(target) }.onFailure {
                                    field.cosObject.setName(COSName.V, target)
                                    field.widgets.forEach { widget ->
                                        val onState = extractWidgetOnState(widget.cosObject)
                                        val stateName = if (onState != null && onState == target) target else "Off"
                                        widget.cosObject.setName(COSName.AS, stateName)
                                    }
                                }
                                fieldChanged = true
                            }
                        }

                        is PDChoice -> {
                            val targetList: List<String> = when (dv) {
                                is COSArray -> buildList {
                                    for (i in 0 until dv.size()) {
                                        val item = dv.getObject(i)
                                        when (item) {
                                            is COSString -> add(item.string)
                                            is COSName -> add(item.name)
                                        }
                                    }
                                }
                                else -> dvStr?.takeIf { it.isNotEmpty() }?.let(::listOf) ?: emptyList()
                            }
                            val currentList = runCatching { field.value }.getOrNull().orEmpty().filter { it.isNotEmpty() }
                            if (currentList != targetList) {
                                if (targetList.isEmpty()) {
                                    runCatching { field.setValue(emptyList<String>()) }.onFailure {
                                        runCatching { field.setValue("") }.onFailure {
                                            field.cosObject.removeItem(COSName.V)
                                            field.cosObject.removeItem(COSName.I)
                                        }
                                    }
                                } else if (targetList.size == 1) {
                                    runCatching { field.setValue(targetList.first()) }.onFailure {
                                        field.cosObject.setString(COSName.V, targetList.first())
                                    }
                                } else {
                                    runCatching { field.setValue(targetList) }.onFailure {
                                        runCatching { field.setValue(targetList.first()) }.onFailure {
                                            field.cosObject.setString(COSName.V, targetList.first())
                                        }
                                    }
                                }
                                fieldChanged = true
                            }
                        }

                        else -> {
                            val target = dvStr.orEmpty()
                            val current = runCatching { field.valueAsString }.getOrNull().orEmpty()
                            if (current != target) {
                                runCatching { field.setValue(target) }.onFailure {
                                    if (target.isEmpty()) {
                                        field.cosObject.removeItem(COSName.V)
                                    } else {
                                        field.cosObject.setString(COSName.V, target)
                                    }
                                }
                                fieldChanged = true
                            }
                        }
                    }

                    if (fieldChanged) {
                        changed = true
                        modifiedFields.add(field)
                    }
                }
            }

            // Fallback: handle non-signature widget annotations not registered in PDAcroForm.
            for (page in doc.pages) {
                for (annot in page.annotations) {
                    val dict = annot.cosObject
                    if (handledWidgets.contains(dict)) continue
                    if (dict.getNameAsString(COSName.SUBTYPE) != "Widget") continue
                    val parent = dict.getDictionaryObject(COSName.PARENT) as? COSDictionary
                    val ft = dict.getNameAsString(COSName.FT) ?: parent?.getNameAsString(COSName.FT)
                    if (ft == COSName.SIG.name) continue
                    val ff = dict.getInt(COSName.FF, parent?.getInt(COSName.FF, 0) ?: 0)
                    val isReadOnly = (ff and 1) != 0
                    val isPushButton = ft == COSName.BTN.name && (ff and (1 shl 16)) != 0
                    if (isReadOnly || isPushButton) continue

                    val targetDict = if (dict.containsKey(COSName.V) || dict.containsKey(COSName.T) || parent == null) {
                        dict
                    } else {
                        parent
                    }
                    val dv = targetDict.getDictionaryObject(COSName.DV)
                    val dvStr = when (dv) {
                        is COSString -> dv.string
                        is COSName -> dv.name
                        else -> null
                    }
                    val currentBase = targetDict.getDictionaryObject(COSName.V)
                    val currentStr = when (currentBase) {
                        is COSString -> currentBase.string
                        is COSName -> currentBase.name
                        else -> ""
                    }
                    if (ft == COSName.BTN.name) {
                        val targetName = dvStr?.trim()?.takeIf { it.isNotEmpty() } ?: "Off"
                        val currentAs = dict.getNameAsString(COSName.AS).orEmpty().ifEmpty { "Off" }
                        if (currentStr.ifEmpty { "Off" } != targetName || currentAs != targetName) {
                            targetDict.setName(COSName.V, targetName)
                            dict.setName(COSName.AS, targetName)
                            changed = true
                        }
                    } else {
                        val targetStr = dvStr.orEmpty()
                        if (currentStr != targetStr) {
                            if (targetStr.isEmpty()) {
                                targetDict.removeItem(COSName.V)
                            } else {
                                targetDict.setString(COSName.V, targetStr)
                            }
                            dict.removeItem(COSName.AP)
                            changed = true
                        }
                    }
                }
            }

            if (!changed) {
                return@editDocument false
            }

            if (form != null) {
                runCatching { form.needAppearances = true }
                runCatching {
                    modifiedFields.forEach { field ->
                        if (field !is PDCheckBox && field !is PDRadioButton) {
                            field.widgets.forEach { widget ->
                                widget.cosObject.removeItem(COSName.AP)
                            }
                        }
                    }
                    if (modifiedFields.isNotEmpty()) {
                        form.refreshAppearances(modifiedFields)
                    } else {
                        form.refreshAppearances()
                    }
                }
            }
            true
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun extractWidgetOnState(widgetDict: COSDictionary): String? {
        val ap = widgetDict.getDictionaryObject(COSName.AP) as? COSDictionary ?: return null
        val normal = ap.getDictionaryObject(COSName.N) as? COSDictionary ?: return null
        return normal.keySet()
            .map { it.name }
            .firstOrNull { !it.equals("Off", ignoreCase = true) }
    }

    private fun detectDateFormatHint(fieldName: String, dict: COSDictionary): String? {
        val aa = dict.getDictionaryObject(COSName.AA) as? COSDictionary
        val formatAction = aa?.getDictionaryObject(COSName.F) as? COSDictionary
        val js = formatAction?.getString(COSName.JS).orEmpty()
        if (js.contains("AFDate_Format", ignoreCase = true)) {
            val match = Regex("\"([^\"]+)\"").find(js)
            return match?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "MM/dd/yyyy"
        }
        val lower = fieldName.lowercase(Locale.ROOT)
        return when {
            lower.contains("date") || lower.contains("dob") || lower.contains("birth") || lower.contains("expir") ->
                "MM/dd/yyyy"
            else -> null
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Document Outline (Table of Contents)
    // ---------------------------------------------------------------------------------------------

    fun extractOutline(file: File): List<PdfOutlineItem> =
        PdfBoxMemory.withDocument(file, emptyList()) { doc -> extractOutline(doc) }

    fun extractOutline(doc: PDDocument): List<PdfOutlineItem> {
        return runCatching {
            val outline = doc.documentCatalog?.documentOutline ?: return@runCatching emptyList()
            val totalPages = doc.numberOfPages
            if (totalPages <= 0) return@runCatching emptyList()
            val pageIndexMap = IdentityHashMap<COSDictionary, Int>(totalPages)
            for (i in 0 until totalPages) {
                pageIndexMap[doc.getPage(i).cosObject] = i
            }
            val visited = IdentityHashMap<COSDictionary, Boolean>()
            collectOutlineChildren(
                doc = doc,
                firstChild = outline.firstChild,
                pageIndexMap = pageIndexMap,
                visited = visited,
                depth = 0,
                maxDepth = 16,
            )
        }.getOrDefault(emptyList())
    }

    private fun collectOutlineChildren(
        doc: PDDocument,
        firstChild: PDOutlineItem?,
        pageIndexMap: IdentityHashMap<COSDictionary, Int>,
        visited: IdentityHashMap<COSDictionary, Boolean>,
        depth: Int,
        maxDepth: Int,
    ): List<PdfOutlineItem> {
        if (firstChild == null || depth > maxDepth) return emptyList()
        val items = mutableListOf<PdfOutlineItem>()
        var current: PDOutlineItem? = firstChild
        var safetyCount = 0
        while (current != null && safetyCount < 2000) {
            safetyCount++
            val cos = current.cosObject
            if (visited.put(cos, true) != null) break
            val title = runCatching { current.title }.getOrNull()?.trim().orEmpty()
            val pageIdx = resolveOutlinePageIndex(doc, current, pageIndexMap)
            val children = if (depth < maxDepth) {
                collectOutlineChildren(
                    doc = doc,
                    firstChild = runCatching { current.firstChild }.getOrNull(),
                    pageIndexMap = pageIndexMap,
                    visited = visited,
                    depth = depth + 1,
                    maxDepth = maxDepth,
                )
            } else {
                emptyList()
            }
            if (title.isNotEmpty() || children.isNotEmpty()) {
                items.add(
                    PdfOutlineItem(
                        title = title.ifEmpty { "Page ${(pageIdx.coerceAtLeast(0)) + 1}" },
                        pageIndex = pageIdx.coerceIn(0, (doc.numberOfPages - 1).coerceAtLeast(0)),
                        children = children,
                    ),
                )
            }
            current = runCatching { current.nextSibling }.getOrNull()
        }
        return items
    }

    private fun resolveOutlinePageIndex(
        doc: PDDocument,
        item: PDOutlineItem,
        pageIndexMap: IdentityHashMap<COSDictionary, Int>,
    ): Int {
        val dest = runCatching { item.destination }.getOrNull()
            ?: (runCatching { item.action }.getOrNull() as? PDActionGoTo)?.destination
        when (dest) {
            is PDPageDestination -> {
                dest.page?.cosObject?.let { pageIndexMap[it] }?.let { return it }
                val num = dest.pageNumber
                if (num in 0 until doc.numberOfPages) return num
            }
            is PDNamedDestination -> {
                val resolved = runCatching { doc.documentCatalog.findNamedDestinationPage(dest) }.getOrNull()
                if (resolved != null) {
                    resolved.page?.cosObject?.let { pageIndexMap[it] }?.let { return it }
                    val num = resolved.pageNumber
                    if (num in 0 until doc.numberOfPages) return num
                }
            }
        }
        val foundPage = runCatching { item.findDestinationPage(doc) }.getOrNull()
        if (foundPage != null) {
            pageIndexMap[foundPage.cosObject]?.let { return it }
        }
        return 0
    }

    /**
     * Extracts clickable PDF link annotations (external URIs and internal page/destination links)
     * in visual top-left page points (accounting for cropBox and page rotation).
     */
    fun extractLinkAnnotations(
        file: File,
        pageIndices: Set<Int>? = null,
        password: String? = null,
    ): List<PdfLinkAnnotation> {
        if (!file.exists() || file.length() == 0L) return emptyList()
        return PdfBoxMemory.withDocument(file, password, emptyList()) { pdDoc ->
            val targetPages = pageIndices ?: (0 until pdDoc.numberOfPages).toSet()
            extractLinkAnnotations(pdDoc, targetPages)
        }
    }

    @Volatile
    internal var onLinkPageIndexMapBuilt: ((Int) -> Unit)? = null

    fun extractLinkAnnotations(
        doc: PDDocument,
        pageIndices: Set<Int> = (0 until doc.numberOfPages).toSet(),
    ): List<PdfLinkAnnotation> {
        val totalPages = doc.numberOfPages
        if (totalPages <= 0 || pageIndices.isEmpty()) return emptyList()
        val validPages = pageIndices.filter { it in 0 until totalPages }.sorted()
        if (validPages.isEmpty()) return emptyList()

        var pageIndexMap: IdentityHashMap<COSDictionary, Int>? = null

        fun getOrBuildPageIndexMap(): IdentityHashMap<COSDictionary, Int> {
            pageIndexMap?.let { return it }
            val built = IdentityHashMap<COSDictionary, Int>(totalPages)
            for (i in 0 until totalPages) {
                built[doc.getPage(i).cosObject] = i
            }
            pageIndexMap = built
            onLinkPageIndexMapBuilt?.invoke(totalPages)
            return built
        }

        val result = mutableListOf<PdfLinkAnnotation>()
        for (pageIndex in validPages) {
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox ?: page.mediaBox ?: continue
            val rotation = ((page.rotation % 360) + 360) % 360
            val annots = runCatching { page.annotations }.getOrDefault(emptyList())
            for (annot in annots) {
                val link = annot as? PDAnnotationLink ?: continue
                val rect = link.rectangle ?: continue
                val visualRect = pdfRectToVisualRect(rect, crop, rotation) ?: continue
                val target = resolveLinkTarget(doc, link, ::getOrBuildPageIndexMap) ?: continue
                result.add(
                    PdfLinkAnnotation(
                        pageIndex = pageIndex,
                        rectPt = visualRect,
                        target = target,
                    ),
                )
            }
        }
        return result
    }

    private fun pdfRectToVisualRect(
        rect: PDRectangle,
        crop: PDRectangle,
        rotation: Int,
    ): android.graphics.RectF? {
        val w = crop.width
        val h = crop.height
        if (w <= 0f || h <= 0f) return null
        val x1 = rect.lowerLeftX - crop.lowerLeftX
        val x2 = rect.upperRightX - crop.lowerLeftX
        val y1 = rect.lowerLeftY - crop.lowerLeftY
        val y2 = rect.upperRightY - crop.lowerLeftY

        fun mapPoint(px: Float, py: Float): Pair<Float, Float> = when (rotation) {
            90 -> py to px
            180 -> (w - px) to py
            270 -> (h - py) to (w - px)
            else -> px to (h - py)
        }

        val corners = listOf(
            mapPoint(x1, y1),
            mapPoint(x2, y1),
            mapPoint(x1, y2),
            mapPoint(x2, y2),
        )
        val left = corners.minOf { it.first }
        val right = corners.maxOf { it.first }
        val top = corners.minOf { it.second }
        val bottom = corners.maxOf { it.second }
        if (right <= left || bottom <= top) return null
        return android.graphics.RectF(left, top, right, bottom)
    }

    private fun resolveLinkTarget(
        doc: PDDocument,
        link: PDAnnotationLink,
        getPageIndexMap: () -> IdentityHashMap<COSDictionary, Int>,
    ): PdfLinkTarget? {
        val action = runCatching { link.action }.getOrNull()
        if (action is PDActionURI) {
            val rawUri = runCatching { action.uri }.getOrNull()?.trim().orEmpty()
            if (rawUri.isNotEmpty()) {
                return PdfLinkTarget.ExternalUri(rawUri)
            }
        }
        val dest = (action as? PDActionGoTo)?.let { runCatching { it.destination }.getOrNull() }
            ?: runCatching { link.destination }.getOrNull()
        val resolvedPage = when (dest) {
            is PDPageDestination -> {
                dest.page?.cosObject?.let { getPageIndexMap()[it] }
                    ?: dest.pageNumber.takeIf { it in 0 until doc.numberOfPages }
            }
            is PDNamedDestination -> {
                val named = runCatching { doc.documentCatalog.findNamedDestinationPage(dest) }.getOrNull()
                named?.page?.cosObject?.let { getPageIndexMap()[it] }
                    ?: named?.pageNumber?.takeIf { it in 0 until doc.numberOfPages }
            }
            else -> null
        }
        if (resolvedPage != null && resolvedPage in 0 until doc.numberOfPages) {
            return PdfLinkTarget.InternalPage(resolvedPage)
        }
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Security & Protection
    // ---------------------------------------------------------------------------------------------

    /**
     * Password Protect & Encrypt Document (Standard AES-128 / AES-256 policy).
     */
    fun protectDocument(
        file: File,
        outputFile: File,
        config: EncryptionConfig,
        preferAES256: Boolean = true,
        sourcePassword: String? = null,
    ): Boolean {
        return PdfPasswordHelper.encryptFile(
            source = file,
            destination = outputFile,
            config = config,
            sourcePassword = sourcePassword,
            preferAES256 = preferAES256,
        )
    }

    /**
     * Applies a standards-compliant PAdES (`adbe.pkcs7.detached`) digital signature using
     * BouncyCastle CMS `SignedData` and PDFBox incremental saving (`doc.saveIncremental`).
     *
     * Any visual signature stamp is committed to the PDF *before* the incremental signature
     * revision is computed so the stamp is covered by `/ByteRange` and never invalidates the
     * cryptographic signature. All sensitive key material and passphrases are cleared in `finally`.
     */
    fun signDocument(
        file: File,
        outputFile: File,
        config: DigitalCertConfig,
    ): Boolean {
        var loadedMaterial: LoadedKeyMaterial? = null
        var stampedTempFile: File? = null
        var success = false
        try {
            val source = config.certificateSource ?: SigningCertificateSource.LocalSelfSigned(config.signerName)
            loadedMaterial = when (source) {
                is SigningCertificateSource.Pkcs12 -> {
                    PdfSigningSupport.loadPkcs12KeyMaterial(source.bytes, source.password)
                }
                is SigningCertificateSource.LocalSelfSigned -> {
                    val cn = source.commonName.trim().ifBlank { config.signerName }
                    PdfSigningSupport.generateSelfSignedKeyMaterial(cn)
                }
            }
            val effectiveSignerName = config.signerName.trim().ifBlank { loadedMaterial.subjectCommonName }

            // Commit optional visual signature stamp BEFORE computing the incremental signature byte range.
            val sourceToSign: File = if (config.visualBounds != null) {
                val parent = outputFile.parentFile ?: file.parentFile
                val temp = File(parent, "stamp_${UUID.randomUUID()}.pdf")
                stampedTempFile = temp
                PdfBoxMemory.load(file).use { stampDoc ->
                    if (stampDoc.numberOfPages > 0) {
                        drawVisualSignatureStamp(
                            doc = stampDoc,
                            pageIndex = config.pageIndex.coerceIn(0, stampDoc.numberOfPages - 1),
                            bounds = config.visualBounds,
                            signerName = effectiveSignerName,
                            reason = config.reason,
                        )
                    }
                    stampDoc.save(temp)
                }
                temp
            } else {
                file
            }

            val signature = PDSignature().apply {
                setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
                setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
                name = effectiveSignerName
                if (config.reason.isNotBlank()) reason = config.reason
                if (config.location.isNotBlank()) location = config.location
                if (config.contactInfo.isNotBlank()) contactInfo = config.contactInfo
                signDate = Calendar.getInstance()
            }

            val materialForSigning = loadedMaterial
            val signatureOptions = SignatureOptions().apply {
                preferredSignatureSize = 16384
            }

            PdfBoxMemory.load(sourceToSign).use { doc ->
                signatureOptions.use { opts ->
                    doc.addSignature(
                        signature,
                        object : SignatureInterface {
                            override fun sign(content: InputStream?): ByteArray {
                                val stream = content
                                    ?: throw IllegalStateException("PDFBox provided null content stream for signing")
                                return PdfSigningSupport.buildDetachedCmsSignature(stream, materialForSigning)
                            }
                        },
                        opts,
                    )
                    outputFile.parentFile?.mkdirs()
                    FileOutputStream(outputFile).use { out ->
                        doc.saveIncremental(out)
                    }
                }
            }
            success = outputFile.exists() && outputFile.length() > 0L
            return success
        } catch (e: Exception) {
            runCatching { android.util.Log.w("PdfDocumentOperations", "Digital signing failed", e) }
            runCatching { outputFile.delete() }
            return false
        } finally {
            runCatching { loadedMaterial?.clear() }
            runCatching { config.certificateSource?.clearSensitiveMaterial() }
            runCatching { stampedTempFile?.delete() }
            if (!success) {
                runCatching { outputFile.delete() }
            }
        }
    }

    private fun drawVisualSignatureStamp(
        doc: PDDocument,
        pageIndex: Int,
        bounds: RectF,
        signerName: String,
        reason: String,
    ) {
        val page = doc.getPage(pageIndex)
        val crop = page.cropBox
        val pageH = crop.height
        val cropX = crop.lowerLeftX
        val cropY = crop.lowerLeftY

        val pdfX = cropX + bounds.left
        val pdfY = cropY + pageH - bounds.top - bounds.height()

        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.setStrokingColor(0.4f, 0.4f, 0.45f)
            cs.setLineWidth(1.2f)
            cs.addRect(pdfX, pdfY, bounds.width(), bounds.height())
            cs.stroke()

            cs.setNonStrokingColor(0.12f, 0.12f, 0.14f)
            val font = PDType1Font.HELVETICA_BOLD
            val fontSize = 9f
            cs.beginText()
            cs.setFont(font, fontSize)
            cs.newLineAtOffset(pdfX + 6f, pdfY + bounds.height() - 14f)
            cs.showText("Digitally Signed by: ${sanitizePdfWinAnsiText(signerName)}")
            cs.endText()

            cs.beginText()
            cs.setFont(PDType1Font.HELVETICA, 8f)
            cs.newLineAtOffset(pdfX + 6f, pdfY + bounds.height() - 26f)
            val dateStr = formatSignatureTimestamp()
            cs.showText("Date: $dateStr")
            cs.endText()

            if (reason.isNotBlank()) {
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8f)
                cs.newLineAtOffset(pdfX + 6f, pdfY + bounds.height() - 38f)
                cs.showText("Reason: ${sanitizePdfWinAnsiText(reason)}")
                cs.endText()
            }
            cs.restoreGraphicsState()
        }
    }

    private fun sanitizePdfWinAnsiText(value: String): String =
        value.map { ch -> if (ch.code in 0x20..0x7E) ch else ' ' }.joinToString("").trim()

    /**
     * Standard or Sequential Bates Page Numbering across selected document pages.
     */
    fun addBatesNumbering(
        file: File,
        config: BatesNumberingConfig,
        ensureActive: () -> Unit = {},
    ): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val totalPages = doc.numberOfPages
            if (totalPages <= 0) return@editDocument false
            val targetIndices = (0 until totalPages).filter { idx ->
                val inRange = config.pageIndices == null || idx in config.pageIndices
                val skippedCover = config.skipCoverPage && idx == 0
                inRange && !skippedCover
            }
            if (targetIndices.isEmpty()) return@editDocument false

            val fontSize = config.fontSize.coerceIn(8f, 24f)
            val r = ((config.colorArgb shr 16) and 0xFF) / 255f
            val g = ((config.colorArgb shr 8) and 0xFF) / 255f
            val b = (config.colorArgb and 0xFF) / 255f
            val font = if (config.mode == PageNumberingMode.STANDARD) {
                PDType1Font.HELVETICA
            } else {
                PDType1Font.HELVETICA_BOLD
            }

            for (i in targetIndices) {
                ensureActive()
                val page = doc.getPage(i)
                val crop = page.cropBox
                val pageW = crop.width
                val pageH = crop.height
                val cropX = crop.lowerLeftX
                val cropY = crop.lowerLeftY

                val labelText = sanitizePdfWinAnsiText(formatPageNumberText(i, totalPages, config))
                if (labelText.isEmpty()) continue
                val textW = font.getStringWidth(labelText) / 1000f * fontSize

                val margin = 24f
                val (tx, ty) = when (config.position) {
                    BatesPosition.TopLeft -> Pair(cropX + margin, cropY + pageH - margin)
                    BatesPosition.TopCenter -> Pair(cropX + (pageW - textW) / 2f, cropY + pageH - margin)
                    BatesPosition.TopRight -> Pair(cropX + pageW - textW - margin, cropY + pageH - margin)
                    BatesPosition.BottomLeft -> Pair(cropX + margin, cropY + margin)
                    BatesPosition.BottomCenter -> Pair(cropX + (pageW - textW) / 2f, cropY + margin)
                    BatesPosition.BottomRight -> Pair(cropX + pageW - textW - margin, cropY + margin)
                }

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.saveGraphicsState()
                    cs.setNonStrokingColor(r, g, b)
                    cs.beginText()
                    cs.setFont(font, fontSize)
                    cs.newLineAtOffset(tx, ty)
                    cs.showText(labelText)
                    cs.endText()
                    cs.restoreGraphicsState()
                }
            }
            true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Watermarking
    // ---------------------------------------------------------------------------------------------

    private fun downscaleWatermarkImageBytes(rawBytes: ByteArray, maxEdgePx: Int = 1024): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return rawBytes
        if (srcW <= maxEdgePx && srcH <= maxEdgePx) return rawBytes

        var sampleSize = 1
        while ((srcW / sampleSize) > maxEdgePx * 2 || (srcH / sampleSize) > maxEdgePx * 2) {
            sampleSize *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            rawBytes,
            0,
            rawBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize },
        ) ?: return rawBytes
        val scaled = try {
            val longest = max(decoded.width, decoded.height)
            if (longest > maxEdgePx) {
                val ratio = maxEdgePx.toFloat() / longest.toFloat()
                val dstW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
                val dstH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
                decoded.scale(dstW, dstH)
            } else {
                decoded
            }
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("PdfDocumentOperations", "Watermark image scaling failed; using original bitmap", e)
            decoded
        }
        return try {
            val out = ByteArrayOutputStream()
            val hasAlpha = scaled.hasAlpha()
            val format = if (hasAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val quality = if (hasAlpha) 100 else 88
            if (scaled.compress(format, quality, out)) {
                out.toByteArray()
            } else {
                rawBytes
            }
        } finally {
            if (scaled !== decoded && !scaled.isRecycled) scaled.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    fun addWatermark(
        file: File,
        config: WatermarkConfig,
        ensureActive: () -> Unit = {},
    ): Boolean {
        val rawImageBytes = config.imageBytes?.takeIf { it.isNotEmpty() }
        val isImage = rawImageBytes != null
        if (!isImage && config.text.isBlank()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            val totalPages = doc.numberOfPages
            if (totalPages <= 0) return@editDocument false
            val targetIndices = (0 until totalPages).filter { idx ->
                config.pageIndices == null || idx in config.pageIndices
            }
            if (targetIndices.isEmpty()) return@editDocument false

            val clampedOpacity = config.opacity.coerceIn(0.05f, 1.0f)
            val sharedImageXObject: PDImageXObject? = if (rawImageBytes != null) {
                val safeBytes = downscaleWatermarkImageBytes(rawImageBytes)
                runCatching {
                    PDImageXObject.createFromByteArray(doc, safeBytes, "watermark_logo")
                }.getOrNull() ?: return@editDocument false
            } else {
                null
            }
            val imageScale = config.imageScale.coerceIn(0.15f, 0.85f)

            for (pageIndex in targetIndices) {
                ensureActive()
                val page = doc.getPage(pageIndex)
                val pageW = page.cropBox.width
                val pageH = page.cropBox.height
                val cropX = page.cropBox.lowerLeftX
                val cropY = page.cropBox.lowerLeftY
                val cx = cropX + pageW / 2f
                val cy = cropY + pageH / 2f

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.saveGraphicsState()
                    val gState = PDExtendedGraphicsState()
                    gState.nonStrokingAlphaConstant = clampedOpacity
                    cs.setGraphicsStateParameters(gState)

                    if (sharedImageXObject != null) {
                        val imgW = sharedImageXObject.width.coerceAtLeast(1).toFloat()
                        val imgH = sharedImageXObject.height.coerceAtLeast(1).toFloat()
                        val aspect = imgH / imgW
                        var drawW = pageW * imageScale
                        var drawH = drawW * aspect
                        val maxH = pageH * 0.85f
                        if (drawH > maxH) {
                            drawH = maxH
                            drawW = drawH / aspect
                        }
                        if (config.diagonal) {
                            val angle = Math.toRadians(45.0)
                            val cosA = cos(angle).toFloat()
                            val sinA = sin(angle).toFloat()
                            // Translate to center, rotate 45 deg, then draw image centered at (-drawW/2, -drawH/2)
                            val tx = cx - (drawW / 2f) * cosA + (drawH / 2f) * sinA
                            val ty = cy - (drawW / 2f) * sinA - (drawH / 2f) * cosA
                            cs.transform(Matrix(cosA, sinA, -sinA, cosA, tx, ty))
                            cs.drawImage(sharedImageXObject, 0f, 0f, drawW, drawH)
                        } else {
                            cs.drawImage(sharedImageXObject, cx - drawW / 2f, cy - drawH / 2f, drawW, drawH)
                        }
                    } else {
                        val r = ((config.colorArgb shr 16) and 0xFF) / 255f
                        val g = ((config.colorArgb shr 8) and 0xFF) / 255f
                        val b = (config.colorArgb and 0xFF) / 255f
                        cs.setNonStrokingColor(r, g, b)

                        runCatching {
                            val fontSize = config.fontSize
                            val font = PDType1Font.HELVETICA_BOLD
                            val sanitizedText = sanitizePdfWinAnsiText(config.text)
                            if (sanitizedText.isNotEmpty()) {
                                val textW = font.getStringWidth(sanitizedText) / 1000f * fontSize
                                cs.beginText()
                                cs.setFont(font, fontSize)

                                if (config.diagonal) {
                                    val angle = Math.toRadians(45.0)
                                    val cosA = cos(angle).toFloat()
                                    val sinA = sin(angle).toFloat()
                                    val tx = cx - (textW / 2f) * cosA
                                    val ty = cy - (textW / 2f) * sinA
                                    cs.setTextMatrix(Matrix(cosA, sinA, -sinA, cosA, tx, ty))
                                } else {
                                    cs.newLineAtOffset(cx - textW / 2f, cy)
                                }
                                cs.showText(sanitizedText)
                                cs.endText()
                            }
                        }
                    }
                    cs.restoreGraphicsState()
                }
            }
            true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Page Tree Operations (Organize)
    // ---------------------------------------------------------------------------------------------

    fun insertBlankPage(file: File, atIndex: Int): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val newPage = PDPage(PDRectangle.A4)
            if (atIndex in 0 until doc.numberOfPages) {
                doc.pages.insertBefore(newPage, doc.getPage(atIndex))
            } else {
                doc.addPage(newPage)
            }
            true
        }
    }

    fun insertPagesFromPdf(
        targetFile: File,
        sourceFile: File,
        sourcePageIndices: List<Int>,
        atIndex: Int,
        sourcePassword: String? = null,
    ): Boolean {
        if (!sourceFile.exists() || sourcePageIndices.isEmpty()) return false
        // Keep srcDoc open until after targetDoc.save() completes inside editDocument(),
        // because PDFBox importPage() lazily reads source COSStreams during save.
        return PdfBoxMemory.withDocument(sourceFile, sourcePassword, false) { srcDoc ->
            val validIndices = sourcePageIndices.filter { it in 0 until srcDoc.numberOfPages }
            if (validIndices.isEmpty()) return@withDocument false
            PdfBoxMemory.editDocument(targetFile) { targetDoc ->
                val anchor = if (atIndex in 0 until targetDoc.numberOfPages) targetDoc.getPage(atIndex) else null
                for (srcIdx in validIndices) {
                    val imported = targetDoc.importPage(srcDoc.getPage(srcIdx))
                    if (anchor != null) {
                        targetDoc.pages.remove(imported)
                        targetDoc.pages.insertBefore(imported, anchor)
                    }
                }
                true
            }
        }
    }

    fun insertImagesAsPagesCount(
        targetFile: File,
        imageBytesList: List<ByteArray>,
        atIndex: Int,
    ): Int {
        if (imageBytesList.isEmpty()) return 0
        var insertedCount = 0
        val saved = PdfBoxMemory.editDocument(targetFile) { doc ->
            val anchor = if (atIndex in 0 until doc.numberOfPages) doc.getPage(atIndex) else null
            insertedCount = 0
            for ((idx, bytes) in imageBytesList.withIndex()) {
                val pdImage = runCatching {
                    PDImageXObject.createFromByteArray(doc, bytes, "inserted_image_$idx")
                }.getOrNull() ?: continue
                val imgW = pdImage.width.coerceAtLeast(1).toFloat()
                val imgH = pdImage.height.coerceAtLeast(1).toFloat()
                val pageRect = if (imgW > imgH) {
                    PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
                } else {
                    PDRectangle.A4
                }
                val newPage = PDPage(pageRect)
                if (anchor != null) {
                    doc.pages.insertBefore(newPage, anchor)
                } else {
                    doc.addPage(newPage)
                }
                val margin = 18f
                val availW = (pageRect.width - margin * 2f).coerceAtLeast(1f)
                val availH = (pageRect.height - margin * 2f).coerceAtLeast(1f)
                val scale = minOf(availW / imgW, availH / imgH)
                val drawW = imgW * scale
                val drawH = imgH * scale
                val drawX = (pageRect.width - drawW) / 2f
                val drawY = (pageRect.height - drawH) / 2f
                PDPageContentStream(doc, newPage).use { cs ->
                    cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
                }
                insertedCount += 1
            }
            insertedCount > 0
        }
        return if (saved) insertedCount else 0
    }

    fun duplicatePage(file: File, pageIndex: Int): Boolean =
        PdfBoxPageOps.duplicatePage(file, pageIndex)

    fun duplicatePages(file: File, pageIndices: Collection<Int>): Boolean =
        PdfBoxPageOps.duplicatePages(file, pageIndices)

    fun rotatePage(file: File, pageIndex: Int, degrees: Int): Boolean =
        PdfBoxPageOps.rotatePage(file, pageIndex, degrees)

    fun rotatePages(file: File, pageIndices: Collection<Int>, degrees: Int): Boolean =
        PdfBoxPageOps.rotatePages(file, pageIndices, degrees)

    fun deletePage(file: File, pageIndex: Int): Boolean =
        PdfBoxPageOps.deletePage(file, pageIndex)

    fun deletePages(file: File, pageIndices: Collection<Int>): Boolean =
        PdfBoxPageOps.deletePages(file, pageIndices)

    fun reorderPages(file: File, newOrder: List<Int>): Boolean =
        PdfBoxPageOps.reorderPages(file, newOrder)

    private fun createScratchDir(prefix: String, fallbackDir: File?): File {
        val base = System.getProperty("java.io.tmpdir")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.exists() || it.mkdirs() }
            ?: fallbackDir
            ?: File(".")
        return File(base, ".tmp_${prefix}_scratch_${UUID.randomUUID()}").apply { mkdirs() }
    }

    fun splitDocument(
        file: File,
        splitRanges: List<IntRange>,
        outputDirectory: File,
        password: String? = null,
        ensureActive: () -> Unit = {},
    ): List<File> {
        val result = mutableListOf<File>()
        runCatching { outputDirectory.mkdirs() }
        val scratchDir = createScratchDir("split", outputDirectory)
        try {
            PdfBoxMemory.load(file, password = password, tempDir = scratchDir).use { source ->
                for ((idx, range) in splitRanges.withIndex()) {
                    ensureActive()
                    PdfBoxMemory.createDocument(tempDir = scratchDir).use { subDoc ->
                        for (p in range) {
                            ensureActive()
                            if (p in 0 until source.numberOfPages) {
                                subDoc.importPage(source.getPage(p))
                            }
                        }
                        ensureActive()
                        if (subDoc.numberOfPages > 0) {
                            val out = File(outputDirectory, "${file.nameWithoutExtension}_part_${idx + 1}.pdf")
                            subDoc.save(out)
                            result.add(out)
                        }
                    }
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            result.forEach { partial -> runCatching { partial.delete() } }
            result.clear()
            throw ce
        } catch (e: Exception) {
            android.util.Log.w("PdfDocumentOperations", "Split document failed", e)
        } finally {
            runCatching { scratchDir.deleteRecursively() }
        }
        return result
    }

    fun extractPages(
        file: File,
        pageIndices: List<Int>,
        destination: File,
        password: String? = null,
        ensureActive: () -> Unit = {},
    ): Boolean {
        if (pageIndices.isEmpty()) return false
        val scratchDir = createScratchDir("extract", destination.parentFile ?: file.parentFile)
        return try {
            PdfBoxMemory.load(file, password = password, tempDir = scratchDir).use { source ->
                PdfBoxMemory.createDocument(tempDir = scratchDir).use { output ->
                    pageIndices.sorted().forEach { idx ->
                        ensureActive()
                        if (idx in 0 until source.numberOfPages) {
                            output.importPage(source.getPage(idx))
                        }
                    }
                    ensureActive()
                    if (output.numberOfPages > 0) {
                        output.save(destination)
                        true
                    } else {
                        false
                    }
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { destination.delete() }
            throw ce
        } catch (e: Exception) {
            android.util.Log.w("PdfDocumentOperations", "Extract pages failed", e)
            false
        } finally {
            runCatching { scratchDir.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Metadata properties
    // ---------------------------------------------------------------------------------------------

    fun getMetadata(file: File): DocumentMetadata {
        return PdfBoxMemory.withDocument(file, DocumentMetadata()) { doc ->
            getMetadata(doc)
        }
    }

    fun getMetadata(doc: PDDocument): DocumentMetadata {
        val info = doc.documentInformation
        return DocumentMetadata(
            title = info.title ?: "",
            author = info.author ?: "",
            subject = info.subject ?: "",
            keywords = info.keywords ?: "",
            creator = info.creator ?: "",
            producer = info.producer ?: "",
        )
    }

    fun updateMetadata(file: File, meta: DocumentMetadata): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val info = doc.documentInformation
            info.title = meta.title
            info.author = meta.author
            info.subject = meta.subject
            info.keywords = meta.keywords
            if (meta.creator.isNotBlank()) info.creator = meta.creator
            info.modificationDate = Calendar.getInstance()
            true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Conversion & Flattening
    // ---------------------------------------------------------------------------------------------

    data class FlattenResult(
        val success: Boolean,
        val flattenedAcroFormFields: Int = 0,
        val flattenedAnnotations: Int = 0,
        val preservedAnnotations: Int = 0,
    ) {
        val totalFlattened: Int
            get() = flattenedAcroFormFields + flattenedAnnotations
    }

    fun flattenDocumentDetailed(
        file: File,
        ensureActive: () -> Unit = {},
    ): FlattenResult {
        var flattenedForms = 0
        var flattenedAnnots = 0
        var preservedAnnots = 0

        val ok = PdfBoxMemory.editDocument(file) { doc ->
            ensureActive()
            // 1. Flatten AcroForm fields first so widget appearances are baked into page content
            val acroForm = doc.documentCatalog.getAcroForm(null) ?: doc.documentCatalog.acroForm
            if (acroForm != null && acroForm.fields.isNotEmpty()) {
                val fieldCount = runCatching {
                    acroForm.fieldTree.asSequence()
                        .filterIsInstance<PDTerminalField>()
                        .count()
                        .coerceAtLeast(acroForm.fields.size)
                }.getOrDefault(acroForm.fields.size)
                val formFlattened = runCatching {
                    acroForm.flatten()
                    true
                }.getOrDefault(false)
                if (formFlattened) {
                    flattenedForms = fieldCount
                }
            }

            // 2. Flatten remaining visible annotations per page into static vector content
            doc.pages.forEachIndexed { pageIndex, page ->
                ensureActive()
                val allAnnotations = page.annotations.toList()
                if (allAnnotations.isEmpty()) return@forEachIndexed

                val crop = page.cropBox ?: page.mediaBox
                val pageRotation = ((page.rotation % 360) + 360) % 360
                val popups = mutableListOf<PDAnnotation>()
                val retained = mutableListOf<PDAnnotation>()
                val retainedCosObjects = mutableSetOf<COSBase>()
                val drawTasks = mutableListOf<Pair<PDAnnotation, (PDPageContentStream) -> Boolean>>()

                for ((annotIdx, annot) in allAnnotations.withIndex()) {
                    val subtype = annot.cosObject.getNameAsString(COSName.SUBTYPE)
                    if (annot is PDAnnotationPopup || subtype == PDAnnotationPopup.SUB_TYPE) {
                        popups.add(annot)
                        continue
                    }

                    // Always preserve hyperlinks so clickable document links stay active
                    if (annot is PDAnnotationLink || subtype == PDAnnotationLink.SUB_TYPE) {
                        retained.add(annot)
                        retainedCosObjects.add(annot.cosObject)
                        preservedAnnots++
                        continue
                    }

                    // Hidden / non-visible annotations are dropped without drawing
                    if (annot.isHidden || annot.isNoView || annot.isInvisible) {
                        continue
                    }

                    // Primary path: bake normal appearance stream as a Form XObject
                    val appStream = runCatching { annot.normalAppearanceStream }.getOrNull()
                    val rect = annot.rectangle
                    if (appStream != null && appStream.cosObject.length > 0L && rect != null) {
                        val placement = computeAppearancePlacementMatrix(appStream, rect)
                        if (placement != null) {
                            drawTasks.add(
                                annot to { cs ->
                                    drawAppearanceStream(cs, appStream, placement)
                                },
                            )
                            continue
                        }
                    }

                    // Synthesize fallback /AP stream for third-party /FreeText annotations lacking /AP
                    if (subtype == "FreeText" && rect != null && crop != null) {
                        val parsed = runCatching {
                            parseFreeTextAnnotation(annot, pageIndex, annotIdx, crop, pageRotation)
                        }.getOrNull()
                        if (parsed != null) {
                            val synthStream = runCatching {
                                buildFreeTextAppearanceStream(
                                    doc = doc,
                                    freeText = parsed,
                                    visualW = parsed.width,
                                    visualH = parsed.height,
                                    bboxW = rect.width.coerceAtLeast(1f),
                                    bboxH = rect.height.coerceAtLeast(1f),
                                    rotDeg = parsed.rotationDegrees,
                                    pageRotation = pageRotation,
                                )
                            }.getOrNull()
                            val placement = synthStream?.let { computeAppearancePlacementMatrix(it, rect) }
                            if (synthStream != null && placement != null) {
                                drawTasks.add(
                                    annot to { cs ->
                                        drawAppearanceStream(cs, synthStream, placement)
                                    },
                                )
                                continue
                            }
                        }
                    }

                    // Fallback path: synthesize vector drawing for third-party markups lacking /AP
                    if (canSynthesizeFallbackVector(annot, subtype)) {
                        drawTasks.add(
                            annot to { cs ->
                                drawFallbackMarkupVector(cs, annot, subtype)
                            },
                        )
                        continue
                    }

                    // Unrenderable / unsupported annotation without /AP: retain rather than delete
                    retained.add(annot)
                    retainedCosObjects.add(annot.cosObject)
                    preservedAnnots++
                }

                if (drawTasks.isNotEmpty()) {
                    if (page.resources == null) {
                        page.resources = PDResources()
                    }
                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true,
                    ).use { cs ->
                        for ((annot, drawOp) in drawTasks) {
                            val drawn = runCatching {
                                cs.saveGraphicsState()
                                try {
                                    drawOp(cs)
                                } finally {
                                    cs.restoreGraphicsState()
                                }
                            }.getOrDefault(false)
                            if (drawn) {
                                flattenedAnnots++
                            } else {
                                retained.add(annot)
                                retainedCosObjects.add(annot.cosObject)
                                preservedAnnots++
                            }
                        }
                    }
                }

                // Retain popups only if their parent annotation was retained
                for (popup in popups) {
                    val parentObj = popup.cosObject.getDictionaryObject(COSName.PARENT)
                    if (parentObj != null && retainedCosObjects.contains(parentObj)) {
                        retained.add(popup)
                        retainedCosObjects.add(popup.cosObject)
                    }
                }

                page.annotations = retained
            }
            true
        }

        return FlattenResult(
            success = ok,
            flattenedAcroFormFields = if (ok) flattenedForms else 0,
            flattenedAnnotations = if (ok) flattenedAnnots else 0,
            preservedAnnotations = if (ok) preservedAnnots else 0,
        )
    }

    internal fun computeAppearancePlacementMatrix(
        appStream: PDAppearanceStream,
        annotRect: PDRectangle,
    ): Matrix? {
        val rectMinX = min(annotRect.lowerLeftX, annotRect.upperRightX)
        val rectMinY = min(annotRect.lowerLeftY, annotRect.upperRightY)
        val rectW = abs(annotRect.upperRightX - annotRect.lowerLeftX)
        val rectH = abs(annotRect.upperRightY - annotRect.lowerLeftY)
        if (rectW <= 0f || rectH <= 0f) return null

        val bBox = appStream.bBox ?: PDRectangle(0f, 0f, rectW, rectH)
        if (abs(bBox.width) <= 0f || abs(bBox.height) <= 0f) return null

        val appMatrix = appStream.matrix ?: Matrix()
        val c0 = appMatrix.transformPoint(bBox.lowerLeftX, bBox.lowerLeftY)
        val c1 = appMatrix.transformPoint(bBox.upperRightX, bBox.lowerLeftY)
        val c2 = appMatrix.transformPoint(bBox.upperRightX, bBox.upperRightY)
        val c3 = appMatrix.transformPoint(bBox.lowerLeftX, bBox.upperRightY)

        val tMinX = minOf(c0.x, c1.x, c2.x, c3.x)
        val tMaxX = maxOf(c0.x, c1.x, c2.x, c3.x)
        val tMinY = minOf(c0.y, c1.y, c2.y, c3.y)
        val tMaxY = maxOf(c0.y, c1.y, c2.y, c3.y)
        val tW = tMaxX - tMinX
        val tH = tMaxY - tMinY
        if (tW <= 1e-4f || tH <= 1e-4f) return null

        val sx = rectW / tW
        val sy = rectH / tH
        val tx = rectMinX - tMinX * sx
        val ty = rectMinY - tMinY * sy
        if (!sx.isFinite() || !sy.isFinite() || !tx.isFinite() || !ty.isFinite()) return null

        return Matrix(sx, 0f, 0f, sy, tx, ty)
    }

    private fun drawAppearanceStream(
        cs: PDPageContentStream,
        appStream: PDAppearanceStream,
        placement: Matrix,
    ): Boolean {
        val form = PDFormXObject(appStream.cosObject)
        form.cosObject.setName(COSName.TYPE, COSName.XOBJECT.name)
        form.cosObject.setName(COSName.SUBTYPE, COSName.FORM.name)
        if (form.resources == null) {
            form.resources = PDResources()
        }
        cs.transform(placement)
        cs.drawForm(form)
        return true
    }

    private fun canSynthesizeFallbackVector(annot: PDAnnotation, subtype: String?): Boolean {
        val rect = annot.rectangle
        val hasValidRect = rect != null && abs(rect.width) > 0.5f && abs(rect.height) > 0.5f
        return when (subtype) {
            PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT,
            PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE,
            PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT,
            PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY,
            -> {
                val quads = (annot as? PDAnnotationTextMarkup)?.quadPoints
                (quads != null && quads.size >= 8) || hasValidRect
            }
            PDAnnotationSquareCircle.SUB_TYPE_SQUARE,
            PDAnnotationSquareCircle.SUB_TYPE_CIRCLE,
            -> hasValidRect
            PDAnnotationLine.SUB_TYPE -> {
                val line = (annot as? PDAnnotationLine)?.line
                line != null && line.size >= 4
            }
            PDAnnotationMarkup.SUB_TYPE_INK -> {
                val inkList = (annot as? PDAnnotationMarkup)?.inkList
                inkList != null && inkList.any { it.size >= 4 }
            }
            else -> false
        }
    }

    private fun resolveRgbComponents(color: PDColor?, defaultRgb: FloatArray): FloatArray {
        val comps = color?.components ?: return defaultRgb
        return when (comps.size) {
            1 -> {
                val g = comps[0].coerceIn(0f, 1f)
                floatArrayOf(g, g, g)
            }
            3 -> floatArrayOf(
                comps[0].coerceIn(0f, 1f),
                comps[1].coerceIn(0f, 1f),
                comps[2].coerceIn(0f, 1f),
            )
            4 -> {
                val c = comps[0].coerceIn(0f, 1f)
                val m = comps[1].coerceIn(0f, 1f)
                val y = comps[2].coerceIn(0f, 1f)
                val k = comps[3].coerceIn(0f, 1f)
                floatArrayOf(
                    (1f - c) * (1f - k),
                    (1f - m) * (1f - k),
                    (1f - y) * (1f - k),
                )
            }
            else -> defaultRgb
        }
    }

    private fun drawFallbackMarkupVector(
        cs: PDPageContentStream,
        annot: PDAnnotation,
        subtype: String?,
    ): Boolean {
        val markup = annot as? PDAnnotationMarkup
        val rawOpacity = markup?.constantOpacity?.takeIf { it.isFinite() && it > 0f }

        when (subtype) {
            PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT,
            PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE,
            PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT,
            PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY,
            -> {
                val defaultRgb = if (subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT) {
                    floatArrayOf(1f, 0.92f, 0.23f)
                } else {
                    floatArrayOf(0.85f, 0.15f, 0.15f)
                }
                val rgb = resolveRgbComponents(annot.color, defaultRgb)
                val quads = (annot as? PDAnnotationTextMarkup)?.quadPoints
                val boxes = mutableListOf<FloatArray>()
                if (quads != null && quads.size >= 8) {
                    var i = 0
                    while (i + 7 < quads.size) {
                        val xs = floatArrayOf(quads[i], quads[i + 2], quads[i + 4], quads[i + 6])
                        val ys = floatArrayOf(quads[i + 1], quads[i + 3], quads[i + 5], quads[i + 7])
                        val minX = xs.minOrNull() ?: 0f
                        val maxX = xs.maxOrNull() ?: 0f
                        val minY = ys.minOrNull() ?: 0f
                        val maxY = ys.maxOrNull() ?: 0f
                        if (maxX > minX && maxY > minY) {
                            boxes.add(floatArrayOf(minX, minY, maxX - minX, maxY - minY))
                        }
                        i += 8
                    }
                }
                if (boxes.isEmpty()) {
                    val r = annot.rectangle ?: return false
                    val minX = min(r.lowerLeftX, r.upperRightX)
                    val minY = min(r.lowerLeftY, r.upperRightY)
                    val w = abs(r.upperRightX - r.lowerLeftX)
                    val h = abs(r.upperRightY - r.lowerLeftY)
                    if (w <= 0.5f || h <= 0.5f) return false
                    boxes.add(floatArrayOf(minX, minY, w, h))
                }

                when (subtype) {
                    PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT -> {
                        val alpha = (rawOpacity ?: 0.4f).coerceIn(0.08f, 0.85f)
                        val gState = PDExtendedGraphicsState()
                        gState.nonStrokingAlphaConstant = alpha
                        gState.cosObject.setName(COSName.BM, "Multiply")
                        cs.setGraphicsStateParameters(gState)
                        cs.setNonStrokingColor(rgb[0], rgb[1], rgb[2])
                        boxes.forEach { b ->
                            cs.addRect(b[0], b[1], b[2], b[3])
                            cs.fill()
                        }
                    }
                    PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE -> {
                        cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                        cs.setLineWidth(1.5f)
                        cs.setLineCapStyle(1)
                        boxes.forEach { b ->
                            val y = b[1] + 1.5f
                            cs.moveTo(b[0], y)
                            cs.lineTo(b[0] + b[2], y)
                            cs.stroke()
                        }
                    }
                    PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT -> {
                        cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                        cs.setLineWidth(1.5f)
                        cs.setLineCapStyle(1)
                        boxes.forEach { b ->
                            val y = b[1] + b[3] * 0.48f
                            cs.moveTo(b[0], y)
                            cs.lineTo(b[0] + b[2], y)
                            cs.stroke()
                        }
                    }
                    PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY -> {
                        cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                        cs.setLineWidth(1.2f)
                        boxes.forEach { b ->
                            val waveW = 4f
                            val waveH = 2f
                            var currX = b[0]
                            val endX = b[0] + b[2]
                            val baseY = b[1] + 2f
                            var up = true
                            cs.moveTo(currX, baseY)
                            while (currX < endX) {
                                val nextX = min(currX + waveW, endX)
                                val nextY = if (up) baseY + waveH else baseY - waveH
                                cs.lineTo(nextX, nextY)
                                currX = nextX
                                up = !up
                            }
                            cs.stroke()
                        }
                    }
                }
                return true
            }
            PDAnnotationSquareCircle.SUB_TYPE_SQUARE,
            PDAnnotationSquareCircle.SUB_TYPE_CIRCLE,
            -> {
                val r = annot.rectangle ?: return false
                val minX = min(r.lowerLeftX, r.upperRightX)
                val minY = min(r.lowerLeftY, r.upperRightY)
                val w = abs(r.upperRightX - r.lowerLeftX)
                val h = abs(r.upperRightY - r.lowerLeftY)
                if (w <= 0.5f || h <= 0.5f) return false

                val strokeRgb = resolveRgbComponents(annot.color, floatArrayOf(0.11f, 0.31f, 0.85f))
                val fillColor = (annot as? PDAnnotationSquareCircle)?.interiorColor
                val strokeW = (markup?.borderStyle?.width ?: 1.5f).coerceIn(0.5f, 24f)
                cs.setStrokingColor(strokeRgb[0], strokeRgb[1], strokeRgb[2])
                cs.setLineWidth(strokeW)
                if (fillColor != null) {
                    val fillRgb = resolveRgbComponents(fillColor, strokeRgb)
                    cs.setNonStrokingColor(fillRgb[0], fillRgb[1], fillRgb[2])
                }
                if (subtype == PDAnnotationSquareCircle.SUB_TYPE_SQUARE) {
                    cs.addRect(minX, minY, w, h)
                } else {
                    drawEllipse(cs, minX + w / 2f, minY + h / 2f, w / 2f, h / 2f)
                }
                if (fillColor != null) cs.fillAndStroke() else cs.stroke()
                return true
            }
            PDAnnotationLine.SUB_TYPE -> {
                val line = (annot as? PDAnnotationLine)?.line ?: return false
                if (line.size < 4) return false
                val rgb = resolveRgbComponents(annot.color, floatArrayOf(0.11f, 0.31f, 0.85f))
                val strokeW = (markup?.borderStyle?.width ?: 1.5f).coerceIn(0.5f, 24f)
                cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                cs.setLineWidth(strokeW)
                cs.setLineCapStyle(1)
                cs.moveTo(line[0], line[1])
                cs.lineTo(line[2], line[3])
                cs.stroke()
                return true
            }
            PDAnnotationMarkup.SUB_TYPE_INK -> {
                val inkList = markup?.inkList ?: return false
                val validPaths = inkList.filter { it.size >= 4 }
                if (validPaths.isEmpty()) return false
                val rgb = resolveRgbComponents(annot.color, floatArrayOf(0.11f, 0.31f, 0.85f))
                val strokeW = (markup.borderStyle?.width ?: 2f).coerceIn(0.5f, 24f)
                val alpha = (rawOpacity ?: 1f).coerceIn(0.05f, 1f)
                if (alpha < 0.99f) {
                    val gState = PDExtendedGraphicsState()
                    gState.strokingAlphaConstant = alpha
                    cs.setGraphicsStateParameters(gState)
                }
                cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                cs.setLineWidth(strokeW)
                cs.setLineCapStyle(1)
                cs.setLineJoinStyle(1)
                validPaths.forEach { pts ->
                    cs.moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 1 < pts.size) {
                        cs.lineTo(pts[i], pts[i + 1])
                        i += 2
                    }
                    cs.stroke()
                }
                return true
            }
            else -> return false
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Page Cropping & Rotate Utilities
    // ---------------------------------------------------------------------------------------------

    data class CropBoxFractions(
        val leftFrac: Float,
        val topFrac: Float,
        val rightFrac: Float,
        val bottomFrac: Float,
    )

    fun cropPagesPerPage(
        file: File,
        cropBoxesByPage: Map<Int, CropBoxFractions>,
        ensureActive: () -> Unit = {},
    ): Boolean {
        val effective = cropBoxesByPage.mapNotNull { (pageIndex, box) ->
            val clampedLeft = box.leftFrac.coerceIn(0f, 0.95f)
            val clampedTop = box.topFrac.coerceIn(0f, 0.95f)
            val clampedRight = box.rightFrac.coerceIn(clampedLeft + 0.05f, 1f)
            val clampedBottom = box.bottomFrac.coerceIn(clampedTop + 0.05f, 1f)
            if (clampedLeft <= 0.0005f && clampedTop <= 0.0005f && clampedRight >= 0.9995f && clampedBottom >= 0.9995f) {
                null
            } else {
                pageIndex to CropBoxFractions(clampedLeft, clampedTop, clampedRight, clampedBottom)
            }
        }.toMap()
        if (effective.isEmpty()) return true
        return PdfBoxMemory.editDocument(file) { doc ->
            val count = doc.numberOfPages
            for ((i, box) in effective) {
                ensureActive()
                if (i !in 0 until count) continue
                val page = doc.getPage(i)
                val baseBox = page.cropBox ?: page.mediaBox
                page.cropBox = computeCroppedPdfBox(
                    baseBox = baseBox,
                    rotationDegrees = page.rotation,
                    leftFrac = box.leftFrac,
                    topFrac = box.topFrac,
                    rightFrac = box.rightFrac,
                    bottomFrac = box.bottomFrac,
                )
            }
            true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Pattern and keyword redaction
    // ---------------------------------------------------------------------------------------------

    fun extractRedactionTextBlocks(file: File): List<com.mattar.app.model.PdfTextBlock> =
        textBackend?.let { rb ->
            runCatching { rb.extractDocumentTextBlocksIsolated(file, readingOrder = true).blocks }.getOrNull()
        }.orEmpty()

    fun findPatternMatches(
        file: File,
        regexes: List<Regex>,
        customQuery: String = "",
    ): List<Pair<Int, RectF>> =
        findPatternMatchDetails(file, regexes, customQuery).map { it.pageIndex to it.boundsPt }

    fun findPatternMatchDetails(
        file: File,
        regexes: List<Regex>,
        customQuery: String = "",
    ): List<PatternMatchDetail> {
        if (regexes.isEmpty() && customQuery.trim().isEmpty()) return emptyList()
        return findPatternMatchDetails(
            blocks = extractRedactionTextBlocks(file),
            regexes = regexes,
            customQuery = customQuery,
        )
    }

    private data class PageLineEntry(
        val block: com.mattar.app.model.PdfTextBlock,
        val line: com.mattar.app.model.PdfTextLine,
    )

    private fun computeVerticalClamps(
        pageLines: List<PageLineEntry>,
    ): IdentityHashMap<com.mattar.app.model.PdfTextLine, Pair<Float, Float>> {
        val clamps = IdentityHashMap<com.mattar.app.model.PdfTextLine, Pair<Float, Float>>(pageLines.size)
        val horizontal = ArrayList<Triple<com.mattar.app.model.PdfTextLine, Float, Float>>(pageLines.size)
        var maxPageFontH = 1f
        for (entry in pageLines) {
            val rotMod = ((entry.block.rotationDegrees % 180f) + 180f) % 180f
            if (rotMod > 20f && rotMod < 160f) continue
            val fontH = entry.line.fontSizePt.takeIf { it > 0.5f } ?: entry.block.fontSize.coerceAtLeast(1f)
            if (fontH > maxPageFontH) maxPageFontH = fontH
            horizontal.add(Triple(entry.line, entry.line.baselinePt, fontH))
        }
        horizontal.sortBy { it.second }
        val n = horizontal.size
        val windowMax = maxPageFontH * 1.1f
        for (i in 0 until n) {
            val (line, baseline, fontH) = horizontal[i]
            var minTop = Float.NEGATIVE_INFINITY
            var maxBottom = Float.POSITIVE_INFINITY
            var j = i - 1
            while (j >= 0) {
                val (other, otherBase, otherFontH) = horizontal[j]
                val absDy = baseline - otherBase
                if (absDy > windowMax) break
                val maxH = max(fontH, otherFontH)
                if (absDy > 0.5f && absDy <= maxH * 1.1f &&
                    min(line.bounds.right, other.bounds.right) > max(line.bounds.left, other.bounds.left)
                ) {
                    val mid = (baseline + otherBase) * 0.5f
                    if (mid > minTop) minTop = mid
                }
                j--
            }
            var k = i + 1
            while (k < n) {
                val (other, otherBase, otherFontH) = horizontal[k]
                val absDy = otherBase - baseline
                if (absDy > windowMax) break
                val maxH = max(fontH, otherFontH)
                if (absDy > 0.5f && absDy <= maxH * 1.1f &&
                    min(line.bounds.right, other.bounds.right) > max(line.bounds.left, other.bounds.left)
                ) {
                    val mid = (baseline + otherBase) * 0.5f
                    if (mid < maxBottom) maxBottom = mid
                }
                k++
            }
            if (minTop.isFinite() || maxBottom.isFinite()) {
                clamps[line] = minTop to maxBottom
            }
        }
        return clamps
    }

    fun findPatternMatchDetails(
        blocks: List<com.mattar.app.model.PdfTextBlock>,
        regexes: List<Regex>,
        customQuery: String = "",
    ): List<PatternMatchDetail> {
        val activeRegexes = regexes.toMutableList()
        if (customQuery.trim().isNotEmpty()) {
            runCatching {
                activeRegexes.add(Regex(Regex.escape(customQuery.trim()), RegexOption.IGNORE_CASE))
            }
        }
        if (activeRegexes.isEmpty() || blocks.isEmpty()) return emptyList()

        val linesByPage = HashMap<Int, MutableList<PageLineEntry>>()
        for (block in blocks) {
            val lines = if (block.lines.isNotEmpty()) {
                block.lines
            } else {
                listOf(
                    com.mattar.app.model.PdfTextLine(
                        lineIndex = 0,
                        text = block.text,
                        bounds = RectF(block.x, block.y, block.x + block.width, block.y + block.height),
                        baselinePt = block.y + block.height * 0.8f,
                        fontSizePt = block.fontSize,
                    ),
                )
            }
            val pageList = linesByPage.getOrPut(block.pageIndex) { ArrayList() }
            for (line in lines) {
                pageList.add(PageLineEntry(block, line))
            }
        }

        val matches = mutableListOf<PatternMatchDetail>()
        for ((pageIndex, pageLines) in linesByPage) {
            val clamps = computeVerticalClamps(pageLines)
            for (entry in pageLines) {
                val line = entry.line
                val text = line.text
                if (text.isBlank()) continue
                val charBoxes = line.charBounds.takeIf { it.size == text.length }
                val verticalClamp = clamps[line]
                for (rx in activeRegexes) {
                    for (m in rx.findAll(text)) {
                        val range = m.range
                        if (range.isEmpty()) continue
                        var startIdx = range.first.coerceIn(0, text.length - 1)
                        var endIdx = range.last.coerceIn(startIdx, text.length - 1)
                        while (startIdx < endIdx && text[startIdx].isWhitespace()) startIdx++
                        while (endIdx > startIdx && text[endIdx].isWhitespace()) endIdx--

                        val rawBox = if (charBoxes != null) {
                            var minL = Float.POSITIVE_INFINITY
                            var minT = Float.POSITIVE_INFINITY
                            var maxR = Float.NEGATIVE_INFINITY
                            var maxB = Float.NEGATIVE_INFINITY
                            for (i in startIdx..endIdx) {
                                val cb = charBoxes[i]
                                if (cb.right <= cb.left && cb.bottom <= cb.top) continue
                                if (cb.left < minL) minL = cb.left
                                if (cb.top < minT) minT = cb.top
                                if (cb.right > maxR) maxR = cb.right
                                if (cb.bottom > maxB) maxB = cb.bottom
                            }
                            if (minL.isFinite() && minT.isFinite() && maxR.isFinite() && maxB.isFinite()) {
                                RectF(minL, minT, maxR, maxB)
                            } else {
                                null
                            }
                        } else {
                            null
                        } ?: run {
                            val len = text.length.coerceAtLeast(1).toFloat()
                            val x0 = line.bounds.left + (startIdx / len) * line.bounds.width()
                            val x1 = line.bounds.left + ((endIdx + 1) / len) * line.bounds.width()
                            RectF(x0, line.bounds.top, x1, line.bounds.bottom)
                        }

                        val box = if (verticalClamp != null) {
                            val (minTop, maxBottom) = verticalClamp
                            val clampedTop = if (minTop.isFinite()) max(rawBox.top, minTop) else rawBox.top
                            val clampedBottom = if (maxBottom.isFinite()) min(rawBox.bottom, maxBottom) else rawBox.bottom
                            if (clampedBottom - clampedTop >= 0.5f) {
                                RectF(rawBox.left, clampedTop, rawBox.right, clampedBottom)
                            } else {
                                rawBox
                            }
                        } else {
                            rawBox
                        }

                        matches.add(
                            PatternMatchDetail(
                                pageIndex = pageIndex,
                                matchedText = m.value.trim(),
                                boundsPt = box,
                            ),
                        )
                    }
                }
            }
        }
        return matches
    }

    fun renderPagePreview(
        file: File,
        pageIndex: Int = 0,
        scale: Float = 0.75f,
        password: String? = null,
    ): PagePreviewResult? {
        return runCatching {
            PdfPageRasterizer.open(
                context = context,
                file = file,
                password = password,
                backendOverride = rasterizerBackendOverride,
                maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
                maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
                maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
            ).use { rasterizer ->
                if (pageIndex !in 0 until rasterizer.pageCount) return@use null
                val info = rasterizer.readPageInfo(pageIndex)
                val bitmap = rasterizer.renderPageAtScale(
                    pageIndex = pageIndex,
                    requestedScale = scale,
                    maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
                    maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
                    maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
                ) ?: return@use null
                PagePreviewResult(
                    bitmap = bitmap,
                    widthPt = info.widthPt,
                    heightPt = info.heightPt,
                )
            }
        }.getOrNull()
    }
}

/**
 * Maps a normalized visual crop rectangle ([leftFrac], [topFrac], [rightFrac], [bottomFrac] in
 * `0f..1f`, origin at visual top-left) onto PDF page coordinates relative to [baseBox], accounting
 * for page [rotationDegrees] (0, 90, 180, 270).
 */
internal fun computeCroppedPdfBox(
    baseBox: PDRectangle,
    rotationDegrees: Int,
    leftFrac: Float,
    topFrac: Float,
    rightFrac: Float,
    bottomFrac: Float,
    minSizePt: Float = 72f,
): PDRectangle {
    val l = leftFrac.coerceIn(0f, 0.95f)
    val t = topFrac.coerceIn(0f, 0.95f)
    val r = rightFrac.coerceIn(l + 0.05f, 1f)
    val b = bottomFrac.coerceIn(t + 0.05f, 1f)

    val llx = baseBox.lowerLeftX
    val lly = baseBox.lowerLeftY
    val urx = baseBox.upperRightX
    val ury = baseBox.upperRightY
    val w = baseBox.width.coerceAtLeast(1f)
    val h = baseBox.height.coerceAtLeast(1f)

    val rot = ((rotationDegrees % 360) + 360) % 360
    val rawX0: Float
    val rawX1: Float
    val rawY0: Float
    val rawY1: Float
    when (rot) {
        90 -> {
            // 90 deg CW: visual +X -> PDF +Y, visual +Y (top->bottom) -> PDF +X
            rawX0 = llx + t * w
            rawX1 = llx + b * w
            rawY0 = lly + l * h
            rawY1 = lly + r * h
        }
        180 -> {
            // 180 deg: visual +X -> PDF -X, visual +Y (top->bottom) -> PDF +Y
            rawX0 = urx - r * w
            rawX1 = urx - l * w
            rawY0 = lly + t * h
            rawY1 = lly + b * h
        }
        270 -> {
            // 270 deg CW (90 CCW): visual +X -> PDF -Y, visual +Y (top->bottom) -> PDF -X
            rawX0 = urx - b * w
            rawX1 = urx - t * w
            rawY0 = ury - r * h
            rawY1 = ury - l * h
        }
        else -> {
            // 0 deg: visual +X -> PDF +X, visual +Y (top->bottom) -> PDF -Y
            rawX0 = llx + l * w
            rawX1 = llx + r * w
            rawY0 = ury - b * h
            rawY1 = ury - t * h
        }
    }

    val effMinW = minOf(minSizePt, w)
    val effMinH = minOf(minSizePt, h)

    var x0 = rawX0.coerceIn(llx, urx - effMinW)
    var x1 = rawX1.coerceIn(x0 + effMinW, urx)
    if (x1 - x0 < effMinW) {
        x0 = (urx - effMinW).coerceAtLeast(llx)
        x1 = urx
    }

    var y0 = rawY0.coerceIn(lly, ury - effMinH)
    var y1 = rawY1.coerceIn(y0 + effMinH, ury)
    if (y1 - y0 < effMinH) {
        y0 = (ury - effMinH).coerceAtLeast(lly)
        y1 = ury
    }

    return PDRectangle(x0, y0, (x1 - x0).coerceAtLeast(1f), (y1 - y0).coerceAtLeast(1f))
}
