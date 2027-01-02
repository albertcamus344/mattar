package com.mattar.app.model

import android.graphics.RectF

const val DEFAULT_INK_PRESSURE: Float = 0.5f

data class InkPoint(
    val x: Float,
    val y: Float,
    val pressure: Float = DEFAULT_INK_PRESSURE,
)

data class InkPath(
    val points: List<InkPoint>,
    val color: Int,
    val strokeWidth: Float,
    val isHighlighter: Boolean = false,
    val opacity: Float = if (isHighlighter) 0.40f else 1.0f,
)

data class PdfInkAnnotation(
    val id: String,
    val pageIndex: Int,
    val paths: List<InkPath>,
    val rotationDegrees: Float = 0f,
) {
    fun boundsPt(): RectF {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxStroke = 2f
        for (path in paths) {
            if (path.strokeWidth > maxStroke) maxStroke = path.strokeWidth
            for (pt in path.points) {
                if (pt.x < minX) minX = pt.x
                if (pt.x > maxX) maxX = pt.x
                if (pt.y < minY) minY = pt.y
                if (pt.y > maxY) maxY = pt.y
            }
        }
        if (minX > maxX || minY > maxY) return RectF(0f, 0f, 0f, 0f)
        val pad = (maxStroke * 0.5f).coerceAtLeast(3f)
        return RectF(minX - pad, minY - pad, maxX + pad, maxY + pad)
    }
}

data class PdfHighlightAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val color: Int = 0xFFFFEB3B.toInt(), // Yellow
    val opacity: Float = 0.45f,
)

data class PdfUnderlineAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val color: Int = 0xFF2196F3.toInt(), // Blue
)

data class PdfStrikeoutAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val color: Int = 0xFFF44336.toInt(), // Red
)

enum class ShapeType { Rectangle, Circle, Arrow, Line }

data class PdfShapeAnnotation(
    val id: String,
    val pageIndex: Int,
    val type: ShapeType,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val strokeColor: Int = 0xFF2196F3.toInt(),
    val fillColor: Int? = null,
    val strokeWidth: Float = 2f,
    val opacity: Float = 1f,
    val rotationDegrees: Float = 0f,
)

enum class TextMarkupType(val label: String) {
    HIGHLIGHT("Highlight"),
    UNDERLINE("Underline"),
    STRIKEOUT("Strikeout"),
}

data class PdfTextMarkupAnnotation(
    val id: String,
    val pageIndex: Int,
    val type: TextMarkupType,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val color: Int,
    val opacity: Float = 0.45f,
    val contents: String = "",
)

data class PdfNoteAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val contents: String,
    val color: Int = 0xFFFFD54F.toInt(),
)

data class PdfFreeTextAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val contents: String = "",
    val textColor: Int = 0xFF1A1A1E.toInt(),
    val fontSize: Float = 14f,
    val fontFamily: String = "Helvetica",
    val alignment: TextAlignment = TextAlignment.Left,
    val fillColor: Int? = null,
    val borderColor: Int? = null,
    val borderWidth: Float = 1f,
    val opacity: Float = 1f,
    val rotationDegrees: Float = 0f,
)

data class PdfTrackedFormMark(
    val id: String,
    val pageIndex: Int,
    val markType: String,
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float = 14f,
    val color: Int = 0xFF1A1A1E.toInt(),
)

enum class StampType(val label: String, val colorArgb: Int) {
    APPROVED("APPROVED", 0xFF2E7D32.toInt()),
    CONFIDENTIAL("CONFIDENTIAL", 0xFFC62828.toInt()),
    DRAFT("DRAFT", 0xFF1565C0.toInt()),
    FINAL("FINAL", 0xFF2E7D32.toInt()),
    VOID("VOID", 0xFFC62828.toInt()),
    REVIEWED("REVIEWED", 0xFFEF6C00.toInt()),
    SIGN_HERE("SIGN HERE", 0xFFAD1457.toInt()),
}

data class PdfStampAnnotation(
    val id: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val stampType: StampType,
    val customText: String? = null,
    val colorArgb: Int? = null,
    val opacity: Float = 1f,
    val rotationDegrees: Float = 0f,
)

data class SavedSignature(
    val id: String,
    val filePath: String,
    val createdAt: Long = System.currentTimeMillis(),
    val isInitials: Boolean = false,
)

enum class AcroFormFieldKind {
    TEXT,
    DATE,
    CHECKBOX,
    RADIO,
    DROPDOWN,
    LIST,
    SIGNATURE,
    BUTTON,
    GENERIC,
    ;

    companion object {
        fun fromLegacyFieldType(
            fieldType: String,
            isDateField: Boolean = false,
            isMultiSelect: Boolean = false,
            hasOptions: Boolean = false,
        ): AcroFormFieldKind = when {
            fieldType.contains("check", ignoreCase = true) -> CHECKBOX
            fieldType.contains("radio", ignoreCase = true) -> RADIO
            fieldType.contains("sig", ignoreCase = true) -> SIGNATURE
            fieldType.contains("pushbutton", ignoreCase = true) ||
                fieldType.contains("button", ignoreCase = true) -> BUTTON
            fieldType.contains("combo", ignoreCase = true) ||
                (fieldType.contains("choice", ignoreCase = true) && !isMultiSelect && hasOptions) -> DROPDOWN
            fieldType.contains("list", ignoreCase = true) ||
                (isMultiSelect && hasOptions) -> LIST
            isDateField -> DATE
            fieldType.contains("text", ignoreCase = true) ||
                fieldType.equals("tx", ignoreCase = true) -> TEXT
            else -> GENERIC
        }
    }
}

data class AcroFormFieldInfo(
    val fullyQualifiedName: String,
    val partialName: String,
    val fieldType: String,
    val value: String,
    val isReadOnly: Boolean = false,
    val pageIndex: Int = 0,
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f,
    val options: List<String> = emptyList(),
    val exportValues: List<String> = emptyList(),
    val selectedExportValue: String? = null,
    val isMultiSelect: Boolean = false,
    val isEditableCombo: Boolean = false,
    val isDateField: Boolean = false,
    val dateFormatHint: String? = null,
    val fieldKind: AcroFormFieldKind = AcroFormFieldKind.fromLegacyFieldType(
        fieldType = fieldType,
        isDateField = isDateField,
        isMultiSelect = isMultiSelect,
        hasOptions = options.isNotEmpty(),
    ),
) {
    val isCheckbox: Boolean
        get() = fieldKind == AcroFormFieldKind.CHECKBOX

    val isRadio: Boolean
        get() = fieldKind == AcroFormFieldKind.RADIO

    val isDropdown: Boolean
        get() = fieldKind == AcroFormFieldKind.DROPDOWN

    val isList: Boolean
        get() = fieldKind == AcroFormFieldKind.LIST

    val isChoice: Boolean
        get() = fieldKind == AcroFormFieldKind.DROPDOWN || fieldKind == AcroFormFieldKind.LIST

    val isSignature: Boolean
        get() = fieldKind == AcroFormFieldKind.SIGNATURE

    val isEditableInQuickDialog: Boolean
        get() = fieldKind != AcroFormFieldKind.SIGNATURE && fieldKind != AcroFormFieldKind.BUTTON

    val isMutableNonSignature: Boolean
        get() = !isReadOnly && fieldKind != AcroFormFieldKind.SIGNATURE && fieldKind != AcroFormFieldKind.BUTTON
}

data class WatermarkConfig(
    val text: String = "",
    val fontSize: Float = 46f,
    val colorArgb: Int = 0x33888888,
    val diagonal: Boolean = true,
    val opacity: Float = 0.25f,
    val pageIndices: Set<Int>? = null,
    val imageBytes: ByteArray? = null,
    val imageScale: Float = 0.4f,
) {
    val isImageWatermark: Boolean
        get() = imageBytes != null && imageBytes.isNotEmpty()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WatermarkConfig) return false
        return text == other.text &&
            fontSize == other.fontSize &&
            colorArgb == other.colorArgb &&
            diagonal == other.diagonal &&
            opacity == other.opacity &&
            pageIndices == other.pageIndices &&
            imageBytes.contentEquals(other.imageBytes) &&
            imageScale == other.imageScale
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + fontSize.hashCode()
        result = 31 * result + colorArgb
        result = 31 * result + diagonal.hashCode()
        result = 31 * result + opacity.hashCode()
        result = 31 * result + (pageIndices?.hashCode() ?: 0)
        result = 31 * result + (imageBytes?.contentHashCode() ?: 0)
        result = 31 * result + imageScale.hashCode()
        return result
    }
}

data class EncryptionConfig(
    val userPassword: String,
    val ownerPassword: String = "",
    val canPrint: Boolean = true,
    val canExtractContent: Boolean = true,
    val canModify: Boolean = false,
)

data class DocumentMetadata(
    val title: String = "",
    val author: String = "",
    val subject: String = "",
    val keywords: String = "",
    val creator: String = "",
    val producer: String = "",
)

data class PdfPointSize(val width: Float, val height: Float)

/** Destination target of a PDF link annotation. */
sealed interface PdfLinkTarget {
    data class ExternalUri(val uri: String) : PdfLinkTarget

    data class InternalPage(val pageIndex: Int) : PdfLinkTarget
}

/** Extracted clickable PDF link annotation in visual top-left PDF page points. */
data class PdfLinkAnnotation(
    val pageIndex: Int,
    val rectPt: RectF,
    val target: PdfLinkTarget,
)

/**
 * Hit-tests a visual PDF point ([ptX], [ptY]) against [links] with an optional [hitSlopPt] margin.
 * Prefers the smallest matching link rectangle when multiple links overlap.
 */
fun findPdfLinkAt(
    links: List<PdfLinkAnnotation>,
    ptX: Float,
    ptY: Float,
    hitSlopPt: Float = 4f,
): PdfLinkAnnotation? {
    if (links.isEmpty()) return null
    val slop = hitSlopPt.coerceAtLeast(0f)
    return links
        .filter { link ->
            val r = link.rectPt
            ptX >= r.left - slop && ptX <= r.right + slop &&
                ptY >= r.top - slop && ptY <= r.bottom + slop
        }
        .minByOrNull { link ->
            val r = link.rectPt
            (r.width().coerceAtLeast(0.1f)) * (r.height().coerceAtLeast(0.1f))
        }
}
