package com.mattar.app.model

import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality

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
    ;

    companion object {
        fun fromKey(key: String?): PdfViewLayoutMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: CONTINUOUS_VERTICAL
    }
}

data class UserProfilePreferences(
    val displayName: String = "",
    val email: String = "",
    val organization: String = "",
    val defaultEditorMode: EditorMode = EditorMode.Read,
    val defaultPageSize: String = "A4",
    val autoSaveEnabled: Boolean = false,
    val themeMode: String = ThemeMode.SYSTEM.key,
    val useDynamicColor: Boolean = true,
    val accentPalette: String = AccentPalette.OCEAN_BLUE.key,
    val pdfPageColorTheme: String = PdfPageColorTheme.DAY.key,
    val pdfViewLayoutMode: String = PdfViewLayoutMode.CONTINUOUS_VERTICAL.key,
    val fitToWidthLocked: Boolean = false,
    val reduceMotion: Boolean = false,
    val keepScreenOnWhileReading: Boolean = false,
    val scanExportPageSize: String? = null,
    val scanExportQuality: String = ScanPdfQuality.STANDARD.name,
    val scanEmbedOcrText: Boolean = false,
) {
    fun resolveScanExportOptions(): ScanExportOptions {
        val resolvedPageSize = scanExportPageSize
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { key ->
                ScanPdfPageSize.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
            }
            ?: when {
                defaultPageSize.equals("US Letter", ignoreCase = true) ||
                    defaultPageSize.equals("LETTER", ignoreCase = true) -> ScanPdfPageSize.LETTER
                else -> ScanPdfPageSize.A4
            }
        val resolvedQuality = ScanPdfQuality.entries
            .firstOrNull { it.name.equals(scanExportQuality.trim(), ignoreCase = true) }
            ?: ScanPdfQuality.STANDARD
        return ScanExportOptions(
            pageSize = resolvedPageSize,
            quality = resolvedQuality,
            embedOcrText = scanEmbedOcrText,
        )
    }
}
