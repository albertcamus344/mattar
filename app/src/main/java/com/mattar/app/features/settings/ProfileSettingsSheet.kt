package com.mattar.app.features.settings

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.mattar.app.BuildConfig
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DeleteSavedSignatureDialog
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarSegmentedCard
import com.mattar.app.designsystem.components.MattarSegmentedSection
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.designsystem.components.MattarSwitch
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.components.springContainerClick
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.SegmentedGroupPosition
import com.mattar.app.designsystem.theme.buildMattarSeedColorScheme
import com.mattar.app.designsystem.theme.segmentedGroupItemShape
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.EditorMode
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.ThemeMode
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.model.formatBackupTimestamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class SettingsPickerSheet {
    Theme,
    AccentColor,
    PageSize,
    LibraryLayout,
    OpeningMode,
    Signatures,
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
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var activePickerSheet by remember { mutableStateOf<SettingsPickerSheet?>(null) }
    var pendingDeleteSignature by remember { mutableStateOf<SavedSignature?>(null) }
    var isHubScrolled by remember { mutableStateOf(false) }

    val activeTheme = ThemeMode.fromKey(profile.themeMode)
    val activeAccent = AccentPalette.fromKey(profile.accentPalette)
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val isDarkPreview = when (activeTheme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val layoutSummary = when {
        homeGridView && filesGridView -> "Grid"
        !homeGridView && !filesGridView -> "List"
        else -> "Mixed"
    }

    fun openExternalLink(url: String) {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!opened) {
            onMessage("No browser app available to open link")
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
            SettingsTopBar(
                title = "Settings",
                isScrolled = isHubScrolled,
                backContentDescription = "Back",
                backButtonTestTag = "settings_back_button",
                onBackClick = onDismiss,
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
                            title = "Theme",
                            trailingText = activeTheme.label,
                            shape = itemShape,
                            testTag = "settings_theme_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.Theme },
                        )
                    }
                    if (supportsDynamic) {
                        add { itemShape ->
                            SettingsSwitchCard(
                                icon = MaterialSymbols.AutoAwesome,
                                title = "Dynamic color",
                                subtitle = "Match wallpaper colors",
                                checked = profile.useDynamicColor,
                                shape = itemShape,
                                testTag = "settings_dynamic_color_switch",
                                onCheckedChange = { enabled ->
                                    onUpdateProfile { it.copy(useDynamicColor = enabled) }
                                },
                            )
                        }
                    }
                    add { itemShape ->
                        val dynamicOverridesAccent = supportsDynamic && profile.useDynamicColor
                        SettingsRowCard(
                            icon = MaterialSymbols.Palette,
                            title = "Accent color",
                            subtitle = if (dynamicOverridesAccent) "Using system colors" else null,
                            trailingText = if (dynamicOverridesAccent) null else activeAccent.label,
                            shape = itemShape,
                            testTag = "settings_accent_color_row",
                            onClick = if (dynamicOverridesAccent) {
                                null
                            } else {
                                { activePickerSheet = SettingsPickerSheet.AccentColor }
                            },
                        )
                    }
                    add { itemShape ->
                        SettingsSwitchCard(
                            icon = MaterialSymbols.Tune,
                            title = "Reduce motion",
                            subtitle = "Simplify animations and transitions",
                            checked = profile.reduceMotion,
                            shape = itemShape,
                            testTag = "settings_reduce_motion_switch",
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(reduceMotion = enabled) }
                            },
                        )
                    }
                }

                val editorItems = listOf<@Composable (Shape) -> Unit>(
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.NoteAdd,
                            title = "Default page size",
                            trailingText = profile.defaultPageSize,
                            shape = itemShape,
                            testTag = "settings_page_size_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.PageSize },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.FormatListBulleted,
                            title = "Library layout",
                            trailingText = layoutSummary,
                            shape = itemShape,
                            testTag = "settings_library_layout_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.LibraryLayout },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.EditNote,
                            title = "Default opening mode",
                            trailingText = editorModeDisplayName(profile.defaultEditorMode),
                            shape = itemShape,
                            testTag = "settings_opening_mode_row",
                            onClick = { activePickerSheet = SettingsPickerSheet.OpeningMode },
                        )
                    },
                    { itemShape ->
                        SettingsSwitchCard(
                            icon = MaterialSymbols.Check,
                            title = "Auto-save edits",
                            subtitle = "Save changes automatically",
                            checked = profile.autoSaveEnabled,
                            shape = itemShape,
                            testTag = "settings_auto_save_switch",
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(autoSaveEnabled = enabled) }
                            },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Draw,
                            title = "Saved signatures",
                            subtitle = if (savedSignatures.isEmpty()) "None saved" else "${savedSignatures.size} saved",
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

                val aboutItems = listOf<@Composable (Shape) -> Unit>(
                    { itemShape ->
                        SettingsRowCard(
                            icon = null,
                            title = "Mattar",
                            subtitle = null,
                            trailingText = "v${BuildConfig.VERSION_NAME}",
                            shape = itemShape,
                            onClick = null,
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.BugReport,
                            title = "Report a bug",
                            showChevron = true,
                            shape = itemShape,
                            testTag = "settings_about_report_bug",
                            onClick = { openExternalLink(bugReportUrl) },
                        )
                    },
                    { itemShape ->
                        SettingsRowCard(
                            icon = MaterialSymbols.Description,
                            title = "Changelog",
                            subtitle = "Available after first release",
                            showChevron = false,
                            enabled = false,
                            shape = itemShape,
                            testTag = "settings_about_changelog",
                            onClick = null,
                        )
                    },
                )

                val sections = listOf(
                    "Appearance" to appearanceItems,
                    "Documents & editor" to editorItems,
                    "About" to aboutItems,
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
                    sections.forEach { (sectionTitle, sectionItems) ->
                        item(key = "section_$sectionTitle") {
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
                title = "Theme",
                onDismiss = { activePickerSheet = null },
            ) {
                themeModes.forEach { mode ->
                    SettingsRadioOptionRow(
                        label = mode.label,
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
                title = "Accent color",
                onDismiss = { activePickerSheet = null },
            ) {
                AccentPalette.entries.forEach { palette ->
                    val previewScheme = remember(palette, isDarkPreview) {
                        buildMattarSeedColorScheme(palette, isDark = isDarkPreview)
                    }
                    SettingsRadioOptionRow(
                        label = palette.label,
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
            val pageSizes = listOf("A4", "US Letter")
            SettingsRadioDialog(
                title = "Default page size",
                onDismiss = { activePickerSheet = null },
            ) {
                pageSizes.forEach { size ->
                    SettingsRadioOptionRow(
                        label = size,
                        selected = profile.defaultPageSize == size,
                        testTag = "page_size_${size.lowercase().replace(' ', '_')}",
                        onClick = {
                            onUpdateProfile { it.copy(defaultPageSize = size) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.LibraryLayout -> {
            val layoutOptions = listOf("List" to false, "Grid" to true)
            SettingsRadioDialog(
                title = "Library layout",
                dismissLabel = "Done",
                onDismiss = { activePickerSheet = null },
            ) {
                Text(
                    text = "Home",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 2.dp),
                )
                Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    layoutOptions.forEach { (label, isGrid) ->
                        SettingsRadioOptionRow(
                            label = label,
                            selected = homeGridView == isGrid,
                            testTag = "home_layout_${label.lowercase()}",
                            onClick = { onSetHomeGridView(isGrid) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Files",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 2.dp),
                )
                Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    layoutOptions.forEach { (label, isGrid) ->
                        SettingsRadioOptionRow(
                            label = label,
                            selected = filesGridView == isGrid,
                            testTag = "files_layout_${label.lowercase()}",
                            onClick = { onSetFilesGridView(isGrid) },
                        )
                    }
                }
            }
        }

        SettingsPickerSheet.OpeningMode -> {
            val editorModes = listOf(EditorMode.Read, EditorMode.Edit, EditorMode.Annotate, EditorMode.Sign)
            SettingsRadioDialog(
                title = "Default opening mode",
                onDismiss = { activePickerSheet = null },
            ) {
                editorModes.forEach { mode ->
                    val label = editorModeDisplayName(mode)
                    SettingsRadioOptionRow(
                        label = label,
                        selected = profile.defaultEditorMode == mode,
                        testTag = "editor_mode_${label.lowercase()}",
                        onClick = {
                            onUpdateProfile { it.copy(defaultEditorMode = mode) }
                            activePickerSheet = null
                        },
                    )
                }
            }
        }

        SettingsPickerSheet.Signatures -> {
            val paperBg = LocalMattarExtendedColors.current.documentPaper
            MattarModalBottomSheet(
                onDismissRequest = { activePickerSheet = null },
                scrollable = true,
                bottomPadding = 16.dp,
                paneTitle = "Saved signatures",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manage_signatures_sheet"),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    MattarSheetHeader(
                        title = "Saved signatures",
                        onDismiss = { activePickerSheet = null },
                    )
                    if (savedSignatures.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            color = scheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = "No saved signatures yet.",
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
                                                    contentDescription = if (sig.isInitials) "Initials preview" else "Signature preview",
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
                                            text = if (sig.isInitials) "Initials" else "Signature",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = scheme.onSurface,
                                        )
                                        Text(
                                            text = formatBackupTimestamp(sig.createdAt),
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
                                            contentDescription = "Delete signature",
                                            tint = scheme.error,
                                        )
                                    }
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
    subtitle: String? = null,
    dismissLabel: String = "Cancel",
    content: @Composable ColumnScope.() -> Unit,
) {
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
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                content()
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = dismissLabel,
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .testTag(testTag)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Spacer(Modifier.width(12.dp))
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
            }
            if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
            modifier = cardModifier.semantics(mergeDescendants = true) {},
            contentAlignment = Alignment.CenterStart,
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsSwitchCard(
    icon: ImageVector?,
    title: String,
    checked: Boolean,
    shape: Shape,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String = "",
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clip(shape)
            .testTag(testTag)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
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
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        MattarSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = true,
        )
    }
}

@Composable
private fun SettingsTopBar(
    title: String,
    isScrolled: Boolean,
    backContentDescription: String,
    backButtonTestTag: String?,
    onBackClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (isScrolled) {
            scheme.surfaceContainerHigh
        } else {
            scheme.surfaceContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "settings_top_bar_container",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 64.dp)
                .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBackClick,
                modifier = Modifier
                    .size(48.dp)
                    .then(if (backButtonTestTag != null) Modifier.testTag(backButtonTestTag) else Modifier),
            ) {
                Icon(
                    imageVector = MaterialSymbols.ArrowBack,
                    contentDescription = backContentDescription,
                    tint = scheme.onSurface,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                fontSize = 26.sp,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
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
internal fun AppearanceSettingsPage(
    profile: UserProfilePreferences,
    onUpdateProfile: ((UserProfilePreferences) -> UserProfilePreferences) -> Unit,
    modifier: Modifier = Modifier,
    onScrolledChange: (Boolean) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val extendedColors = LocalMattarExtendedColors.current
    val activeThemeMode = ThemeMode.fromKey(profile.themeMode)
    val activeAccent = AccentPalette.fromKey(profile.accentPalette)
    val themeModes = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.AMOLED)
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicOverridesAccent = supportsDynamic && profile.useDynamicColor
    val isDarkPreview = when (activeThemeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }

    val listState = rememberLazyListState()
    TrackListScrollState(listState, onScrolledChange)

    LazyColumn(
        state = listState,
        modifier = modifier
            .testTag("appearance_settings_list")
            .alwaysVerticalStretchOverscroll {
                listState.canScrollForward || listState.canScrollBackward
            },
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            MattarSegmentedSection("Display", headerTopPadding = 0.dp) {
                MattarSegmentedCard(SegmentedGroupPosition.Top) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "Theme",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                        val selectedThemeIndex = themeModes.indexOf(activeThemeMode).coerceAtLeast(0)
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val useHorizontalScroll = maxWidth < 360.dp
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (useHorizontalScroll) {
                                            Modifier.horizontalScroll(rememberScrollState())
                                        } else {
                                            Modifier
                                        },
                                    ),
                            ) {
                                ConnectedButtonGroup(
                                    items = themeModes,
                                    selectedIndex = selectedThemeIndex,
                                    onSelect = { idx ->
                                        onUpdateProfile { it.copy(themeMode = themeModes[idx].key) }
                                    },
                                    equalWeight = !useHorizontalScroll,
                                    itemContentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    itemModifier = { _, mode ->
                                        Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                                            .testTag("theme_mode_${mode.key.lowercase()}")
                                    },
                                    itemLabel = { _, mode -> mode.label },
                                ) { _, mode, selected ->
                                    val modeIcon = when (mode) {
                                        ThemeMode.SYSTEM -> MaterialSymbols.BrightnessAuto
                                        ThemeMode.LIGHT -> MaterialSymbols.LightMode
                                        ThemeMode.DARK -> MaterialSymbols.DarkMode
                                        ThemeMode.AMOLED -> MaterialSymbols.Contrast
                                    }
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = modeIcon,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = mode.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (supportsDynamic) {
                    MattarSegmentedCard(SegmentedGroupPosition.Middle) {
                        SettingsSwitchRow(
                            icon = MaterialSymbols.AutoAwesome,
                            title = "Dynamic color",
                            checked = profile.useDynamicColor,
                            testTag = "settings_dynamic_color_switch",
                            onCheckedChange = { enabled ->
                                onUpdateProfile { it.copy(useDynamicColor = enabled) }
                            },
                        )
                    }
                }

                MattarSegmentedCard(SegmentedGroupPosition.Bottom) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Accent palette",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = if (dynamicOverridesAccent) {
                                    "Overridden while Dynamic color is on — turn off Dynamic color to apply ${activeAccent.label}"
                                } else {
                                    "Active preset: ${activeAccent.label}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val fontScale = LocalDensity.current.fontScale
                            val maxPerRow = if (maxWidth < 380.dp || fontScale > 1.25f) 3 else 6
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (dynamicOverridesAccent) 0.65f else 1f),
                                maxItemsInEachRow = maxPerRow,
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AccentPalette.entries.forEach { palette ->
                                    val isSelected = activeAccent == palette
                                    val previewScheme = remember(palette, isDarkPreview) {
                                        buildMattarSeedColorScheme(palette, isDark = isDarkPreview)
                                    }
                                    val swatchColor = previewScheme.primary
                                    val checkTint = previewScheme.onPrimary
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                                            .semantics(mergeDescendants = true) {
                                                role = Role.RadioButton
                                                selected = isSelected
                                                contentDescription = "${palette.label} accent palette"
                                            }
                                            .testTag("accent_palette_${palette.key.lowercase()}")
                                            .springClick(
                                                onClick = {
                                                    onUpdateProfile { it.copy(accentPalette = palette.key) }
                                                },
                                            )
                                            .padding(vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(swatchColor)
                                                .border(
                                                    width = if (isSelected) 2.5.dp else 1.dp,
                                                    color = if (isSelected) scheme.onSurface else extendedColors.borderStrong,
                                                    shape = CircleShape,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = MaterialSymbols.Check,
                                                    contentDescription = null,
                                                    tint = checkTint,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = palette.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) scheme.onSurface else scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            MattarSegmentedSection("Accessibility", headerTopPadding = 0.dp) {
                MattarSegmentedCard(SegmentedGroupPosition.Single) {
                    SettingsSwitchRow(
                        icon = MaterialSymbols.Gesture,
                        title = "Reduce motion",
                        checked = profile.reduceMotion,
                        testTag = "settings_reduce_motion_switch",
                        onCheckedChange = { enabled ->
                            onUpdateProfile { it.copy(reduceMotion = enabled) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector?,
    title: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String = "",
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 72.dp)
            .testTag(testTag)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = scheme.onSurface,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        MattarSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = true,
        )
    }
}

private fun editorModeDisplayName(mode: EditorMode): String = when (mode) {
    EditorMode.Read -> "Read"
    EditorMode.Edit -> "Edit"
    EditorMode.Annotate -> "Annotate"
    EditorMode.Sign -> "Sign"
    EditorMode.Organize -> "Organize"
}
