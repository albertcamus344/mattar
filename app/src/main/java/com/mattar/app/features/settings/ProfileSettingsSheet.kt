package com.mattar.app.features.settings

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.mattar.app.BuildConfig
import com.mattar.app.R
import com.mattar.app.data.AppStorageUsage
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.data.StoragePreflightChecker
import com.mattar.app.designsystem.components.DeleteSavedSignatureDialog
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarSegmentedCard
import com.mattar.app.designsystem.components.MattarSegmentedSection
import com.mattar.app.designsystem.components.MattarSelectableOptionRow
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.springContainerClick
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.buildMattarSeedColorScheme
import com.mattar.app.designsystem.theme.segmentedGroupItemShape
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.EditorMode
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.ThemeMode
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.model.formatBackupTimestampText
import com.mattar.app.model.formatBytes
import com.mattar.app.pipelines.OcrScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class SettingsPickerSheet {
    Theme,
    AccentColor,
    PageSize,
    ScanExportPageSize,
    ScanExportQuality,
    ScanOcrScript,
    LibraryLayout,
    OpeningMode,
    Signatures,
    Help,
    Changelog,
}

/**
 * Full-screen Settings screen displaying Appearance, Documents & editor,
 * and About inline inside connected segmented cards matching [ToolsScreen], with centered
 * radio-button selection dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSettingsSheet(
    profile: UserProfilePreferences,
    savedSignatures: List<SavedSignature>,
    homeGridView: Boolean = false,
    filesGridView: Boolean = false,
    onSetHomeGridView: (Boolean) -> Unit = {},
    onSetFilesGridView: (Boolean) -> Unit = {},
    onUpdateProfile: ((UserProfilePreferences) -> UserProfilePreferences) -> Unit,
    onDeleteSignature: (String) -> Unit,
    onLoadSignatureBitmap: suspend (SavedSignature) -> Bitmap? = { sig ->
        withContext(Dispatchers.IO) {
            val file = File(sig.filePath)
            if (file.isFile) {
                runCatching {
                    com.mattar.app.data.BoundedBitmapDecoder.decodeFile(
                        file = file,
                        maxLongEdge = com.mattar.app.data.BoundedBitmapDecoder.SIGNATURE_MAX_LONG_EDGE,
                        preferredConfig = Bitmap.Config.ARGB_8888,
                    )
                }.getOrNull()
            } else {
                null
            }
        }
    },
    onMessage: (String) -> Unit = {},
    onOpenWelcomeGuide: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var activePickerSheet by remember { mutableStateOf<SettingsPickerSheet?>(null) }
    var pendingDeleteSignature by remember { mutableStateOf<SavedSignature?>(null) }
    var isHubScrolled by remember { mutableStateOf(false) }
    var cacheRefreshNonce by remember { mutableIntStateOf(0) }
    var isClearingCache by remember { mutableStateOf(false) }
    val storageUsage by produceState<AppStorageUsage?>(
        initialValue = null,
        key1 = cacheRefreshNonce,
    ) {
        value = StoragePreflightChecker.computeStorageUsage(context)
    }

    val activeTheme = ThemeMode.fromKey(profile.themeMode)
    val activeAccent = AccentPalette.fromKey(profile.accentPalette)
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val isDarkPreview = when (activeTheme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val layoutSummary = when {
        homeGridView && filesGridView -> stringResource(R.string.settings_layout_grid)
        !homeGridView && !filesGridView -> stringResource(R.string.settings_layout_list)
        else -> stringResource(R.string.settings_layout_mixed)
    }

    fun openExternalLink(url: String) {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!opened) {
            onMessage(resources.getString(R.string.settings_no_browser_message))
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_page"),
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val backCd = stringResource(R.string.common_back)
            MattarTopAppBar(
                title = stringResource(R.string.settings_title),
                isScrolled = isHubScrolled,
                applyStatusBarsPadding = true,
                navigationIcon = {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("settings_back_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.ArrowBack,
                            contentDescription = backCd,
                            tint = scheme.onSurface,
                        )
                    }
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.TopCenter,
            ) {
                val listState = rememberLazyListState()
                TrackListScrollState(listState) { isHubScrolled = it }

                val appearanceItems = buildList<@Composable (Shape) -> Unit> {
                    add { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.DarkMode,
                            title = stringResource(R.string.settings_theme_title),
                            subtitle = themeModeDisplayName(activeTheme),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_theme_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.Theme },
                        )
                    }
                    if (supportsDynamic) {
                        add { itemShape ->
                            MattarSwitchRow(
                                title = stringResource(R.string.settings_dynamic_color_title),
                                subtitle = stringResource(R.string.settings_dynamic_color_subtitle),
                                checked = profile.useDynamicColor,
                                onCheckedChange = { enabled ->
                                    onUpdateProfile { it.copy(useDynamicColor = enabled) }
                                },
                                modifier = Modifier.testTag("settings_dynamic_color_switch"),
                                shape = itemShape,
                                minHeight = 64.dp,
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                                leadingIcon = {
                                    Icon(
                                        imageVector = MaterialSymbols.Tune,
                                        contentDescription = null,
                                        tint = scheme.onSurface,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                            )
                        }
                    }
                    add { itemShape ->
                        val dynamicOverridesAccent = supportsDynamic && profile.useDynamicColor
                        SettingsRowCard(
                            icon = MaterialSymbols.Palette,
                            title = stringResource(R.string.settings_accent_color_title),
                            subtitle = if (dynamicOverridesAccent) {
                                stringResource(R.string.settings_accent_using_system_colors)
                            } else {
                                accentPaletteDisplayName(activeAccent)
                            },
                            showChevron = !dynamicOverridesAccent,
                            shape = itemShape,
                            enabled = !dynamicOverridesAccent,
                            testTag = "settings_accent_color_row",
                            onClick = if (dynamicOverridesAccent) {
                                null
                            } else {
                                { activePickerSheet = SettingsPickerSheet.AccentColor }
                            },
                        )
                    }
                    add { itemShape ->
                        MattarSwitchRow(
                            title = stringResource(R.string.settings_reduce_motion_title),
                            subtitle = stringResource(R.string.settings_reduce_motion_subtitle),
                            checked = profile.reduceMotion,
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(reduceMotion = enabled) }
                            },
                            modifier = Modifier.testTag("settings_reduce_motion_switch"),
                            shape = itemShape,
                            minHeight = 64.dp,
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.Tune,
                                    contentDescription = null,
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                        )
                    }
                }

                val editorItems = listOf<@Composable (Shape) -> Unit>(
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.NoteAdd,
                            title = stringResource(R.string.settings_default_page_size_title),
                            subtitle = pageSizeDisplayName(profile.defaultPageSize),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_page_size_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.PageSize },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.DocumentScanner,
                            title = stringResource(R.string.settings_scan_page_size_title),
                            subtitle = scanPageSizeDisplayName(
                                scanExportPageSize = profile.scanExportPageSize,
                                defaultPageSize = profile.defaultPageSize,
                            ),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_scan_page_size_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.ScanExportPageSize },
                        )
                    },
                    { itemShape ->
                        val resolvedScanQuality = profile.resolveScanExportOptions().quality
                        SettingsRowCard(
                            icon = MaterialSymbols.Tune,
                            title = stringResource(R.string.settings_scan_export_quality_title),
                            subtitle = scanQualityDisplayName(resolvedScanQuality),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_scan_export_quality_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.ScanExportQuality },
                        )
                    },
                    { itemShape ->
                        val resolvedScanOcrScript = profile.resolveScanExportOptions().ocrScript
                        SettingsRowCard(
                            icon = MaterialSymbols.DocumentScanner,
                            title = stringResource(R.string.settings_default_ocr_script_title),
                            subtitle = stringResource(resolvedScanOcrScript.labelRes),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_default_ocr_script_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.ScanOcrScript },
                        )
                    },
                    { itemShape ->
                        MattarSwitchRow(
                            title = stringResource(R.string.settings_scan_searchable_pdf_title),
                            subtitle = stringResource(R.string.settings_scan_searchable_pdf_subtitle),
                            checked = profile.scanEmbedOcrText,
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(scanEmbedOcrText = enabled) }
                            },
                            modifier = Modifier.testTag("settings_scan_searchable_pdf_switch"),
                            shape = itemShape,
                            minHeight = 64.dp,
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.DocumentScanner,
                                    contentDescription = null,
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.FormatListBulleted,
                            title = stringResource(R.string.settings_library_layout_title),
                            subtitle = layoutSummary,
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_library_layout_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.LibraryLayout },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.EditNote,
                            title = stringResource(R.string.settings_default_opening_mode_title),
                            subtitle = editorModeDisplayName(profile.defaultEditorMode),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_opening_mode_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.OpeningMode },
                        )
                    },
                    { itemShape ->
                        MattarSwitchRow(
                            title = stringResource(R.string.settings_auto_save_title),
                            subtitle = stringResource(R.string.settings_auto_save_subtitle),
                            checked = profile.autoSaveEnabled,
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(autoSaveEnabled = enabled) }
                            },
                            modifier = Modifier.testTag("settings_auto_save_switch"),
                            shape = itemShape,
                            minHeight = 64.dp,
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.Check,
                                    contentDescription = null,
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Draw,
                            title = stringResource(R.string.settings_saved_signatures_title),
                            subtitle = if (savedSignatures.isEmpty()) {
                                stringResource(R.string.settings_saved_signatures_none)
                            } else {
                                pluralStringResource(
                                    R.plurals.settings_saved_signatures_count,
                                    savedSignatures.size,
                                    savedSignatures.size,
                                )
                            },
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_manage_signatures_button",
                            onClick = { activePickerSheet = SettingsPickerSheet.Signatures },
                        )
                    },
                )

                val bugReportUrl = "https://github.com/albertcamus344/mattar/issues/new".toUri()
                    .buildUpon()
                    .appendQueryParameter("labels", "bug")
                    .appendQueryParameter(
                        "body",
                        buildString {
                            appendLine("### Describe the bug")
                            appendLine()
                            appendLine("### Steps to reproduce")
                            appendLine()
                            appendLine("### Device info")
                            appendLine("- App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                            appendLine("- Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                            append("- Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                        },
                    )
                    .build()
                    .toString()

                val storageItems = listOf<@Composable (Shape) -> Unit>(
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Description,
                            title = stringResource(R.string.settings_storage_documents_title),
                            trailingText = storageUsage?.let { formatBytes(it.documentsBytes) }
                                ?: stringResource(R.string.settings_storage_calculating),
                            shape = itemShape,
                            testTag = "settings_storage_documents_row",
                            onClick = null,
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Layers,
                            title = stringResource(R.string.settings_storage_cache_title),
                            trailingText = storageUsage?.let { formatBytes(it.tempCacheBytes) }
                                ?: stringResource(R.string.settings_storage_calculating),
                            shape = itemShape,
                            testTag = "settings_storage_cache_row",
                            onClick = null,
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.CleaningServices,
                            title = stringResource(
                                if (isClearingCache) {
                                    R.string.settings_clear_cache_clearing
                                } else {
                                    R.string.settings_clear_cache_title
                                },
                            ),
                            subtitle = stringResource(R.string.settings_clear_cache_subtitle),
                            enabled = !isClearingCache,
                            shape = itemShape,
                            testTag = "settings_clear_cache_row",
                            onClick = {
                                if (!isClearingCache) {
                                    isClearingCache = true
                                    scope.launch {
                                        val freed = try {
                                            StoragePreflightChecker.clearTemporaryCache(context)
                                        } finally {
                                            isClearingCache = false
                                            cacheRefreshNonce++
                                        }
                                        val msg = if (freed > 0L) {
                                            resources.getString(R.string.settings_clear_cache_done, formatBytes(freed))
                                        } else {
                                            resources.getString(R.string.settings_clear_cache_already_empty)
                                        }
                                        onMessage(msg)
                                    }
                                }
                            },
                        )
                    },
                )

                val aboutItems = listOf<@Composable (Shape) -> Unit>(
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.PictureAsPdf,
                            title = stringResource(R.string.app_name),
                            subtitle = null,
                            trailingText = stringResource(R.string.settings_version_label, BuildConfig.VERSION_NAME),
                            shape = itemShape,
                            testTag = "settings_about_app",
                            onClick = null,
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Info,
                            title = stringResource(R.string.settings_help_title),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_about_help",
                            onClick = { activePickerSheet = SettingsPickerSheet.Help },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Description,
                            title = stringResource(R.string.settings_changelog_title),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_about_changelog",
                            onClick = { activePickerSheet = SettingsPickerSheet.Changelog },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.BugReport,
                            title = stringResource(R.string.settings_report_bug_title),
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_about_report_bug",
                            onClick = { openExternalLink(bugReportUrl) },
                        )
                    },
                )

                val sections = listOf(
                    Triple("section_appearance", stringResource(R.string.settings_section_appearance), appearanceItems),
                    Triple("section_documents_editor", stringResource(R.string.settings_section_documents_editor), editorItems),
                    Triple("section_storage_cache", stringResource(R.string.settings_section_storage_cache), storageItems),
                    Triple("section_about", stringResource(R.string.settings_section_about), aboutItems),
                )

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 640.dp)
                        .alwaysVerticalStretchOverscroll {
                            listState.canScrollForward || listState.canScrollBackward
                        },
                    contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    sections.forEach { (sectionKey, sectionTitle, sectionItems) ->
                        item(key = sectionKey) {
                            MattarSegmentedSection(title = sectionTitle) {
                                sectionItems.forEachIndexed { idx, renderItem ->
                                    val itemShape = segmentedGroupItemShape(
                                        index = idx,
                                        count = sectionItems.size,
                                    )
                                    MattarSegmentedCard(
                                        index = idx,
                                        count = sectionItems.size,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    ) {
                                        renderItem(itemShape)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (activePickerSheet) {
        SettingsPickerSheet.Theme -> {
            val themeModes = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.AMOLED)
            SettingsRadioDialog(
                title = stringResource(R.string.settings_theme_title),
                onDismiss = { activePickerSheet = null },
            ) {
                themeModes.forEach { mode ->
                    SettingsRadioOptionRow(
                        label = themeModeDisplayName(mode),
                        selected = activeTheme == mode,
                        testTag = "theme_mode_${mode.key.lowercase()}",
                        onClick = {
                            onUpdateProfile { it.copy(themeMode = mode.key) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.AccentColor -> {
            val extendedColors = LocalMattarExtendedColors.current
            SettingsRadioDialog(
                title = stringResource(R.string.settings_accent_color_title),
                onDismiss = { activePickerSheet = null },
            ) {
                AccentPalette.entries.forEach { palette ->
                    val previewScheme = remember(palette, isDarkPreview) {
                        buildMattarSeedColorScheme(palette, isDark = isDarkPreview)
                    }
                    SettingsRadioOptionRow(
                        label = accentPaletteDisplayName(palette),
                        selected = activeAccent == palette,
                        testTag = "accent_palette_${palette.key.lowercase()}",
                        trailingContent = {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(previewScheme.primary)
                                    .border(1.dp, extendedColors.borderStrong, CircleShape),
                            )
                        },
                        onClick = {
                            onUpdateProfile { it.copy(accentPalette = palette.key) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.PageSize -> {
            val pageSizes = listOf(
                Triple("A4", "a4", stringResource(R.string.settings_page_size_a4)),
                Triple("US Letter", "us_letter", stringResource(R.string.settings_page_size_us_letter)),
            )
            SettingsRadioDialog(
                title = stringResource(R.string.settings_default_page_size_title),
                onDismiss = { activePickerSheet = null },
            ) {
                pageSizes.forEach { (storedValue, tagSuffix, label) ->
                    SettingsRadioOptionRow(
                        label = label,
                        selected = profile.defaultPageSize == storedValue,
                        testTag = "page_size_$tagSuffix",
                        onClick = {
                            onUpdateProfile { current ->
                                current.copy(defaultPageSize = storedValue)
                            }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.ScanExportPageSize -> {
            val selectedOverride = profile.scanExportPageSize
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { key ->
                    ScanPdfPageSize.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
                }
            val scanPageSizeOptions: List<Triple<String?, String, String>> = listOf(
                Triple(
                    null,
                    "match_default",
                    stringResource(R.string.settings_scan_page_size_match_default),
                ),
                Triple(
                    ScanPdfPageSize.FIT_SCAN.name,
                    "fit_scan",
                    stringResource(R.string.settings_scan_page_size_fit_scan),
                ),
                Triple(
                    ScanPdfPageSize.A4.name,
                    "a4",
                    stringResource(R.string.settings_page_size_a4),
                ),
                Triple(
                    ScanPdfPageSize.LETTER.name,
                    "us_letter",
                    stringResource(R.string.settings_page_size_us_letter),
                ),
            )
            SettingsRadioDialog(
                title = stringResource(R.string.settings_scan_page_size_title),
                onDismiss = { activePickerSheet = null },
            ) {
                scanPageSizeOptions.forEach { (storedValue, tagSuffix, label) ->
                    val isSelected = if (storedValue == null) {
                        selectedOverride == null
                    } else {
                        selectedOverride?.name == storedValue
                    }
                    SettingsRadioOptionRow(
                        label = label,
                        selected = isSelected,
                        testTag = "scan_page_size_$tagSuffix",
                        onClick = {
                            onUpdateProfile { current ->
                                current.copy(scanExportPageSize = storedValue)
                            }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.ScanExportQuality -> {
            val resolvedScanQuality = profile.resolveScanExportOptions().quality
            SettingsRadioDialog(
                title = stringResource(R.string.settings_scan_export_quality_title),
                onDismiss = { activePickerSheet = null },
            ) {
                ScanPdfQuality.entries.forEach { qualityOption ->
                    SettingsRadioOptionRow(
                        label = scanQualityDisplayName(qualityOption),
                        selected = resolvedScanQuality == qualityOption,
                        testTag = "scan_quality_${qualityOption.name.lowercase()}",
                        onClick = {
                            onUpdateProfile { it.copy(scanExportQuality = qualityOption.name) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.ScanOcrScript -> {
            val resolvedOcrScript = profile.resolveScanExportOptions().ocrScript
            SettingsRadioDialog(
                title = stringResource(R.string.settings_default_ocr_script_title),
                onDismiss = { activePickerSheet = null },
            ) {
                OcrScript.entries.forEach { scriptOption ->
                    SettingsRadioOptionRow(
                        label = stringResource(scriptOption.labelRes),
                        selected = resolvedOcrScript == scriptOption,
                        testTag = "scan_ocr_script_${scriptOption.name.lowercase()}",
                        onClick = {
                            onUpdateProfile { it.copy(scanOcrScript = scriptOption.name) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.LibraryLayout -> {
            val layoutOptions = listOf(
                Triple("list", stringResource(R.string.settings_layout_list), false),
                Triple("grid", stringResource(R.string.settings_layout_grid), true),
            )
            SettingsRadioDialog(
                title = stringResource(R.string.settings_library_layout_title),
                dismissLabel = null,
                confirmLabel = stringResource(R.string.common_done),
                applySelectableGroup = false,
                onDismiss = { activePickerSheet = null },
            ) {
                Text(
                    text = stringResource(R.string.common_home),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 2.dp),
                )
                Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    layoutOptions.forEach { (tagSuffix, label, isGrid) ->
                        SettingsRadioOptionRow(
                            label = label,
                            selected = homeGridView == isGrid,
                            testTag = "home_layout_$tagSuffix",
                            onClick = { onSetHomeGridView(isGrid) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.common_files),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 2.dp),
                )
                Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    layoutOptions.forEach { (tagSuffix, label, isGrid) ->
                        SettingsRadioOptionRow(
                            label = label,
                            selected = filesGridView == isGrid,
                            testTag = "files_layout_$tagSuffix",
                            onClick = { onSetFilesGridView(isGrid) },
                        )
                    }
                }
            }
        }

        SettingsPickerSheet.OpeningMode -> {
            val editorModes = listOf(EditorMode.Read, EditorMode.Edit, EditorMode.Annotate, EditorMode.Sign)
            SettingsRadioDialog(
                title = stringResource(R.string.settings_default_opening_mode_title),
                onDismiss = { activePickerSheet = null },
            ) {
                editorModes.forEach { mode ->
                    val label = editorModeDisplayName(mode)
                    SettingsRadioOptionRow(
                        label = label,
                        selected = profile.defaultEditorMode == mode,
                        testTag = "editor_mode_${mode.name.lowercase()}",
                        onClick = {
                            onUpdateProfile { it.copy(defaultEditorMode = mode) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.Help -> {
            val helpTitle = stringResource(R.string.settings_help_dialog_title)
            val topics = listOf(
                R.string.settings_help_topic_scanning_title to R.string.settings_help_topic_scanning_body,
                R.string.settings_help_topic_annotations_title to R.string.settings_help_topic_annotations_body,
                R.string.settings_help_topic_forms_title to R.string.settings_help_topic_forms_body,
                R.string.settings_help_topic_privacy_title to R.string.settings_help_topic_privacy_body,
            )
            MattarAlertDialog(
                onDismissRequest = { activePickerSheet = null },
                paneTitle = helpTitle,
                title = { Text(helpTitle, color = scheme.onSurface) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_help_dialog_content"),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        topics.forEach { (titleRes, bodyRes) ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(titleRes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                )
                                Text(
                                    text = stringResource(bodyRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { activePickerSheet = null },
                        modifier = Modifier.testTag("settings_help_dialog_close"),
                    ) {
                        Text(stringResource(R.string.common_done), color = scheme.primary)
                    }
                },
                dismissButton = if (onOpenWelcomeGuide != null) {
                    {
                        TextButton(
                            onClick = {
                                activePickerSheet = null
                                onOpenWelcomeGuide()
                            },
                            modifier = Modifier.testTag("settings_help_reopen_welcome_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_help_reopen_welcome),
                                color = scheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    null
                },
            )
        }

        SettingsPickerSheet.Changelog -> {
            val changelogTitle = stringResource(R.string.settings_changelog_dialog_title)
            val entries = listOf(
                R.string.settings_changelog_entry_flatten,
                R.string.settings_changelog_entry_forms,
                R.string.settings_changelog_entry_storage,
                R.string.settings_changelog_entry_help,
            )
            MattarAlertDialog(
                onDismissRequest = { activePickerSheet = null },
                paneTitle = changelogTitle,
                title = { Text(changelogTitle, color = scheme.onSurface) },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_changelog_dialog_content"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_changelog_version_header, BuildConfig.VERSION_NAME),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary,
                        )
                        entries.forEach { entryRes ->
                            Text(
                                text = "• ${stringResource(entryRes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { activePickerSheet = null },
                        modifier = Modifier.testTag("settings_changelog_dialog_close"),
                    ) {
                        Text(stringResource(R.string.common_done), color = scheme.primary)
                    }
                },
            )
        }

        SettingsPickerSheet.Signatures -> {
            val paperBg = LocalMattarExtendedColors.current.documentPaper
            val signaturesTitle = stringResource(R.string.settings_saved_signatures_title)
            MattarActionSheetScaffold(
                title = signaturesTitle,
                onDismissRequest = { activePickerSheet = null },
                modifier = Modifier.testTag("manage_signatures_sheet"),
                paneTitle = signaturesTitle,
                bottomPadding = 16.dp,
                bodyVerticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (savedSignatures.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = scheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_saved_signatures_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                } else {
                    savedSignatures.forEach { sig ->
                        val bitmapState by produceState<Pair<Boolean, Bitmap?>>(
                            initialValue = false to null,
                            key1 = sig.id,
                            key2 = sig.filePath,
                        ) {
                            value = true to onLoadSignatureBitmap(sig)
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("saved_signature_item_${sig.id}"),
                            shape = MaterialTheme.shapes.large,
                            color = scheme.surfaceContainerLow,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .width(104.dp)
                                        .height(52.dp),
                                    shape = MaterialTheme.shapes.medium,
                                    color = paperBg,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val (loaded, bmp) = bitmapState
                                        when {
                                            !loaded -> MiniLoader(size = 20.dp)
                                            bmp != null -> Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = stringResource(
                                                    if (sig.isInitials) {
                                                        R.string.settings_initials_preview_cd
                                                    } else {
                                                        R.string.settings_signature_preview_cd
                                                    },
                                                ),
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                            else -> Icon(
                                                imageVector = MaterialSymbols.Draw,
                                                contentDescription = null,
                                                tint = scheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (sig.isInitials) R.string.common_initials else R.string.common_signature,
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.onSurface,
                                    )
                                    Text(
                                        text = formatBackupTimestampText(sig.createdAt).asString(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteSignature = sig },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("delete_signature_${sig.id}"),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Delete,
                                        contentDescription = stringResource(R.string.settings_delete_signature_cd),
                                        tint = scheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        null -> Unit
    }

    val deleteSig = pendingDeleteSignature
    if (deleteSig != null) {
        DeleteSavedSignatureDialog(
            isInitials = deleteSig.isInitials,
            onConfirm = {
                val id = deleteSig.id
                pendingDeleteSignature = null
                onDeleteSignature(id)
            },
            onDismiss = { pendingDeleteSignature = null },
        )
    }
}

@Composable
private fun SettingsRadioDialog(
    title: String,
    onDismiss: () -> Unit,
    dismissLabel: String? = stringResource(R.string.common_cancel),
    confirmLabel: String? = null,
    applySelectableGroup: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hasBothButtons = confirmLabel != null && dismissLabel != null
    val primaryActionLabel = confirmLabel ?: dismissLabel ?: stringResource(R.string.common_done)
    val primaryActionTag = if (confirmLabel != null) {
        "settings_radio_dialog_confirm"
    } else {
        "settings_radio_dialog_dismiss"
    }
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = title,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (applySelectableGroup) Modifier.selectableGroup() else Modifier),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                content()
            }
        },
        dismissButton = if (hasBothButtons) {
            {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_radio_dialog_dismiss"),
                ) {
                    Text(
                        text = dismissLabel,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        } else {
            null
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(primaryActionTag),
            ) {
                Text(
                    text = primaryActionLabel,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
    )
}

@Composable
private fun SettingsRadioOptionRow(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    MattarSelectableOptionRow(
        selected = selected,
        onClick = onClick,
        modifier = modifier.testTag(testTag),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (trailingContent != null) {
            Spacer(Modifier.width(12.dp))
            trailingContent()
        }
    }
}

@Composable
private fun SettingsRowCard(
    icon: ImageVector?,
    title: String,
    shape: Shape,
    subtitle: String? = null,
    trailingText: String? = null,
    showChevron: Boolean = false,
    enabled: Boolean = true,
    testTag: String? = null,
    onClick: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val stackTrailingBelowTitle = LocalDensity.current.fontScale > 1.3f
    val cardModifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 64.dp)
        .alpha(if (enabled) 1f else 0.5f)
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = scheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (stackTrailingBelowTitle && !trailingText.isNullOrBlank()) {
                    Text(
                        text = trailingText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!stackTrailingBelowTitle && !trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
            }
            if (showChevron) {
                Icon(
                    imageVector = MaterialSymbols.KeyboardArrowRight,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    if (enabled && onClick != null) {
        Box(
            modifier = cardModifier.springContainerClick(
                shape = shape,
                color = Color.Transparent,
                pressedScale = 0.985f,
                role = Role.Button,
                onClick = onClick,
            ),
            contentAlignment = Alignment.CenterStart,
        ) {
            content()
        }
    } else {
        Box(
            modifier = cardModifier.semantics(mergeDescendants = true) {
                if (!enabled) disabled()
            },
            contentAlignment = Alignment.CenterStart,
        ) {
            content()
        }
    }
}

@Composable
private fun TrackListScrollState(
    listState: androidx.compose.foundation.lazy.LazyListState,
    onScrolledChange: (Boolean) -> Unit,
) {
    val scrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8
        }
    }
    LaunchedEffect(scrolled, onScrolledChange) {
        onScrolledChange(scrolled)
    }
}

@Composable
private fun themeModeDisplayName(mode: ThemeMode): String = stringResource(
    when (mode) {
        ThemeMode.SYSTEM -> R.string.theme_mode_system
        ThemeMode.LIGHT -> R.string.theme_mode_light
        ThemeMode.DARK -> R.string.theme_mode_dark
        ThemeMode.AMOLED -> R.string.theme_mode_amoled
    },
)

@Composable
private fun scanQualityDisplayName(quality: ScanPdfQuality): String = stringResource(
    when (quality) {
        ScanPdfQuality.COMPACT -> R.string.settings_scan_quality_compact
        ScanPdfQuality.STANDARD -> R.string.settings_scan_quality_standard
        ScanPdfQuality.HIGH -> R.string.settings_scan_quality_high
    },
)

@Composable
private fun accentPaletteDisplayName(palette: AccentPalette): String = stringResource(
    when (palette) {
        AccentPalette.OCEAN_BLUE -> R.string.accent_palette_ocean
        AccentPalette.EMERALD_TEAL -> R.string.accent_palette_emerald
        AccentPalette.ROYAL_VIOLET -> R.string.accent_palette_violet
        AccentPalette.AMBER_GOLD -> R.string.accent_palette_amber
        AccentPalette.ROSE_CORAL -> R.string.accent_palette_coral
        AccentPalette.SLATE_MONO -> R.string.accent_palette_slate
    },
)

@Composable
private fun pageSizeDisplayName(pageSize: String): String = when (pageSize) {
    "A4" -> stringResource(R.string.settings_page_size_a4)
    "US Letter" -> stringResource(R.string.settings_page_size_us_letter)
    else -> pageSize
}

@Composable
private fun scanPageSizeDisplayName(
    scanExportPageSize: String?,
    defaultPageSize: String,
): String {
    val parsed = scanExportPageSize
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { key ->
            ScanPdfPageSize.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
        }
    return when (parsed) {
        ScanPdfPageSize.FIT_SCAN -> stringResource(R.string.settings_scan_page_size_fit_scan)
        ScanPdfPageSize.A4 -> stringResource(R.string.settings_page_size_a4)
        ScanPdfPageSize.LETTER -> stringResource(R.string.settings_page_size_us_letter)
        null -> stringResource(
            R.string.settings_scan_page_size_match_default_summary,
            pageSizeDisplayName(defaultPageSize),
        )
    }
}

@Composable
private fun editorModeDisplayName(mode: EditorMode): String = stringResource(
    when (mode) {
        EditorMode.Read -> R.string.editor_mode_read
        EditorMode.Edit -> R.string.editor_mode_edit
        EditorMode.Annotate -> R.string.editor_mode_annotate
        EditorMode.Sign -> R.string.editor_mode_sign
        EditorMode.Organize -> R.string.editor_mode_organize
    },
)
