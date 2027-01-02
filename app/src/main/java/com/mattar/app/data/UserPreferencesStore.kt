package com.mattar.app.data

import android.content.Context
import androidx.core.content.edit
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.EditorMode
import com.mattar.app.model.MarginTrimMode
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pipelines.OcrScript
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Persistent preferences and custom folder store for Mattar user profile, editor defaults,
 * and workspace organization.
 */
class UserPreferencesStore(
    private val context: Context,
    deferInitialization: Boolean = false,
) {
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Volatile
    private var initialized: Boolean = false

    private val _profile = MutableStateFlow(UserProfilePreferences())
    val profile: StateFlow<UserProfilePreferences> = _profile.asStateFlow()

    private val _folders = MutableStateFlow<List<String>>(emptyList())
    val folders: StateFlow<List<String>> = _folders.asStateFlow()

    private val _recentTools = MutableStateFlow<List<String>>(emptyList())
    val recentTools: StateFlow<List<String>> = _recentTools.asStateFlow()

    private val _homeGridView = MutableStateFlow(false)
    val homeGridView: StateFlow<Boolean> = _homeGridView.asStateFlow()

    private val _filesGridView = MutableStateFlow(false)
    val filesGridView: StateFlow<Boolean> = _filesGridView.asStateFlow()

    private val _filesSortField = MutableStateFlow(DocumentSortField.DATE)
    val filesSortField: StateFlow<DocumentSortField> = _filesSortField.asStateFlow()

    private val _filesSortAscending = MutableStateFlow(DocumentSortField.DATE.defaultAscending)
    val filesSortAscending: StateFlow<Boolean> = _filesSortAscending.asStateFlow()

    private val _notificationPromptShown = MutableStateFlow(false)
    val notificationPromptShown: StateFlow<Boolean> = _notificationPromptShown.asStateFlow()

    private val _welcomeSampleSeeded = MutableStateFlow(false)
    val welcomeSampleSeeded: StateFlow<Boolean> = _welcomeSampleSeeded.asStateFlow()

    init {
        if (!deferInitialization) {
            initialize()
        }
    }

    /**
     * Idempotent initialization: loads profile/theme state and parses JSON-backed collections
     * (`folders`, `recentTools`).
     */
    @Synchronized
    fun initialize() {
        if (initialized) return
        val target = prefs
        _profile.value = loadProfile()
        _folders.value = loadFolders()
        _recentTools.value = loadRecentTools()
        _homeGridView.value = target.getBoolean("home_grid_view", false)
        _filesGridView.value = target.getBoolean("files_grid_view", false)
        val sortField = DocumentSortField.fromKey(target.getString(KEY_FILES_SORT_FIELD, DocumentSortField.DATE.name))
        _filesSortField.value = sortField
        _filesSortAscending.value = target.getBoolean(KEY_FILES_SORT_ASCENDING, sortField.defaultAscending)
        _notificationPromptShown.value = target.getBoolean(KEY_NOTIFICATION_PROMPT_SHOWN, false)
        _welcomeSampleSeeded.value = target.getBoolean(KEY_WELCOME_SAMPLE_SEEDED, false)
        initialized = true
    }

    private fun ensureInitialized() {
        if (!initialized) {
            initialize()
        }
    }

    fun setHomeGridView(isGrid: Boolean) {
        ensureInitialized()
        if (_homeGridView.value == isGrid) return
        prefs.edit { putBoolean("home_grid_view", isGrid) }
        _homeGridView.value = isGrid
    }

    fun setFilesGridView(isGrid: Boolean) {
        ensureInitialized()
        if (_filesGridView.value == isGrid) return
        prefs.edit { putBoolean("files_grid_view", isGrid) }
        _filesGridView.value = isGrid
    }

    fun setFilesSortOrder(field: DocumentSortField, ascending: Boolean) {
        ensureInitialized()
        if (_filesSortField.value == field && _filesSortAscending.value == ascending) return
        prefs.edit {
            putString(KEY_FILES_SORT_FIELD, field.name)
            putBoolean(KEY_FILES_SORT_ASCENDING, ascending)
        }
        _filesSortField.value = field
        _filesSortAscending.value = ascending
    }

    fun markNotificationPromptShown() {
        ensureInitialized()
        if (_notificationPromptShown.value) return
        prefs.edit { putBoolean(KEY_NOTIFICATION_PROMPT_SHOWN, true) }
        _notificationPromptShown.value = true
    }

    fun markWelcomeSampleSeeded() {
        ensureInitialized()
        if (_welcomeSampleSeeded.value) return
        prefs.edit { putBoolean(KEY_WELCOME_SAMPLE_SEEDED, true) }
        _welcomeSampleSeeded.value = true
    }

    private fun loadProfile(): UserProfilePreferences {
        val modeStr = prefs.getString("default_editor_mode_v2", EditorMode.Read.name) ?: EditorMode.Read.name
        val mode = runCatching { EditorMode.valueOf(modeStr) }.getOrDefault(EditorMode.Read)
        val autoSaveEnabled = when {
            prefs.contains(KEY_AUTO_SAVE_ENABLED) -> prefs.getBoolean(KEY_AUTO_SAVE_ENABLED, true)
            prefs.contains(KEY_AUTO_SAVE_ENABLED_V2) && !prefs.getBoolean(KEY_AUTO_SAVE_ENABLED_V2, true) -> false
            else -> true
        }
        return UserProfilePreferences(
            displayName = prefs.getString("display_name", "") ?: "",
            email = prefs.getString("email", "") ?: "",
            organization = prefs.getString("organization", "") ?: "",
            defaultEditorMode = mode,
            defaultPageSize = prefs.getString("default_page_size", "A4") ?: "A4",
            autoSaveEnabled = autoSaveEnabled,
            themeMode = prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM",
            useDynamicColor = prefs.getBoolean("use_dynamic_color", true),
            accentPalette = prefs.getString("accent_palette", "OCEAN_BLUE") ?: "OCEAN_BLUE",
            pdfPageColorTheme = PdfPageColorTheme.fromKey(
                prefs.getString("pdf_page_color_theme", PdfPageColorTheme.DAY.key),
            ).key,
            pdfViewLayoutMode = PdfViewLayoutMode.fromKey(
                prefs.getString("pdf_view_layout_mode", PdfViewLayoutMode.CONTINUOUS_VERTICAL.key),
            ).key,
            lastFixedPdfViewLayoutMode = PdfViewLayoutMode.fixedFromKey(
                prefs.getString(
                    KEY_LAST_FIXED_LAYOUT_MODE,
                    prefs.getString("pdf_view_layout_mode", PdfViewLayoutMode.CONTINUOUS_VERTICAL.key),
                ),
            ).key,
            twoPageCoverSeparate = prefs.getBoolean(KEY_TWO_PAGE_COVER_SEPARATE, true),
            reflowFontSizeSp = UserProfilePreferences.clampReflowFontSizeSp(
                prefs.getFloat(KEY_REFLOW_FONT_SIZE_SP, UserProfilePreferences.DEFAULT_REFLOW_FONT_SIZE_SP),
            ),
            reflowLineSpacing = ReflowLineSpacing.fromKey(
                prefs.getString(KEY_REFLOW_LINE_SPACING, ReflowLineSpacing.COMFORTABLE.key),
            ).key,
            fitToWidthLocked = prefs.getBoolean("fit_to_width_locked", false),
            reduceMotion = prefs.getBoolean("reduce_motion", false),
            keepScreenOnWhileReading = prefs.getBoolean("keep_screen_on_while_reading", false),
            scanExportPageSize = prefs.getString(KEY_SCAN_EXPORT_PAGE_SIZE, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
            scanExportQuality = prefs.getString(KEY_SCAN_EXPORT_QUALITY, ScanPdfQuality.STANDARD.name)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: ScanPdfQuality.STANDARD.name,
            scanEmbedOcrText = prefs.getBoolean(KEY_SCAN_EMBED_OCR_TEXT, false),
            scanExportFormat = prefs.getString(KEY_SCAN_EXPORT_FORMAT, ScanExportFormat.PDF.name)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: ScanExportFormat.PDF.name,
            scanOcrScript = OcrScript.fromKey(
                prefs.getString(KEY_SCAN_OCR_SCRIPT, OcrScript.LATIN.key),
            ).key,
            marginTrimMode = MarginTrimMode.fromKey(
                prefs.getString(KEY_MARGIN_TRIM_MODE, MarginTrimMode.OFF.key),
            ).key,
            marginTrimPaddingFraction = UserProfilePreferences.clampMarginTrimPadding(
                prefs.getFloat(KEY_MARGIN_TRIM_PADDING, UserProfilePreferences.DEFAULT_MARGIN_TRIM_PADDING),
            ),
        )
    }

    fun updateProfile(transform: (UserProfilePreferences) -> UserProfilePreferences) {
        ensureInitialized()
        val updated = transform(_profile.value)
        val normalizedScanPageSize = updated.scanExportPageSize
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { key ->
                ScanPdfPageSize.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }?.name
            }
        val normalizedScanQuality = ScanPdfQuality.entries
            .firstOrNull { it.name.equals(updated.scanExportQuality.trim(), ignoreCase = true) }
            ?.name
            ?: ScanPdfQuality.STANDARD.name
        val normalizedScanFormat = ScanExportFormat.entries
            .firstOrNull { it.name.equals(updated.scanExportFormat.trim(), ignoreCase = true) }
            ?.name
            ?: ScanExportFormat.PDF.name
        val normalizedLayoutMode = PdfViewLayoutMode.fromKey(updated.pdfViewLayoutMode)
        val normalizedLastFixedLayout = if (normalizedLayoutMode.isFixedLayout) {
            normalizedLayoutMode
        } else {
            PdfViewLayoutMode.fixedFromKey(updated.lastFixedPdfViewLayoutMode)
        }
        val trimmed = updated.copy(
            displayName = updated.displayName.trim(),
            email = updated.email.trim(),
            organization = updated.organization.trim(),
            pdfPageColorTheme = PdfPageColorTheme.fromKey(updated.pdfPageColorTheme).key,
            pdfViewLayoutMode = normalizedLayoutMode.key,
            lastFixedPdfViewLayoutMode = normalizedLastFixedLayout.key,
            reflowFontSizeSp = UserProfilePreferences.clampReflowFontSizeSp(updated.reflowFontSizeSp),
            reflowLineSpacing = ReflowLineSpacing.fromKey(updated.reflowLineSpacing).key,
            scanExportPageSize = normalizedScanPageSize,
            scanExportQuality = normalizedScanQuality,
            scanExportFormat = normalizedScanFormat,
            scanOcrScript = OcrScript.fromKey(updated.scanOcrScript).key,
            marginTrimMode = MarginTrimMode.fromKey(updated.marginTrimMode).key,
            marginTrimPaddingFraction = UserProfilePreferences.clampMarginTrimPadding(updated.marginTrimPaddingFraction),
        )
        prefs.edit {
            putString("display_name", trimmed.displayName)
            putString("email", trimmed.email)
            putString("organization", trimmed.organization)
            putString("default_editor_mode_v2", trimmed.defaultEditorMode.name)
            putString("default_page_size", trimmed.defaultPageSize)
            putBoolean(KEY_AUTO_SAVE_ENABLED, trimmed.autoSaveEnabled)
            putString("theme_mode", trimmed.themeMode)
            putBoolean("use_dynamic_color", trimmed.useDynamicColor)
            putString("accent_palette", trimmed.accentPalette)
            putString("pdf_page_color_theme", trimmed.pdfPageColorTheme)
            putString("pdf_view_layout_mode", trimmed.pdfViewLayoutMode)
            putString(KEY_LAST_FIXED_LAYOUT_MODE, trimmed.lastFixedPdfViewLayoutMode)
            putBoolean(KEY_TWO_PAGE_COVER_SEPARATE, trimmed.twoPageCoverSeparate)
            putFloat(KEY_REFLOW_FONT_SIZE_SP, trimmed.reflowFontSizeSp)
            putString(KEY_REFLOW_LINE_SPACING, trimmed.reflowLineSpacing)
            putBoolean("fit_to_width_locked", trimmed.fitToWidthLocked)
            putBoolean("reduce_motion", trimmed.reduceMotion)
            putBoolean("keep_screen_on_while_reading", trimmed.keepScreenOnWhileReading)
            if (trimmed.scanExportPageSize != null) {
                putString(KEY_SCAN_EXPORT_PAGE_SIZE, trimmed.scanExportPageSize)
            } else {
                remove(KEY_SCAN_EXPORT_PAGE_SIZE)
            }
            putString(KEY_SCAN_EXPORT_QUALITY, trimmed.scanExportQuality)
            putBoolean(KEY_SCAN_EMBED_OCR_TEXT, trimmed.scanEmbedOcrText)
            putString(KEY_SCAN_EXPORT_FORMAT, trimmed.scanExportFormat)
            putString(KEY_SCAN_OCR_SCRIPT, trimmed.scanOcrScript)
            putString(KEY_MARGIN_TRIM_MODE, trimmed.marginTrimMode)
            putFloat(KEY_MARGIN_TRIM_PADDING, trimmed.marginTrimPaddingFraction)
        }
        _profile.value = trimmed
    }

    private fun loadFolders(): List<String> {
        val raw = prefs.getString("custom_folders_json", null)
        if (raw.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }.distinct()
        }.getOrDefault(emptyList())
    }

    fun addFolder(name: String): Boolean {
        ensureInitialized()
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val current = _folders.value
        if (current.any { it.equals(clean, ignoreCase = true) }) return false
        val updated = current + clean
        saveFolders(updated)
        return true
    }

    fun renameFolder(oldName: String, newName: String): Boolean {
        ensureInitialized()
        val cleanOld = oldName.trim()
        val cleanNew = newName.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty()) return false
        val current = _folders.value
        val idx = current.indexOfFirst { it.equals(cleanOld, ignoreCase = true) }
        if (idx < 0) return false
        if (current.indices.any { i -> i != idx && current[i].equals(cleanNew, ignoreCase = true) }) {
            return false
        }
        val updated = current.toMutableList()
        updated[idx] = cleanNew
        saveFolders(updated)
        return true
    }

    fun deleteFolder(name: String): Boolean {
        ensureInitialized()
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val current = _folders.value
        val updated = current.filterNot { it.equals(clean, ignoreCase = true) }
        if (updated.size == current.size) return false
        saveFolders(updated)
        return true
    }

    private fun saveFolders(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit { putString("custom_folders_json", arr.toString()) }
        _folders.value = list
    }

    private fun loadRecentTools(): List<String> {
        val raw = prefs.getString("recent_tools_v2_json", null)
        if (raw.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val k = arr.optString(i).trim()
                    if (k.isNotEmpty()) add(k)
                }
            }.distinct().take(4)
        }.getOrDefault(emptyList())
    }

    fun recordToolUsed(toolKey: String) {
        ensureInitialized()
        val updated = (listOf(toolKey) + _recentTools.value.filterNot { it == toolKey }).take(4)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs.edit { putString("recent_tools_v2_json", arr.toString()) }
        _recentTools.value = updated
    }

    private companion object {
        const val PREFS_NAME = "mattar_user_preferences"
        const val KEY_FILES_SORT_FIELD = "files_sort_field"
        const val KEY_FILES_SORT_ASCENDING = "files_sort_ascending"
        const val KEY_NOTIFICATION_PROMPT_SHOWN = "notification_prompt_shown"
        const val KEY_WELCOME_SAMPLE_SEEDED = "welcome_sample_seeded"
        const val KEY_AUTO_SAVE_ENABLED_V2 = "auto_save_enabled_v2"
        const val KEY_AUTO_SAVE_ENABLED = "auto_save_enabled_v3"
        const val KEY_SCAN_EXPORT_PAGE_SIZE = "scan_export_page_size"
        const val KEY_SCAN_EXPORT_QUALITY = "scan_export_quality"
        const val KEY_SCAN_EMBED_OCR_TEXT = "scan_embed_ocr_text"
        const val KEY_SCAN_EXPORT_FORMAT = "scan_export_format"
        const val KEY_SCAN_OCR_SCRIPT = "scan_ocr_script"
        const val KEY_MARGIN_TRIM_MODE = "margin_trim_mode"
        const val KEY_MARGIN_TRIM_PADDING = "margin_trim_padding"
        const val KEY_LAST_FIXED_LAYOUT_MODE = "last_fixed_pdf_view_layout_mode"
        const val KEY_TWO_PAGE_COVER_SEPARATE = "two_page_cover_separate"
        const val KEY_REFLOW_FONT_SIZE_SP = "reflow_font_size_sp"
        const val KEY_REFLOW_LINE_SPACING = "reflow_line_spacing"
    }
}
