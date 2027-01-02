package com.mattar.app.features.tools

import android.content.ClipData
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.mattar.app.R
import com.mattar.app.data.ImportUriValidator
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.DocumentThumbnail
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarActionSheetContent
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarCheckboxRow
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSelectableOptionCard
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.dragReorderContainer
import com.mattar.app.designsystem.components.dragReorderItem
import com.mattar.app.designsystem.components.mattarTextFieldColors
import com.mattar.app.designsystem.components.rememberLazyListDragReorderState
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarColorSwatch
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.UiText
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.pdf.BatesNumberingConfig
import com.mattar.app.pdf.BatesPosition
import com.mattar.app.pdf.BoundedCertificateReadResult
import com.mattar.app.pdf.CertificateInspection
import com.mattar.app.pdf.CertificateInspectionResult
import com.mattar.app.pdf.DigitalCertConfig
import com.mattar.app.pdf.PageNumberingMode
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PatternMatchDetail
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfSigningSupport
import com.mattar.app.pdf.PrecomputedRedactionMatches
import com.mattar.app.pdf.SigningCertificateSource
import com.mattar.app.pdf.StandardPageNumberFormat
import com.mattar.app.pdf.formatPageNumberText
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import com.mattar.app.pipelines.ImagePdfOrientation
import com.mattar.app.pipelines.ImagePdfQuality
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPipeline
import com.mattar.app.pipelines.OcrScript
import com.mattar.app.pipelines.PageSizePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private val toolboxFieldColors
    @Composable get() = mattarTextFieldColors()

@Composable
internal fun ToolboxPagePickerSection(
    pdfFile: java.io.File,
    pageCount: Int,
    selectedPages: MutableList<Int>,
    password: String? = null,
    enabled: Boolean = true,
    maxGridHeight: androidx.compose.ui.unit.Dp = 260.dp,
) {
    val allSelected = pageCount > 0 && selectedPages.size == pageCount
    val oddPages = (0 until pageCount).filter { it % 2 == 0 }
    val evenPages = (0 until pageCount).filter { it % 2 == 1 }
    val oddSelected = !allSelected && oddPages.isNotEmpty() && selectedPages.size == oddPages.size && oddPages.all { it in selectedPages }
    val evenSelected = !allSelected && evenPages.isNotEmpty() && selectedPages.size == evenPages.size && evenPages.all { it in selectedPages }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MattarFilterChip(
            selected = allSelected,
            onClick = {
                selectedPages.clear()
                selectedPages.addAll(0 until pageCount)
            },
            label = stringResource(R.string.common_all),
            enabled = enabled,
        )
        MattarFilterChip(
            selected = oddSelected,
            onClick = {
                selectedPages.clear()
                selectedPages.addAll(oddPages)
            },
            label = stringResource(R.string.tools_pages_odd),
            enabled = enabled,
        )
        MattarFilterChip(
            selected = evenSelected,
            onClick = {
                selectedPages.clear()
                selectedPages.addAll(evenPages)
            },
            label = stringResource(R.string.tools_pages_even),
            enabled = enabled,
        )
        MattarFilterChip(
            selected = false,
            onClick = { selectedPages.clear() },
            label = stringResource(R.string.common_clear),
            enabled = enabled,
        )
    }
    Spacer(Modifier.height(10.dp))
    PageThumbnailPickerGrid(
        pdfFile = pdfFile,
        pageCount = pageCount,
        selectedPages = selectedPages.toSet(),
        password = password,
        onTogglePage = { idx ->
            if (idx in selectedPages) selectedPages.remove(idx) else selectedPages.add(idx)
        },
        enabled = enabled,
        maxGridHeight = maxGridHeight,
    )
}

@Composable
internal fun SaveDestinationSection(
    saveAsCopy: Boolean,
    onSaveAsCopyChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    copySubtitle: String? = null,
    overwriteSubtitle: String? = null,
    wrappedInCard: Boolean = true,
    enabled: Boolean = true,
) {
    val containerModifier = if (wrappedInCard) {
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    } else {
        modifier.fillMaxWidth()
    }
    val activeSubtitle = if (saveAsCopy) copySubtitle else overwriteSubtitle
    Column(modifier = containerModifier) {
        MattarSwitchRow(
            title = stringResource(R.string.tools_save_as_new_copy_title),
            subtitle = activeSubtitle,
            checked = saveAsCopy,
            onCheckedChange = onSaveAsCopyChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            shape = if (wrappedInCard) MaterialTheme.shapes.large else MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        )
        if (!saveAsCopy) {
            val warningText = stringResource(R.string.tools_overwrite_warning)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("save_destination_overwrite_warning")
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = warningText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

// =================================================================================================
// 1. MergeOrderToolboxSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeOrderToolboxSheet(
    initialDocs: List<PdfDocument>,
    allLibraryDocs: List<PdfDocument> = emptyList(),
    onImportExternalPdfs: ((List<Uri>, (List<PdfDocument>) -> Unit) -> Unit)? = null,
    onEnsureDocsUnlocked: ((List<PdfDocument>, () -> Unit) -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirmMerge: (orderedDocs: List<PdfDocument>, outputTitle: String) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_merge_title),
    ) {
        MergeOrderToolboxSheetContent(
            initialDocs = initialDocs,
            allLibraryDocs = allLibraryDocs,
            onImportExternalPdfs = onImportExternalPdfs,
            onEnsureDocsUnlocked = onEnsureDocsUnlocked,
            onDismiss = onDismiss,
            onConfirmMerge = onConfirmMerge,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

private data class MergeQueueEntry(
    val uid: Long,
    val doc: PdfDocument,
)

@Composable
internal fun MergeOrderToolboxSheetContent(
    initialDocs: List<PdfDocument>,
    allLibraryDocs: List<PdfDocument> = emptyList(),
    onImportExternalPdfs: ((List<Uri>, (List<PdfDocument>) -> Unit) -> Unit)? = null,
    onEnsureDocsUnlocked: ((List<PdfDocument>, () -> Unit) -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirmMerge: (orderedDocs: List<PdfDocument>, outputTitle: String) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val savedDocIds = rememberSaveable(saver = MergeDocIdQueueSaver) {
        mutableStateListOf<String>().apply {
            initialDocs.forEach { add(it.id) }
        }
    }
    val resolvedInitialDocs = remember(initialDocs, allLibraryDocs) {
        val docsById = buildMap {
            allLibraryDocs.forEach { put(it.id, it) }
            initialDocs.forEach { put(it.id, it) }
        }
        val restored = savedDocIds.mapNotNull { docsById[it] }
        if (restored.isNotEmpty()) restored else initialDocs
    }
    var nextUid by remember(resolvedInitialDocs) { mutableLongStateOf(resolvedInitialDocs.size.toLong()) }
    val ordered = remember(resolvedInitialDocs) {
        mutableStateListOf<MergeQueueEntry>().apply {
            resolvedInitialDocs.forEachIndexed { i, doc -> add(MergeQueueEntry(i.toLong(), doc)) }
        }
    }
    var outputTitle by rememberSaveable { mutableStateOf("Merged Document") }
    var showFilePicker by remember { mutableStateOf(false) }
    var duplicateSkippedMessage by remember { mutableStateOf<String?>(null) }
    val resources = LocalResources.current

    val totalPages = ordered.sumOf { it.doc.pageCount }

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_merge_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.MergeType,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Spacer(Modifier.height(12.dp))
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_merge_submitting),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = {
                        val list = ordered.map { it.doc }
                        if (dismissOnSubmit) onDismiss()
                        onConfirmMerge(list, outputTitle)
                    },
                    enabled = ordered.size >= 2,
                ) {
                    Icon(MaterialSymbols.MergeType, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    val pagesLabel = pluralStringResource(R.plurals.tools_page_count, totalPages, totalPages)
                    Text(
                        pluralStringResource(R.plurals.tools_merge_combine_files, ordered.size, ordered.size, pagesLabel),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        MattarOutlinedTextField(
            value = outputTitle,
            onValueChange = { outputTitle = it },
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.tools_merge_output_filename)) },
            modifier = Modifier.fillMaxWidth(),
            colors = toolboxFieldColors,
            singleLine = true,
        )

        Spacer(Modifier.height(10.dp))

        if (allLibraryDocs.isNotEmpty() || onImportExternalPdfs != null) {
            MattarSheetSecondaryButton(
                onClick = { showFilePicker = true },
                enabled = !isSubmitting,
                modifier = Modifier.testTag("merge_add_files_button"),
            ) {
                Text(
                    text = stringResource(R.string.tools_merge_add_files),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (duplicateSkippedMessage != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = duplicateSkippedMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        val mergeListState = rememberLazyListState()

        fun moveMergeItem(from: Int, to: Int) {
            if (from !in ordered.indices || to !in ordered.indices || from == to) return
            val moved = ordered.removeAt(from)
            ordered.add(to, moved)
            if (from in savedDocIds.indices && to in 0..savedDocIds.size) {
                val movedId = savedDocIds.removeAt(from)
                savedDocIds.add(to.coerceAtMost(savedDocIds.size), movedId)
            }
        }

        val mergeDragState = rememberLazyListDragReorderState(
            listState = mergeListState,
            itemKeys = { ordered.map { it.uid } },
            onMove = ::moveMergeItem,
            isVertical = true,
            enabled = !isSubmitting,
        )
        val moveUpLabel = stringResource(R.string.action_move_up)
        val moveDownLabel = stringResource(R.string.action_move_down)

        LazyColumn(
            state = mergeListState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .testTag("merge_queue_list")
                .dragReorderContainer(mergeDragState),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(ordered, key = { _, entry -> entry.uid }) { index, entry ->
                val doc = entry.doc
                val isDragging = mergeDragState.isDragging(entry.uid)
                val reorderActions = remember(index, ordered.lastIndex, isSubmitting, moveUpLabel, moveDownLabel) {
                    buildList {
                        if (!isSubmitting && index > 0) {
                            add(
                                CustomAccessibilityAction(label = moveUpLabel) {
                                    moveMergeItem(index, index - 1)
                                    true
                                },
                            )
                        }
                        if (!isSubmitting && index < ordered.lastIndex) {
                            add(
                                CustomAccessibilityAction(label = moveDownLabel) {
                                    moveMergeItem(index, index + 1)
                                    true
                                },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .dragReorderItem(
                            lazyItemScope = this,
                            state = mergeDragState,
                            key = entry.uid,
                            dragScale = 1.02f,
                            shadowElevation = 10f,
                        )
                        .clip(MaterialTheme.shapes.medium)
                        .background(
                            if (isDragging) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        )
                        .semantics {
                            if (reorderActions.isNotEmpty()) {
                                customActions = reorderActions
                            }
                        }
                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(width = 44.dp, height = 52.dp),
                    ) {
                        DocumentThumbnail(
                            doc = doc,
                            slotWidth = 40.dp,
                            slotHeight = 48.dp,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .testTag("merge_item_thumbnail_${doc.id}"),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${index + 1}",
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(doc.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(
                            text = pluralStringResource(R.plurals.tools_page_count, doc.pageCount, doc.pageCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (ordered.size > 1) {
                        IconButton(
                            onClick = {
                                ordered.removeAt(index)
                                if (index in savedDocIds.indices) {
                                    savedDocIds.removeAt(index)
                                }
                                duplicateSkippedMessage = null
                            },
                            enabled = !isSubmitting,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(MaterialSymbols.Delete, contentDescription = stringResource(R.string.tools_merge_remove_doc_cd, doc.name), tint = if (!isSubmitting) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                        }
                    }
                }
            }
        }
    }

    if (showFilePicker) {
        DocumentPickerDialog(
            documents = allLibraryDocs,
            title = stringResource(R.string.tools_merge_add_files_title),
            multiSelect = true,
            onDismiss = { showFilePicker = false },
            onConfirm = { picked ->
                val existingIds = ordered.map { it.doc.id }.toHashSet()
                val uniquePicked = mutableListOf<PdfDocument>()
                var skippedCount = 0
                picked.forEach { doc ->
                    if (existingIds.add(doc.id)) {
                        uniquePicked.add(doc)
                    } else {
                        skippedCount++
                    }
                }

                fun appendPicked() {
                    uniquePicked.forEach { doc ->
                        ordered.add(MergeQueueEntry(nextUid++, doc))
                        savedDocIds.add(doc.id)
                    }
                    duplicateSkippedMessage = if (skippedCount > 0) {
                        resources.getQuantityString(
                            R.plurals.tools_merge_duplicates_skipped,
                            skippedCount,
                            skippedCount,
                        )
                    } else {
                        null
                    }
                    showFilePicker = false
                }
                if (uniquePicked.isNotEmpty() && onEnsureDocsUnlocked != null) {
                    showFilePicker = false
                    onEnsureDocsUnlocked(uniquePicked) {
                        appendPicked()
                    }
                } else {
                    appendPicked()
                }
            },
            onImportExternalUris = onImportExternalPdfs,
        )
    }
}

// =================================================================================================
// 2. SplitExtractToolboxSheet
// =================================================================================================

data class PageRangeValidationResult(
    val ranges: List<IntRange>,
    val errorUiText: UiText? = null,
)

fun parsePageRangesValidated(input: String, maxPages: Int): PageRangeValidationResult {
    if (maxPages <= 0) {
        return PageRangeValidationResult(
            ranges = emptyList(),
            errorUiText = UiText.res(R.string.tools_page_range_error_no_pages),
        )
    }
    val trimmed = input.trim()
    if (trimmed.isEmpty()) {
        return PageRangeValidationResult(
            ranges = emptyList(),
            errorUiText = UiText.res(R.string.tools_page_range_error_empty, maxPages),
        )
    }
    val ranges = mutableListOf<IntRange>()
    val parts = trimmed.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) {
        return PageRangeValidationResult(
            ranges = emptyList(),
            errorUiText = UiText.res(R.string.tools_page_range_error_empty, maxPages),
        )
    }
    for (part in parts) {
        if (part.contains('-')) {
            val bounds = part.split('-').map { it.trim() }
            if (bounds.size != 2) {
                return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_invalid_range, part),
                )
            }
            val start = bounds[0].toIntOrNull()
            val end = bounds[1].toIntOrNull()
            if (start == null || end == null) {
                return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_invalid_numbers, part),
                )
            }
            if (start < 1 || end < 1 || start > maxPages || end > maxPages) {
                return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_range_out_of_bounds, part, maxPages),
                )
            }
            if (start > end) {
                return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_reversed, part),
                )
            }
            ranges.add((start - 1)..(end - 1))
        } else {
            val single = part.toIntOrNull()
                ?: return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_invalid_page, part),
                )
            if (single < 1 || single > maxPages) {
                return PageRangeValidationResult(
                    ranges = emptyList(),
                    errorUiText = UiText.res(R.string.tools_page_range_error_page_out_of_bounds, single, maxPages),
                )
            }
            ranges.add((single - 1)..(single - 1))
        }
    }
    return PageRangeValidationResult(ranges, null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitExtractToolboxSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onSplitRanges: (ranges: List<IntRange>, extractIntoSingleDoc: Boolean) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    startWithPagePicker: Boolean = false,
    password: String? = null,
    previewPdfFile: java.io.File? = null,
) {
    val context = LocalContext.current
    val pageCount = doc.pageCount.coerceAtLeast(1)
    var selectedTab by rememberSaveable(doc.id, startWithPagePicker) {
        mutableIntStateOf(if (startWithPagePicker) 2 else 0)
    }
    val sheetTitle = if (selectedTab == 2) {
        stringResource(R.string.tools_split_extract_pages_title)
    } else {
        stringResource(R.string.tools_catalog_split_title)
    }

    // Tab 0: Custom ranges
    var rangeText by rememberSaveable(doc.id, pageCount) {
        mutableStateOf(
            if (pageCount > 1) "1-${pageCount / 2}, ${pageCount / 2 + 1}-$pageCount" else "1",
        )
    }
    var combineCustomRanges by rememberSaveable(doc.id) { mutableStateOf(false) }

    // Tab 1: Fixed interval
    var intervalPages by rememberSaveable(doc.id, pageCount) {
        mutableIntStateOf(1.coerceAtMost(pageCount))
    }

    // Tab 2: Page selector
    val selectedPages = rememberSaveable(doc.id, startWithPagePicker, saver = IntSnapshotStateListSaver) {
        mutableStateListOf<Int>().apply { if (!startWithPagePicker) add(0) }
    }
    var combineSelectedPages by rememberSaveable(doc.id) { mutableStateOf(true) }

    val rangeValidation = remember(rangeText, pageCount) {
        parsePageRangesValidated(rangeText, pageCount)
    }

    val activeRanges: List<IntRange> = remember(selectedTab, rangeValidation, intervalPages, selectedPages.toList(), pageCount) {
        when (selectedTab) {
            0 -> rangeValidation.ranges
            1 -> {
                val step = intervalPages.coerceIn(1, pageCount)
                val list = mutableListOf<IntRange>()
                var p = 0
                while (p < pageCount) {
                    val end = (p + step - 1).coerceAtMost(pageCount - 1)
                    list.add(p..end)
                    p += step
                }
                list
            }
            else -> selectedPages.sorted().map { it..it }
        }
    }

    val extractSingle = when (selectedTab) {
        0 -> combineCustomRanges
        1 -> false
        else -> combineSelectedPages
    }

    val outputCount = if (extractSingle && activeRanges.isNotEmpty()) 1 else activeRanges.size
    val canSplit = activeRanges.isNotEmpty() && (selectedTab != 0 || rangeValidation.errorUiText == null) && !isSubmitting

    MattarActionSheetScaffold(
        title = sheetTitle,
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.CallSplit,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_split_submitting),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = {
                        if (canSplit) {
                            if (dismissOnSubmit) onDismiss()
                            onSplitRanges(activeRanges, extractSingle)
                        }
                    },
                    enabled = canSplit,
                ) {
                    Icon(MaterialSymbols.CallSplit, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            selectedTab == 2 && activeRanges.isEmpty() -> stringResource(R.string.tools_split_select_pages_to_extract)
                            extractSingle -> stringResource(R.string.tools_split_extract_single_pdf)
                            else -> pluralStringResource(R.plurals.tools_split_into_pdfs, outputCount, outputCount)
                        },
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.tools_split_tab_ranges),
                stringResource(R.string.tools_split_tab_every_n),
                stringResource(R.string.tools_pages_pick),
            ),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            enabled = !isSubmitting,
        )

        Spacer(Modifier.height(14.dp))

        when (selectedTab) {
            0 -> {
                MattarOutlinedTextField(
                    value = rangeText,
                    onValueChange = { rangeText = it },
                    enabled = !isSubmitting,
                    label = { Text(stringResource(R.string.tools_split_page_ranges_label, pageCount)) },
                    placeholder = { Text(stringResource(R.string.tools_split_page_ranges_placeholder)) },
                    errorText = rangeValidation.errorUiText?.asString(context),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (canSplit) {
                                if (dismissOnSubmit) onDismiss()
                                onSplitRanges(activeRanges, extractSingle)
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    colors = toolboxFieldColors,
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                MattarCheckboxRow(
                    title = stringResource(R.string.tools_split_merge_ranges_title),
                    checked = combineCustomRanges,
                    onCheckedChange = { combineCustomRanges = it },
                    enabled = !isSubmitting,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                )
            }
            1 -> {
                Text(
                    if (pageCount <= 1) {
                        stringResource(R.string.tools_split_single_page_document)
                    } else {
                        pluralStringResource(R.plurals.tools_split_every_n_pages, intervalPages, intervalPages)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = intervalPages.toFloat(),
                    onValueChange = { intervalPages = it.roundToInt().coerceIn(1, pageCount) },
                    enabled = !isSubmitting && pageCount > 1,
                    valueRange = 1f..pageCount.coerceAtLeast(2).toFloat(),
                    steps = if (pageCount in 3..25) pageCount - 2 else 0,
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
                )
            }
            2 -> {
                ToolboxPagePickerSection(
                    pdfFile = previewPdfFile ?: doc.file,
                    pageCount = pageCount,
                    selectedPages = selectedPages,
                    password = if (previewPdfFile != null) null else password,
                    enabled = !isSubmitting,
                    maxGridHeight = 260.dp,
                )
                Spacer(Modifier.height(8.dp))
                MattarCheckboxRow(
                    title = stringResource(R.string.tools_split_combine_selected_title),
                    checked = combineSelectedPages,
                    onCheckedChange = { combineSelectedPages = it },
                    enabled = !isSubmitting,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// =================================================================================================
// 3. CompressToolboxSheet
// =================================================================================================

@Composable
internal fun ToolboxSheetProgressSection(
    statusLabel: String,
    progress: Float?,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier,
    isCancelling: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("toolbox_sheet_progress_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val effectiveLabel = if (isCancelling) {
            stringResource(R.string.scanner_cancelling)
        } else {
            statusLabel
        }
        val clampedProgress = if (isCancelling) null else progress?.coerceIn(0f, 1f)
        val percent = ((clampedProgress ?: 0f) * 100f).toInt()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = effectiveLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (clampedProgress != null) {
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        MattarProgressBar(
            progress = clampedProgress,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("toolbox_sheet_progress_bar"),
        )
        if (onCancel != null) {
            MattarSheetSecondaryButton(
                onClick = onCancel,
                enabled = !isCancelling,
                modifier = Modifier.testTag("toolbox_sheet_cancel_button"),
            ) {
                Text(stringResource(R.string.common_cancel), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Shared submitting-footer wrapper for toolbox sheets.
 *
 * Renders [ToolboxSheetProgressSection] while [isSubmitting] is `true`, and renders [actions]
 * otherwise so sheets never duplicate progress indicators with inline button loaders.
 */
@Composable
internal fun ToolboxSheetSubmittingFooter(
    isSubmitting: Boolean,
    statusLabel: String,
    progress: Float?,
    isCancelling: Boolean,
    onCancel: (() -> Unit)?,
    actions: @Composable ColumnScope.() -> Unit,
) {
    if (isSubmitting) {
        ToolboxSheetProgressSection(
            statusLabel = statusLabel,
            progress = progress,
            isCancelling = isCancelling,
            onCancel = onCancel,
        )
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = actions,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressToolboxSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onCompress: (config: CompressionConfig, saveAsCopy: Boolean) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_compress_title),
    ) {
        CompressToolboxSheetContent(
            doc = doc,
            onDismiss = onDismiss,
            onCompress = onCompress,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

@Composable
internal fun CompressToolboxSheetContent(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onCompress: (config: CompressionConfig, saveAsCopy: Boolean) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var targetDpi by rememberSaveable(doc.id) { mutableIntStateOf(CompressionConfig.DEFAULT_TARGET_DPI) }
    var level by rememberSaveable(
        doc.id,
        stateSaver = enumNameSaver(CompressionLevel.entries, CompressionLevel.BALANCED),
    ) { mutableStateOf(CompressionLevel.BALANCED) }
    var showAdvanced by rememberSaveable(doc.id) { mutableStateOf(false) }
    var removeMetadata by rememberSaveable(doc.id) { mutableStateOf(true) }
    var saveAsCopy by rememberSaveable(doc.id) { mutableStateOf(true) }

    fun defaultDpiForLevel(compressionLevel: CompressionLevel): Int = when (compressionLevel) {
        CompressionLevel.LIGHT -> CompressionConfig.DPI_PRINT
        CompressionLevel.BALANCED -> CompressionConfig.DPI_BALANCED
        CompressionLevel.STRONG -> CompressionConfig.DPI_WEB
    }

    fun submitCompression(asCopy: Boolean) {
        val config = CompressionConfig(
            level = level,
            removeMetadata = removeMetadata,
            targetDpi = targetDpi,
        )
        if (dismissOnSubmit) onDismiss()
        onCompress(config, asCopy)
    }

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_compress_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.Compress,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            ToolboxSheetSubmittingFooter(
                isSubmitting = isSubmitting,
                statusLabel = stringResource(R.string.tools_compress_submitting),
                progress = progress,
                isCancelling = isCancelling,
                onCancel = onCancel,
            ) {
                MattarSheetPrimaryButton(
                    onClick = { submitCompression(saveAsCopy) },
                    enabled = !isSubmitting,
                ) {
                    Icon(MaterialSymbols.Compress, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (saveAsCopy) R.string.tools_compress_action else R.string.tools_compress_overwrite_action,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        Spacer(Modifier.height(6.dp))

        Text(
            text = stringResource(R.string.tools_compression_level),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        CompressionLevel.entries.forEach { cl ->
            MattarSelectableOptionCard(
                title = cl.label,
                subtitle = cl.description,
                selected = cl == level,
                onClick = {
                    level = cl
                    targetDpi = defaultDpiForLevel(cl)
                },
                enabled = !isSubmitting,
            )
            Spacer(Modifier.height(10.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(enabled = !isSubmitting, role = Role.Button) {
                    showAdvanced = !showAdvanced
                }
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.tools_compress_advanced),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = if (showAdvanced) MaterialSymbols.KeyboardArrowUp else MaterialSymbols.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        if (showAdvanced) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.tools_image_quality),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            ConnectedButtonGroup(
                options = CompressionConfig.DPI_PRESETS.map { dpi ->
                    when (dpi) {
                        CompressionConfig.DPI_PRINT -> "High"
                        CompressionConfig.DPI_BALANCED -> "Standard"
                        else -> "Compact"
                    }
                },
                selectedIndex = CompressionConfig.DPI_PRESETS.indexOf(targetDpi).coerceAtLeast(0),
                onSelect = { idx -> targetDpi = CompressionConfig.DPI_PRESETS[idx] },
                enabled = !isSubmitting,
            )
            Spacer(Modifier.height(14.dp))
        } else {
            Spacer(Modifier.height(6.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            MattarCheckboxRow(
                title = stringResource(R.string.tools_compress_remove_metadata_title),
                checked = removeMetadata,
                onCheckedChange = { removeMetadata = it },
                enabled = !isSubmitting,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            SaveDestinationSection(
                saveAsCopy = saveAsCopy,
                onSaveAsCopyChange = { saveAsCopy = it },
                wrappedInCard = false,
                enabled = !isSubmitting,
            )
        }
    }
}

// =================================================================================================
// 5. OcrToolboxSheet
// =================================================================================================

enum class OcrSubmitAction {
    NONE,
    EMBED_PDF,
    EXPORT_TXT,
    EXPORT_DOCX,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OcrToolboxSheet(
    doc: PdfDocument,
    ocrPipeline: OcrPipeline,
    onDismiss: () -> Unit,
    onEmbedSearchablePdf: (OcrDocumentResult) -> Unit = {},
    onExportDocx: () -> Unit = {},
    onExportTxt: () -> Unit = {},
    onNotify: (String) -> Unit,
    password: String? = null,
    initialScript: OcrScript = OcrScript.LATIN,
    onEmbedSearchablePdfWithCopy: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportDocxResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportTxtResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportDocxResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportTxtResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    submittingAction: OcrSubmitAction = OcrSubmitAction.NONE,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var scanning by remember { mutableStateOf(true) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var selectedScript by rememberSaveable(doc.id) { mutableStateOf(initialScript) }
    var progressPage by remember { mutableIntStateOf(0) }
    var totalPages by remember { mutableIntStateOf(doc.pageCount.coerceAtLeast(1)) }
    var ocrResult by remember { mutableStateOf<OcrDocumentResult?>(null) }

    LaunchedEffect(doc.id, password, retryNonce, selectedScript) {
        scanning = true
        progressPage = 0
        val res = ocrPipeline.recognizeDocument(
            pdfFile = doc.file,
            onProgress = { cur, tot ->
                progressPage = cur
                totalPages = tot
            },
            password = password,
            script = selectedScript,
        )
        ocrResult = res.getOrNull()
        scanning = false
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_ocr_title),
    ) {
        OcrToolboxSheetContent(
            doc = doc,
            scanning = scanning,
            progressPage = progressPage,
            totalPages = totalPages,
            ocrResult = ocrResult,
            selectedScript = selectedScript,
            onSelectScript = { script ->
                if (script != selectedScript) {
                    selectedScript = script
                }
            },
            onRetry = { retryNonce += 1 },
            onDismiss = onDismiss,
            onEmbedSearchablePdf = onEmbedSearchablePdf,
            onExportDocx = onExportDocx,
            onExportTxt = onExportTxt,
            onNotify = onNotify,
            onEmbedSearchablePdfWithCopy = onEmbedSearchablePdfWithCopy,
            onExportDocxResult = onExportDocxResult,
            onExportTxtResult = onExportTxtResult,
            onExportDocxResultWithSaveOption = onExportDocxResultWithSaveOption,
            onExportTxtResultWithSaveOption = onExportTxtResultWithSaveOption,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            submittingAction = submittingAction,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

@Composable
internal fun OcrToolboxSheetContent(
    doc: PdfDocument,
    scanning: Boolean,
    progressPage: Int,
    totalPages: Int,
    ocrResult: OcrDocumentResult?,
    selectedScript: OcrScript = OcrScript.LATIN,
    onSelectScript: (OcrScript) -> Unit = {},
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onEmbedSearchablePdf: (OcrDocumentResult) -> Unit = {},
    onExportDocx: () -> Unit = {},
    onExportTxt: () -> Unit = {},
    onNotify: (String) -> Unit,
    onEmbedSearchablePdfWithCopy: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportDocxResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportTxtResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportDocxResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportTxtResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    submittingAction: OcrSubmitAction = OcrSubmitAction.NONE,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()

    val effectiveSubmittingAction = when {
        submittingAction != OcrSubmitAction.NONE -> submittingAction
        isSubmitting -> OcrSubmitAction.EMBED_PDF
        else -> OcrSubmitAction.NONE
    }
    val isAnySubmitting = effectiveSubmittingAction != OcrSubmitAction.NONE

    var filterQuery by rememberSaveable(doc.id) { mutableStateOf("") }
    var selectedPageTab by rememberSaveable(doc.id) { mutableIntStateOf(-1) } // -1 = All Pages
    var saveAsCopy by rememberSaveable(doc.id) { mutableStateOf(true) }

    fun submitEmbedSearchablePdf(res: OcrDocumentResult, asCopy: Boolean) {
        if (dismissOnSubmit) onDismiss()
        onEmbedSearchablePdfWithCopy?.invoke(res, asCopy) ?: onEmbedSearchablePdf(res)
    }

    val readyResult = if (!scanning) ocrResult else null

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_ocr_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isAnySubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.DocumentScanner,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = if (readyResult != null) infoMessage else null,
        errorMessage = if (readyResult != null) errorMessage else null,
        footer = if (readyResult != null) {
            {
                val hasRecognizedText = readyResult.totalWords > 0
                val statusLabel = when (effectiveSubmittingAction) {
                    OcrSubmitAction.EXPORT_TXT -> stringResource(R.string.tools_ocr_exporting_text)
                    OcrSubmitAction.EXPORT_DOCX -> stringResource(R.string.tools_ocr_exporting_word)
                    else -> stringResource(R.string.tools_ocr_making_searchable)
                }
                ToolboxSheetSubmittingFooter(
                    isSubmitting = isAnySubmitting,
                    statusLabel = statusLabel,
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                ) {
                    Text(
                        text = stringResource(R.string.tools_ocr_export_heading),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MattarSheetSecondaryButton(
                            onClick = {
                                if (dismissOnSubmit) onDismiss()
                                onExportTxtResultWithSaveOption?.invoke(readyResult, true)
                                    ?: onExportTxtResult?.invoke(readyResult)
                                    ?: onExportTxt()
                            },
                            enabled = hasRecognizedText && !isAnySubmitting,
                            fillMaxWidth = false,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.tools_ocr_export_text), fontWeight = FontWeight.SemiBold)
                        }
                        MattarSheetSecondaryButton(
                            onClick = {
                                if (dismissOnSubmit) onDismiss()
                                onExportDocxResultWithSaveOption?.invoke(readyResult, true)
                                    ?: onExportDocxResult?.invoke(readyResult)
                                    ?: onExportDocx()
                            },
                            enabled = hasRecognizedText && !isAnySubmitting,
                            fillMaxWidth = false,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.tools_ocr_export_word), fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    MattarSheetPrimaryButton(
                        onClick = { submitEmbedSearchablePdf(readyResult, if (showSaveDestinationToggle) saveAsCopy else true) },
                        enabled = hasRecognizedText && !isAnySubmitting,
                    ) {
                        Icon(MaterialSymbols.DocumentScanner, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                if (showSaveDestinationToggle && !saveAsCopy) {
                                    R.string.tools_ocr_overwrite_action
                                } else {
                                    R.string.tools_ocr_make_searchable
                                },
                            ),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        } else {
            null
        },
    ) {
        Text(
            text = stringResource(R.string.ocr_script_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ocr_script_chips_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                items = OcrScript.entries,
                key = { it.name },
            ) { script ->
                MattarFilterChip(
                    selected = selectedScript == script,
                    onClick = { onSelectScript(script) },
                    enabled = !isAnySubmitting,
                    label = stringResource(script.labelRes),
                    modifier = Modifier.testTag("ocr_script_chip_${script.name.lowercase()}"),
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        if (scanning) {
            com.mattar.app.designsystem.components.DelayedIndicator {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.tools_ocr_recognizing_progress, progressPage, totalPages),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Spacer(Modifier.height(14.dp))
                    MattarProgressBar(
                        progress = (progressPage.toFloat() / totalPages.coerceAtLeast(1)).coerceIn(0f, 1f),
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .testTag("toolbox_sheet_progress_bar"),
                    )
                    Spacer(Modifier.height(16.dp))
                    MattarSheetSecondaryButton(
                        onClick = onCancel ?: onDismiss,
                        modifier = Modifier
                            .fillMaxWidth(0.6f)
                            .testTag("toolbox_sheet_cancel_button"),
                    ) {
                        Text(stringResource(R.string.common_cancel), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            val res = ocrResult
            if (res == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f))
                        .padding(16.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(R.string.tools_ocr_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MattarSheetSecondaryButton(
                        onClick = onRetry,
                    ) {
                        Icon(MaterialSymbols.Refresh, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.common_retry), fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                val hasRecognizedText = res.totalWords > 0
                if (!hasRecognizedText) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string.tools_ocr_zero_text_script_hint,
                                stringResource(selectedScript.labelRes),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("ocr_zero_text_script_hint"),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }

                MattarOutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    enabled = !isAnySubmitting,
                    placeholder = { Text(stringResource(R.string.tools_ocr_filter_placeholder)) },
                    leadingIcon = { Icon(MaterialSymbols.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = toolboxFieldColors,
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                // Page filter chips (lazy so large multi-page documents only compose visible chips)
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ocr_page_chips_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = -1) {
                        MattarFilterChip(
                            selected = selectedPageTab == -1,
                            onClick = { selectedPageTab = -1 },
                            enabled = !isAnySubmitting,
                            label = stringResource(R.string.tools_pages_all),
                        )
                    }
                    items(
                        items = res.pages,
                        key = { pg -> pg.pageIndex },
                    ) { pg ->
                        MattarFilterChip(
                            selected = selectedPageTab == pg.pageIndex,
                            onClick = { selectedPageTab = pg.pageIndex },
                            enabled = !isAnySubmitting,
                            label = "${pg.pageIndex + 1}",
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                var previewLines by remember(res) { mutableStateOf<List<OcrPreviewLineItem>>(emptyList()) }
                var previewComputedKey by remember(res) { mutableStateOf<Pair<Int, String>?>(null) }
                var lastScheduledQuery by remember(res) { mutableStateOf(filterQuery) }
                val previewListState = rememberLazyListState()

                LaunchedEffect(res, selectedPageTab, filterQuery) {
                    val queryChanged = filterQuery != lastScheduledQuery
                    lastScheduledQuery = filterQuery
                    if (queryChanged && filterQuery.isNotBlank()) {
                        delay(OCR_FILTER_DEBOUNCE_MS)
                    }
                    val computed = withContext(Dispatchers.Default) {
                        buildFilteredOcrLines(
                            result = res,
                            selectedPageTab = selectedPageTab,
                            filterQuery = filterQuery,
                        )
                    }
                    previewLines = computed
                    previewComputedKey = selectedPageTab to filterQuery
                    previewListState.scrollToItem(0)
                }

                val isEmptyPreview = previewLines.isEmpty() || previewLines.all { it.text.isBlank() }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(14.dp),
                ) {
                    LazyColumn(
                        state = previewListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("ocr_preview_lines_list"),
                    ) {
                        if (isEmptyPreview) {
                            item(key = "empty_state") {
                                Text(
                                    text = stringResource(
                                        if (selectedPageTab == -1) {
                                            R.string.tools_ocr_no_matching_text_all_pages
                                        } else {
                                            R.string.tools_ocr_no_matching_text_page
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            items(
                                items = previewLines,
                                key = { line -> line.id },
                            ) { line ->
                                Text(
                                    text = line.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            val activeTab = selectedPageTab
                            val activeQuery = filterQuery
                            val cachedLines = if (previewComputedKey == (activeTab to activeQuery)) {
                                previewLines
                            } else {
                                null
                            }
                            clipboardScope.launch {
                                val textToCopy = withContext(Dispatchers.Default) {
                                    val lines = cachedLines ?: buildFilteredOcrLines(
                                        result = res,
                                        selectedPageTab = activeTab,
                                        filterQuery = activeQuery,
                                    )
                                    joinOcrPreviewLines(lines)
                                }
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(resources.getString(R.string.tools_ocr_clipboard_label), textToCopy)))
                                onNotify(
                                    resources.getQuantityString(
                                        R.plurals.tools_ocr_copied_characters,
                                        textToCopy.length,
                                        textToCopy.length,
                                    ),
                                )
                            }
                        },
                        enabled = hasRecognizedText && !isAnySubmitting,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Icon(MaterialSymbols.ContentCopy, contentDescription = stringResource(R.string.tools_ocr_copy_text_cd), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }

                if (showSaveDestinationToggle) {
                    Spacer(Modifier.height(12.dp))
                    SaveDestinationSection(
                        saveAsCopy = saveAsCopy,
                        onSaveAsCopyChange = { saveAsCopy = it },
                        enabled = !isAnySubmitting,
                    )
                }
            }
        }
    }
}

// =================================================================================================
// 6. ConvertToolboxSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConvertToolboxSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    showFlattenCopyToggle: Boolean = true,
    onConvert: (formatKey: String, dpi: Float, saveAsCopy: Boolean) -> Unit = { _, _, _ -> },
    onConvertWithSaveOption: ((formatKey: String, dpi: Float, saveAsCopy: Boolean, saveToDevice: Boolean) -> Unit)? = null,
    onConvertPages: ((formatKey: String, dpi: Float, saveAsCopy: Boolean, saveToDevice: Boolean, pageIndices: List<Int>?) -> Unit)? = null,
    currentPageIndex: Int? = null,
    password: String? = null,
    previewPdfFile: java.io.File? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_convert_title),
    ) {
        ConvertToolboxSheetContent(
            doc = doc,
            onDismiss = onDismiss,
            showFlattenCopyToggle = showFlattenCopyToggle,
            onConvert = onConvert,
            onConvertWithSaveOption = onConvertWithSaveOption,
            onConvertPages = onConvertPages,
            currentPageIndex = currentPageIndex,
            password = password,
            previewPdfFile = previewPdfFile,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

@Composable
internal fun ConvertToolboxSheetContent(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    showFlattenCopyToggle: Boolean = true,
    onConvert: (formatKey: String, dpi: Float, saveAsCopy: Boolean) -> Unit = { _, _, _ -> },
    onConvertWithSaveOption: ((formatKey: String, dpi: Float, saveAsCopy: Boolean, saveToDevice: Boolean) -> Unit)? = null,
    onConvertPages: ((formatKey: String, dpi: Float, saveAsCopy: Boolean, saveToDevice: Boolean, pageIndices: List<Int>?) -> Unit)? = null,
    currentPageIndex: Int? = null,
    password: String? = null,
    previewPdfFile: java.io.File? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val totalPages = doc.pageCount.coerceAtLeast(1)
    var selectedDpi by rememberSaveable(doc.id) { mutableFloatStateOf(150f) }
    var saveAsCopy by rememberSaveable(doc.id) { mutableStateOf(true) }
    // Image export page selection mode: 0 = All pages, 1 = Page range, 2 = Pick pages
    var imagePageMode by rememberSaveable(doc.id) { mutableIntStateOf(0) }
    var imageRangeText by rememberSaveable(doc.id) {
        mutableStateOf(if (totalPages > 1) "1-$totalPages" else "1")
    }
    val pickedImagePages = rememberSaveable(doc.id, saver = IntSnapshotStateListSaver) {
        mutableStateListOf<Int>()
    }
    val validCurrentPage = currentPageIndex?.takeIf { it in 0 until totalPages }

    val imageRangeValidation = remember(imageRangeText, totalPages) {
        parsePageRangesValidated(imageRangeText, totalPages)
    }
    val resolvedImagePages: List<Int>? = when (imagePageMode) {
        0 -> null
        1 -> if (imageRangeValidation.errorUiText == null) {
            imageRangeValidation.ranges.flatMap { it.toList() }.distinct().sorted()
        } else {
            emptyList()
        }
        else -> pickedImagePages.distinct().sorted()
    }

    fun triggerConvert(formatKey: String, asCopy: Boolean) {
        val pagesForExport = if (formatKey == "png" || formatKey == "jpg") resolvedImagePages else null
        if (dismissOnSubmit) onDismiss()
        when {
            onConvertPages != null -> onConvertPages(formatKey, selectedDpi, asCopy, true, pagesForExport)
            onConvertWithSaveOption != null -> onConvertWithSaveOption(formatKey, selectedDpi, asCopy, true)
            else -> onConvert(formatKey, selectedDpi, asCopy)
        }
    }

    val formatOptions = remember {
        listOf(
            "docx" to "Word document",
            "csv" to "Spreadsheet",
            "txt" to "Plain text",
            "png" to "PNG images",
            "jpg" to "JPG images",
            "flatten" to "Permanent PDF",
        )
    }
    var selectedFormat by rememberSaveable(doc.id) { mutableStateOf("docx") }
    val isImageFormat = selectedFormat == "png" || selectedFormat == "jpg"
    val isFlatten = selectedFormat == "flatten"

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_convert_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.SwapHoriz,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            val needsPageSelection = isImageFormat && imagePageMode == 2 && resolvedImagePages.isNullOrEmpty()
            ToolboxSheetSubmittingFooter(
                isSubmitting = isSubmitting,
                statusLabel = stringResource(R.string.tools_convert_submitting),
                progress = progress,
                isCancelling = isCancelling,
                onCancel = onCancel,
            ) {
                MattarSheetPrimaryButton(
                    onClick = { triggerConvert(selectedFormat, saveAsCopy) },
                    enabled = !isSubmitting && (!isImageFormat || imagePageMode == 0 || !resolvedImagePages.isNullOrEmpty()),
                ) {
                    Icon(MaterialSymbols.SwapHoriz, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            when {
                                needsPageSelection -> R.string.tools_convert_select_pages
                                isFlatten && showFlattenCopyToggle && !saveAsCopy -> R.string.tools_convert_overwrite_action
                                else -> R.string.tools_convert_action
                            },
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        Spacer(Modifier.height(6.dp))

        Text(
            text = stringResource(R.string.tools_convert_output_format),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            formatOptions.chunked(2).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowOptions.forEach { (formatKey, label) ->
                        val isSelected = selectedFormat == formatKey
                        val scheme = MaterialTheme.colorScheme
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(MaterialTheme.shapes.large)
                                .selectable(
                                    selected = isSelected,
                                    enabled = !isSubmitting,
                                    role = Role.RadioButton,
                                    onClick = { selectedFormat = formatKey },
                                ),
                            shape = MaterialTheme.shapes.large,
                            color = if (isSelected) {
                                scheme.secondaryContainer
                            } else {
                                scheme.surfaceContainerLow
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    scheme.primary
                                } else {
                                    scheme.outlineVariant.copy(alpha = 0.45f)
                                },
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = label,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        scheme.onSecondaryContainer
                                    } else {
                                        scheme.onSurface
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = MaterialSymbols.Check,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (rowOptions.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (isImageFormat) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.tools_image_quality),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            val dpiOptions = listOf(150f, 300f)
            ConnectedButtonGroup(
                options = listOf(
                    stringResource(R.string.settings_scan_quality_standard),
                    stringResource(R.string.settings_scan_quality_high),
                ),
                selectedIndex = dpiOptions.indexOf(selectedDpi).coerceAtLeast(0),
                onSelect = { idx -> selectedDpi = dpiOptions[idx] },
                enabled = !isSubmitting,
            )

            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.tools_convert_pages_to_export),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MattarFilterChip(
                    selected = imagePageMode == 0,
                    onClick = { imagePageMode = 0 },
                    label = stringResource(R.string.tools_pages_all),
                    enabled = !isSubmitting,
                )
                MattarFilterChip(
                    selected = imagePageMode == 1,
                    onClick = { imagePageMode = 1 },
                    label = stringResource(R.string.tools_pages_range),
                    enabled = !isSubmitting,
                )
                MattarFilterChip(
                    selected = imagePageMode == 2,
                    onClick = { imagePageMode = 2 },
                    label = stringResource(R.string.tools_pages_pick),
                    enabled = !isSubmitting,
                )
                if (validCurrentPage != null) {
                    val isCurrentOnly = imagePageMode == 2 &&
                        pickedImagePages.size == 1 &&
                        pickedImagePages.first() == validCurrentPage
                    MattarFilterChip(
                        selected = isCurrentOnly,
                        onClick = {
                            imagePageMode = 2
                            pickedImagePages.clear()
                            pickedImagePages.add(validCurrentPage)
                        },
                        label = stringResource(R.string.tools_pages_current_page, validCurrentPage + 1),
                        enabled = !isSubmitting,
                    )
                }
            }

            if (imagePageMode == 1) {
                Spacer(Modifier.height(10.dp))
                MattarOutlinedTextField(
                    value = imageRangeText,
                    onValueChange = { imageRangeText = it },
                    label = { Text(stringResource(R.string.tools_convert_pages_label)) },
                    singleLine = true,
                    enabled = !isSubmitting,
                    errorText = imageRangeValidation.errorUiText?.asString(LocalContext.current),
                    supportingText = if (imageRangeValidation.errorUiText == null) {
                        {
                            val count = resolvedImagePages?.size ?: 0
                            Text(
                                pluralStringResource(
                                    R.plurals.tools_convert_pages_selected,
                                    count,
                                    count,
                                    totalPages,
                                ),
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("convert_image_page_range_input"),
                )
            } else if (imagePageMode == 2) {
                Spacer(Modifier.height(10.dp))
                ToolboxPagePickerSection(
                    pdfFile = previewPdfFile ?: doc.file,
                    pageCount = totalPages,
                    selectedPages = pickedImagePages,
                    password = if (previewPdfFile != null) null else password,
                    enabled = !isSubmitting,
                    maxGridHeight = 240.dp,
                )
            }
        }

        if (isFlatten && showFlattenCopyToggle) {
            Spacer(Modifier.height(8.dp))
            SaveDestinationSection(
                saveAsCopy = saveAsCopy,
                onSaveAsCopyChange = { saveAsCopy = it },
                enabled = !isSubmitting,
            )
        }
    }
}

// =================================================================================================
// 7. ImagePdfToolboxSheet
// =================================================================================================

private data class ImageQueueEntry(
    val uid: Long,
    val uri: Uri,
    val rotationDegrees: Int = 0,
)

private val IntQueueSaver: Saver<SnapshotStateList<Int>, ArrayList<Int>> = Saver(
    save = { list -> ArrayList(list) },
    restore = { saved -> mutableStateListOf<Int>().apply { addAll(saved) } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePdfToolboxSheet(
    initialUris: List<Uri> = emptyList(),
    onDismiss: () -> Unit,
    onCreatePdfFromImages: (uris: List<Uri>, title: String, preset: PageSizePreset, marginPt: Float) -> Unit = { _, _, _, _ -> },
    onCreatePdfFromImagesConfigured: (
        (
            uris: List<Uri>,
            title: String,
            preset: PageSizePreset,
            marginPt: Float,
            rotationsByIndex: List<Int>,
            orientation: ImagePdfOrientation,
            quality: ImagePdfQuality,
        ) -> Unit
    )? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_images_title),
    ) {
        ImagePdfToolboxSheetContent(
            initialUris = initialUris,
            onDismiss = onDismiss,
            onCreatePdfFromImages = onCreatePdfFromImages,
            onCreatePdfFromImagesConfigured = onCreatePdfFromImagesConfigured,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

@Composable
internal fun ImagePdfToolboxSheetContent(
    initialUris: List<Uri> = emptyList(),
    onDismiss: () -> Unit,
    onCreatePdfFromImages: (uris: List<Uri>, title: String, preset: PageSizePreset, marginPt: Float) -> Unit = { _, _, _, _ -> },
    onCreatePdfFromImagesConfigured: (
        (
            uris: List<Uri>,
            title: String,
            preset: PageSizePreset,
            marginPt: Float,
            rotationsByIndex: List<Int>,
            orientation: ImagePdfOrientation,
            quality: ImagePdfQuality,
        ) -> Unit
    )? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val context = LocalContext.current

    // Images -> PDF
    val savedUris = rememberSaveable(saver = UriQueueSaver) {
        mutableStateListOf<Uri>().apply { addAll(initialUris) }
    }
    val savedRotations = rememberSaveable(saver = IntQueueSaver) {
        mutableStateListOf<Int>().apply { repeat(initialUris.size) { add(0) } }
    }
    var nextUid by remember(initialUris) { mutableLongStateOf(savedUris.size.toLong()) }
    val pickedEntries = remember(initialUris) {
        mutableStateListOf<ImageQueueEntry>().apply {
            savedUris.forEachIndexed { idx, uri ->
                val rotation = savedRotations.getOrElse(idx) { 0 }
                add(ImageQueueEntry(idx.toLong(), uri, rotation))
            }
        }
    }
    var outputTitle by rememberSaveable { mutableStateOf("Image Gallery") }
    var selectedPreset by rememberSaveable(
        stateSaver = enumNameSaver(PageSizePreset.entries, PageSizePreset.A4),
    ) { mutableStateOf(PageSizePreset.A4) }
    var selectedOrientation by rememberSaveable(
        stateSaver = enumNameSaver(ImagePdfOrientation.entries, ImagePdfOrientation.AUTO),
    ) { mutableStateOf(ImagePdfOrientation.AUTO) }
    var selectedQuality by rememberSaveable(
        stateSaver = enumNameSaver(ImagePdfQuality.entries, ImagePdfQuality.STANDARD),
    ) { mutableStateOf(ImagePdfQuality.STANDARD) }
    var marginPt by rememberSaveable { mutableFloatStateOf(24f) }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        uris.forEach { uri ->
            pickedEntries.add(ImageQueueEntry(nextUid++, uri, rotationDegrees = 0))
            savedUris.add(uri)
            savedRotations.add(0)
        }
    }

    fun movePickedImage(from: Int, to: Int) {
        if (from !in pickedEntries.indices || to !in pickedEntries.indices || from == to) return
        val moved = pickedEntries.removeAt(from)
        pickedEntries.add(to, moved)
        if (from in savedUris.indices && to in 0..savedUris.size) {
            val movedUri = savedUris.removeAt(from)
            savedUris.add(to.coerceAtMost(savedUris.size), movedUri)
        }
        if (from in savedRotations.indices && to in 0..savedRotations.size) {
            val movedRot = savedRotations.removeAt(from)
            savedRotations.add(to.coerceAtMost(savedRotations.size), movedRot)
        }
    }

    val stripState = rememberLazyListState()
    val stripDragState = rememberLazyListDragReorderState(
        listState = stripState,
        itemKeys = { pickedEntries.map { it.uid } },
        onMove = ::movePickedImage,
        isVertical = false,
        enabled = !isSubmitting,
    )
    val moveEarlierLabel = stringResource(R.string.editor_move_earlier)
    val moveLaterLabel = stringResource(R.string.editor_move_later)

    MattarActionSheetContent(
        title = stringResource(R.string.tools_images_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            ToolboxSheetSubmittingFooter(
                isSubmitting = isSubmitting,
                statusLabel = stringResource(R.string.vm_busy_creating_pdf),
                progress = progress,
                isCancelling = isCancelling,
                onCancel = onCancel,
            ) {
                MattarSheetPrimaryButton(
                    onClick = {
                        val list = pickedEntries.map { it.uri }
                        val rotations = pickedEntries.map { it.rotationDegrees }
                        if (dismissOnSubmit) onDismiss()
                        if (onCreatePdfFromImagesConfigured != null) {
                            onCreatePdfFromImagesConfigured(
                                list,
                                outputTitle,
                                selectedPreset,
                                marginPt,
                                rotations,
                                selectedOrientation,
                                selectedQuality,
                            )
                        } else {
                            onCreatePdfFromImages(list, outputTitle, selectedPreset, marginPt)
                        }
                    },
                    enabled = pickedEntries.isNotEmpty() && !isSubmitting,
                ) {
                    Icon(MaterialSymbols.Image, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        pluralStringResource(R.plurals.tools_image_pdf_create_action, pickedEntries.size, pickedEntries.size),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        MattarOutlinedTextField(
            value = outputTitle,
            onValueChange = { outputTitle = it },
            label = { Text(stringResource(R.string.tools_image_pdf_output_name)) },
            enabled = !isSubmitting,
            modifier = Modifier.fillMaxWidth(),
            colors = toolboxFieldColors,
            singleLine = true,
        )
        Spacer(Modifier.height(10.dp))

        MattarSheetSecondaryButton(
            onClick = {
                multiPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            enabled = !isSubmitting,
        ) {
            Icon(MaterialSymbols.AddPhotoAlternate, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (pickedEntries.isEmpty()) {
                    stringResource(R.string.tools_image_pdf_select_gallery)
                } else {
                    pluralStringResource(
                        R.plurals.tools_image_pdf_selected_add_more,
                        pickedEntries.size,
                        pickedEntries.size,
                    )
                },
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (pickedEntries.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            LazyRow(
                state = stripState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("image_pdf_thumbnail_strip")
                    .dragReorderContainer(stripDragState),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(pickedEntries, key = { _, entry -> entry.uid }) { index, entry ->
                    val isDragging = stripDragState.isDragging(entry.uid)
                    val thumbRequest = remember(entry.uri) {
                        ImageRequest.Builder(context)
                            .data(entry.uri)
                            .size(240, 240)
                            .crossfade(false)
                            .build()
                    }
                    val reorderActions = remember(index, pickedEntries.lastIndex, isSubmitting, moveEarlierLabel, moveLaterLabel) {
                        buildList {
                            if (!isSubmitting && index > 0) {
                                add(
                                    CustomAccessibilityAction(label = moveEarlierLabel) {
                                        movePickedImage(index, index - 1)
                                        true
                                    },
                                )
                            }
                            if (!isSubmitting && index < pickedEntries.lastIndex) {
                                add(
                                    CustomAccessibilityAction(label = moveLaterLabel) {
                                        movePickedImage(index, index + 1)
                                        true
                                    },
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(104.dp)
                            .height(124.dp)
                            .dragReorderItem(
                                lazyItemScope = this,
                                state = stripDragState,
                                key = entry.uid,
                                dragScale = 1.04f,
                                shadowElevation = 10f,
                            )
                            .clip(RectangleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .then(
                                if (isDragging) {
                                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RectangleShape)
                                } else {
                                    Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RectangleShape)
                                },
                            )
                            .semantics {
                                if (reorderActions.isNotEmpty()) {
                                    customActions = reorderActions
                                }
                            },
                    ) {
                        AsyncImage(
                            model = thumbRequest,
                            contentDescription = stringResource(R.string.tools_images_selected_cd, index + 1),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { rotationZ = entry.rotationDegrees.toFloat() },
                            contentScale = ContentScale.Fit,
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .clip(RectangleShape)
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(48.dp)
                                .clickable(
                                    enabled = !isSubmitting,
                                    role = Role.Button,
                                ) {
                                    val idx = pickedEntries.indexOfFirst { it.uid == entry.uid }
                                    if (idx >= 0) {
                                        pickedEntries.removeAt(idx)
                                        if (idx in savedUris.indices) savedUris.removeAt(idx)
                                        if (idx in savedRotations.indices) savedRotations.removeAt(idx)
                                    }
                                },
                            contentAlignment = Alignment.TopEnd,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (!isSubmitting) {
                                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.94f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    MaterialSymbols.Close,
                                    contentDescription = stringResource(R.string.tools_images_remove_cd, index + 1),
                                    tint = if (!isSubmitting) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    },
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(48.dp)
                                .clickable(
                                    enabled = !isSubmitting,
                                    role = Role.Button,
                                ) {
                                    val idx = pickedEntries.indexOfFirst { it.uid == entry.uid }
                                    if (idx >= 0) {
                                        val nextRotation = (pickedEntries[idx].rotationDegrees + 90) % 360
                                        pickedEntries[idx] = pickedEntries[idx].copy(rotationDegrees = nextRotation)
                                        while (savedRotations.size <= idx) {
                                            savedRotations.add(0)
                                        }
                                        savedRotations[idx] = nextRotation
                                    }
                                },
                            contentAlignment = Alignment.BottomEnd,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (!isSubmitting) {
                                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    MaterialSymbols.RotateRight,
                                    contentDescription = stringResource(R.string.tools_images_rotate_cd, index + 1),
                                    tint = if (!isSubmitting) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    },
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.tools_image_pdf_page_size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        val presets = PageSizePreset.entries
        ConnectedButtonGroup(
            options = presets.map { preset ->
                when (preset) {
                    PageSizePreset.A4 -> stringResource(R.string.settings_page_size_a4)
                    PageSizePreset.LETTER -> stringResource(R.string.settings_page_size_us_letter)
                    PageSizePreset.FIT_IMAGE -> stringResource(R.string.tools_image_pdf_fit_image)
                }
            },
            selectedIndex = presets.indexOf(selectedPreset).coerceAtLeast(0),
            onSelect = { idx -> selectedPreset = presets[idx] },
            enabled = !isSubmitting,
        )

        if (selectedPreset != PageSizePreset.FIT_IMAGE) {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.tools_image_pdf_orientation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            val orientations = ImagePdfOrientation.entries
            ConnectedButtonGroup(
                options = orientations.map { orient ->
                    when (orient) {
                        ImagePdfOrientation.AUTO -> stringResource(R.string.tools_image_pdf_orientation_auto)
                        ImagePdfOrientation.PORTRAIT -> stringResource(R.string.create_orientation_portrait)
                        ImagePdfOrientation.LANDSCAPE -> stringResource(R.string.create_orientation_landscape)
                    }
                },
                selectedIndex = orientations.indexOf(selectedOrientation).coerceAtLeast(0),
                onSelect = { idx -> selectedOrientation = orientations[idx] },
                enabled = !isSubmitting,
            )
        }

        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.tools_image_pdf_quality),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        val qualities = ImagePdfQuality.entries
        ConnectedButtonGroup(
            options = qualities.map { quality ->
                when (quality) {
                    ImagePdfQuality.COMPACT -> stringResource(R.string.tools_image_pdf_quality_compact)
                    ImagePdfQuality.STANDARD -> stringResource(R.string.tools_image_pdf_quality_standard)
                    ImagePdfQuality.ORIGINAL -> stringResource(R.string.scanner_original)
                }
            },
            selectedIndex = qualities.indexOf(selectedQuality).coerceAtLeast(0),
            onSelect = { idx -> selectedQuality = qualities[idx] },
            enabled = !isSubmitting,
        )

        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.tools_image_pdf_page_margin, marginPt.roundToInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = marginPt,
            onValueChange = { marginPt = it },
            enabled = !isSubmitting,
            valueRange = 0f..54f,
            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}

// =================================================================================================
// 8. RedactToolboxSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RedactToolboxSheet(
    doc: PdfDocument,
    pdfOps: PdfDocumentOperations,
    onDismiss: () -> Unit,
    onOpenInteractiveRedact: () -> Unit,
    onScrubPatternsWithPrecomputed: (
        regexes: List<Regex>,
        customQuery: String,
        saveAsCopy: Boolean,
        precomputedMatches: PrecomputedRedactionMatches?,
    ) -> Unit,
    extractBlocks: (suspend () -> List<PdfTextBlock>)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var redactEmails by rememberSaveable(doc.id) { mutableStateOf(true) }
    var redactPhones by rememberSaveable(doc.id) { mutableStateOf(true) }
    var redactSsn by rememberSaveable(doc.id) { mutableStateOf(true) }
    var redactCards by rememberSaveable(doc.id) { mutableStateOf(false) }
    var customKeyword by rememberSaveable(doc.id) { mutableStateOf("") }

    val activeRegexes = remember(redactEmails, redactPhones, redactSsn, redactCards) {
        buildList {
            if (redactEmails) add(Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""))
            if (redactPhones) add(Regex("""(\+\d{1,3}[\s-]?)?\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}"""))
            if (redactSsn) add(Regex("""\b\d{3}-\d{2}-\d{4}\b"""))
            if (redactCards) add(Regex("""\b(?:\d[ -]*?){13,16}\b"""))
        }
    }

    val docFingerprint = remember(doc.id, doc.modifiedAt, doc.sizeBytes) {
        Triple(doc.id, doc.modifiedAt, doc.sizeBytes)
    }
    var extractedFileFingerprint by remember(docFingerprint) { mutableStateOf<Pair<Long, Long>?>(null) }

    val extractedBlocks by produceState<List<PdfTextBlock>?>(null, docFingerprint, extractBlocks) {
        value = null
        extractedFileFingerprint = null
        val (diskLastModified, diskLength, blocks) = withContext(Dispatchers.IO) {
            val modified = doc.file.lastModified()
            val length = doc.file.length()
            val extracted = extractBlocks?.invoke() ?: pdfOps.extractRedactionTextBlocks(doc.file)
            Triple(modified, length, extracted)
        }
        value = blocks
        extractedFileFingerprint = diskLastModified to diskLength
    }

    var debouncedKeyword by remember(docFingerprint) { mutableStateOf("") }
    LaunchedEffect(customKeyword) {
        if (customKeyword == debouncedKeyword) return@LaunchedEffect
        delay(150L)
        debouncedKeyword = customKeyword
    }

    val matchDetails by produceState<List<PatternMatchDetail>?>(
        null,
        docFingerprint,
        extractedBlocks,
        activeRegexes,
        debouncedKeyword,
    ) {
        val blocks = extractedBlocks
        if (blocks == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            pdfOps.findPatternMatchDetails(blocks, activeRegexes, debouncedKeyword)
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_redact_title),
    ) {
        RedactToolboxSheetContent(
            docName = doc.name,
            docId = doc.id,
            matchCount = matchDetails?.size,
            matchDetails = matchDetails.orEmpty(),
            redactEmails = redactEmails,
            onRedactEmailsChange = { redactEmails = it },
            redactPhones = redactPhones,
            onRedactPhonesChange = { redactPhones = it },
            redactSsn = redactSsn,
            onRedactSsnChange = { redactSsn = it },
            redactCards = redactCards,
            onRedactCardsChange = { redactCards = it },
            customKeyword = customKeyword,
            onCustomKeywordChange = { customKeyword = it },
            onDismiss = onDismiss,
            onConfirmScrub = {},
            onConfirmScrubWithCopy = { saveAsCopy ->
                if (dismissOnSubmit) onDismiss()
                val fp = extractedFileFingerprint
                val blocks = extractedBlocks
                val resolvedMatches = when {
                    fp == null -> null
                    customKeyword == debouncedKeyword && matchDetails != null -> matchDetails
                    blocks != null -> pdfOps.findPatternMatchDetails(
                        blocks = blocks,
                        regexes = activeRegexes,
                        customQuery = customKeyword,
                    )
                    else -> null
                }
                val precomputed = if (fp != null && resolvedMatches != null) {
                    PrecomputedRedactionMatches(
                        matches = resolvedMatches,
                        fileLastModified = fp.first,
                        fileLength = fp.second,
                    )
                } else {
                    null
                }
                onScrubPatternsWithPrecomputed(activeRegexes, customKeyword, saveAsCopy, precomputed)
            },
            onOpenInteractiveRedact = onOpenInteractiveRedact,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
        )
    }
}

@Composable
internal fun RedactToolboxSheetContent(
    docName: String,
    matchCount: Int?,
    redactEmails: Boolean,
    onRedactEmailsChange: (Boolean) -> Unit,
    redactPhones: Boolean,
    onRedactPhonesChange: (Boolean) -> Unit,
    redactSsn: Boolean,
    onRedactSsnChange: (Boolean) -> Unit,
    redactCards: Boolean,
    onRedactCardsChange: (Boolean) -> Unit,
    customKeyword: String,
    onCustomKeywordChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirmScrub: () -> Unit,
    onOpenInteractiveRedact: () -> Unit,
    matchDetails: List<PatternMatchDetail> = emptyList(),
    onConfirmScrubWithCopy: ((saveAsCopy: Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    docId: String = docName,
) {
    var showRedactConfirm by remember { mutableStateOf(false) }
    var saveAsCopy by rememberSaveable(docId) { mutableStateOf(true) }

    val reducedMotion = LocalReducedMotion.current
    val hasMatches = (matchCount ?: 0) > 0
    val bannerContainer by animateColorAsState(
        targetValue = if (hasMatches) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "redactBannerContainer",
    )
    val bannerContent by animateColorAsState(
        targetValue = if (hasMatches) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "redactBannerContent",
    )

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_redact_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.InkEraser,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_redact_submitting),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = {
                        if (showSaveDestinationToggle && saveAsCopy) {
                            onConfirmScrubWithCopy?.invoke(true) ?: onConfirmScrub()
                        } else {
                            showRedactConfirm = true
                        }
                    },
                    enabled = hasMatches,
                    isDestructive = true,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.InkEraser,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    val count = matchCount ?: 0
                    Text(
                        text = pluralStringResource(R.plurals.tools_redact_permanently_action, count, count),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        MattarSheetSecondaryButton(
            onClick = {
                onDismiss()
                onOpenInteractiveRedact()
            },
            enabled = !isSubmitting,
        ) {
            Text(
                text = stringResource(R.string.tools_redact_select_on_page),
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.tools_redact_auto_find_heading),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            )
        }

        Spacer(Modifier.height(14.dp))

        // Animated live match status banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(bannerContainer)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (matchCount == null) {
                com.mattar.app.designsystem.components.MiniLoader(size = 20.dp)
            } else {
                Icon(
                    imageVector = if (hasMatches) MaterialSymbols.Security else MaterialSymbols.CheckCircle,
                    contentDescription = null,
                    tint = if (hasMatches) bannerContent else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = when {
                        matchCount == null -> stringResource(R.string.tools_redact_scanning)
                        matchCount == 0 -> stringResource(R.string.tools_redact_no_matches)
                        else -> pluralStringResource(R.plurals.tools_redact_matches_found, matchCount, matchCount)
                    },
                    fontWeight = FontWeight.Bold,
                    color = bannerContent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        if (matchDetails.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 160.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("redact_match_preview_list"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                matchDetails.forEachIndexed { idx, detail ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "${detail.pageIndex + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        Text(
                            text = detail.matchedText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (idx < matchDetails.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        MattarOutlinedTextField(
            value = customKeyword,
            onValueChange = onCustomKeywordChange,
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.tools_redact_custom_keyword_label)) },
            placeholder = { Text(stringResource(R.string.tools_redact_custom_keyword_placeholder)) },
            trailingIcon = if (customKeyword.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { onCustomKeywordChange("") },
                        enabled = !isSubmitting,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Close,
                            contentDescription = stringResource(R.string.tools_redact_clear_keyword_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
            colors = toolboxFieldColors,
            singleLine = true,
        )

        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.tools_redact_detectors_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            RedactPatternRow(
                title = stringResource(R.string.tools_redact_email_addresses_title),
                checked = redactEmails,
                onCheckedChange = onRedactEmailsChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = stringResource(R.string.tools_redact_phone_numbers_title),
                checked = redactPhones,
                onCheckedChange = onRedactPhonesChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = stringResource(R.string.tools_redact_tax_ids_title),
                checked = redactSsn,
                onCheckedChange = onRedactSsnChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = stringResource(R.string.tools_redact_cards_title),
                checked = redactCards,
                onCheckedChange = onRedactCardsChange,
                enabled = !isSubmitting,
            )
        }

        if (showSaveDestinationToggle) {
            Spacer(Modifier.height(12.dp))
            SaveDestinationSection(
                saveAsCopy = saveAsCopy,
                onSaveAsCopyChange = { saveAsCopy = it },
                enabled = !isSubmitting,
            )
        }
    }

    if (showRedactConfirm) {
        MattarAlertDialog(
            onDismissRequest = { showRedactConfirm = false },
            paneTitle = stringResource(R.string.tools_redact_confirm_pane_title),
            scrollable = true,
            title = { Text(stringResource(R.string.tools_redact_confirm_title)) },
            text = {
                val count = matchCount ?: 0
                val action = pluralStringResource(R.plurals.tools_redact_confirm_in_place, count, count, docName)
                Text("$action\n\n" + stringResource(R.string.redaction_document_warning))
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = stringResource(R.string.tools_redact_permanently),
                    onClick = {
                        showRedactConfirm = false
                        onConfirmScrubWithCopy?.invoke(saveAsCopy) ?: onConfirmScrub()
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showRedactConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun RedactPatternRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    MattarCheckboxRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        titleFontWeight = FontWeight.Medium,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    )
}

// =================================================================================================
// 9. WatermarkBatesToolboxSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatermarkBatesToolboxSheet(
    doc: PdfDocument,
    pdfOps: PdfDocumentOperations,
    onDismiss: () -> Unit,
    onApplyWatermark: (WatermarkConfig) -> Unit = {},
    onApplyBates: (BatesNumberingConfig) -> Unit = {},
    onApplyWatermarkWithCopy: ((WatermarkConfig, Boolean) -> Unit)? = null,
    onApplyBatesWithCopy: ((BatesNumberingConfig, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    password: String? = null,
) {
    val preview by produceState<PagePreviewResult?>(null, doc.id, password) {
        value = withContext(Dispatchers.IO) {
            runCatching { pdfOps.renderPagePreview(doc.file, 0, 0.55f, password = password) }.getOrNull()
        }
    }
    DisposableEffect(preview) {
        val current = preview
        onDispose {
            if (current != null && !current.bitmap.isRecycled) {
                current.bitmap.recycle()
            }
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_watermark_title),
    ) {
        WatermarkBatesToolboxSheetContent(
            docName = doc.name,
            docId = doc.id,
            pageCount = doc.pageCount.coerceAtLeast(1),
            preview = preview,
            onDismiss = onDismiss,
            onApplyWatermark = onApplyWatermark,
            onApplyBates = onApplyBates,
            onApplyWatermarkWithCopy = onApplyWatermarkWithCopy,
            onApplyBatesWithCopy = onApplyBatesWithCopy,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

private enum class ToolboxPageRangeMode {
    ALL,
    ODD,
    EVEN,
    CUSTOM,
}

private data class ResolvedPageSelection(
    val pageIndices: Set<Int>?,
    val targetCount: Int,
    val isSubset: Boolean,
    val errorUiText: UiText? = null,
)

private fun resolvePageRangeSelection(
    mode: ToolboxPageRangeMode,
    customInput: String,
    pageCount: Int,
    skipCoverPage: Boolean = false,
): ResolvedPageSelection {
    val safeTotal = pageCount.coerceAtLeast(1)
    val baseIndices: Set<Int>? = when (mode) {
        ToolboxPageRangeMode.ALL -> null
        ToolboxPageRangeMode.ODD -> (0 until safeTotal).filter { it % 2 == 0 }.toSet()
        ToolboxPageRangeMode.EVEN -> (0 until safeTotal).filter { it % 2 == 1 }.toSet()
        ToolboxPageRangeMode.CUSTOM -> {
            val validation = parsePageRangesValidated(customInput, safeTotal)
            if (validation.errorUiText != null) {
                return ResolvedPageSelection(
                    pageIndices = emptySet(),
                    targetCount = 0,
                    isSubset = true,
                    errorUiText = validation.errorUiText,
                )
            }
            validation.ranges.flatMap { range -> range.map { it - 1 } }.filter { it in 0 until safeTotal }.toSet()
        }
    }
    val effectiveIndices = if (baseIndices == null) {
        if (skipCoverPage) (1 until safeTotal).toSet() else (0 until safeTotal).toSet()
    } else {
        if (skipCoverPage) baseIndices - 0 else baseIndices
    }
    if (effectiveIndices.isEmpty()) {
        return ResolvedPageSelection(
            pageIndices = emptySet(),
            targetCount = 0,
            isSubset = true,
            errorUiText = UiText.res(R.string.tools_page_range_no_matching_pages),
        )
    }
    val isSubset = effectiveIndices.size < safeTotal
    return ResolvedPageSelection(
        pageIndices = if (mode == ToolboxPageRangeMode.ALL) null else baseIndices,
        targetCount = effectiveIndices.size,
        isSubset = isSubset,
        errorUiText = null,
    )
}

@Composable
private fun ToolboxPageRangeSelector(
    mode: ToolboxPageRangeMode,
    onModeChange: (ToolboxPageRangeMode) -> Unit,
    customInput: String,
    onCustomInputChange: (String) -> Unit,
    errorUiText: UiText?,
    enabled: Boolean,
    testTagPrefix: String,
) {
    Text(
        text = stringResource(R.string.tools_page_range_label),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(6.dp))
    val modes = ToolboxPageRangeMode.entries
    ConnectedButtonGroup(
        options = listOf(
            stringResource(R.string.tools_page_range_all),
            stringResource(R.string.tools_pages_odd),
            stringResource(R.string.tools_pages_even),
            stringResource(R.string.tools_page_range_custom),
        ),
        selectedIndex = modes.indexOf(mode).coerceAtLeast(0),
        onSelect = { idx -> onModeChange(modes[idx]) },
        enabled = enabled,
        itemTestTag = { idx, _ -> "${testTagPrefix}_range_${modes[idx].name.lowercase(Locale.ROOT)}" },
    )
    if (mode == ToolboxPageRangeMode.CUSTOM) {
        Spacer(Modifier.height(8.dp))
        MattarOutlinedTextField(
            value = customInput,
            onValueChange = onCustomInputChange,
            enabled = enabled,
            label = { Text(stringResource(R.string.tools_page_range_custom_label)) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_custom_range_input"),
            colors = toolboxFieldColors,
            singleLine = true,
        )
    }
    if (errorUiText != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = errorUiText.asString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("${testTagPrefix}_range_error"),
        )
    }
}

@Composable
internal fun WatermarkBatesToolboxSheetContent(
    docName: String,
    preview: PagePreviewResult?,
    onDismiss: () -> Unit,
    onApplyWatermark: (WatermarkConfig) -> Unit = {},
    onApplyBates: (BatesNumberingConfig) -> Unit = {},
    onApplyWatermarkWithCopy: ((WatermarkConfig, Boolean) -> Unit)? = null,
    onApplyBatesWithCopy: ((BatesNumberingConfig, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    docId: String = docName,
    pageCount: Int = 1,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safePageCount = pageCount.coerceAtLeast(1)

    var selectedTab by rememberSaveable(docId) { mutableIntStateOf(0) }
    var saveAsCopy by rememberSaveable(docId) { mutableStateOf(true) }

    // Tab 0: Watermark (Text or Image)
    var wmIsImage by rememberSaveable(docId) { mutableStateOf(false) }
    var wmText by rememberSaveable(docId) { mutableStateOf("CONFIDENTIAL") }
    var wmDiagonal by rememberSaveable(docId) { mutableStateOf(true) }
    var wmFontSize by rememberSaveable(docId) { mutableFloatStateOf(44f) }
    var wmColor by rememberSaveable(docId) { mutableIntStateOf(0xFF9E9E9E.toInt()) }
    var wmOpacity by rememberSaveable(docId) { mutableFloatStateOf(0.25f) }
    var wmImageScale by rememberSaveable(docId) { mutableFloatStateOf(0.4f) }
    var wmImageBytes by remember(docId) { mutableStateOf<ByteArray?>(null) }
    var wmImageLoadError by remember(docId) { mutableStateOf<String?>(null) }
    var wmRangeMode by rememberSaveable(
        docId,
        stateSaver = enumNameSaver(ToolboxPageRangeMode.entries, ToolboxPageRangeMode.ALL),
    ) { mutableStateOf(ToolboxPageRangeMode.ALL) }
    var wmCustomRange by rememberSaveable(docId) { mutableStateOf("1") }

    val wmImagePreviewBitmap = remember(wmImageBytes) {
        val bytes = wmImageBytes ?: return@remember null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }.getOrNull()
    }
    DisposableEffect(wmImagePreviewBitmap) {
        val current = wmImagePreviewBitmap
        onDispose {
            if (current != null && !current.isRecycled) {
                current.recycle()
            }
        }
    }

    val imageLoadErrorMsg = stringResource(R.string.tools_watermark_image_load_error)
    val wmImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        wmImageLoadError = null
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes()
                    }
                }.getOrNull()
            }
            if (bytes != null && bytes.isNotEmpty()) {
                wmImageBytes = bytes
            } else {
                wmImageLoadError = imageLoadErrorMsg
            }
        }
    }

    // Tab 1: Page Numbering (Standard or Bates)
    var numberingMode by rememberSaveable(
        docId,
        stateSaver = enumNameSaver(PageNumberingMode.entries, PageNumberingMode.BATES),
    ) { mutableStateOf(PageNumberingMode.BATES) }
    var standardFormat by rememberSaveable(
        docId,
        stateSaver = enumNameSaver(StandardPageNumberFormat.entries, StandardPageNumberFormat.PLAIN),
    ) { mutableStateOf(StandardPageNumberFormat.PLAIN) }
    var batesPrefix by rememberSaveable(docId) { mutableStateOf("DOC-") }
    var batesSuffix by rememberSaveable(docId) { mutableStateOf("") }
    var batesStart by rememberSaveable(docId) { mutableStateOf("1") }
    var batesDigits by rememberSaveable(docId) { mutableIntStateOf(6) }
    var batesFontSize by rememberSaveable(docId) { mutableFloatStateOf(10f) }
    var batesColor by rememberSaveable(docId) { mutableIntStateOf(0xFF333333.toInt()) }
    var skipCoverPage by rememberSaveable(docId) { mutableStateOf(false) }
    var batesPos by rememberSaveable(
        docId,
        stateSaver = enumNameSaver(BatesPosition.entries, BatesPosition.BottomRight),
    ) { mutableStateOf(BatesPosition.BottomRight) }
    var batesRangeMode by rememberSaveable(
        docId,
        stateSaver = enumNameSaver(ToolboxPageRangeMode.entries, ToolboxPageRangeMode.ALL),
    ) { mutableStateOf(ToolboxPageRangeMode.ALL) }
    var batesCustomRange by rememberSaveable(docId) { mutableStateOf("1") }

    val wmSelection = remember(wmRangeMode, wmCustomRange, safePageCount) {
        resolvePageRangeSelection(wmRangeMode, wmCustomRange, safePageCount)
    }
    val batesSelection = remember(batesRangeMode, batesCustomRange, safePageCount, skipCoverPage) {
        resolvePageRangeSelection(batesRangeMode, batesCustomRange, safePageCount, skipCoverPage = skipCoverPage)
    }

    val currentBatesConfig = BatesNumberingConfig(
        prefix = batesPrefix,
        suffix = batesSuffix,
        startNumber = batesStart.toIntOrNull() ?: 1,
        numberOfDigits = batesDigits,
        fontSize = batesFontSize.coerceIn(8f, 24f),
        position = batesPos,
        mode = numberingMode,
        standardFormat = standardFormat,
        colorArgb = batesColor,
        skipCoverPage = skipCoverPage,
        pageIndices = batesSelection.pageIndices,
    )
    val previewPageIndex = if (skipCoverPage && safePageCount > 1) 1 else 0
    val previewBates = formatPageNumberText(previewPageIndex, safePageCount, currentBatesConfig)

    val watermarkSwatches = remember {
        buildList {
            add(MattarColorSwatch(0xFF9E9E9E.toInt(), "Gray"))
            addAll(MattarEditorSwatches.penPalette)
        }
    }
    val numberingSwatches = remember {
        buildList {
            add(MattarColorSwatch(0xFF333333.toInt(), "Charcoal"))
            addAll(MattarEditorSwatches.penPalette)
        }
    }
    val batesDigitOptions = remember { listOf(4, 5, 6, 8) }

    val canSubmitWatermark = wmSelection.errorUiText == null &&
        if (wmIsImage) wmImageBytes?.isNotEmpty() == true else wmText.isNotBlank()
    val canSubmitBates = batesSelection.errorUiText == null

    fun submitWatermark(asCopy: Boolean) {
        if (!canSubmitWatermark) return
        if (dismissOnSubmit) onDismiss()
        val cfg = WatermarkConfig(
            text = if (wmIsImage) "" else wmText,
            fontSize = wmFontSize,
            colorArgb = wmColor,
            diagonal = wmDiagonal,
            opacity = wmOpacity.coerceIn(0.05f, 1.0f),
            pageIndices = wmSelection.pageIndices,
            imageBytes = if (wmIsImage) wmImageBytes else null,
            imageScale = wmImageScale.coerceIn(0.15f, 0.85f),
        )
        onApplyWatermarkWithCopy?.invoke(cfg, asCopy) ?: onApplyWatermark(cfg)
    }

    fun submitBates(asCopy: Boolean) {
        if (!canSubmitBates) return
        if (dismissOnSubmit) onDismiss()
        onApplyBatesWithCopy?.invoke(currentBatesConfig, asCopy) ?: onApplyBates(currentBatesConfig)
    }

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_watermark_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.BrandingWatermark,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage ?: wmImageLoadError,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(
                        if (selectedTab == 0) R.string.vm_busy_applying_watermark else R.string.tools_bates_submitting,
                    ),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else if (selectedTab == 0) {
                MattarSheetPrimaryButton(
                    onClick = {
                        if (canSubmitWatermark) {
                            submitWatermark(if (showSaveDestinationToggle) saveAsCopy else true)
                        }
                    },
                    enabled = canSubmitWatermark,
                    modifier = Modifier.testTag("watermark_apply_button"),
                ) {
                    Icon(MaterialSymbols.BrandingWatermark, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    val overwrite = showSaveDestinationToggle && !saveAsCopy
                    val label = when {
                        wmSelection.isSubset && overwrite ->
                            pluralStringResource(R.plurals.tools_watermark_overwrite_subset_action, wmSelection.targetCount, wmSelection.targetCount)
                        wmSelection.isSubset ->
                            pluralStringResource(R.plurals.tools_watermark_apply_subset_action, wmSelection.targetCount, wmSelection.targetCount)
                        overwrite ->
                            stringResource(R.string.tools_watermark_overwrite_action)
                        else ->
                            stringResource(R.string.tools_watermark_apply_action)
                    }
                    Text(label, fontWeight = FontWeight.Bold)
                }
            } else {
                MattarSheetPrimaryButton(
                    onClick = {
                        if (canSubmitBates) {
                            submitBates(if (showSaveDestinationToggle) saveAsCopy else true)
                        }
                    },
                    enabled = canSubmitBates,
                    modifier = Modifier.testTag("bates_apply_button"),
                ) {
                    Icon(MaterialSymbols.BrandingWatermark, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    val overwrite = showSaveDestinationToggle && !saveAsCopy
                    val label = when {
                        batesSelection.isSubset && overwrite ->
                            pluralStringResource(R.plurals.tools_numbering_overwrite_subset_action, batesSelection.targetCount, batesSelection.targetCount, previewBates)
                        batesSelection.isSubset ->
                            pluralStringResource(R.plurals.tools_numbering_add_subset_action, batesSelection.targetCount, batesSelection.targetCount, previewBates)
                        overwrite ->
                            stringResource(R.string.tools_bates_overwrite_action, previewBates)
                        else ->
                            stringResource(R.string.tools_bates_add_action, previewBates)
                    }
                    Text(label, fontWeight = FontWeight.Bold)
                }
            }
        },
    ) {
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.tools_watermark_tab_text),
                stringResource(R.string.tools_watermark_tab_page_numbering),
            ),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            enabled = !isSubmitting,
        )

        Spacer(Modifier.height(12.dp))

        // Live First-Page Preview with Watermark / Page Numbering Overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = preview?.bitmap?.takeUnless { it.isRecycled }
            val pageW = when {
                preview != null && preview.widthPt.isFinite() && preview.widthPt > 1f -> preview.widthPt
                bmp != null && bmp.width > 0 -> bmp.width.toFloat()
                else -> 595f
            }
            val pageH = when {
                preview != null && preview.heightPt.isFinite() && preview.heightPt > 1f -> preview.heightPt
                bmp != null && bmp.height > 0 -> bmp.height.toFloat()
                else -> 842f
            }
            val density = LocalDensity.current

            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                val pageAspect = (pageW / pageH).coerceIn(0.25f, 4f)
                val boxAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1f
                val fittedWidth = if (boxAspect > pageAspect) maxHeight * pageAspect else maxWidth
                val fittedHeight = if (boxAspect > pageAspect) maxHeight else maxWidth / pageAspect
                val scalePtToPx = with(density) { fittedWidth.toPx() } / pageW

                Box(
                    modifier = Modifier
                        .size(fittedWidth, fittedHeight)
                        .clip(RectangleShape)
                        .background(LocalMattarExtendedColors.current.documentPaper)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RectangleShape)
                        .testTag("watermark_bates_preview_page"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.tools_watermark_first_page_preview_cd),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.FillBounds,
                        )
                    }

                    if (selectedTab == 0) {
                        val effectiveAlpha = wmOpacity.coerceIn(0.05f, 1.0f)
                        if (wmIsImage) {
                            val imgBmp = wmImagePreviewBitmap?.takeUnless { it.isRecycled }
                            if (imgBmp != null) {
                                Image(
                                    bitmap = imgBmp.asImageBitmap(),
                                    contentDescription = stringResource(R.string.tools_watermark_image_selected_cd),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .width(fittedWidth * wmImageScale.coerceIn(0.15f, 0.85f))
                                        .graphicsLayer {
                                            alpha = effectiveAlpha
                                            rotationZ = if (wmDiagonal) -45f else 0f
                                        }
                                        .testTag("watermark_image_preview_overlay"),
                                )
                            }
                        } else {
                            val scaledFontSp = with(density) { (wmFontSize * scalePtToPx).coerceIn(8f, 34f).toSp() }
                            Text(
                                text = wmText.ifBlank { stringResource(R.string.tools_watermark_preview_fallback) },
                                color = Color(wmColor).copy(
                                    alpha = if (wmText.isBlank()) 0.14f else effectiveAlpha,
                                ),
                                fontWeight = FontWeight.Bold,
                                fontSize = scaledFontSp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .graphicsLayer {
                                        rotationZ = if (wmDiagonal) -45f else 0f
                                    }
                                    .padding(horizontal = 4.dp)
                                    .testTag("watermark_preview_overlay"),
                            )
                        }
                    } else {
                        val batesAlignment = when (batesPos) {
                            BatesPosition.TopLeft -> Alignment.TopStart
                            BatesPosition.TopCenter -> Alignment.TopCenter
                            BatesPosition.TopRight -> Alignment.TopEnd
                            BatesPosition.BottomLeft -> Alignment.BottomStart
                            BatesPosition.BottomCenter -> Alignment.BottomCenter
                            BatesPosition.BottomRight -> Alignment.BottomEnd
                        }
                        val marginDp = with(density) { (24f * scalePtToPx).coerceIn(4f, 16f).toDp() }
                        val batesFontSp = with(density) {
                            (batesFontSize.coerceIn(8f, 24f) * scalePtToPx).coerceIn(7f, 18f).toSp()
                        }
                        Text(
                            text = previewBates,
                            color = Color(batesColor),
                            fontWeight = if (numberingMode == PageNumberingMode.STANDARD) FontWeight.Normal else FontWeight.Bold,
                            fontSize = batesFontSp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .align(batesAlignment)
                                .padding(marginDp)
                                .testTag("bates_preview_overlay"),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        when (selectedTab) {
            0 -> {
                ConnectedButtonGroup(
                    options = listOf(
                        stringResource(R.string.tools_watermark_mode_text),
                        stringResource(R.string.tools_watermark_mode_image),
                    ),
                    selectedIndex = if (wmIsImage) 1 else 0,
                    onSelect = { idx -> wmIsImage = idx == 1 },
                    enabled = !isSubmitting,
                    itemTestTag = { idx, _ -> if (idx == 1) "watermark_mode_image" else "watermark_mode_text" },
                )
                Spacer(Modifier.height(10.dp))

                if (!wmIsImage) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("CONFIDENTIAL", "DRAFT", "DO NOT COPY", "SAMPLE", "APPROVED").forEach { preset ->
                            MattarFilterChip(
                                selected = wmText == preset,
                                onClick = { wmText = preset },
                                label = preset,
                                enabled = !isSubmitting,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    MattarOutlinedTextField(
                        value = wmText,
                        onValueChange = { wmText = it.take(40) },
                        enabled = !isSubmitting,
                        label = { Text(stringResource(R.string.tools_watermark_text_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = toolboxFieldColors,
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.tools_watermark_color_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        watermarkSwatches.forEach { swatch ->
                            val isSelected = wmColor == swatch.argb
                            AccessibleColorSwatch(
                                color = Color(swatch.argb),
                                selected = isSelected,
                                contentDescription = swatch.label,
                                onClick = { wmColor = swatch.argb },
                                enabled = !isSubmitting,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.tools_watermark_font_size, wmFontSize.roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = wmFontSize,
                        onValueChange = { wmFontSize = it },
                        enabled = !isSubmitting,
                        valueRange = 20f..72f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val thumb = wmImagePreviewBitmap?.takeUnless { it.isRecycled }
                        if (thumb != null) {
                            Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = stringResource(R.string.tools_watermark_image_selected_cd),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
                            )
                        }
                        MattarSheetSecondaryButton(
                            onClick = {
                                wmImagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            enabled = !isSubmitting,
                            fillMaxWidth = thumb == null,
                            modifier = Modifier
                                .then(if (thumb != null) Modifier.weight(1f) else Modifier)
                                .testTag("watermark_pick_image_button"),
                        ) {
                            Text(
                                stringResource(
                                    if (thumb != null) R.string.tools_watermark_change_image else R.string.tools_watermark_pick_image,
                                ),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.tools_watermark_image_scale_label, (wmImageScale * 100f).roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = wmImageScale,
                        onValueChange = { wmImageScale = it },
                        enabled = !isSubmitting,
                        valueRange = 0.15f..0.85f,
                        modifier = Modifier.testTag("watermark_image_scale_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                Text(
                    stringResource(R.string.tools_watermark_opacity_label, (wmOpacity * 100f).roundToInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = wmOpacity,
                    onValueChange = { wmOpacity = it },
                    enabled = !isSubmitting,
                    valueRange = 0.05f..1.0f,
                    modifier = Modifier.testTag("watermark_opacity_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                MattarSwitchRow(
                    title = stringResource(R.string.tools_watermark_diagonal_stamp_title),
                    checked = wmDiagonal,
                    onCheckedChange = { wmDiagonal = it },
                    enabled = !isSubmitting,
                    titleStyle = MaterialTheme.typography.bodyLarge,
                    titleFontWeight = FontWeight.Normal,
                    contentPadding = PaddingValues(vertical = 4.dp),
                )

                Spacer(Modifier.height(8.dp))
                ToolboxPageRangeSelector(
                    mode = wmRangeMode,
                    onModeChange = { wmRangeMode = it },
                    customInput = wmCustomRange,
                    onCustomInputChange = { wmCustomRange = it },
                    errorUiText = wmSelection.errorUiText,
                    enabled = !isSubmitting,
                    testTagPrefix = "watermark",
                )

                if (showSaveDestinationToggle) {
                    Spacer(Modifier.height(8.dp))
                    SaveDestinationSection(
                        saveAsCopy = saveAsCopy,
                        onSaveAsCopyChange = { saveAsCopy = it },
                        enabled = !isSubmitting,
                    )
                }
            }
            1 -> {
                ConnectedButtonGroup(
                    options = listOf(
                        stringResource(R.string.tools_numbering_mode_standard),
                        stringResource(R.string.tools_numbering_mode_bates),
                    ),
                    selectedIndex = if (numberingMode == PageNumberingMode.STANDARD) 0 else 1,
                    onSelect = { idx ->
                        numberingMode = if (idx == 0) PageNumberingMode.STANDARD else PageNumberingMode.BATES
                    },
                    enabled = !isSubmitting,
                    itemTestTag = { idx, _ -> if (idx == 0) "numbering_mode_standard" else "numbering_mode_bates" },
                )
                Spacer(Modifier.height(10.dp))

                if (numberingMode == PageNumberingMode.STANDARD) {
                    Text(
                        text = stringResource(R.string.tools_numbering_format_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    val standardFormatOptions = listOf(
                        StandardPageNumberFormat.PLAIN to stringResource(R.string.tools_numbering_format_plain),
                        StandardPageNumberFormat.PAGE_OF_TOTAL to stringResource(R.string.tools_numbering_format_page_of_total),
                        StandardPageNumberFormat.SLASH_TOTAL to stringResource(R.string.tools_numbering_format_slash_total),
                        StandardPageNumberFormat.ROMAN_LOWER to stringResource(R.string.tools_numbering_format_roman_lower),
                        StandardPageNumberFormat.ROMAN_UPPER to stringResource(R.string.tools_numbering_format_roman_upper),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        standardFormatOptions.forEach { (fmt, label) ->
                            MattarFilterChip(
                                selected = standardFormat == fmt,
                                onClick = { standardFormat = fmt },
                                label = label,
                                enabled = !isSubmitting,
                                modifier = Modifier.testTag("standard_format_${fmt.name.lowercase(Locale.ROOT)}"),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    MattarOutlinedTextField(
                        value = batesStart,
                        onValueChange = { batesStart = it.filter { ch -> ch.isDigit() } },
                        enabled = !isSubmitting,
                        label = { Text(stringResource(R.string.tools_bates_starting_number_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        colors = toolboxFieldColors,
                        singleLine = true,
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MattarOutlinedTextField(
                            value = batesPrefix,
                            onValueChange = { batesPrefix = it },
                            enabled = !isSubmitting,
                            label = { Text(stringResource(R.string.tools_bates_prefix_label)) },
                            modifier = Modifier.weight(1f),
                            colors = toolboxFieldColors,
                            singleLine = true,
                        )
                        MattarOutlinedTextField(
                            value = batesSuffix,
                            onValueChange = { batesSuffix = it },
                            enabled = !isSubmitting,
                            label = { Text(stringResource(R.string.tools_bates_suffix_label)) },
                            modifier = Modifier.weight(1f),
                            colors = toolboxFieldColors,
                            singleLine = true,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    MattarOutlinedTextField(
                        value = batesStart,
                        onValueChange = { batesStart = it.filter { ch -> ch.isDigit() } },
                        enabled = !isSubmitting,
                        label = { Text(stringResource(R.string.tools_bates_starting_number_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        colors = toolboxFieldColors,
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.tools_bates_number_length_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    ConnectedButtonGroup(
                        options = batesDigitOptions.map { "$it" },
                        selectedIndex = batesDigitOptions.indexOf(batesDigits).coerceAtLeast(0),
                        onSelect = { idx -> batesDigits = batesDigitOptions[idx] },
                        enabled = !isSubmitting,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.tools_bates_position_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .testTag("bates_position_picker"),
                ) {
                    BatesPosition.entries.chunked(3).forEach { rowPositions ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            rowPositions.forEach { pos ->
                                val selected = batesPos == pos
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(
                                            if (selected) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerLow
                                            },
                                        )
                                        .selectable(
                                            selected = selected,
                                            enabled = !isSubmitting,
                                            role = Role.RadioButton,
                                            onClick = { batesPos = pos },
                                        )
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = pos.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = when {
                                            isSubmitting -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            selected -> MaterialTheme.colorScheme.onSecondaryContainer
                                            else -> MaterialTheme.colorScheme.onSurface
                                        },
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.tools_watermark_font_size, batesFontSize.roundToInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = batesFontSize,
                    onValueChange = { batesFontSize = it },
                    enabled = !isSubmitting,
                    valueRange = 8f..24f,
                    modifier = Modifier.testTag("numbering_font_size_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                Text(
                    text = stringResource(R.string.tools_watermark_color_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    numberingSwatches.forEach { swatch ->
                        val isSelected = batesColor == swatch.argb
                        AccessibleColorSwatch(
                            color = Color(swatch.argb),
                            selected = isSelected,
                            contentDescription = swatch.label,
                            onClick = { batesColor = swatch.argb },
                            enabled = !isSubmitting,
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                MattarSwitchRow(
                    title = stringResource(R.string.tools_numbering_skip_cover_title),
                    subtitle = stringResource(R.string.tools_numbering_skip_cover_subtitle),
                    checked = skipCoverPage,
                    onCheckedChange = { skipCoverPage = it },
                    enabled = !isSubmitting,
                    modifier = Modifier.testTag("numbering_skip_cover_switch"),
                    titleStyle = MaterialTheme.typography.bodyLarge,
                    titleFontWeight = FontWeight.Normal,
                    contentPadding = PaddingValues(vertical = 4.dp),
                )

                Spacer(Modifier.height(8.dp))
                ToolboxPageRangeSelector(
                    mode = batesRangeMode,
                    onModeChange = { batesRangeMode = it },
                    customInput = batesCustomRange,
                    onCustomInputChange = { batesCustomRange = it },
                    errorUiText = batesSelection.errorUiText,
                    enabled = !isSubmitting,
                    testTagPrefix = "numbering",
                )
                if (showSaveDestinationToggle) {
                    Spacer(Modifier.height(10.dp))
                    SaveDestinationSection(
                        saveAsCopy = saveAsCopy,
                        onSaveAsCopyChange = { saveAsCopy = it },
                        enabled = !isSubmitting,
                    )
                }
            }
        }
    }
}

// =================================================================================================
// 10. DigitalSignToolboxSheet
// =================================================================================================

internal fun computeDefaultSignatureBounds(
    pageWidthPt: Float,
    pageHeightPt: Float,
): RectF {
    val safeW = pageWidthPt.takeIf { it.isFinite() && it > 1f } ?: 612f
    val safeH = pageHeightPt.takeIf { it.isFinite() && it > 1f } ?: 792f
    val marginX = (safeW * 0.05f).coerceIn(12f, 40f)
    val marginY = (safeH * 0.05f).coerceIn(12f, 40f)
    val maxBoxW = (safeW - marginX * 2f).coerceAtLeast(1f)
    val maxBoxH = (safeH - marginY * 2f).coerceAtLeast(1f)
    val boxW = (safeW * 0.34f).coerceIn(110f, 220f).coerceAtMost(maxBoxW)
    val boxH = (safeH * 0.08f).coerceIn(40f, 68f).coerceAtMost(maxBoxH)
    val right = safeW - marginX
    val left = (right - boxW).coerceAtLeast(marginX)
    val bottom = safeH - marginY
    val top = (bottom - boxH).coerceAtLeast(marginY)
    return RectF(left, top, right, bottom)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DigitalSignToolboxSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onCertifyDocument: (DigitalCertConfig) -> Unit = {},
    onCertifyDocumentWithCopy: ((DigitalCertConfig, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    password: String? = null,
) {
    val pageDimensions by produceState(612f to 792f, doc.id, doc.filePath, password) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                PdfBoxMemory.load(doc.file, password).use { pdf ->
                    if (pdf.numberOfPages > 0) {
                        val box = pdf.getPage(0).cropBox
                        val w = box.width.takeIf { it.isFinite() && it > 1f } ?: 612f
                        val h = box.height.takeIf { it.isFinite() && it > 1f } ?: 792f
                        w to h
                    } else {
                        612f to 792f
                    }
                }
            }.getOrDefault(612f to 792f)
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_catalog_digital_sign_title),
    ) {
        DigitalSignSheetContent(
            docName = doc.name,
            docId = doc.id,
            onDismiss = onDismiss,
            onCertifyDocument = onCertifyDocument,
            onCertifyDocumentWithCopy = onCertifyDocumentWithCopy,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
            pageWidthPt = pageDimensions.first,
            pageHeightPt = pageDimensions.second,
        )
    }
}

internal sealed class CertificateUriLoadResult {
    class Loaded(val displayName: String, val bytes: ByteArray) : CertificateUriLoadResult()

    data class Error(val message: String) : CertificateUriLoadResult()
}

internal fun loadCertificateFromUri(
    context: Context,
    uri: Uri,
    maxBytes: Int = PdfSigningSupport.MAX_PKCS12_BYTES,
): CertificateUriLoadResult {
    if (!ImportUriValidator.isAllowedExternalUri(context, uri)) {
        return CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_disallowed_uri))
    }
    val maxMb = (maxBytes / (1024 * 1024)).coerceAtLeast(1)
    var displayName: String? = null
    var reportedSize: Long? = null
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    displayName = cursor.getString(nameIdx)
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    reportedSize = cursor.getLong(sizeIdx)
                }
            }
        }
    }
    val size = reportedSize
    if (size != null && size > maxBytes.toLong()) {
        return CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_too_large, maxMb))
    }
    val resolvedName = displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')
        ?: context.getString(R.string.tools_sign_cert_selected_fallback)
    return runCatching {
        val readResult = context.contentResolver.openInputStream(uri)?.use { stream ->
            PdfSigningSupport.readPkcs12StreamBounded(stream, maxBytes = maxBytes)
        }
        when (readResult) {
            is BoundedCertificateReadResult.Success -> CertificateUriLoadResult.Loaded(resolvedName, readResult.bytes)
            BoundedCertificateReadResult.TooLarge ->
                CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_too_large, maxMb))
            BoundedCertificateReadResult.Empty ->
                CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_empty))
            null -> CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_read_failed))
        }
    }.getOrElse {
        CertificateUriLoadResult.Error(context.getString(R.string.tools_sign_cert_read_failed))
    }
}

@Composable
internal fun DigitalSignSheetContent(
    docName: String,
    onDismiss: () -> Unit,
    onCertifyDocument: (DigitalCertConfig) -> Unit = {},
    initialPkcs12Bytes: ByteArray? = null,
    initialPkcs12FileName: String? = null,
    onCertifyDocumentWithCopy: ((DigitalCertConfig, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    pageWidthPt: Float = 612f,
    pageHeightPt: Float = 792f,
    docId: String = docName,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 0 = Import .p12 certificate, 1 = Local self-signed key
    var selectedMode by rememberSaveable(docId) { mutableIntStateOf(0) }
    var saveAsCopy by rememberSaveable(docId) { mutableStateOf(true) }

    // Secret certificate material and password stay in plain remember and are cleared on dispose.
    var pkcs12Bytes by remember { mutableStateOf(initialPkcs12Bytes) }
    var pkcs12FileName by remember { mutableStateOf(initialPkcs12FileName) }
    var certPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var certInspection by remember { mutableStateOf<CertificateInspection?>(null) }
    var certError by remember { mutableStateOf<String?>(null) }

    var selfSignedSignerName by rememberSaveable(docId) { mutableStateOf("") }
    var reason by rememberSaveable(docId) { mutableStateOf("Contract approval") }
    var location by rememberSaveable(docId) { mutableStateOf("") }
    var includeVisualStamp by rememberSaveable(docId) { mutableStateOf(true) }

    // Clear sensitive certificate bytes from memory when the sheet leaves composition.
    DisposableEffect(Unit) {
        onDispose {
            pkcs12Bytes?.fill(0)
            pkcs12Bytes = null
            certPassword = ""
        }
    }

    // Re-inspect PKCS#12 in memory whenever file or password changes.
    LaunchedEffect(pkcs12Bytes, certPassword) {
        val bytes = pkcs12Bytes
        if (bytes == null) {
            certInspection = null
            certError = null
            return@LaunchedEffect
        }
        val pwChars = certPassword.toCharArray()
        val result = withContext(Dispatchers.IO) {
            try {
                PdfSigningSupport.inspectPkcs12(bytes, pwChars)
            } finally {
                pwChars.fill('\u0000')
            }
        }
        when (result) {
            is CertificateInspectionResult.Valid -> {
                certInspection = result.info
                certError = null
            }
            is CertificateInspectionResult.Invalid -> {
                certInspection = null
                certError = if (certPassword.isEmpty() && result.isPasswordError) {
                    null
                } else {
                    result.message
                }
            }
        }
    }

    val certPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadCertificateFromUri(context, uri)
            }
            when (loaded) {
                is CertificateUriLoadResult.Loaded -> {
                    pkcs12Bytes?.fill(0)
                    pkcs12FileName = loaded.displayName
                    pkcs12Bytes = loaded.bytes
                    certInspection = null
                    certError = null
                }
                is CertificateUriLoadResult.Error -> {
                    certError = loaded.message
                }
            }
        }
    }

    val canCertify = when (selectedMode) {
        0 -> pkcs12Bytes != null && certInspection != null && certError == null
        else -> selfSignedSignerName.isNotBlank()
    }

    val signFieldColors = mattarTextFieldColors()

    fun submitSignature(asCopy: Boolean) {
        val config = if (selectedMode == 0) {
            val bytes = pkcs12Bytes ?: return
            val info = certInspection ?: return
            val pwChars = certPassword.toCharArray()
            val bytesCopy = bytes.copyOf()
            DigitalCertConfig(
                signerName = info.subjectCn,
                reason = reason.trim(),
                location = location.trim(),
                pageIndex = 0,
                visualBounds = if (includeVisualStamp) computeDefaultSignatureBounds(pageWidthPt, pageHeightPt) else null,
                certificateSource = SigningCertificateSource.Pkcs12(
                    bytes = bytesCopy,
                    password = pwChars,
                ),
            )
        } else {
            val name = selfSignedSignerName.trim()
            if (name.isBlank()) return
            DigitalCertConfig(
                signerName = name,
                reason = reason.trim(),
                location = location.trim(),
                pageIndex = 0,
                visualBounds = if (includeVisualStamp) computeDefaultSignatureBounds(pageWidthPt, pageHeightPt) else null,
                certificateSource = SigningCertificateSource.LocalSelfSigned(commonName = name),
            )
        }
        if (dismissOnSubmit) onDismiss()
        onCertifyDocumentWithCopy?.invoke(config, asCopy) ?: onCertifyDocument(config)
    }

    MattarActionSheetContent(
        title = stringResource(R.string.tools_catalog_digital_sign_title),
        onDismissRequest = onDismiss,
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.VerifiedUser,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        bodyVerticalArrangement = Arrangement.spacedBy(14.dp),
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_sign_submitting),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = { submitSignature(if (showSaveDestinationToggle) saveAsCopy else true) },
                    enabled = canCertify,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.VerifiedUser,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (showSaveDestinationToggle && !saveAsCopy) {
                                R.string.tools_sign_overwrite_action
                            } else {
                                R.string.tools_sign_certify_action
                            },
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        // Two-Segment Switch
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.tools_sign_tab_import_certificate),
                stringResource(R.string.tools_sign_tab_on_device_signature),
            ),
            selectedIndex = selectedMode,
            onSelect = { selectedMode = it },
            enabled = !isSubmitting,
        )

        if (selectedMode == 0) {
            // Tonal Attachment Card for .p12 / .pfx certificate
            val certInfo = certInspection
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(
                            when {
                                certInfo?.isExpired == true -> MaterialTheme.colorScheme.errorContainer
                                certInfo != null -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.VerifiedUser,
                        contentDescription = null,
                        tint = when {
                            certInfo?.isExpired == true -> MaterialTheme.colorScheme.onErrorContainer
                            certInfo != null -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.primary
                        },
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = pkcs12FileName ?: stringResource(R.string.tools_sign_no_cert_selected),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when {
                        certInfo != null -> stringResource(
                            R.string.tools_sign_cert_issued_expires,
                            certInfo.issuerCn,
                            certInfo.formattedExpiry,
                        )
                        pkcs12Bytes != null && certError != null -> stringResource(R.string.tools_sign_cert_locked)
                        else -> null
                    }
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (certInfo?.isExpired == true) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TextButton(
                    onClick = {
                        certPickerLauncher.launch(
                            arrayOf(
                                "application/x-pkcs12",
                                "application/pkcs12",
                                "application/octet-stream",
                                "*/*",
                            ),
                        )
                    },
                    enabled = !isSubmitting,
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(
                            if (pkcs12FileName != null) R.string.tools_sign_change_cert else R.string.tools_sign_choose_cert,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Masked Certificate Password Field
            MattarOutlinedTextField(
                value = certPassword,
                onValueChange = { certPassword = it },
                enabled = !isSubmitting,
                label = { Text(stringResource(R.string.tools_sign_cert_password_label)) },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                ),
                trailingIcon = {
                    IconButton(
                        onClick = { passwordVisible = !passwordVisible },
                        enabled = !isSubmitting,
                    ) {
                        Icon(
                            imageVector = if (passwordVisible) MaterialSymbols.Visibility else MaterialSymbols.VisibilityOff,
                            contentDescription = stringResource(if (passwordVisible) R.string.common_hide_password else R.string.common_show_password),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                errorText = certError,
                supportingText = certInspection?.let { info ->
                    {
                        Text(
                            text = if (info.isExpired) {
                                stringResource(R.string.tools_sign_signer_expired, info.subjectCn)
                            } else {
                                stringResource(R.string.tools_sign_signer_valid, info.subjectCn)
                            },
                            color = if (info.isExpired) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = signFieldColors,
                singleLine = true,
            )
        } else {
            // Local self-signed trust limitation notice
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.tools_sign_device_key_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.tools_sign_device_key_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Signer name for self-signed cert
            MattarOutlinedTextField(
                value = selfSignedSignerName,
                onValueChange = { selfSignedSignerName = it },
                enabled = !isSubmitting,
                label = { Text(stringResource(R.string.tools_sign_signer_name_label)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
                colors = signFieldColors,
                singleLine = true,
            )
        }

        // Reason for signing
        MattarOutlinedTextField(
            value = reason,
            onValueChange = { reason = it },
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.tools_sign_reason_label)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
            colors = signFieldColors,
            singleLine = true,
        )

        // Location (optional)
        MattarOutlinedTextField(
            value = location,
            onValueChange = { location = it },
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.tools_sign_location_label)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
            colors = signFieldColors,
            singleLine = true,
        )

        // Visible signature stamp checkbox card
        MattarCheckboxRow(
            title = stringResource(R.string.tools_cert_embed_visible_stamp_title),
            checked = includeVisualStamp,
            onCheckedChange = { includeVisualStamp = it },
            enabled = !isSubmitting,
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        )
        if (showSaveDestinationToggle) {
            SaveDestinationSection(
                saveAsCopy = saveAsCopy,
                onSaveAsCopyChange = { saveAsCopy = it },
                enabled = !isSubmitting,
            )
        }
    }
}

internal const val OCR_FILTER_DEBOUNCE_MS = 180L

@Immutable
internal data class OcrPreviewLineItem(
    val id: String,
    val text: String,
)

internal fun buildFilteredOcrLines(
    result: OcrDocumentResult,
    selectedPageTab: Int,
    filterQuery: String,
): List<OcrPreviewLineItem> {
    val pages = if (selectedPageTab == -1) {
        result.pages
    } else {
        result.pages.filter { it.pageIndex == selectedPageTab }
    }
    if (pages.isEmpty()) return emptyList()

    val hasFilter = filterQuery.isNotBlank()
    val items = ArrayList<OcrPreviewLineItem>(pages.size * 4)
    pages.forEachIndexed { ordinal, pg ->
        if (ordinal > 0 && !hasFilter) {
            items.add(OcrPreviewLineItem(id = "sep_${pg.pageIndex}_$ordinal", text = ""))
        }
        val header = "--- Page ${pg.pageIndex + 1} (${pg.wordCount} words) ---"
        if (!hasFilter || header.contains(filterQuery, ignoreCase = true)) {
            items.add(OcrPreviewLineItem(id = "p${pg.pageIndex}_${ordinal}_h", text = header))
        }
        val bodyLines = pg.text.lines()
        for (lineIdx in bodyLines.indices) {
            val line = bodyLines[lineIdx]
            if (!hasFilter || line.contains(filterQuery, ignoreCase = true)) {
                items.add(OcrPreviewLineItem(id = "p${pg.pageIndex}_${ordinal}_l$lineIdx", text = line))
            }
        }
    }
    return items
}

internal fun joinOcrPreviewLines(lines: List<OcrPreviewLineItem>): String =
    lines.joinToString("\n") { it.text }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnlockDocumentSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onUnlock: (saveAsCopy: Boolean) -> Unit,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    var saveAsCopy by rememberSaveable(doc.id) { mutableStateOf(true) }

    fun submitUnlock(copy: Boolean) {
        if (dismissOnSubmit) onDismiss()
        onUnlock(copy)
    }

    MattarActionSheetScaffold(
        title = stringResource(R.string.tools_unlock_sheet_title),
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        closeEnabled = !isSubmitting,
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.LockOpen,
                contentDescription = null,
                tint = scheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        },
        infoMessage = infoMessage,
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.viewer_protect_unlocking),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = { submitUnlock(copy = saveAsCopy) },
                    modifier = Modifier.testTag("unlock_submit_button"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (saveAsCopy) {
                                R.string.tools_unlock_save_unlocked_copy
                            } else {
                                R.string.tools_unlock_overwrite_action
                            },
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        Text(
            text = stringResource(R.string.tools_unlock_sheet_description, doc.name),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        SaveDestinationSection(
            saveAsCopy = saveAsCopy,
            onSaveAsCopyChange = { saveAsCopy = it },
            wrappedInCard = true,
            enabled = !isSubmitting,
        )
    }
}
