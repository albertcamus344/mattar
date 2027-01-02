package com.mattar.app.features.viewer

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.AccessibleIconAction
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarFullScreenDialog
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarSelectionBadge
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.computeEdgeAutoScrollDelta
import com.mattar.app.designsystem.components.computeViewportDragVisualOffset
import com.mattar.app.designsystem.components.findGridSwapTarget
import com.mattar.app.designsystem.components.mattarTextFieldColors
import com.mattar.app.designsystem.components.runEdgeAutoScrollLoop
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.designsystem.theme.PdfPageThemeTokens
import com.mattar.app.features.tools.PageThumbnailPickerGrid
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.editor.textAlignmentControlItems
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.CustomMarginTrimConfig
import com.mattar.app.model.MarginTrimInsets
import com.mattar.app.model.MarginTrimMode
import com.mattar.app.model.PdfBookmark
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private val textFieldColors
    @Composable get() = mattarTextFieldColors()

/** Alpha byte for the RGB-only swatch values. `Color(Int)` reads ARGB, so without it swatches are invisible. */
private const val OPAQUE = 0xFF000000.toInt()

private val swatches = MattarEditorSwatches.textPalette.map { it.argb to it.label }

/**
 * Accessible fallback sheet for text editing.
 *
 * Provides a standard text field for TalkBack and complex editing scenarios,
 * with real-time font scale, styling, alignment, and substitution controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextEditSheet(
    block: PdfTextBlock,
    onDismiss: () -> Unit,
    /** Receives the edited text and the complete formatting to commit. */
    onApply: (String, TextFormattingState) -> Unit,
    onDelete: () -> Unit,
    onOpenFontSubstitution: (() -> Unit)? = null,
    /** Starting text, for example the unsaved text from the on-canvas editor. */
    initialText: String = block.text,
    /** Starting formatting. Defaults to the block's own formatting so Apply alone changes nothing. */
    initialFormatting: TextFormattingState = block.defaultFormatting(),
    onEditInPlace: (() -> Unit)? = null,
    dismissOnApply: Boolean = true,
    applyInProgress: Boolean = false,
) {
    val baseFontSize = block.fontSize.coerceAtLeast(1f)
    var text by remember(block.id) { mutableStateOf(initialText) }
    var scale by remember(block.id) { mutableFloatStateOf(initialFormatting.fontSize / baseFontSize) }
    var color by remember(block.id) { mutableIntStateOf(initialFormatting.color) }
    var isBold by remember(block.id) { mutableStateOf(initialFormatting.isBold) }
    var isItalic by remember(block.id) { mutableStateOf(initialFormatting.isItalic) }
    var isUnderline by remember(block.id) { mutableStateOf(initialFormatting.isUnderline) }
    var isStrikethrough by remember(block.id) { mutableStateOf(initialFormatting.isStrikethrough) }
    var alignment by remember(block.id) { mutableStateOf(initialFormatting.alignment) }

    MattarActionSheetScaffold(
        title = stringResource(R.string.viewer_edit_text_title),
        subtitle = stringResource(
            R.string.viewer_edit_text_subtitle,
            block.pageIndex + 1,
            com.mattar.app.model.formatDisplayFontName(block.fontName),
            block.fontSize.toInt(),
        ),
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(R.string.viewer_close_text_editor_cd),
        paneTitle = stringResource(R.string.viewer_edit_text_title),
        modifier = Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                onDismiss()
                true
            } else {
                false
            }
        },
        leadingIcon = {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MaterialSymbols.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
            }
        },
        trailingHeaderAction = if (onOpenFontSubstitution != null) {
            {
                AccessibleIconAction(
                    icon = MaterialSymbols.FontDownload,
                    contentDescription = stringResource(R.string.viewer_edit_text_change_font_cd),
                    onClick = onOpenFontSubstitution,
                    contentColor = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        bodyVerticalArrangement = Arrangement.Top,
        footer = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        onDelete()
                        onDismiss()
                    },
                ) {
                    Icon(MaterialSymbols.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                MattarSheetPrimaryButton(
                    label = stringResource(R.string.common_apply),
                    onClick = {
                        // Keep the exact original size when the stepper wasn't touched, so the
                        // commit no-op check and font-size comparisons see no change.
                        val newSize = if (kotlin.math.abs(scale * baseFontSize - initialFormatting.fontSize) < 0.01f) {
                            initialFormatting.fontSize
                        } else {
                            baseFontSize * scale
                        }
                        onApply(
                            text,
                            initialFormatting.copy(
                                fontSize = newSize,
                                color = color,
                                isBold = isBold,
                                isItalic = isItalic,
                                isUnderline = isUnderline,
                                isStrikethrough = isStrikethrough,
                                alignment = alignment,
                            ),
                        )
                        if (dismissOnApply) onDismiss()
                    },
                    enabled = text.isNotBlank() && !applyInProgress,
                    fillMaxWidth = false,
                )
            }
        },
    ) {
        if (onEditInPlace != null) {
            TextButton(onClick = onEditInPlace) { Text(stringResource(R.string.editor_edit_on_page)) }
        }
        MattarOutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
            label = { Text(stringResource(R.string.form_field_kind_text)) },
            shape = MaterialTheme.shapes.medium,
            colors = textFieldColors,
        )
        Spacer(Modifier.height(12.dp))

        // Text Style & Alignment Toolbar
        val styleToggleColors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        val alignmentItems = textAlignmentControlItems()
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalIconToggleButton(
                checked = isBold,
                onCheckedChange = { isBold = it },
                modifier = Modifier.size(48.dp),
                colors = styleToggleColors,
            ) {
                Icon(MaterialSymbols.FormatBold, contentDescription = stringResource(R.string.viewer_format_bold_cd), modifier = Modifier.size(17.dp))
            }
            FilledTonalIconToggleButton(
                checked = isItalic,
                onCheckedChange = { isItalic = it },
                modifier = Modifier.size(48.dp),
                colors = styleToggleColors,
            ) {
                Icon(MaterialSymbols.FormatItalic, contentDescription = stringResource(R.string.viewer_format_italic_cd), modifier = Modifier.size(17.dp))
            }
            FilledTonalIconToggleButton(
                checked = isUnderline,
                onCheckedChange = { isUnderline = it },
                modifier = Modifier.size(48.dp),
                colors = styleToggleColors,
            ) {
                Icon(MaterialSymbols.FormatUnderlined, contentDescription = stringResource(R.string.viewer_format_underline_cd), modifier = Modifier.size(17.dp))
            }
            FilledTonalIconToggleButton(
                checked = isStrikethrough,
                onCheckedChange = { isStrikethrough = it },
                modifier = Modifier.size(48.dp),
                colors = styleToggleColors,
            ) {
                Icon(MaterialSymbols.FormatStrikethrough, contentDescription = stringResource(R.string.viewer_format_strikethrough_cd), modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(6.dp))
            ConnectedButtonGroup(
                items = alignmentItems,
                selectedIndex = alignmentItems.indexOfFirst { it.alignment == alignment }.coerceAtLeast(0),
                onSelect = { idx -> alignment = alignmentItems[idx].alignment },
                equalWeight = false,
                itemLabel = { _, item -> item.label },
            ) { _, item, _ ->
                Icon(
                    imageVector = item.icon,
                    contentDescription = item.label,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Size & Color Controls
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.editor_size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = { scale = (scale - 0.1f).coerceAtLeast(0.5f) },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(MaterialSymbols.Remove, contentDescription = stringResource(R.string.viewer_format_smaller_cd), modifier = Modifier.size(16.dp))
            }
            Text(
                stringResource(R.string.common_points_unit, (block.fontSize * scale).toInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            IconButton(
                onClick = { scale = (scale + 0.1f).coerceAtMost(2.5f) },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(MaterialSymbols.Add, contentDescription = stringResource(R.string.viewer_format_larger_cd), modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                swatches.forEach { (value, label) ->
                    // Compare RGB only: block colors carry an alpha byte; normalize before comparing.
                    val isSelected = (color and 0xFFFFFF) == (value and 0xFFFFFF)
                    AccessibleColorSwatch(
                        color = Color(value or OPAQUE),
                        selected = isSelected,
                        contentDescription = stringResource(R.string.viewer_format_text_color_cd, label),
                        onClick = { color = value },
                    )
                }
            }
        }
    }
}

/**
 * Full-screen page organizer:
 * - Supports live PDF page thumbnails, multi-page selection (All, Odd, Even, Clear),
 *   batch rotation/duplication/deletion, and direct page reordering (`Move left` / `Move right`).
 */
private data class OrganizerPageTile(
    val tileId: Int,
    val docIndex: Int,
    val renderVersion: Int,
)

internal fun computeContextualInsertIndex(selectedPages: Set<Int>, pageCount: Int): Int {
    val safeCount = pageCount.coerceAtLeast(0)
    val lastSelected = selectedPages.filter { it in 0 until safeCount }.maxOrNull()
    return if (lastSelected != null) (lastSelected + 1).coerceIn(0, safeCount) else safeCount
}

/**
 * Full-screen page organizer sheet for viewing, selecting, rotating, duplicating, deleting,
 * inserting, and reordering pages via drag-and-drop, the overflow menu (`Move earlier` /
 * `Move later`), and per-page custom accessibility actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagesSheet(
    session: PdfDocumentSession?,
    version: Int,
    pageCount: Int,
    onDismiss: () -> Unit,
    onRotate: (Int, Int) -> Unit,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onDelete: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onInsertBlank: (Int) -> Unit = {},
    onDuplicate: (Int) -> Unit = {},
    canRedo: Boolean = false,
    onRedo: () -> Unit = {},
    onRotatePages: ((Set<Int>, Int) -> Unit)? = null,
    onDeletePages: ((Set<Int>) -> Unit)? = null,
    onDuplicatePages: ((Set<Int>) -> Unit)? = null,
    onExtractPages: ((List<Int>) -> Unit)? = null,
    availableDocuments: List<PdfDocument> = emptyList(),
    currentDocumentId: String? = null,
    onInsertFromPdf: ((PdfDocument, List<Int>, Int) -> Unit)? = null,
    onInsertFromImages: ((List<Uri>, Int) -> Unit)? = null,
    onStageExternalPdf: (suspend (Uri) -> Pair<File, Int>?)? = null,
    onInsertFromPdfFile: ((File, List<Int>, Int, Boolean) -> Unit)? = null,
    passwordForDocument: ((String) -> String?)? = null,
) {
    var selectedPages by remember(pageCount) { mutableStateOf(setOf<Int>()) }
    val gridState = rememberLazyGridState()
    val pageOrder = remember {
        mutableStateListOf<OrganizerPageTile>().apply {
            for (idx in 0 until pageCount) {
                add(OrganizerPageTile(tileId = idx, docIndex = idx, renderVersion = version))
            }
        }
    }
    var pendingMoveCommits by remember { mutableIntStateOf(0) }
    var draggingTileId by remember { mutableStateOf<Int?>(null) }
    var dragStartSlot by remember { mutableStateOf<Int?>(null) }
    var preDragOrder by remember { mutableStateOf<List<OrganizerPageTile>>(emptyList()) }
    var dragVisualOrigin by remember { mutableStateOf(Offset.Zero) }
    var settlingTileId by remember { mutableStateOf<Int?>(null) }
    val settleAnim = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val dragScope = rememberCoroutineScope()
    val latestOnMove by rememberUpdatedState(onMove)
    val haptic = LocalHapticFeedback.current
    val edgeMarginPx = with(LocalDensity.current) { 48.dp.toPx() }
    val maxAutoScrollPx = with(LocalDensity.current) { 12.dp.toPx() }

    var prevPageCount by remember { mutableIntStateOf(pageCount) }
    LaunchedEffect(pageCount, version) {
        val countChanged = pageCount != prevPageCount
        prevPageCount = pageCount
        val validSelection = selectedPages.filterTo(mutableSetOf()) { it in 0 until pageCount }
        if (validSelection.size != selectedPages.size) {
            selectedPages = validSelection
        }
        if (!countChanged && pendingMoveCommits > 0 && pageOrder.size == pageCount) {
            // Keep moved tiles in their dropped slots so numbers update without re-swapping or blanking thumbnails.
            pendingMoveCommits -= 1
            for (slot in 0 until pageCount) {
                val cur = pageOrder[slot]
                if (cur.docIndex != slot) {
                    pageOrder[slot] = cur.copy(docIndex = slot)
                }
            }
        } else {
            pendingMoveCommits = 0
            draggingTileId = null
            dragStartSlot = null
            preDragOrder = emptyList()
            settlingTileId = null
            pageOrder.clear()
            for (idx in 0 until pageCount) {
                pageOrder.add(OrganizerPageTile(tileId = idx, docIndex = idx, renderVersion = version))
            }
        }
    }

    val latestPageCount by rememberUpdatedState(pageCount)

    fun commitMove(fromSlot: Int, toSlot: Int, mutatePageOrder: Boolean = true) {
        if (fromSlot == toSlot) return
        if (pageOrder.size != latestPageCount) return
        if (fromSlot !in 0 until latestPageCount || toSlot !in 0 until latestPageCount) return
        if (fromSlot !in pageOrder.indices || toSlot !in pageOrder.indices) return
        if (mutatePageOrder) {
            if (draggingTileId != null) return
            val moved = pageOrder.removeAt(fromSlot)
            pageOrder.add(toSlot, moved)
        }
        pendingMoveCommits += 1
        latestOnMove(fromSlot, toSlot)
        if (selectedPages.isNotEmpty()) {
            selectedPages = selectedPages.mapNotNull { idx ->
                val mapped = when {
                    idx == fromSlot -> toSlot
                    fromSlot < toSlot && idx in (fromSlot + 1)..toSlot -> idx - 1
                    fromSlot > toSlot && idx in toSlot until fromSlot -> idx + 1
                    else -> idx
                }
                mapped.takeIf { it in 0 until latestPageCount }
            }.toSet()
        }
    }

    fun evaluateSwap(activeTileId: Int) {
        val curSlot = pageOrder.indexOfFirst { it.tileId == activeTileId }
        if (curSlot !in pageOrder.indices) return
        val visible = gridState.layoutInfo.visibleItemsInfo
        // Wait for layout to settle on curSlot before allowing another swap
        val curInfo = visible.firstOrNull { (it.key as? Int) == activeTileId } ?: return
        if (curInfo.index != curSlot) return
        val centerX = dragVisualOrigin.x + curInfo.size.width / 2f
        val centerY = dragVisualOrigin.y + curInfo.size.height / 2f
        val target = findGridSwapTarget(
            visibleItems = visible,
            currentIndex = curSlot,
            itemCount = pageOrder.size,
            draggedCenterX = centerX,
            draggedCenterY = centerY,
            bandFraction = com.mattar.app.designsystem.components.TightListSwapBandFraction,
        )
        if (target != null && target.index in pageOrder.indices && target.index != curSlot) {
            val anchorIdx = gridState.firstVisibleItemIndex
            val anchorOffset = gridState.firstVisibleItemScrollOffset
            val moved = pageOrder.removeAt(curSlot)
            pageOrder.add(target.index, moved)
            gridState.requestScrollToItem(anchorIdx, anchorOffset)
        }
    }

    LaunchedEffect(draggingTileId) {
        val activeTileId = draggingTileId ?: return@LaunchedEffect
        runEdgeAutoScrollLoop(
            isActive = { draggingTileId == activeTileId },
            computeScrollDelta = {
                val layout = gridState.layoutInfo
                val curInfo = layout.visibleItemsInfo.firstOrNull { (it.key as? Int) == activeTileId }
                    ?: return@runEdgeAutoScrollLoop 0f
                val draggedTop = dragVisualOrigin.y
                computeEdgeAutoScrollDelta(
                    draggedStart = draggedTop,
                    draggedEnd = draggedTop + curInfo.size.height,
                    viewportStart = layout.viewportStartOffset.toFloat(),
                    viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                    edgeMarginPx = edgeMarginPx,
                    maxAutoScrollPx = maxAutoScrollPx,
                )
            },
            scrollBy = { delta -> gridState.scrollBy(delta) },
            onScrolled = { _ -> },
            onEvaluateSwap = { evaluateSwap(activeTileId) },
        )
    }

    val scheme = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    var addMenuOpen by remember { mutableStateOf(false) }
    var showSourcePdfPicker by remember { mutableStateOf(false) }
    var pendingSourcePdf by remember { mutableStateOf<PdfDocument?>(null) }
    var pendingExternalPdf by remember { mutableStateOf<Pair<File, Int>?>(null) }
    var pendingSourcePages by remember { mutableStateOf<Set<Int>>(emptySet()) }
    val externalPdfLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && onStageExternalPdf != null) {
            dragScope.launch {
                val staged = onStageExternalPdf(uri)
                if (staged != null) {
                    pendingExternalPdf = staged
                    pendingSourcePages = (0 until staged.second.coerceAtLeast(1)).toSet()
                }
            }
        }
    }
    var pendingInsertIndex by remember { mutableIntStateOf(pageCount.coerceAtLeast(0)) }
    val hasSelection = selectedPages.isNotEmpty()
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onInsertFromImages?.invoke(uris, pendingInsertIndex)
            selectedPages = emptySet()
        }
    }

    fun cancelDrag() {
        draggingTileId = null
        dragStartSlot = null
        settlingTileId = null
        if (preDragOrder.isNotEmpty() && preDragOrder.size == pageCount) {
            pageOrder.clear()
            pageOrder.addAll(preDragOrder)
        }
        preDragOrder = emptyList()
    }

    BackHandler(enabled = draggingTileId != null) {
        cancelDrag()
    }

    MattarFullScreenDialog(
        onDismissRequest = {
            if (draggingTileId != null) {
                cancelDrag()
            } else {
                onDismiss()
            }
        },
        paneTitle = stringResource(R.string.editor_pages_title),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = scheme.surfaceContainer) {
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.background(scheme.primary, CircleShape),
                        ) {
                            Icon(MaterialSymbols.Check, stringResource(R.string.common_done), tint = scheme.onPrimary)
                        }
                        Text(
                            text = if (hasSelection) {
                                stringResource(R.string.editor_selected_pages_count, selectedPages.size)
                            } else {
                                stringResource(R.string.editor_pages_title)
                            },
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp)
                                .semantics { heading() },
                        )
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(MaterialSymbols.MoreVert, stringResource(R.string.editor_selection_and_page_order_cd))
                            }
                            MattarDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                fun choose(pages: Set<Int>) {
                                    selectedPages = pages
                                    menuOpen = false
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.editor_select_all)) }, onClick = { choose((0 until pageCount).toSet()) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.editor_odd_pages)) }, onClick = { choose((0 until pageCount step 2).toSet()) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.editor_even_pages)) }, onClick = { choose((1 until pageCount step 2).toSet()) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.editor_deselect)) }, onClick = { choose(emptySet()) })
                                val singleSelectedSlot = selectedPages.singleOrNull()
                                val canMoveEarlier = pageCount > 1 &&
                                    draggingTileId == null &&
                                    singleSelectedSlot != null &&
                                    singleSelectedSlot > 0
                                val canMoveLater = pageCount > 1 &&
                                    draggingTileId == null &&
                                    singleSelectedSlot != null &&
                                    singleSelectedSlot < pageCount - 1
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_move_earlier)) },
                                    enabled = canMoveEarlier,
                                    onClick = {
                                        menuOpen = false
                                        if (singleSelectedSlot != null) {
                                            commitMove(singleSelectedSlot, singleSelectedSlot - 1)
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_move_later)) },
                                    enabled = canMoveLater,
                                    onClick = {
                                        menuOpen = false
                                        if (singleSelectedSlot != null) {
                                            commitMove(singleSelectedSlot, singleSelectedSlot + 1)
                                        }
                                    },
                                )
                            }
                        }
                        IconButton(
                            onClick = onUndo,
                            enabled = canUndo,
                            modifier = Modifier
                                .background(scheme.surfaceContainerLowest, CircleShape)
                                .testTag("pages_undo_button"),
                        ) {
                            Icon(MaterialSymbols.Undo, stringResource(R.string.common_undo))
                        }
                        Spacer(Modifier.width(6.dp))
                        IconButton(
                            onClick = onRedo,
                            enabled = canRedo,
                            modifier = Modifier
                                .background(scheme.surfaceContainerLowest, CircleShape)
                                .testTag("pages_redo_button"),
                        ) {
                            Icon(MaterialSymbols.Redo, stringResource(R.string.common_redo))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds()
                            .alwaysVerticalStretchOverscroll {
                                gridState.canScrollForward || gridState.canScrollBackward
                            },
                    ) {
                        // Stationary page number pills anchored to each fixed grid slot (never move during drag)
                        val visibleSlots by remember(gridState) {
                            derivedStateOf {
                                val layout = gridState.layoutInfo
                                val padTopPx = layout.beforeContentPadding
                                layout.visibleItemsInfo.map { itemInfo ->
                                    Triple(
                                        itemInfo.index,
                                        IntOffset(itemInfo.offset.x, padTopPx + itemInfo.offset.y),
                                        itemInfo.size,
                                    )
                                }
                            }
                        }
                        val density = LocalDensity.current
                        val reducedMotion = LocalReducedMotion.current
                        visibleSlots.forEach { (slotIndex, slotOffset, slotSize) ->
                            val displayNumber = slotIndex + 1
                            // Keep stationary slot pills neutral while dragging so highlight stays on the dragged card itself.
                            val slotSelected = draggingTileId == null && slotIndex in selectedPages
                            val slotWidthDp = with(density) { slotSize.width.toDp() }
                            val slotHeightDp = with(density) { slotSize.height.toDp() }
                            Box(
                                modifier = Modifier
                                    .offset { slotOffset }
                                    .size(width = slotWidthDp, height = slotHeightDp),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                Text(
                                    text = "$displayNumber",
                                    modifier = Modifier
                                        .testTag("page_thumb_number_$displayNumber")
                                        .background(if (slotSelected) scheme.secondaryContainer else Color.Transparent, CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (slotSelected) scheme.onSecondaryContainer else scheme.onSurface,
                                )
                            }
                        }

                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Adaptive(134.dp),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { startOffset ->
                                            if (latestPageCount <= 1 || pageOrder.size != latestPageCount) return@detectDragGesturesAfterLongPress
                                            val padTop = gridState.layoutInfo.beforeContentPadding
                                            val hitX = startOffset.x
                                            val hitY = startOffset.y - padTop
                                            val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                                hitX >= item.offset.x &&
                                                    hitX <= item.offset.x + item.size.width &&
                                                    hitY >= item.offset.y &&
                                                    hitY <= item.offset.y + item.size.height
                                            }
                                            if (hit != null && hit.index in pageOrder.indices) {
                                                settlingTileId = null
                                                preDragOrder = pageOrder.toList()
                                                draggingTileId = pageOrder[hit.index].tileId
                                                dragStartSlot = hit.index
                                                dragVisualOrigin = Offset(hit.offset.x.toFloat(), hit.offset.y.toFloat())
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            }
                                        },
                                        onDrag = { change, dragAmount ->
                                            val activeTileId = draggingTileId ?: return@detectDragGesturesAfterLongPress
                                            if (pageOrder.none { it.tileId == activeTileId }) {
                                                draggingTileId = null
                                                dragStartSlot = null
                                                preDragOrder = emptyList()
                                                settlingTileId = null
                                                return@detectDragGesturesAfterLongPress
                                            }
                                            change.consume()
                                            dragVisualOrigin += dragAmount
                                            evaluateSwap(activeTileId)
                                        },
                                        onDragEnd = {
                                            val activeTileId = draggingTileId
                                            val fromSlot = dragStartSlot
                                            val toSlot = if (activeTileId != null) {
                                                pageOrder.indexOfFirst { it.tileId == activeTileId }
                                            } else {
                                                -1
                                            }
                                            val curInfo = if (activeTileId != null) {
                                                gridState.layoutInfo.visibleItemsInfo.firstOrNull {
                                                    (it.key as? Int) == activeTileId
                                                }
                                            } else {
                                                null
                                            }
                                            val startDelta = if (curInfo != null) {
                                                Offset(
                                                    x = dragVisualOrigin.x - curInfo.offset.x,
                                                    y = dragVisualOrigin.y - curInfo.offset.y,
                                                )
                                            } else {
                                                Offset.Zero
                                            }
                                            draggingTileId = null
                                            dragStartSlot = null
                                            preDragOrder = emptyList()
                                            if (activeTileId != null && startDelta != Offset.Zero && !reducedMotion) {
                                                settlingTileId = activeTileId
                                                dragScope.launch {
                                                    settleAnim.snapTo(startDelta)
                                                    settleAnim.animateTo(
                                                        targetValue = Offset.Zero,
                                                        animationSpec = spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMedium,
                                                        ),
                                                    )
                                                    if (settlingTileId == activeTileId) {
                                                        settlingTileId = null
                                                    }
                                                }
                                            }
                                            if (fromSlot != null) {
                                                commitMove(fromSlot, toSlot, mutatePageOrder = false)
                                            }
                                        },
                                        onDragCancel = {
                                            cancelDrag()
                                        },
                                    )
                                },
                        ) {
                            itemsIndexed(pageOrder, key = { _, tile -> tile.tileId }) { slotIndex, tile ->
                                val selected = if (draggingTileId != null && preDragOrder.isNotEmpty()) {
                                    val origSlot = preDragOrder.indexOfFirst { it.tileId == tile.tileId }
                                    origSlot in selectedPages
                                } else {
                                    slotIndex in selectedPages
                                }
                                val isDragging = draggingTileId == tile.tileId
                                val isSettling = settlingTileId == tile.tileId
                                Box(
                                    modifier = Modifier
                                        .zIndex(if (isDragging || isSettling) 1f else 0f)
                                        .then(
                                            if (isDragging || isSettling) {
                                                Modifier
                                            } else {
                                                Modifier.animateItem(
                                                    placementSpec = spring(
                                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                                        stiffness = Spring.StiffnessMediumLow,
                                                    ),
                                                )
                                            },
                                        ),
                                ) {
                                    PageThumbCard(
                                        session = session,
                                        docIndex = tile.docIndex,
                                        displayNumber = slotIndex + 1,
                                        renderVersion = tile.renderVersion,
                                        isSelected = selected,
                                        isDragging = isDragging,
                                        isSettling = isSettling,
                                        computeDragTranslation = {
                                            when {
                                                isDragging -> {
                                                    val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
                                                        (it.key as? Int) == tile.tileId
                                                    }
                                                    if (info != null) {
                                                        computeViewportDragVisualOffset(
                                                            currentItemOffset = info.offset,
                                                            dragVisualOrigin = dragVisualOrigin,
                                                        )
                                                    } else {
                                                        Offset.Zero
                                                    }
                                                }
                                                isSettling -> settleAnim.value
                                                else -> Offset.Zero
                                            }
                                        },
                                        onMoveEarlier = if (draggingTileId == null && pageCount > 1 && slotIndex > 0) {
                                            { commitMove(slotIndex, slotIndex - 1) }
                                        } else {
                                            null
                                        },
                                        onMoveLater = if (draggingTileId == null && pageCount > 1 && slotIndex < pageCount - 1) {
                                            { commitMove(slotIndex, slotIndex + 1) }
                                        } else {
                                            null
                                        },
                                    ) {
                                        if (slotIndex in 0 until pageCount) {
                                            selectedPages = if (selected) selectedPages - slotIndex else selectedPages + slotIndex
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 18.dp),
                    color = scheme.surfaceContainerHigh,
                    shape = CircleShape,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Box {
                            IconButton(
                                onClick = {
                                    pendingInsertIndex = computeContextualInsertIndex(selectedPages, pageCount)
                                    addMenuOpen = true
                                },
                                modifier = Modifier.testTag("pages_add_button"),
                            ) {
                                Icon(MaterialSymbols.Add, stringResource(R.string.editor_add_page_cd))
                            }
                            MattarDropdownMenu(
                                expanded = addMenuOpen,
                                onDismissRequest = { addMenuOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_blank_page)) },
                                    leadingIcon = { Icon(MaterialSymbols.NoteAdd, null) },
                                    onClick = {
                                        addMenuOpen = false
                                        onInsertBlank(pendingInsertIndex)
                                        selectedPages = emptySet()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_from_another_pdf)) },
                                    leadingIcon = { Icon(MaterialSymbols.PictureAsPdf, null) },
                                    enabled = (onInsertFromPdf != null && availableDocuments.any { it.id != currentDocumentId }) ||
                                        (onStageExternalPdf != null && onInsertFromPdfFile != null),
                                    onClick = {
                                        addMenuOpen = false
                                        if (availableDocuments.any { it.id != currentDocumentId }) {
                                            showSourcePdfPicker = true
                                        } else {
                                            externalPdfLauncher.launch(arrayOf("application/pdf"))
                                        }
                                    },
                                )
                                if (onStageExternalPdf != null && onInsertFromPdfFile != null && availableDocuments.any { it.id != currentDocumentId }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.editor_from_device_pdf)) },
                                        leadingIcon = { Icon(MaterialSymbols.FolderOpen, null) },
                                        onClick = {
                                            addMenuOpen = false
                                            externalPdfLauncher.launch(arrayOf("application/pdf"))
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_from_gallery_photo)) },
                                    leadingIcon = { Icon(MaterialSymbols.PhotoLibrary, null) },
                                    enabled = onInsertFromImages != null,
                                    onClick = {
                                        addMenuOpen = false
                                        galleryLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                        )
                                    },
                                )
                            }
                        }
                        IconButton(
                            enabled = hasSelection,
                            onClick = {
                                val pages = selectedPages.filter { it in 0 until pageCount }.toSet()
                                selectedPages = emptySet()
                                if (pages.isEmpty()) return@IconButton
                                if (onDuplicatePages != null) {
                                    onDuplicatePages(pages)
                                } else {
                                    pages.sortedDescending().forEach(onDuplicate)
                                }
                            },
                        ) {
                            Icon(MaterialSymbols.ContentCopy, stringResource(R.string.editor_duplicate_selected_pages_cd))
                        }
                        IconButton(
                            enabled = hasSelection && selectedPages.size < pageCount,
                            onClick = {
                                val pages = selectedPages.filter { it in 0 until pageCount }.toSet()
                                selectedPages = emptySet()
                                if (pages.isEmpty() || pages.size >= pageCount) return@IconButton
                                if (onDeletePages != null) {
                                    onDeletePages(pages)
                                } else {
                                    pages.sortedDescending().forEach(onDelete)
                                }
                            },
                        ) {
                            Icon(MaterialSymbols.Delete, stringResource(R.string.editor_delete_selected_pages_cd))
                        }
                        if (onExtractPages != null) {
                            IconButton(
                                enabled = hasSelection,
                                onClick = {
                                    val pages = selectedPages.filter { it in 0 until pageCount }.sorted()
                                    selectedPages = emptySet()
                                    if (pages.isEmpty()) return@IconButton
                                    onExtractPages(pages)
                                },
                                modifier = Modifier.testTag("pages_extract_button"),
                            ) {
                                Icon(MaterialSymbols.DriveFileMove, stringResource(R.string.editor_extract_selected_pages_cd))
                            }
                        }
                        IconButton(
                            enabled = hasSelection,
                            onClick = {
                                val pages = selectedPages.filter { it in 0 until pageCount }.toSet()
                                if (pages.isEmpty()) return@IconButton
                                if (onRotatePages != null) {
                                    onRotatePages(pages, -90)
                                } else {
                                    pages.forEach { onRotate(it, -90) }
                                }
                            },
                        ) {
                            Icon(MaterialSymbols.RotateLeft, stringResource(R.string.editor_rotate_selected_ccw_cd))
                        }
                        IconButton(
                            enabled = hasSelection,
                            onClick = {
                                val pages = selectedPages.filter { it in 0 until pageCount }.toSet()
                                if (pages.isEmpty()) return@IconButton
                                if (onRotatePages != null) {
                                    onRotatePages(pages, 90)
                                } else {
                                    pages.forEach { onRotate(it, 90) }
                                }
                            },
                        ) {
                            Icon(MaterialSymbols.RotateRight, stringResource(R.string.editor_rotate_selected_cw_cd))
                        }
                    }
                }
            }
        }
    }

    if (showSourcePdfPicker) {
        val candidateDocs = remember(availableDocuments, currentDocumentId) {
            availableDocuments.filter { it.id != currentDocumentId }
        }
        DocumentPickerDialog(
            documents = candidateDocs,
            title = stringResource(R.string.viewer_select_source_pdf_title),
            multiSelect = false,
            onDismiss = { showSourcePdfPicker = false },
            onConfirm = { picked ->
                showSourcePdfPicker = false
                val doc = picked.firstOrNull()
                if (doc != null) {
                    pendingSourcePdf = doc
                    pendingSourcePages = (0 until doc.pageCount.coerceAtLeast(1)).toSet()
                }
            },
        )
    }

    val sourcePdf = pendingSourcePdf
    if (sourcePdf != null) {
        SourcePdfPagePickerSheet(
            title = stringResource(R.string.editor_select_pages_from_pdf, sourcePdf.name),
            pdfFile = File(sourcePdf.filePath),
            pageCount = sourcePdf.pageCount.coerceAtLeast(1),
            selectedPages = pendingSourcePages,
            password = passwordForDocument?.invoke(sourcePdf.id),
            onSelectedPagesChange = { pendingSourcePages = it },
            onDismiss = { pendingSourcePdf = null },
            onConfirm = {
                val pages = pendingSourcePages.sorted()
                val targetIndex = pendingInsertIndex
                pendingSourcePdf = null
                selectedPages = emptySet()
                onInsertFromPdf?.invoke(sourcePdf, pages, targetIndex)
            },
        )
    }

    val extPdf = pendingExternalPdf
    if (extPdf != null) {
        val (extFile, extPageCount) = extPdf
        val dismissExternalPicker: () -> Unit = {
            pendingExternalPdf = null
            runCatching { extFile.delete() }
        }
        SourcePdfPagePickerSheet(
            title = stringResource(R.string.editor_select_pages_to_insert),
            pdfFile = extFile,
            pageCount = extPageCount.coerceAtLeast(1),
            selectedPages = pendingSourcePages,
            onSelectedPagesChange = { pendingSourcePages = it },
            onDismiss = dismissExternalPicker,
            onConfirm = {
                val pages = pendingSourcePages.sorted()
                val targetIndex = pendingInsertIndex
                pendingExternalPdf = null
                selectedPages = emptySet()
                onInsertFromPdfFile?.invoke(extFile, pages, targetIndex, true)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcePdfPagePickerSheet(
    title: String,
    pdfFile: File,
    pageCount: Int,
    selectedPages: Set<Int>,
    password: String? = null,
    onSelectedPagesChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val totalPages = pageCount.coerceAtLeast(1)
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = title,
    ) {
        MattarSheetHeader(
            title = title,
            onDismiss = onDismiss,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(
                    R.string.editor_pages_selected_of_total,
                    selectedPages.size,
                    totalPages,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onSelectedPagesChange((0 until totalPages).toSet()) }) {
                    Text(stringResource(R.string.common_all))
                }
                TextButton(onClick = { onSelectedPagesChange(emptySet()) }) {
                    Text(stringResource(R.string.common_clear))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        PageThumbnailPickerGrid(
            pdfFile = pdfFile,
            pageCount = totalPages,
            selectedPages = selectedPages,
            password = password,
            onTogglePage = { idx ->
                onSelectedPagesChange(
                    if (idx in selectedPages) {
                        selectedPages - idx
                    } else {
                        selectedPages + idx
                    },
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MattarSheetSecondaryButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
            MattarSheetPrimaryButton(
                onClick = onConfirm,
                enabled = selectedPages.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.common_insert))
            }
        }
    }
}

@Composable
private fun PageThumbCard(
    session: PdfDocumentSession?,
    docIndex: Int,
    displayNumber: Int,
    renderVersion: Int,
    isSelected: Boolean,
    isDragging: Boolean = false,
    isSettling: Boolean = false,
    computeDragTranslation: () -> Offset = { Offset.Zero },
    onMoveEarlier: (() -> Unit)? = null,
    onMoveLater: (() -> Unit)? = null,
    onToggleSelect: () -> Unit,
) {
    var bitmap by remember(session) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(session, docIndex, renderVersion) {
        if (docIndex < 0) return@LaunchedEffect
        val rendered = withContext(Dispatchers.IO) { session?.renderPageSuspend(docIndex, 320) }
        if (rendered != null) {
            bitmap = rendered
        }
    }
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val cardBorderColor by animateColorAsState(
        targetValue = when {
            isDragging -> scheme.primary
            isSelected -> scheme.primary
            else -> scheme.outlineVariant.copy(alpha = 0.7f)
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "page_thumb_border",
    )
    val pageAspect = remember(session, docIndex, renderVersion, bitmap) {
        val image = bitmap
        val rawAspect = when {
            image != null && !image.isRecycled && image.height > 0 ->
                image.width.toFloat() / image.height.toFloat()
            docIndex >= 0 -> {
                val info = runCatching { session?.pageInfo(docIndex) }.getOrNull()
                if (info != null && info.heightPt > 0f && info.widthPt > 0f) {
                    info.widthPt / info.heightPt
                } else {
                    0.77f
                }
            }
            else -> 0.77f
        }
        rawAspect.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.45f, 1.85f) ?: 0.77f
    }
    val moveEarlierLabel = stringResource(R.string.editor_move_earlier)
    val moveLaterLabel = stringResource(R.string.editor_move_later)
    val reorderActions = remember(onMoveEarlier, onMoveLater, moveEarlierLabel, moveLaterLabel) {
        buildList {
            if (onMoveEarlier != null) {
                add(
                    CustomAccessibilityAction(label = moveEarlierLabel) {
                        onMoveEarlier()
                        true
                    },
                )
            }
            if (onMoveLater != null) {
                add(
                    CustomAccessibilityAction(label = moveLaterLabel) {
                        onMoveLater()
                        true
                    },
                )
            }
        }
    }
    val pageThumbCd = stringResource(R.string.viewer_page_number_label, displayNumber)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(pageAspect)
                .graphicsLayer {
                    if (isDragging || isSettling) {
                        val delta = computeDragTranslation()
                        translationX = delta.x
                        translationY = delta.y
                        if (isDragging) {
                            scaleX = 1.05f
                            scaleY = 1.05f
                            shadowElevation = 12f
                        }
                    }
                }
                .clip(RectangleShape)
                .background(if (isSelected) scheme.secondaryContainer else scheme.surfaceContainerLowest)
                .border(
                    width = if (isSelected || isDragging) 2.dp else 0.75.dp,
                    color = cardBorderColor,
                    shape = RectangleShape,
                )
                .testTag("page_thumb_card_$displayNumber")
                .semantics {
                    contentDescription = pageThumbCd
                    if (reorderActions.isNotEmpty()) {
                        customActions = reorderActions
                    }
                }
                .toggleable(value = isSelected, role = Role.Checkbox, onValueChange = { onToggleSelect() }),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            val imageBitmap = remember(image) {
                image?.takeIf { !it.isRecycled }?.asImageBitmap()
            }
            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
            } else {
                com.mattar.app.designsystem.components.DelayedIndicator {
                    com.mattar.app.designsystem.components.MiniLoader(size = 24.dp)
                }
            }
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.primary.copy(alpha = 0.12f)),
                )
            }
            MattarSelectionBadge(
                selected = isSelected,
                unselectedContainerColor = scheme.surface.copy(alpha = 0.85f),
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        // Height-reserving invisible placeholder; stationary visible page number is rendered in the fixed slot overlay.
        Text(
            text = "$displayNumber",
            modifier = Modifier
                .alpha(0f)
                .clearAndSetSemantics {}
                .padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
internal fun SearchPageThumbnailPreview(
    bitmap: android.graphics.Bitmap?,
    pageNumber: Int,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val slotWidth = 42.dp
    val slotHeight = 52.dp
    val aspect = if (bitmap != null && !bitmap.isRecycled && bitmap.height > 0) {
        (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.45f, 1.85f)
    } else {
        0.77f
    }
    val slotRatio = slotWidth.value / slotHeight.value
    val (thumbW, thumbH) = if (aspect >= slotRatio) {
        slotWidth to (slotWidth / aspect).coerceIn(24.dp, slotHeight)
    } else {
        (slotHeight * aspect).coerceIn(24.dp, slotWidth) to slotHeight
    }

    Box(
        modifier = modifier
            .size(width = slotWidth, height = slotHeight)
            .testTag("search_result_thumb_$pageNumber"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = thumbW, height = thumbH)
                .clip(RectangleShape)
                .background(scheme.surfaceContainerLowest)
                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.65f), RectangleShape),
            contentAlignment = Alignment.Center,
        ) {
            val previewImageBitmap = remember(bitmap) {
                bitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
            }
            if (previewImageBitmap != null) {
                Image(
                    bitmap = previewImageBitmap,
                    contentDescription = stringResource(R.string.tools_page_preview_cd, pageNumber),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
            } else {
                Text(
                    "$pageNumber",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * vector style sheet for tuning a vector node's fill, stroke, and stroke
 * width. Exposes fill/stroke/width/delete controls for the selected vector block.
 */
@Composable
fun VectorStyleSheet(
    vector: PdfVectorBlock,
    modifier: Modifier = Modifier,
    onFillChange: (Int?) -> Unit = {},
    onStrokeChange: (Int?) -> Unit = {},
    onStrokeWidthChange: (Float) -> Unit = {},
    onDelete: () -> Unit = {},
    onDone: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    var fill by remember(vector.id) { mutableStateOf(vector.fillColorArgb) }
    var stroke by remember(vector.id) { mutableStateOf(vector.strokeColorArgb) }
    var strokeWidth by remember(vector.id) { mutableFloatStateOf(vector.strokeWidthPt.coerceIn(0.5f, 24f)) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val scrollModifier = if (constraints.hasBoundedHeight) {
            Modifier.verticalScroll(rememberScrollState())
        } else {
            Modifier
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(scrollModifier)
                .padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MattarSheetHeader(
                title = stringResource(R.string.viewer_shape_style_title),
                onDismiss = onDone,
                closeContentDescription = stringResource(R.string.viewer_close_shape_style_cd),
            )

            ColorSwatchRow(
                label = stringResource(R.string.viewer_shape_style_fill),
                value = fill,
                onColor = {
                    fill = it
                    onFillChange(it)
                },
                hasNone = true,
                scheme = scheme,
            )
            ColorSwatchRow(
                label = stringResource(R.string.viewer_shape_style_stroke),
                value = stroke,
                onColor = {
                    stroke = it
                    onStrokeChange(it)
                },
                hasNone = true,
                scheme = scheme,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.editor_line_width),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 84.dp),
                )
                Slider(
                    value = strokeWidth,
                    onValueChange = { strokeWidth = it },
                    onValueChangeFinished = { onStrokeWidthChange(strokeWidth) },
                    valueRange = 0.5f..24f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vector_stroke_width_slider"),
                )
                Text(
                    text = stringResource(R.string.common_points_unit, strokeWidth.roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier
                        .widthIn(min = 56.dp)
                        .testTag("vector_stroke_width_readout"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onDelete() },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.editor_delete_shape), color = scheme.error, fontWeight = FontWeight.SemiBold)
                }
                MattarSheetPrimaryButton(
                    label = stringResource(R.string.common_done),
                    onClick = { onDone() },
                    fillMaxWidth = false,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ColorSwatchRow(
    label: String,
    value: Int?,
    onColor: (Int?) -> Unit,
    hasNone: Boolean,
    scheme: ColorScheme,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasNone) {
                val noColorCd = stringResource(R.string.viewer_shape_no_color_cd, label)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = noColorCd }
                        .selectable(
                            selected = value == null,
                            role = Role.RadioButton,
                            onClick = { onColor(null) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (value == null) scheme.primaryContainer else Color.Transparent)
                            .border(
                                width = if (value == null) 2.dp else 1.dp,
                                color = if (value == null) scheme.primary else scheme.outlineVariant,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Remove,
                            contentDescription = null,
                            tint = if (value == null) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            MattarEditorSwatches.textPalette.forEach { swatch ->
                val colorVal = swatch.argb
                val colorLabel = swatch.label
                AccessibleColorSwatch(
                    color = Color(colorVal or (0xFF shl 24)),
                    selected = value == colorVal,
                    contentDescription = stringResource(R.string.viewer_shape_color_cd, colorLabel, label),
                    onClick = { onColor(colorVal) },
                )
            }
        }
    }
}

/**
 * Navigation sheet with two tabs: embedded PDF Outline (Table of Contents) and user Bookmarks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutlineAndBookmarksSheet(
    outlineItems: List<PdfOutlineItem>,
    bookmarks: List<PdfBookmark>,
    currentPage: Int,
    onJumpToPage: (Int) -> Unit,
    onAddBookmark: (Int, String) -> Unit,
    onRenameBookmark: (String, String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDismiss: () -> Unit,
    renderThumbnail: (suspend (Int, Int) -> android.graphics.Bitmap?)? = null,
    isOutlineLoading: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    var selectedTab by remember { mutableIntStateOf(if (outlineItems.isNotEmpty() || isOutlineLoading) 0 else 1) }
    var userManuallySwitchedTab by remember { mutableStateOf(false) }
    LaunchedEffect(outlineItems.isNotEmpty(), isOutlineLoading) {
        if (!userManuallySwitchedTab) {
            if (outlineItems.isNotEmpty()) {
                selectedTab = 0
            } else if (!isOutlineLoading) {
                selectedTab = 1
            }
        }
    }
    var collapsedIds by remember { mutableStateOf(setOf<String>()) }
    var renamingBookmark by remember { mutableStateOf<PdfBookmark?>(null) }
    val thumbCache = remember(renderThumbnail) { mutableStateMapOf<Int, android.graphics.Bitmap?>() }
    val outlineListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val bookmarksListState = androidx.compose.foundation.lazy.rememberLazyListState()

    val flattenedOutline = remember(outlineItems, collapsedIds) {
        buildList {
            fun visit(items: List<PdfOutlineItem>, depth: Int, parentKey: String) {
                items.forEachIndexed { idx, item ->
                    val itemKey = "$parentKey/$idx"
                    add(Triple(item, depth, itemKey))
                    if (item.children.isNotEmpty() && itemKey !in collapsedIds) {
                        visit(item.children, depth + 1, itemKey)
                    }
                }
            }
            visit(outlineItems, 0, "root")
        }
    }
    val currentPageBookmark = remember(bookmarks, currentPage) {
        bookmarks.firstOrNull { it.pageIndex == currentPage }
    }

    val sheetTitle = if (selectedTab == 0) {
        stringResource(R.string.editor_contents_title)
    } else {
        stringResource(R.string.editor_bookmarks_title)
    }
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        bottomPadding = 16.dp,
        paneTitle = sheetTitle,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            MattarSheetHeader(
                title = sheetTitle,
                onDismiss = onDismiss,
            )

            Spacer(Modifier.height(10.dp))

            ConnectedButtonGroup(
                options = listOf(
                    stringResource(R.string.editor_tab_contents_count, outlineItems.size),
                    stringResource(R.string.editor_tab_bookmarks_count, bookmarks.size),
                ),
                selectedIndex = selectedTab,
                onSelect = {
                    userManuallySwitchedTab = true
                    selectedTab = it
                },
            )

            Spacer(Modifier.height(12.dp))

            if (selectedTab == 0) {
                if (isOutlineLoading && flattenedOutline.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(scheme.surfaceContainerLow),
                        contentAlignment = Alignment.Center,
                    ) {
                        com.mattar.app.designsystem.components.MiniLoader(size = 28.dp)
                    }
                } else if (flattenedOutline.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(scheme.surfaceContainerLow),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.editor_no_table_of_contents),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        state = outlineListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .alwaysVerticalStretchOverscroll {
                                outlineListState.canScrollForward || outlineListState.canScrollBackward
                            },
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(flattenedOutline, key = { it.third }) { (item, depth, itemKey) ->
                            val hasChildren = item.children.isNotEmpty()
                            val isCollapsed = itemKey in collapsedIds
                            val isCurrentPage = item.pageIndex == currentPage
                            val rowContentColor = if (isCurrentPage) scheme.onPrimaryContainer else scheme.onSurface
                            val rowMutedColor = if (isCurrentPage) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(if (isCurrentPage) scheme.primaryContainer else Color.Transparent)
                                    .clickable(enabled = item.pageIndex >= 0) {
                                        onJumpToPage(item.pageIndex)
                                        onDismiss()
                                    }
                                    .padding(
                                        start = (8 + (depth.coerceAtMost(5) * 16)).dp,
                                        end = 12.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (hasChildren) {
                                    AccessibleIconAction(
                                        icon = if (isCollapsed) MaterialSymbols.KeyboardArrowRight else MaterialSymbols.KeyboardArrowDown,
                                        contentDescription = stringResource(if (isCollapsed) R.string.viewer_outline_expand_cd else R.string.viewer_outline_collapse_cd),
                                        onClick = {
                                            collapsedIds = if (isCollapsed) collapsedIds - itemKey else collapsedIds + itemKey
                                        },
                                        visualSize = 32.dp,
                                        iconSize = 18.dp,
                                        contentColor = rowMutedColor,
                                    )
                                } else {
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (depth == 0) FontWeight.SemiBold else FontWeight.Normal,
                                    color = rowContentColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (item.pageIndex >= 0) {
                                    Spacer(Modifier.width(8.dp))
                                    if (renderThumbnail != null) {
                                        LaunchedEffect(item.pageIndex, renderThumbnail) {
                                            if (!thumbCache.containsKey(item.pageIndex)) {
                                                thumbCache[item.pageIndex] = withContext(Dispatchers.IO) {
                                                    renderThumbnail(item.pageIndex, 160)
                                                }
                                            }
                                        }
                                        SearchPageThumbnailPreview(
                                            bitmap = thumbCache[item.pageIndex],
                                            pageNumber = item.pageIndex + 1,
                                        )
                                    } else {
                                        Text(
                                            text = "${item.pageIndex + 1}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = rowMutedColor,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (currentPageBookmark != null) {
                    MattarSheetSecondaryButton(
                        onClick = { onDeleteBookmark(currentPageBookmark.id) },
                        modifier = Modifier.testTag("bookmark_current_page_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.StarFilled,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.editor_remove_bookmark_on_page, currentPage + 1),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    MattarSheetPrimaryButton(
                        onClick = { onAddBookmark(currentPage, "Page ${currentPage + 1}") },
                        modifier = Modifier.testTag("bookmark_current_page_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Star,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.editor_bookmark_page, currentPage + 1),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (bookmarks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(scheme.surfaceContainerLow),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.editor_no_bookmarks_yet),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val sortedBookmarks = remember(bookmarks) { bookmarks.sortedBy { it.pageIndex } }
                    LazyColumn(
                        state = bookmarksListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .alwaysVerticalStretchOverscroll {
                                bookmarksListState.canScrollForward || bookmarksListState.canScrollBackward
                            },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(sortedBookmarks, key = { it.id }) { bm ->
                            if (renderThumbnail != null && !thumbCache.containsKey(bm.pageIndex)) {
                                LaunchedEffect(bm.pageIndex, renderThumbnail) {
                                    thumbCache[bm.pageIndex] = withContext(Dispatchers.IO) {
                                        renderThumbnail(bm.pageIndex, 160)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(scheme.surfaceContainerLow)
                                    .clickable {
                                        onJumpToPage(bm.pageIndex)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (renderThumbnail != null) {
                                    SearchPageThumbnailPreview(
                                        bitmap = thumbCache[bm.pageIndex],
                                        pageNumber = bm.pageIndex + 1,
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RectangleShape)
                                            .background(scheme.primaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "${bm.pageIndex + 1}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = scheme.onPrimaryContainer,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = bm.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                AccessibleIconAction(
                                    icon = MaterialSymbols.Edit,
                                    contentDescription = stringResource(R.string.viewer_bookmark_rename_cd),
                                    onClick = { renamingBookmark = bm },
                                    visualSize = 36.dp,
                                    iconSize = 18.dp,
                                    contentColor = scheme.onSurfaceVariant,
                                )
                                AccessibleIconAction(
                                    icon = MaterialSymbols.Delete,
                                    contentDescription = stringResource(R.string.viewer_bookmark_delete_cd),
                                    onClick = { onDeleteBookmark(bm.id) },
                                    visualSize = 36.dp,
                                    iconSize = 18.dp,
                                    contentColor = scheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renamingBookmark?.let { bm ->
        var editedTitle by remember(bm.id) { mutableStateOf(bm.title) }
        MattarAlertDialog(
            onDismissRequest = { renamingBookmark = null },
            paneTitle = stringResource(R.string.editor_rename_bookmark),
            title = { Text(stringResource(R.string.editor_rename_bookmark), fontWeight = FontWeight.Bold) },
            text = {
                MattarOutlinedTextField(
                    value = editedTitle,
                    onValueChange = { editedTitle = it },
                    label = { Text(stringResource(R.string.editor_bookmark_name_label)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = textFieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameBookmark(bm.id, editedTitle)
                        renamingBookmark = null
                    },
                    enabled = editedTitle.isNotBlank(),
                ) {
                    Text(stringResource(R.string.common_save), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingBookmark = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/**
 * Viewer display settings sheet: GPU page color themes (Day, Night, Sepia),
 * scroll layout (Continuous vs Horizontal paging), and Fit-to-Width lock.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewSettingsSheet(
    pageColorTheme: PdfPageColorTheme,
    layoutMode: PdfViewLayoutMode,
    fitToWidthLocked: Boolean,
    onPageColorThemeChange: (PdfPageColorTheme) -> Unit,
    onLayoutModeChange: (PdfViewLayoutMode) -> Unit,
    onFitToWidthLockedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    keepScreenOnWhileReading: Boolean = false,
    onKeepScreenOnWhileReadingChange: ((Boolean) -> Unit)? = null,
    reflowFontSizeSp: Float = UserProfilePreferences.DEFAULT_REFLOW_FONT_SIZE_SP,
    reflowLineSpacing: ReflowLineSpacing = ReflowLineSpacing.COMFORTABLE,
    onReflowFontSizeChange: ((Float) -> Unit)? = null,
    onReflowLineSpacingChange: ((ReflowLineSpacing) -> Unit)? = null,
    reflowAvailable: Boolean = true,
    twoPageCoverSeparate: Boolean = true,
    onTwoPageCoverSeparateChange: ((Boolean) -> Unit)? = null,
    marginTrimMode: MarginTrimMode = MarginTrimMode.OFF,
    onMarginTrimModeChange: ((MarginTrimMode) -> Unit)? = null,
    customMarginTrim: CustomMarginTrimConfig = CustomMarginTrimConfig(),
    onCustomMarginTrimChange: ((CustomMarginTrimConfig) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    MattarActionSheetScaffold(
        title = stringResource(R.string.viewer_view_settings_title),
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(R.string.common_close),
        bottomPadding = 18.dp,
        paneTitle = stringResource(R.string.viewer_view_settings_title),
        bodyVerticalArrangement = Arrangement.Top,
    ) {
        Text(
            text = stringResource(R.string.editor_page_theme),
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(
                PdfPageColorTheme.DAY to "Day",
                PdfPageColorTheme.SEPIA to "Sepia",
                PdfPageColorTheme.NIGHT_INVERT to "Night",
            ).forEach { (theme, label) ->
                val swatch = PdfPageThemeTokens.forTheme(theme).swatchPreview
                val selected = pageColorTheme == theme
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(if (selected) scheme.primaryContainer else scheme.surfaceContainerLow)
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) scheme.primary else scheme.outlineVariant,
                            shape = MaterialTheme.shapes.medium,
                        )
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { onPageColorThemeChange(theme) },
                        )
                        .padding(vertical = 10.dp, horizontal = 8.dp)
                        .testTag("view_theme_${theme.name.lowercase()}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(1.dp, scheme.outlineVariant, CircleShape),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.editor_page_layout),
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.editor_layout_continuous),
                stringResource(R.string.editor_layout_horizontal),
            ),
            selectedIndex = when (layoutMode) {
                PdfViewLayoutMode.CONTINUOUS_VERTICAL -> 0
                PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL -> 1
                else -> -1
            },
            onSelect = { idx ->
                onLayoutModeChange(
                    if (idx == 1) {
                        PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL
                    } else {
                        PdfViewLayoutMode.CONTINUOUS_VERTICAL
                    },
                )
            },
            itemTestTag = { idx, _ ->
                if (idx == 1) "view_layout_horizontal" else "view_layout_continuous"
            },
        )
        Spacer(Modifier.height(6.dp))
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.editor_layout_two_page_spread),
                stringResource(R.string.editor_layout_reflow),
            ),
            selectedIndex = when (layoutMode) {
                PdfViewLayoutMode.TWO_PAGE_SPREAD -> 0
                PdfViewLayoutMode.REFLOW -> 1
                else -> -1
            },
            onSelect = { idx ->
                onLayoutModeChange(
                    if (idx == 1) {
                        PdfViewLayoutMode.REFLOW
                    } else {
                        PdfViewLayoutMode.TWO_PAGE_SPREAD
                    },
                )
            },
            itemTestTag = { idx, _ ->
                if (idx == 1) "view_layout_reflow" else "view_layout_two_page_spread"
            },
            itemEnabled = { idx, _ -> idx != 1 || reflowAvailable },
        )
        if (!reflowAvailable) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.editor_reflow_read_mode_only),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.testTag("view_layout_reflow_unavailable_caption"),
            )
        }

        if (layoutMode == PdfViewLayoutMode.TWO_PAGE_SPREAD && onTwoPageCoverSeparateChange != null) {
            Spacer(Modifier.height(8.dp))
            MattarSwitchRow(
                title = stringResource(R.string.editor_two_page_cover_separate_title),
                subtitle = stringResource(R.string.editor_two_page_cover_separate_subtitle),
                checked = twoPageCoverSeparate,
                onCheckedChange = onTwoPageCoverSeparateChange,
                modifier = Modifier.testTag("view_two_page_cover_separate_switch"),
                titleStyle = MaterialTheme.typography.bodyMedium,
                titleFontWeight = FontWeight.SemiBold,
                contentPadding = PaddingValues(vertical = 8.dp),
            )
        }

        if (layoutMode == PdfViewLayoutMode.REFLOW) {
            Spacer(Modifier.height(14.dp))
            val clampedFontSize = UserProfilePreferences.clampReflowFontSizeSp(reflowFontSizeSp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.editor_reflow_font_size),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.editor_reflow_font_size_value, clampedFontSize.roundToInt()),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.testTag("view_reflow_font_size_value"),
                )
            }
            Slider(
                value = clampedFontSize,
                onValueChange = { updated ->
                    onReflowFontSizeChange?.invoke(
                        UserProfilePreferences.clampReflowFontSizeSp(updated.roundToInt().toFloat()),
                    )
                },
                valueRange = UserProfilePreferences.MIN_REFLOW_FONT_SIZE_SP..UserProfilePreferences.MAX_REFLOW_FONT_SIZE_SP,
                steps = (UserProfilePreferences.MAX_REFLOW_FONT_SIZE_SP - UserProfilePreferences.MIN_REFLOW_FONT_SIZE_SP).toInt() - 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("view_reflow_font_size_slider"),
            )

            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.editor_reflow_line_spacing),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            ConnectedButtonGroup(
                options = listOf(
                    stringResource(R.string.editor_reflow_spacing_compact),
                    stringResource(R.string.editor_reflow_spacing_comfortable),
                    stringResource(R.string.editor_reflow_spacing_relaxed),
                ),
                selectedIndex = when (reflowLineSpacing) {
                    ReflowLineSpacing.COMPACT -> 0
                    ReflowLineSpacing.COMFORTABLE -> 1
                    ReflowLineSpacing.RELAXED -> 2
                },
                onSelect = { idx ->
                    val spacing = when (idx) {
                        0 -> ReflowLineSpacing.COMPACT
                        2 -> ReflowLineSpacing.RELAXED
                        else -> ReflowLineSpacing.COMFORTABLE
                    }
                    onReflowLineSpacingChange?.invoke(spacing)
                },
                itemTestTag = { idx, _ ->
                    when (idx) {
                        0 -> "view_reflow_spacing_compact"
                        2 -> "view_reflow_spacing_relaxed"
                        else -> "view_reflow_spacing_comfortable"
                    }
                },
            )
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
        Spacer(Modifier.height(6.dp))

        if (layoutMode != PdfViewLayoutMode.REFLOW) {
            if (onMarginTrimModeChange != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.editor_margin_trim_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                ConnectedButtonGroup(
                    options = listOf(
                        stringResource(R.string.editor_margin_trim_off),
                        stringResource(R.string.editor_margin_trim_auto),
                        stringResource(R.string.editor_margin_trim_custom),
                    ),
                    selectedIndex = when (marginTrimMode) {
                        MarginTrimMode.OFF -> 0
                        MarginTrimMode.AUTO -> 1
                        MarginTrimMode.CUSTOM -> 2
                    },
                    onSelect = { idx ->
                        val nextMode = when (idx) {
                            1 -> MarginTrimMode.AUTO
                            2 -> MarginTrimMode.CUSTOM
                            else -> MarginTrimMode.OFF
                        }
                        onMarginTrimModeChange(nextMode)
                    },
                    itemTestTag = { idx, _ ->
                        when (idx) {
                            1 -> "view_margin_trim_auto"
                            2 -> "view_margin_trim_custom"
                            else -> "view_margin_trim_off"
                        }
                    },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.editor_margin_trim_view_only_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )

                if (marginTrimMode == MarginTrimMode.CUSTOM && onCustomMarginTrimChange != null) {
                    var editingEvenPages by remember { mutableStateOf(false) }
                    Spacer(Modifier.height(6.dp))
                    MattarSwitchRow(
                        title = stringResource(R.string.editor_margin_trim_odd_even_title),
                        subtitle = stringResource(R.string.editor_margin_trim_odd_even_subtitle),
                        checked = customMarginTrim.separateOddEven,
                        onCheckedChange = { separate ->
                            onCustomMarginTrimChange(customMarginTrim.copy(separateOddEven = separate))
                        },
                        modifier = Modifier.testTag("view_margin_trim_odd_even_switch"),
                        titleStyle = MaterialTheme.typography.bodyMedium,
                        titleFontWeight = FontWeight.SemiBold,
                        contentPadding = PaddingValues(vertical = 6.dp),
                    )
                    if (customMarginTrim.separateOddEven) {
                        Spacer(Modifier.height(4.dp))
                        ConnectedButtonGroup(
                            options = listOf(
                                stringResource(R.string.editor_odd_pages),
                                stringResource(R.string.editor_even_pages),
                            ),
                            selectedIndex = if (editingEvenPages) 1 else 0,
                            onSelect = { idx -> editingEvenPages = idx == 1 },
                            itemTestTag = { idx, _ ->
                                if (idx == 1) "view_margin_trim_target_even" else "view_margin_trim_target_odd"
                            },
                        )
                    }
                    val activeInsets = if (customMarginTrim.separateOddEven && editingEvenPages) {
                        customMarginTrim.evenInsets
                    } else {
                        customMarginTrim.oddInsets
                    }

                    fun updateActiveInsets(transform: (MarginTrimInsets) -> MarginTrimInsets) {
                        val updated = transform(activeInsets).normalized()
                        onCustomMarginTrimChange(
                            if (customMarginTrim.separateOddEven && editingEvenPages) {
                                customMarginTrim.copy(evenInsets = updated)
                            } else {
                                customMarginTrim.copy(oddInsets = updated)
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    MarginTrimInsetSlider(
                        label = stringResource(R.string.editor_margin_trim_left_value, (activeInsets.left * 100f).roundToInt()),
                        value = activeInsets.left,
                        onValueChange = { v -> updateActiveInsets { it.copy(left = v) } },
                        testTag = "view_margin_trim_left_slider",
                    )
                    MarginTrimInsetSlider(
                        label = stringResource(R.string.editor_margin_trim_right_value, (activeInsets.right * 100f).roundToInt()),
                        value = activeInsets.right,
                        onValueChange = { v -> updateActiveInsets { it.copy(right = v) } },
                        testTag = "view_margin_trim_right_slider",
                    )
                    MarginTrimInsetSlider(
                        label = stringResource(R.string.editor_margin_trim_top_value, (activeInsets.top * 100f).roundToInt()),
                        value = activeInsets.top,
                        onValueChange = { v -> updateActiveInsets { it.copy(top = v) } },
                        testTag = "view_margin_trim_top_slider",
                    )
                    MarginTrimInsetSlider(
                        label = stringResource(R.string.editor_margin_trim_bottom_value, (activeInsets.bottom * 100f).roundToInt()),
                        value = activeInsets.bottom,
                        onValueChange = { v -> updateActiveInsets { it.copy(bottom = v) } },
                        testTag = "view_margin_trim_bottom_slider",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = { onCustomMarginTrimChange(CustomMarginTrimConfig()) },
                            modifier = Modifier.testTag("view_margin_trim_reset_button"),
                        ) {
                            Text(stringResource(R.string.editor_margin_trim_reset))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(4.dp))
            }

            MattarSwitchRow(
                title = stringResource(R.string.viewer_view_fit_width_lock_title),
                subtitle = stringResource(R.string.viewer_view_fit_width_lock_subtitle),
                checked = fitToWidthLocked,
                onCheckedChange = onFitToWidthLockedChange,
                modifier = Modifier.testTag("view_fit_width_switch"),
                titleStyle = MaterialTheme.typography.bodyMedium,
                titleFontWeight = FontWeight.SemiBold,
                contentPadding = PaddingValues(vertical = 8.dp),
            )
        }
        if (onKeepScreenOnWhileReadingChange != null) {
            MattarSwitchRow(
                title = stringResource(R.string.viewer_view_keep_screen_on_title),
                checked = keepScreenOnWhileReading,
                onCheckedChange = onKeepScreenOnWhileReadingChange,
                modifier = Modifier.testTag("view_keep_screen_on_switch"),
                titleStyle = MaterialTheme.typography.bodyMedium,
                titleFontWeight = FontWeight.SemiBold,
                contentPadding = PaddingValues(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun MarginTrimInsetSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    testTag: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value.coerceIn(0f, 0.35f),
            onValueChange = onValueChange,
            valueRange = 0f..0.35f,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
        )
    }
}
