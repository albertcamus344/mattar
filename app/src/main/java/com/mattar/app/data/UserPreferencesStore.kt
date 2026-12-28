package com.mattar.app.data

import android.content.Context
import android.os.storage.StorageManager
import androidx.core.content.edit
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.UserProfilePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StorageBreakdown(
    val documentsBytes: Long = 0L,
    val thumbnailsBytes: Long = 0L,
    val tempCacheBytes: Long = 0L,
    val totalDeviceFreeBytes: Long = 64L * 1024 * 1024 * 1024,
) {
    val totalUsedBytes: Long
        get() = documentsBytes + thumbnailsBytes + tempCacheBytes
}

data class BackupMetadata(
    val timestampMs: Long,
    val pdfCount: Int,
    val folderCount: Int,
    val signatureCount: Int,
)

internal data class PreferencesSnapshot(
    val profile: UserProfilePreferences,
    val folders: List<String>,
    val recentTools: List<String>,
    val homeGridView: Boolean,
    val filesGridView: Boolean,
    val filesSortField: DocumentSortField = DocumentSortField.DATE,
    val filesSortAscending: Boolean = DocumentSortField.DATE.defaultAscending,
    val notificationPromptShown: Boolean = false,
)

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

    private val _lastBackup = MutableStateFlow<BackupMetadata?>(null)
    val lastBackup: StateFlow<BackupMetadata?> = _lastBackup.asStateFlow()

    internal var directorySizeObserver: ((File) -> Unit)? = null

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
        _lastBackup.value = loadLastBackup()
        initialized = true
    }

    private fun ensureInitialized() {
        if (!initialized) {
            initialize()
        }
    }

    private fun loadLastBackup(): BackupMetadata? {
        val ts = prefs.getLong(KEY_LAST_BACKUP_TIMESTAMP, 0L)
        if (ts <= 0L) return null
        return BackupMetadata(
            timestampMs = ts,
            pdfCount = prefs.getInt(KEY_LAST_BACKUP_PDF_COUNT, 0),
            folderCount = prefs.getInt(KEY_LAST_BACKUP_FOLDER_COUNT, 0),
            signatureCount = prefs.getInt(KEY_LAST_BACKUP_SIGNATURE_COUNT, 0),
        )
    }

    fun recordLastBackup(
        timestampMs: Long,
        pdfCount: Int,
        folderCount: Int,
        signatureCount: Int,
    ) {
        ensureInitialized()
        prefs.edit {
            putLong(KEY_LAST_BACKUP_TIMESTAMP, timestampMs)
            putInt(KEY_LAST_BACKUP_PDF_COUNT, pdfCount)
            putInt(KEY_LAST_BACKUP_FOLDER_COUNT, folderCount)
            putInt(KEY_LAST_BACKUP_SIGNATURE_COUNT, signatureCount)
        }
        _lastBackup.value = BackupMetadata(
            timestampMs = timestampMs,
            pdfCount = pdfCount,
            folderCount = folderCount,
            signatureCount = signatureCount,
        )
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

    private fun loadProfile(): UserProfilePreferences {
        val modeStr = prefs.getString("default_editor_mode_v2", EditorMode.Read.name) ?: EditorMode.Read.name
        val mode = runCatching { EditorMode.valueOf(modeStr) }.getOrDefault(EditorMode.Read)
        return UserProfilePreferences(
            displayName = prefs.getString("display_name", "") ?: "",
            email = prefs.getString("email", "") ?: "",
            organization = prefs.getString("organization", "") ?: "",
            defaultEditorMode = mode,
            defaultPageSize = prefs.getString("default_page_size", "A4") ?: "A4",
            // Deliberately ignore the legacy `auto_save_enabled` key: it was persisted as true for
            // most existing installs, which caused silent saves while editing. Auto-save is now
            // opt-in and only the v2 key (written when the user flips the setting) enables it.
            autoSaveEnabled = prefs.getBoolean(KEY_AUTO_SAVE_ENABLED, false),
            highDpiRendering = prefs.getBoolean("high_dpi_rendering", true),
            themeMode = prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM",
            useDynamicColor = prefs.getBoolean("use_dynamic_color", true),
            accentPalette = prefs.getString("accent_palette", "OCEAN_BLUE") ?: "OCEAN_BLUE",
            pdfPageColorTheme = PdfPageColorTheme.fromKey(
                prefs.getString("pdf_page_color_theme", PdfPageColorTheme.DAY.key),
            ).key,
            pdfViewLayoutMode = PdfViewLayoutMode.fromKey(
                prefs.getString("pdf_view_layout_mode", PdfViewLayoutMode.CONTINUOUS_VERTICAL.key),
            ).key,
            fitToWidthLocked = prefs.getBoolean("fit_to_width_locked", false),
            reduceMotion = prefs.getBoolean("reduce_motion", false),
            keepScreenOnWhileReading = prefs.getBoolean("keep_screen_on_while_reading", false),
        )
    }

    fun updateProfile(transform: (UserProfilePreferences) -> UserProfilePreferences) {
        ensureInitialized()
        val updated = transform(_profile.value)
        prefs.edit {
            putString("display_name", updated.displayName.trim())
            putString("email", updated.email.trim())
            putString("organization", updated.organization.trim())
            putString("default_editor_mode_v2", updated.defaultEditorMode.name)
            putString("default_page_size", updated.defaultPageSize)
            putBoolean(KEY_AUTO_SAVE_ENABLED, updated.autoSaveEnabled)
            putBoolean("high_dpi_rendering", updated.highDpiRendering)
            putString("theme_mode", updated.themeMode)
            putBoolean("use_dynamic_color", updated.useDynamicColor)
            putString("accent_palette", updated.accentPalette)
            putString("pdf_page_color_theme", PdfPageColorTheme.fromKey(updated.pdfPageColorTheme).key)
            putString("pdf_view_layout_mode", PdfViewLayoutMode.fromKey(updated.pdfViewLayoutMode).key)
            putBoolean("fit_to_width_locked", updated.fitToWidthLocked)
            putBoolean("reduce_motion", updated.reduceMotion)
            putBoolean("keep_screen_on_while_reading", updated.keepScreenOnWhileReading)
        }
        _profile.value = loadProfile()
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

    fun computeStorageBreakdown(): StorageBreakdown {
        val docsDir = File(context.filesDir, "documents")
        val docsTotal = directorySize(docsDir)
        var thumbsBytes = 0L
        var cacheBytes = 0L
        context.cacheDir.listFiles()?.forEach { child ->
            val size = directorySize(child)
            if (child.name == THUMBNAILS_DIR_NAME) {
                thumbsBytes += size
            } else {
                cacheBytes += size
            }
        }
        val freeSpace = runCatching {
            val storageManager = context.getSystemService(StorageManager::class.java)
                ?: return@runCatching DEFAULT_FREE_SPACE_BYTES
            val uuid = storageManager.getUuidForPath(context.filesDir)
            storageManager.getAllocatableBytes(uuid)
        }.getOrDefault(DEFAULT_FREE_SPACE_BYTES)
        return StorageBreakdown(
            documentsBytes = docsTotal,
            thumbnailsBytes = thumbsBytes,
            tempCacheBytes = cacheBytes,
            totalDeviceFreeBytes = freeSpace.coerceAtLeast(MIN_DEVICE_FREE_SPACE_BYTES),
        )
    }

    fun clearTemporaryCache(): Long {
        var freed = 0L
        context.cacheDir.listFiles()?.forEach { child ->
            freed += directorySize(child)
            runCatching { child.deleteRecursively() }
        }
        return freed
    }

    internal fun exportPreferencesJson(): String {
        ensureInitialized()
        val p = _profile.value
        return JSONObject().apply {
            put("displayName", p.displayName)
            put("email", p.email)
            put("organization", p.organization)
            put("defaultEditorMode", p.defaultEditorMode.name)
            put("defaultPageSize", p.defaultPageSize)
            put("autoSaveEnabled", p.autoSaveEnabled)
            put("highDpiRendering", p.highDpiRendering)
            put("themeMode", p.themeMode)
            put("useDynamicColor", p.useDynamicColor)
            put("accentPalette", p.accentPalette)
            put("pdfPageColorTheme", p.pdfPageColorTheme)
            put("pdfViewLayoutMode", p.pdfViewLayoutMode)
            put("fitToWidthLocked", p.fitToWidthLocked)
            put("reduceMotion", p.reduceMotion)
            put("keepScreenOnWhileReading", p.keepScreenOnWhileReading)
            put("homeGridView", _homeGridView.value)
            put("filesGridView", _filesGridView.value)
            put("filesSortField", _filesSortField.value.name)
            put("filesSortAscending", _filesSortAscending.value)
            put("customFolders", JSONArray().apply { _folders.value.forEach { put(it) } })
            put("recentTools", JSONArray().apply { _recentTools.value.forEach { put(it) } })
        }.toString(2)
    }

    internal fun captureSnapshot(): PreferencesSnapshot {
        ensureInitialized()
        return PreferencesSnapshot(
            profile = _profile.value,
            folders = _folders.value,
            recentTools = _recentTools.value,
            homeGridView = _homeGridView.value,
            filesGridView = _filesGridView.value,
            filesSortField = _filesSortField.value,
            filesSortAscending = _filesSortAscending.value,
            notificationPromptShown = _notificationPromptShown.value,
        )
    }

    internal fun restoreSnapshot(snapshot: PreferencesSnapshot) {
        ensureInitialized()
        updateProfile { snapshot.profile }
        saveFolders(snapshot.folders)
        val recentArr = JSONArray()
        snapshot.recentTools.forEach { recentArr.put(it) }
        prefs.edit {
            putString("recent_tools_v2_json", recentArr.toString())
            putBoolean("home_grid_view", snapshot.homeGridView)
            putBoolean("files_grid_view", snapshot.filesGridView)
            putString(KEY_FILES_SORT_FIELD, snapshot.filesSortField.name)
            putBoolean(KEY_FILES_SORT_ASCENDING, snapshot.filesSortAscending)
            putBoolean(KEY_NOTIFICATION_PROMPT_SHOWN, snapshot.notificationPromptShown)
        }
        _recentTools.value = snapshot.recentTools
        _homeGridView.value = snapshot.homeGridView
        _filesGridView.value = snapshot.filesGridView
        _filesSortField.value = snapshot.filesSortField
        _filesSortAscending.value = snapshot.filesSortAscending
        _notificationPromptShown.value = snapshot.notificationPromptShown
    }

    internal fun restorePreferencesJson(rawJson: String, replaceExisting: Boolean): Int {
        ensureInitialized()
        val obj = JSONObject(rawJson)
        val current = _profile.value
        val modeName = obj.optString("defaultEditorMode", current.defaultEditorMode.name)
        val mode = runCatching { EditorMode.valueOf(modeName) }.getOrDefault(current.defaultEditorMode)
        val restoredProfile = UserProfilePreferences(
            displayName = obj.optString("displayName", current.displayName),
            email = obj.optString("email", current.email),
            organization = obj.optString("organization", current.organization),
            defaultEditorMode = mode,
            defaultPageSize = obj.optString("defaultPageSize", current.defaultPageSize),
            autoSaveEnabled = obj.optBoolean("autoSaveEnabled", current.autoSaveEnabled),
            highDpiRendering = obj.optBoolean("highDpiRendering", current.highDpiRendering),
            themeMode = obj.optString("themeMode", current.themeMode),
            useDynamicColor = obj.optBoolean("useDynamicColor", current.useDynamicColor),
            accentPalette = obj.optString("accentPalette", current.accentPalette),
            pdfPageColorTheme = PdfPageColorTheme.fromKey(
                obj.optString("pdfPageColorTheme", current.pdfPageColorTheme),
            ).key,
            pdfViewLayoutMode = PdfViewLayoutMode.fromKey(
                obj.optString("pdfViewLayoutMode", current.pdfViewLayoutMode),
            ).key,
            fitToWidthLocked = obj.optBoolean("fitToWidthLocked", current.fitToWidthLocked),
            reduceMotion = if (obj.has("reduceMotion")) {
                obj.optBoolean("reduceMotion", false)
            } else if (replaceExisting) {
                false
            } else {
                current.reduceMotion
            },
            keepScreenOnWhileReading = if (obj.has("keepScreenOnWhileReading")) {
                obj.optBoolean("keepScreenOnWhileReading", false)
            } else {
                current.keepScreenOnWhileReading
            },
        )
        updateProfile { restoredProfile }

        val incomingFolders = buildList {
            val arr = obj.optJSONArray("customFolders")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }
        val finalFolders = if (replaceExisting) {
            incomingFolders.distinctBy { it.lowercase() }
        } else {
            val existing = _folders.value.toMutableList()
            for (folder in incomingFolders) {
                if (existing.none { it.equals(folder, ignoreCase = true) }) {
                    existing.add(folder)
                }
            }
            existing
        }
        saveFolders(finalFolders)

        val incomingRecent = buildList {
            val arr = obj.optJSONArray("recentTools")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }
        val finalRecent = if (replaceExisting) {
            incomingRecent.distinct().take(4)
        } else {
            (_recentTools.value + incomingRecent).distinct().take(4)
        }
        val recentArr = JSONArray()
        finalRecent.forEach { recentArr.put(it) }
        val homeGrid = if (obj.has("homeGridView")) obj.optBoolean("homeGridView") else _homeGridView.value
        val filesGrid = if (obj.has("filesGridView")) obj.optBoolean("filesGridView") else _filesGridView.value
        val sortField = if (obj.has("filesSortField")) {
            DocumentSortField.fromKey(obj.optString("filesSortField"))
        } else {
            _filesSortField.value
        }
        val sortAsc = if (obj.has("filesSortAscending")) {
            obj.optBoolean("filesSortAscending")
        } else {
            _filesSortAscending.value
        }
        prefs.edit {
            putString("recent_tools_v2_json", recentArr.toString())
            putBoolean("home_grid_view", homeGrid)
            putBoolean("files_grid_view", filesGrid)
            putString(KEY_FILES_SORT_FIELD, sortField.name)
            putBoolean(KEY_FILES_SORT_ASCENDING, sortAsc)
        }
        _recentTools.value = finalRecent
        _homeGridView.value = homeGrid
        _filesGridView.value = filesGrid
        _filesSortField.value = sortField
        _filesSortAscending.value = sortAsc
        return incomingFolders.size
    }

    private fun directorySize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        directorySizeObserver?.invoke(file)
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }

    private companion object {
        const val PREFS_NAME = "mattar_user_preferences"
        const val THUMBNAILS_DIR_NAME = "thumbnails"
        const val KEY_LAST_BACKUP_TIMESTAMP = "last_backup_timestamp_ms"
        const val KEY_LAST_BACKUP_PDF_COUNT = "last_backup_pdf_count"
        const val KEY_LAST_BACKUP_FOLDER_COUNT = "last_backup_folder_count"
        const val KEY_LAST_BACKUP_SIGNATURE_COUNT = "last_backup_signature_count"
        const val KEY_FILES_SORT_FIELD = "files_sort_field"
        const val KEY_FILES_SORT_ASCENDING = "files_sort_ascending"
        const val KEY_NOTIFICATION_PROMPT_SHOWN = "notification_prompt_shown"
        const val KEY_AUTO_SAVE_ENABLED = "auto_save_enabled_v2"
        const val DEFAULT_FREE_SPACE_BYTES = 64L * 1024 * 1024 * 1024
        const val MIN_DEVICE_FREE_SPACE_BYTES = 1024L * 1024L * 1024L
    }
}
