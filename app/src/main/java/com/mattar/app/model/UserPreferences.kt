package com.mattar.app.model

import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.pipelines.OcrScript

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("SYSTEM", "System"),
    LIGHT("LIGHT", "Light"),
    DARK("DARK", "Dark"),
    AMOLED("AMOLED", "AMOLED"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SYSTEM
    }
}

enum class AccentPalette(
    val key: String,
    val label: String,
    val darkPrimaryArgb: Long,
    val lightPrimaryArgb: Long,
) {
    OCEAN_BLUE("OCEAN_BLUE", "Ocean", 0xFF67B7F7, 0xFF00639B),
    EMERALD_TEAL("EMERALD_TEAL", "Emerald", 0xFF34D399, 0xFF006C4C),
    ROYAL_VIOLET("ROYAL_VIOLET", "Violet", 0xFFA78BFA, 0xFF5B3FD3),
    AMBER_GOLD("AMBER_GOLD", "Amber", 0xFFFBBF24, 0xFF7D5700),
    ROSE_CORAL("ROSE_CORAL", "Coral", 0xFFFB7185, 0xFF9C1C38),
    SLATE_MONO("SLATE_MONO", "Slate", 0xFF94A3B8, 0xFF334155),
    ;

    companion object {
        fun fromKey(key: String?): AccentPalette =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: OCEAN_BLUE
    }
}

enum class PdfPageColorTheme(val key: String, val label: String) {
    DAY("DAY", "Day"),
    NIGHT_INVERT("NIGHT_INVERT", "Night Invert"),
    SEPIA("SEPIA", "Sepia"),
    ;

    companion object {
        fun fromKey(key: String?): PdfPageColorTheme =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DAY
    }
}

enum class PdfViewLayoutMode(val key: String, val label: String) {
    CONTINUOUS_VERTICAL("CONTINUOUS_VERTICAL", "Continuous Vertical"),
    SINGLE_PAGE_HORIZONTAL("SINGLE_PAGE_HORIZONTAL", "Single-Page Horizontal"),
    TWO_PAGE_SPREAD("TWO_PAGE_SPREAD", "Two-Page Spread"),
    REFLOW("REFLOW", "Reflow"),
    ;

    val isFixedLayout: Boolean
        get() = this != REFLOW

    val isHorizontalPager: Boolean
        get() = this == SINGLE_PAGE_HORIZONTAL || this == TWO_PAGE_SPREAD

    companion object {
        fun fromKey(key: String?): PdfViewLayoutMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: CONTINUOUS_VERTICAL

        fun fixedFromKey(key: String?): PdfViewLayoutMode =
            when (val parsed = fromKey(key)) {
                REFLOW -> CONTINUOUS_VERTICAL
                else -> parsed
            }
    }
}

enum class ReflowLineSpacing(
    val key: String,
    val label: String,
    val multiplier: Float,
) {
    COMPACT("COMPACT", "Compact", 1.25f),
    COMFORTABLE("COMFORTABLE", "Comfortable", 1.5f),
    RELAXED("RELAXED", "Relaxed", 1.85f),
    ;

    companion object {
        fun fromKey(key: String?): ReflowLineSpacing =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: COMFORTABLE
    }
}

enum class MarginTrimMode(val key: String) {
    OFF("OFF"),
    AUTO("AUTO"),
    CUSTOM("CUSTOM"),
    ;

    companion object {
        fun fromKey(key: String?): MarginTrimMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OFF
    }
}

/**
 * Normalized view-only margin trim insets (0.0..0.32 per edge) preserving at least 35% of page width/height.
 */
data class MarginTrimInsets(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    fun normalized(): MarginTrimInsets {
        val maxSingle = 0.32f
        val minRemaining = 0.35f
        var l = left.coerceIn(0f, maxSingle)
        var r = right.coerceIn(0f, maxSingle)
        if (1f - l - r < minRemaining) {
            val scale = (1f - minRemaining) / (l + r).coerceAtLeast(0.001f)
            l *= scale
            r *= scale
        }
        var t = top.coerceIn(0f, maxSingle)
        var b = bottom.coerceIn(0f, maxSingle)
        if (1f - t - b < minRemaining) {
            val scale = (1f - minRemaining) / (t + b).coerceAtLeast(0.001f)
            t *= scale
            b *= scale
        }
        return MarginTrimInsets(left = l, top = t, right = r, bottom = b)
    }

    val isZero: Boolean
        get() = left <= 0.001f && top <= 0.001f && right <= 0.001f && bottom <= 0.001f
}

/**
 * Session-scoped custom view-only margin trim settings (never persisted to disk or written to the PDF).
 */
data class CustomMarginTrimConfig(
    val separateOddEven: Boolean = false,
    val allInsets: MarginTrimInsets = MarginTrimInsets(),
    val oddInsets: MarginTrimInsets = MarginTrimInsets(),
    val evenInsets: MarginTrimInsets = MarginTrimInsets(),
) {
    fun insetsForPage(pageIndex: Int): MarginTrimInsets {
        val raw = if (!separateOddEven) {
            allInsets
        } else if (pageIndex % 2 == 0) {
            // 1-based odd page (page 1, 3, 5...)
            oddInsets
        } else {
            // 1-based even page (page 2, 4, 6...)
            evenInsets
        }
        return raw.normalized()
    }
}

data class UserProfilePreferences(
    val displayName: String = "",
    val email: String = "",
    val organization: String = "",
    val defaultEditorMode: EditorMode = EditorMode.Read,
    val defaultPageSize: String = "A4",
    val autoSaveEnabled: Boolean = true,
    val themeMode: String = ThemeMode.SYSTEM.key,
    val useDynamicColor: Boolean = true,
    val accentPalette: String = AccentPalette.OCEAN_BLUE.key,
    val pdfPageColorTheme: String = PdfPageColorTheme.DAY.key,
    val pdfViewLayoutMode: String = PdfViewLayoutMode.CONTINUOUS_VERTICAL.key,
    val lastFixedPdfViewLayoutMode: String = PdfViewLayoutMode.CONTINUOUS_VERTICAL.key,
    val twoPageCoverSeparate: Boolean = true,
    val reflowFontSizeSp: Float = DEFAULT_REFLOW_FONT_SIZE_SP,
    val reflowLineSpacing: String = ReflowLineSpacing.COMFORTABLE.key,
    val fitToWidthLocked: Boolean = false,
    val reduceMotion: Boolean = false,
    val keepScreenOnWhileReading: Boolean = false,
    val scanExportPageSize: String? = null,
    val scanExportQuality: String = ScanPdfQuality.STANDARD.name,
    val scanEmbedOcrText: Boolean = false,
    val scanExportFormat: String = ScanExportFormat.PDF.name,
    val scanOcrScript: String = OcrScript.LATIN.key,
    val marginTrimMode: String = MarginTrimMode.OFF.key,
    val marginTrimPaddingFraction: Float = DEFAULT_MARGIN_TRIM_PADDING,
) {
    fun defaultScanPdfPageSize(): ScanPdfPageSize = when {
        defaultPageSize.equals("US Letter", ignoreCase = true) ||
            defaultPageSize.equals("LETTER", ignoreCase = true) -> ScanPdfPageSize.LETTER
        else -> ScanPdfPageSize.A4
    }

    fun withScanExportDefaults(options: ScanExportOptions): UserProfilePreferences {
        val hasExplicitPageSizeOverride = !scanExportPageSize.isNullOrBlank()
        val nextScanExportPageSize = if (!hasExplicitPageSizeOverride && options.pageSize == defaultScanPdfPageSize()) {
            null
        } else {
            options.pageSize.name
        }
        return copy(
            scanExportPageSize = nextScanExportPageSize,
            scanExportQuality = options.quality.name,
            scanEmbedOcrText = options.embedOcrText,
            scanExportFormat = options.format.name,
            scanOcrScript = options.ocrScript.key,
        )
    }

    fun resolveScanExportOptions(): ScanExportOptions {
        val resolvedPageSize = scanExportPageSize
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { key ->
                ScanPdfPageSize.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
            }
            ?: defaultScanPdfPageSize()
        val resolvedQuality = ScanPdfQuality.entries
            .firstOrNull { it.name.equals(scanExportQuality.trim(), ignoreCase = true) }
            ?: ScanPdfQuality.STANDARD
        val resolvedFormat = ScanExportFormat.entries
            .firstOrNull { it.name.equals(scanExportFormat.trim(), ignoreCase = true) }
            ?: ScanExportFormat.PDF
        val resolvedOcrScript = OcrScript.fromKey(scanOcrScript)
        return ScanExportOptions(
            pageSize = resolvedPageSize,
            quality = resolvedQuality,
            embedOcrText = scanEmbedOcrText,
            format = resolvedFormat,
            ocrScript = resolvedOcrScript,
        )
    }

    companion object {
        const val MIN_REFLOW_FONT_SIZE_SP = 14f
        const val MAX_REFLOW_FONT_SIZE_SP = 28f
        const val DEFAULT_REFLOW_FONT_SIZE_SP = 18f
        const val MIN_MARGIN_TRIM_PADDING = 0f
        const val MAX_MARGIN_TRIM_PADDING = 0.10f
        const val DEFAULT_MARGIN_TRIM_PADDING = 0.02f

        fun clampReflowFontSizeSp(sizeSp: Float): Float =
            sizeSp.coerceIn(MIN_REFLOW_FONT_SIZE_SP, MAX_REFLOW_FONT_SIZE_SP)

        fun clampMarginTrimPadding(padding: Float): Float =
            if (padding.isFinite()) padding.coerceIn(MIN_MARGIN_TRIM_PADDING, MAX_MARGIN_TRIM_PADDING) else DEFAULT_MARGIN_TRIM_PADDING
    }
}
