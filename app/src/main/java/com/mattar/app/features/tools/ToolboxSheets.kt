package com.mattar.app.features.tools

import android.content.ClipData
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.mattar.app.R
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
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.computeEdgeAutoScrollDelta
import com.mattar.app.designsystem.components.computeViewportDragVisualOffset
import com.mattar.app.designsystem.components.findTightListSwapTarget
import com.mattar.app.designsystem.components.mattarTextFieldColors
import com.mattar.app.designsystem.components.runEdgeAutoScrollLoop
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.MattarColorSwatch
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.pdf.BatesNumberingConfig
import com.mattar.app.pdf.BatesPosition
import com.mattar.app.pdf.CertificateInspection
import com.mattar.app.pdf.CertificateInspectionResult
import com.mattar.app.pdf.DigitalCertConfig
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PatternMatchDetail
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfSigningSupport
import com.mattar.app.pdf.PrecomputedRedactionMatches
import com.mattar.app.pdf.SigningCertificateSource
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPipeline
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
            label = "All",
            enabled = enabled,
        )
        MattarFilterChip(
            selected = oddSelected,
            onClick = {
                selectedPages.clear()
                selectedPages.addAll(oddPages)
            },
            label = "Odd",
            enabled = enabled,
        )
        MattarFilterChip(
            selected = evenSelected,
            onClick = {
                selectedPages.clear()
                selectedPages.addAll(evenPages)
            },
            label = "Even",
            enabled = enabled,
        )
        MattarFilterChip(
            selected = false,
            onClick = { selectedPages.clear() },
            label = "Clear",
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
            title = "Save as new copy",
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
    onDismiss: () -> Unit,
    onConfirmMerge: (orderedDocs: List<PdfDocument>, outputTitle: String) -> Unit,
    isSubmitting: Boolean = false,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "Merge",
    ) {
        MergeOrderToolboxSheetContent(
            initialDocs = initialDocs,
            allLibraryDocs = allLibraryDocs,
            onImportExternalPdfs = onImportExternalPdfs,
            onDismiss = onDismiss,
            onConfirmMerge = onConfirmMerge,
            isSubmitting = isSubmitting,
            progress = progress,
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
    onDismiss: () -> Unit,
    onConfirmMerge: (orderedDocs: List<PdfDocument>, outputTitle: String) -> Unit,
    isSubmitting: Boolean = false,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var nextUid by remember(initialDocs) { mutableLongStateOf(initialDocs.size.toLong()) }
    val ordered = remember(initialDocs) {
        mutableStateListOf<MergeQueueEntry>().apply {
            initialDocs.forEachIndexed { i, doc -> add(MergeQueueEntry(i.toLong(), doc)) }
        }
    }
    var outputTitle by remember { mutableStateOf("Merged Document") }
    var showFilePicker by remember { mutableStateOf(false) }
    var duplicateSkippedMessage by remember { mutableStateOf<String?>(null) }
    val resources = LocalResources.current

    val totalPages = ordered.sumOf { it.doc.pageCount }

    MattarActionSheetContent(
        title = "Merge",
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
        errorMessage = errorMessage,
        footer = {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Spacer(Modifier.height(12.dp))
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_merge_submitting),
                    progress = progress,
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
        val haptic = LocalHapticFeedback.current
        val dragScope = rememberCoroutineScope()
        val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val latestSettleSpec by rememberUpdatedState(settleSpec)
        val edgeMarginPx = with(LocalDensity.current) { 36.dp.toPx() }
        val maxAutoScrollPx = with(LocalDensity.current) { 10.dp.toPx() }
        var draggedUid by remember { mutableStateOf<Long?>(null) }
        var dragVisualOriginY by remember { mutableFloatStateOf(0f) }
        var settlingUid by remember { mutableStateOf<Long?>(null) }
        val settleOffsetY = remember { Animatable(0f) }
        val latestSubmitting by rememberUpdatedState(isSubmitting)
        val latestOrdered by rememberUpdatedState(ordered)

        fun evaluateSwap(activeUid: Long) {
            val queue = latestOrdered
            val curIdx = queue.indexOfFirst { it.uid == activeUid }
            if (curIdx < 0) return
            val visible = mergeListState.layoutInfo.visibleItemsInfo
            // Wait for layout to settle on curIdx before allowing another swap
            val currentInfo = visible.firstOrNull { (it.key as? Long) == activeUid } ?: return
            if (currentInfo.index != curIdx) return
            val draggedCenterY = dragVisualOriginY + currentInfo.size / 2f
            val targetInfo = findTightListSwapTarget(
                visibleItems = visible,
                currentIndex = curIdx,
                itemCount = queue.size,
                draggedCenter = draggedCenterY,
            )
            if (targetInfo != null) {
                val anchorIdx = mergeListState.firstVisibleItemIndex
                val anchorOffset = mergeListState.firstVisibleItemScrollOffset
                val moved = queue.removeAt(curIdx)
                queue.add(targetInfo.index, moved)
                mergeListState.requestScrollToItem(anchorIdx, anchorOffset)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }

        fun settleActiveDrag() {
            val activeUid = draggedUid ?: return
            val curInfo = mergeListState.layoutInfo.visibleItemsInfo
                .firstOrNull { (it.key as? Long) == activeUid }
            val residualOffset = if (curInfo != null) {
                computeViewportDragVisualOffset(
                    currentItemOffset = curInfo.offset.toFloat(),
                    dragVisualOrigin = dragVisualOriginY,
                )
            } else {
                0f
            }
            settlingUid = activeUid
            draggedUid = null
            dragScope.launch {
                settleOffsetY.snapTo(residualOffset)
                settleOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = latestSettleSpec,
                )
                if (settlingUid == activeUid) {
                    settlingUid = null
                }
            }
        }

        LaunchedEffect(draggedUid) {
            val activeUid = draggedUid ?: return@LaunchedEffect
            runEdgeAutoScrollLoop(
                isActive = { draggedUid == activeUid && !latestSubmitting },
                computeScrollDelta = {
                    val layout = mergeListState.layoutInfo
                    val curInfo = layout.visibleItemsInfo.firstOrNull { (it.key as? Long) == activeUid }
                        ?: return@runEdgeAutoScrollLoop 0f
                    computeEdgeAutoScrollDelta(
                        draggedStart = dragVisualOriginY,
                        draggedEnd = dragVisualOriginY + curInfo.size,
                        viewportStart = layout.viewportStartOffset.toFloat(),
                        viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                        edgeMarginPx = edgeMarginPx,
                        maxAutoScrollPx = maxAutoScrollPx,
                    )
                },
                scrollBy = { delta -> mergeListState.scrollBy(delta) },
                onScrolled = { /* dragVisualOriginY stays anchored in viewport space */ },
                onEvaluateSwap = { evaluateSwap(activeUid) },
            )
        }

        LazyColumn(
            state = mergeListState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .testTag("merge_queue_list")
                .pointerInput(Unit) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { startOffset ->
                            val queue = latestOrdered
                            if (queue.size <= 1 || latestSubmitting) return@detectDragGesturesAfterLongPress
                            val padTop = mergeListState.layoutInfo.beforeContentPadding
                            val hitY = startOffset.y - padTop
                            val hit = mergeListState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                hitY >= item.offset && hitY <= item.offset + item.size
                            }
                            if (hit != null && hit.index in queue.indices) {
                                settlingUid = null
                                draggedUid = queue[hit.index].uid
                                dragVisualOriginY = hit.offset.toFloat()
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDrag = { change, dragAmount ->
                            val activeUid = draggedUid ?: return@detectDragGesturesAfterLongPress
                            if (latestSubmitting) {
                                settleActiveDrag()
                                return@detectDragGesturesAfterLongPress
                            }
                            change.consume()
                            dragVisualOriginY += dragAmount.y
                            evaluateSwap(activeUid)
                        },
                        onDragEnd = { settleActiveDrag() },
                        onDragCancel = { settleActiveDrag() },
                    )
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(ordered, key = { _, entry -> entry.uid }) { index, entry ->
                val doc = entry.doc
                val isDragging = draggedUid == entry.uid
                val isSettling = settlingUid == entry.uid
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging || isSettling) 1f else 0f)
                        .then(
                            when {
                                isDragging -> Modifier.graphicsLayer {
                                    val curOffset = mergeListState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { (it.key as? Long) == entry.uid }
                                        ?.offset
                                        ?.toFloat()
                                    translationY = if (curOffset != null) {
                                        computeViewportDragVisualOffset(curOffset, dragVisualOriginY)
                                    } else {
                                        0f
                                    }
                                    shadowElevation = 10f
                                    scaleX = 1.02f
                                    scaleY = 1.02f
                                }
                                isSettling -> Modifier.graphicsLayer {
                                    translationY = settleOffsetY.value
                                }
                                else -> Modifier.animateItem()
                            },
                        )
                        .clip(MaterialTheme.shapes.medium)
                        .background(
                            if (isDragging) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        )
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
                                duplicateSkippedMessage = null
                            },
                            enabled = !isSubmitting,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(MaterialSymbols.Delete, contentDescription = "Remove ${doc.name}", tint = if (!isSubmitting) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                        }
                    }
                }
            }
        }
    }

    if (showFilePicker) {
        DocumentPickerDialog(
            documents = allLibraryDocs,
            title = "Add files to merge",
            multiSelect = true,
            onDismiss = { showFilePicker = false },
            onConfirm = { picked ->
                val existingIds = ordered.map { it.doc.id }.toHashSet()
                var skippedCount = 0
                picked.forEach { doc ->
                    if (existingIds.add(doc.id)) {
                        ordered.add(MergeQueueEntry(nextUid++, doc))
                    } else {
                        skippedCount++
                    }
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
    val errorMessage: String? = null,
)

fun parsePageRangesValidated(input: String, maxPages: Int): PageRangeValidationResult {
    if (maxPages <= 0) {
        return PageRangeValidationResult(emptyList(), "Document has no pages.")
    }
    val trimmed = input.trim()
    if (trimmed.isEmpty()) {
        return PageRangeValidationResult(emptyList(), "Enter at least one page or range (1–$maxPages).")
    }
    val ranges = mutableListOf<IntRange>()
    val parts = trimmed.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) {
        return PageRangeValidationResult(emptyList(), "Enter at least one page or range (1–$maxPages).")
    }
    for (part in parts) {
        if (part.contains('-')) {
            val bounds = part.split('-').map { it.trim() }
            if (bounds.size != 2) {
                return PageRangeValidationResult(emptyList(), "Invalid range \"$part\". Use format like 1-3.")
            }
            val start = bounds[0].toIntOrNull()
            val end = bounds[1].toIntOrNull()
            if (start == null || end == null) {
                return PageRangeValidationResult(emptyList(), "Invalid numbers in \"$part\".")
            }
            if (start < 1 || end < 1 || start > maxPages || end > maxPages) {
                return PageRangeValidationResult(emptyList(), "Pages in \"$part\" must be between 1 and $maxPages.")
            }
            if (start > end) {
                return PageRangeValidationResult(emptyList(), "Range \"$part\" starts after it ends.")
            }
            ranges.add((start - 1)..(end - 1))
        } else {
            val single = part.toIntOrNull()
                ?: return PageRangeValidationResult(emptyList(), "Invalid page number \"$part\".")
            if (single < 1 || single > maxPages) {
                return PageRangeValidationResult(emptyList(), "Page $single is out of bounds (1–$maxPages).")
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    startWithPagePicker: Boolean = false,
    password: String? = null,
    previewPdfFile: java.io.File? = null,
) {
    val pageCount = doc.pageCount.coerceAtLeast(1)
    var selectedTab by remember { mutableIntStateOf(if (startWithPagePicker) 2 else 0) }
    val sheetTitle = if (selectedTab == 2) "Extract pages" else "Split"

    // Tab 0: Custom ranges
    var rangeText by remember(pageCount) {
        mutableStateOf(
            if (pageCount > 1) "1-${pageCount / 2}, ${pageCount / 2 + 1}-$pageCount" else "1",
        )
    }
    var combineCustomRanges by remember { mutableStateOf(false) }

    // Tab 1: Fixed interval
    var intervalPages by remember { mutableIntStateOf(1.coerceAtMost(pageCount)) }

    // Tab 2: Page selector
    val selectedPages = remember {
        mutableStateListOf<Int>().apply { if (!startWithPagePicker) add(0) }
    }
    var combineSelectedPages by remember { mutableStateOf(true) }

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
    val canSplit = activeRanges.isNotEmpty() && (selectedTab != 0 || rangeValidation.errorMessage == null) && !isSubmitting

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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_split_submitting),
                    progress = progress,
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
            options = listOf("Ranges", "Every N", "Pick pages"),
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
                    errorText = rangeValidation.errorMessage,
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
                    title = "Merge all ranges into a single extracted PDF",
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
                    title = "Combine selected pages into 1 PDF",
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
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("toolbox_sheet_progress_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val clampedProgress = progress?.coerceIn(0f, 1f)
        val percent = ((clampedProgress ?: 0f) * 100f).toInt()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = statusLabel,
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
                modifier = Modifier.testTag("toolbox_sheet_cancel_button"),
            ) {
                Text(stringResource(R.string.common_cancel), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressToolboxSheet(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onCompress: (config: CompressionConfig, saveAsCopy: Boolean) -> Unit,
    isSubmitting: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "Compress",
    ) {
        CompressToolboxSheetContent(
            doc = doc,
            onDismiss = onDismiss,
            onCompress = onCompress,
            isSubmitting = isSubmitting,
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
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var targetDpi by remember { mutableIntStateOf(CompressionConfig.DEFAULT_TARGET_DPI) }
    var level by remember { mutableStateOf(CompressionLevel.BALANCED) }
    var showAdvanced by remember { mutableStateOf(false) }
    var removeMetadata by remember { mutableStateOf(true) }
    var saveAsCopy by remember { mutableStateOf(true) }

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
        title = "Compress",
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
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = "Compressing PDF…",
                    progress = progress,
                    onCancel = onCancel,
                )
                Spacer(Modifier.height(8.dp))
            }
            MattarSheetPrimaryButton(
                onClick = { submitCompression(saveAsCopy) },
                enabled = !isSubmitting,
            ) {
                if (isSubmitting) {
                    MiniLoader(size = 18.dp, primaryColor = LocalContentColor.current, containerColor = Color.Transparent)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.tools_compress_submitting), fontWeight = FontWeight.Bold)
                } else {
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
                title = "Remove hidden document details",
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
    onEmbedSearchablePdfWithCopy: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportDocxResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportTxtResult: ((OcrDocumentResult) -> Unit)? = null,
    onExportDocxResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    onExportTxtResultWithSaveOption: ((OcrDocumentResult, Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isSubmitting: Boolean = false,
    submittingAction: OcrSubmitAction = OcrSubmitAction.NONE,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var scanning by remember { mutableStateOf(true) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var progressPage by remember { mutableIntStateOf(0) }
    var totalPages by remember { mutableIntStateOf(doc.pageCount.coerceAtLeast(1)) }
    var ocrResult by remember { mutableStateOf<OcrDocumentResult?>(null) }

    LaunchedEffect(doc.id, password, retryNonce) {
        scanning = true
        progressPage = 0
        val res = ocrPipeline.recognizeDocument(
            pdfFile = doc.file,
            onProgress = { cur, tot ->
                progressPage = cur
                totalPages = tot
            },
            password = password,
        )
        ocrResult = res.getOrNull()
        scanning = false
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "Scan text",
    ) {
        OcrToolboxSheetContent(
            doc = doc,
            scanning = scanning,
            progressPage = progressPage,
            totalPages = totalPages,
            ocrResult = ocrResult,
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
            submittingAction = submittingAction,
            progress = progress,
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
    submittingAction: OcrSubmitAction = OcrSubmitAction.NONE,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()

    val effectiveSubmittingAction = when {
        submittingAction != OcrSubmitAction.NONE -> submittingAction
        isSubmitting -> OcrSubmitAction.EMBED_PDF
        else -> OcrSubmitAction.NONE
    }
    val isAnySubmitting = effectiveSubmittingAction != OcrSubmitAction.NONE

    var filterQuery by remember { mutableStateOf("") }
    var selectedPageTab by remember { mutableIntStateOf(-1) } // -1 = All Pages
    var saveAsCopy by remember { mutableStateOf(true) }

    fun submitEmbedSearchablePdf(res: OcrDocumentResult, asCopy: Boolean) {
        if (dismissOnSubmit) onDismiss()
        onEmbedSearchablePdfWithCopy?.invoke(res, asCopy) ?: onEmbedSearchablePdf(res)
    }

    val readyResult = if (!scanning) ocrResult else null

    MattarActionSheetContent(
        title = "Scan text",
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
        errorMessage = if (readyResult != null) errorMessage else null,
        footer = if (readyResult != null) {
            {
                val hasRecognizedText = readyResult.totalWords > 0
                if (isAnySubmitting) {
                    val statusLabel = when (effectiveSubmittingAction) {
                        OcrSubmitAction.EXPORT_TXT -> "Exporting text…"
                        OcrSubmitAction.EXPORT_DOCX -> "Exporting Word…"
                        else -> "Making PDF searchable…"
                    }
                    ToolboxSheetProgressSection(
                        statusLabel = statusLabel,
                        progress = progress,
                        onCancel = onCancel,
                    )
                    Spacer(Modifier.height(10.dp))
                }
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
                        if (effectiveSubmittingAction == OcrSubmitAction.EXPORT_TXT) {
                            MiniLoader(size = 16.dp, primaryColor = LocalContentColor.current, containerColor = Color.Transparent)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.tools_ocr_exporting_text), fontWeight = FontWeight.SemiBold)
                        } else {
                            Text(stringResource(R.string.tools_ocr_export_text), fontWeight = FontWeight.SemiBold)
                        }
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
                        if (effectiveSubmittingAction == OcrSubmitAction.EXPORT_DOCX) {
                            MiniLoader(size = 16.dp, primaryColor = LocalContentColor.current, containerColor = Color.Transparent)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.tools_ocr_exporting_word), fontWeight = FontWeight.SemiBold)
                        } else {
                            Text(stringResource(R.string.tools_ocr_export_word), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                MattarSheetPrimaryButton(
                    onClick = { submitEmbedSearchablePdf(readyResult, if (showSaveDestinationToggle) saveAsCopy else true) },
                    enabled = hasRecognizedText && !isAnySubmitting,
                ) {
                    if (effectiveSubmittingAction == OcrSubmitAction.EMBED_PDF) {
                        MiniLoader(size = 18.dp, primaryColor = LocalContentColor.current, containerColor = Color.Transparent)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.tools_ocr_making_searchable), fontWeight = FontWeight.Bold)
                    } else {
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
                            text = stringResource(R.string.tools_ocr_no_text_found),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            label = "All pages",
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
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Recognized text", textToCopy)))
                                onNotify("Copied ${textToCopy.length} characters to clipboard")
                            }
                        },
                        enabled = hasRecognizedText && !isAnySubmitting,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Icon(MaterialSymbols.ContentCopy, contentDescription = "Copy text", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "Convert",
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
            progress = progress,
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val totalPages = doc.pageCount.coerceAtLeast(1)
    var selectedDpi by remember { mutableFloatStateOf(150f) }
    var saveAsCopy by remember { mutableStateOf(true) }
    // Image export page selection mode: 0 = All pages, 1 = Page range, 2 = Pick pages
    var imagePageMode by remember(doc.id) { mutableIntStateOf(0) }
    var imageRangeText by remember(doc.id) {
        mutableStateOf(if (totalPages > 1) "1-$totalPages" else "1")
    }
    val pickedImagePages = remember(doc.id) { mutableStateListOf<Int>() }
    val validCurrentPage = currentPageIndex?.takeIf { it in 0 until totalPages }

    val imageRangeValidation = remember(imageRangeText, totalPages) {
        parsePageRangesValidated(imageRangeText, totalPages)
    }
    val resolvedImagePages: List<Int>? = when (imagePageMode) {
        0 -> null
        1 -> if (imageRangeValidation.errorMessage == null) {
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
    var selectedFormat by remember { mutableStateOf("docx") }
    val isImageFormat = selectedFormat == "png" || selectedFormat == "jpg"
    val isFlatten = selectedFormat == "flatten"

    MattarActionSheetContent(
        title = "Convert",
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
        errorMessage = errorMessage,
        footer = {
            val needsPageSelection = isImageFormat && imagePageMode == 2 && resolvedImagePages.isNullOrEmpty()
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = "Converting…",
                    progress = progress,
                    onCancel = onCancel,
                )
                Spacer(Modifier.height(8.dp))
            }
            MattarSheetPrimaryButton(
                onClick = { triggerConvert(selectedFormat, saveAsCopy) },
                enabled = !isSubmitting && (!isImageFormat || imagePageMode == 0 || !resolvedImagePages.isNullOrEmpty()),
            ) {
                if (isSubmitting) {
                    MiniLoader(
                        size = 18.dp,
                        primaryColor = LocalContentColor.current,
                        containerColor = Color.Transparent,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.tools_convert_submitting), fontWeight = FontWeight.Bold)
                } else {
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
                options = listOf("Standard", "High"),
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
                    label = "All pages",
                    enabled = !isSubmitting,
                )
                MattarFilterChip(
                    selected = imagePageMode == 1,
                    onClick = { imagePageMode = 1 },
                    label = "Page range",
                    enabled = !isSubmitting,
                )
                MattarFilterChip(
                    selected = imagePageMode == 2,
                    onClick = { imagePageMode = 2 },
                    label = "Pick pages",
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
                        label = "Current page (${validCurrentPage + 1})",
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
                    errorText = imageRangeValidation.errorMessage,
                    supportingText = if (imageRangeValidation.errorMessage == null) {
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
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePdfToolboxSheet(
    initialUris: List<Uri> = emptyList(),
    onDismiss: () -> Unit,
    onCreatePdfFromImages: (uris: List<Uri>, title: String, preset: PageSizePreset, marginPt: Float) -> Unit,
    isSubmitting: Boolean = false,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "Images",
    ) {
        ImagePdfToolboxSheetContent(
            initialUris = initialUris,
            onDismiss = onDismiss,
            onCreatePdfFromImages = onCreatePdfFromImages,
            isSubmitting = isSubmitting,
            progress = progress,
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
    onCreatePdfFromImages: (uris: List<Uri>, title: String, preset: PageSizePreset, marginPt: Float) -> Unit,
    isSubmitting: Boolean = false,
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val context = LocalContext.current

    // Images -> PDF
    var nextUid by remember(initialUris) { mutableLongStateOf(initialUris.size.toLong()) }
    val pickedEntries = remember(initialUris) {
        mutableStateListOf<ImageQueueEntry>().apply {
            initialUris.forEachIndexed { idx, uri -> add(ImageQueueEntry(idx.toLong(), uri)) }
        }
    }
    var outputTitle by remember { mutableStateOf("Image Gallery") }
    var selectedPreset by remember { mutableStateOf(PageSizePreset.A4) }
    var marginPt by remember { mutableFloatStateOf(24f) }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        uris.forEach { uri ->
            pickedEntries.add(ImageQueueEntry(nextUid++, uri))
        }
    }

    val stripState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val dragScope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val latestSettleSpec by rememberUpdatedState(settleSpec)
    val edgeMarginPx = with(LocalDensity.current) { 36.dp.toPx() }
    val maxAutoScrollPx = with(LocalDensity.current) { 10.dp.toPx() }
    var draggedUid by remember { mutableStateOf<Long?>(null) }
    var dragVisualOriginX by remember { mutableFloatStateOf(0f) }
    var settlingUid by remember { mutableStateOf<Long?>(null) }
    val settleOffsetX = remember { Animatable(0f) }
    val latestSubmitting by rememberUpdatedState(isSubmitting)
    val latestEntries by rememberUpdatedState(pickedEntries)

    fun evaluateImageSwap(activeUid: Long) {
        val entries = latestEntries
        val curIdx = entries.indexOfFirst { it.uid == activeUid }
        if (curIdx < 0) return
        val visible = stripState.layoutInfo.visibleItemsInfo
        val currentInfo = visible.firstOrNull { (it.key as? Long) == activeUid } ?: return
        if (currentInfo.index != curIdx) return
        val draggedCenterX = dragVisualOriginX + currentInfo.size / 2f
        val targetInfo = findTightListSwapTarget(
            visibleItems = visible,
            currentIndex = curIdx,
            itemCount = entries.size,
            draggedCenter = draggedCenterX,
        )
        if (targetInfo != null) {
            val anchorIdx = stripState.firstVisibleItemIndex
            val anchorOffset = stripState.firstVisibleItemScrollOffset
            val moved = entries.removeAt(curIdx)
            entries.add(targetInfo.index, moved)
            stripState.requestScrollToItem(anchorIdx, anchorOffset)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun settleImageDrag() {
        val activeUid = draggedUid ?: return
        val curInfo = stripState.layoutInfo.visibleItemsInfo
            .firstOrNull { (it.key as? Long) == activeUid }
        val residual = if (curInfo != null) {
            computeViewportDragVisualOffset(
                currentItemOffset = curInfo.offset.toFloat(),
                dragVisualOrigin = dragVisualOriginX,
            )
        } else {
            0f
        }
        settlingUid = activeUid
        draggedUid = null
        dragScope.launch {
            settleOffsetX.snapTo(residual)
            settleOffsetX.animateTo(
                targetValue = 0f,
                animationSpec = latestSettleSpec,
            )
            if (settlingUid == activeUid) {
                settlingUid = null
            }
        }
    }

    LaunchedEffect(draggedUid) {
        val activeUid = draggedUid ?: return@LaunchedEffect
        runEdgeAutoScrollLoop(
            isActive = { draggedUid == activeUid && !latestSubmitting },
            computeScrollDelta = {
                val layout = stripState.layoutInfo
                val curInfo = layout.visibleItemsInfo.firstOrNull { (it.key as? Long) == activeUid }
                    ?: return@runEdgeAutoScrollLoop 0f
                computeEdgeAutoScrollDelta(
                    draggedStart = dragVisualOriginX,
                    draggedEnd = dragVisualOriginX + curInfo.size,
                    viewportStart = layout.viewportStartOffset.toFloat(),
                    viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                    edgeMarginPx = edgeMarginPx,
                    maxAutoScrollPx = maxAutoScrollPx,
                )
            },
            scrollBy = { delta -> stripState.scrollBy(delta) },
            onScrolled = { /* dragVisualOriginX stays anchored in viewport space */ },
            onEvaluateSwap = { evaluateImageSwap(activeUid) },
        )
    }

    MattarActionSheetContent(
        title = "Images",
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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_image_pdf_submitting),
                    progress = progress,
                    onCancel = onCancel,
                )
                Spacer(Modifier.height(8.dp))
            }
            MattarSheetPrimaryButton(
                onClick = {
                    val list = pickedEntries.map { it.uri }
                    if (dismissOnSubmit) onDismiss()
                    onCreatePdfFromImages(list, outputTitle, selectedPreset, marginPt)
                },
                enabled = pickedEntries.isNotEmpty() && !isSubmitting,
            ) {
                if (isSubmitting) {
                    MiniLoader(size = 18.dp, primaryColor = LocalContentColor.current, containerColor = Color.Transparent)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.tools_image_pdf_submitting), fontWeight = FontWeight.Bold)
                } else {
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
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { startOffset ->
                                val entries = latestEntries
                                if (entries.size <= 1 || latestSubmitting) return@detectDragGesturesAfterLongPress
                                val padStart = stripState.layoutInfo.beforeContentPadding
                                val hitX = startOffset.x - padStart
                                val hit = stripState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                    hitX >= item.offset && hitX <= item.offset + item.size
                                }
                                if (hit != null && hit.index in entries.indices) {
                                    settlingUid = null
                                    draggedUid = entries[hit.index].uid
                                    dragVisualOriginX = hit.offset.toFloat()
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            },
                            onDrag = { change, dragAmount ->
                                val activeUid = draggedUid ?: return@detectDragGesturesAfterLongPress
                                if (latestSubmitting) {
                                    settleImageDrag()
                                    return@detectDragGesturesAfterLongPress
                                }
                                change.consume()
                                dragVisualOriginX += dragAmount.x
                                evaluateImageSwap(activeUid)
                            },
                            onDragEnd = { settleImageDrag() },
                            onDragCancel = { settleImageDrag() },
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(pickedEntries, key = { _, entry -> entry.uid }) { index, entry ->
                    val isDragging = draggedUid == entry.uid
                    val isSettling = settlingUid == entry.uid
                    val thumbRequest = remember(entry.uri) {
                        ImageRequest.Builder(context)
                            .data(entry.uri)
                            .size(240, 240)
                            .crossfade(false)
                            .build()
                    }
                    Box(
                        modifier = Modifier
                            .width(104.dp)
                            .height(124.dp)
                            .zIndex(if (isDragging || isSettling) 1f else 0f)
                            .then(
                                when {
                                    isDragging -> Modifier.graphicsLayer {
                                        val curOffset = stripState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { (it.key as? Long) == entry.uid }
                                            ?.offset
                                            ?.toFloat()
                                        translationX = if (curOffset != null) {
                                            computeViewportDragVisualOffset(curOffset, dragVisualOriginX)
                                        } else {
                                            0f
                                        }
                                        shadowElevation = 10f
                                        scaleX = 1.04f
                                        scaleY = 1.04f
                                    }
                                    isSettling -> Modifier.graphicsLayer {
                                        translationX = settleOffsetX.value
                                    }
                                    else -> Modifier.animateItem()
                                },
                            )
                            .clip(RectangleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .then(
                                if (isDragging) {
                                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RectangleShape)
                                } else {
                                    Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RectangleShape)
                                },
                            ),
                    ) {
                        AsyncImage(
                            model = thumbRequest,
                            contentDescription = "Selected image ${index + 1}",
                            modifier = Modifier.fillMaxSize(),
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
                                    if (idx >= 0) pickedEntries.removeAt(idx)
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
                                    contentDescription = "Remove image ${index + 1}",
                                    tint = if (!isSubmitting) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    },
                                    modifier = Modifier.size(14.dp),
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
        val presets = PageSizePreset.values().toList()
        ConnectedButtonGroup(
            options = presets.map { it.label },
            selectedIndex = presets.indexOf(selectedPreset).coerceAtLeast(0),
            onSelect = { idx -> selectedPreset = presets[idx] },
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var redactEmails by remember { mutableStateOf(true) }
    var redactPhones by remember { mutableStateOf(true) }
    var redactSsn by remember { mutableStateOf(true) }
    var redactCards by remember { mutableStateOf(false) }
    var customKeyword by remember { mutableStateOf("") }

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
        paneTitle = "Redact",
    ) {
        RedactToolboxSheetContent(
            docName = doc.name,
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
            progress = progress,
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
) {
    var showRedactConfirm by remember { mutableStateOf(false) }
    var saveAsCopy by remember { mutableStateOf(true) }

    val hasMatches = (matchCount ?: 0) > 0
    val bannerContainer by animateColorAsState(
        targetValue = if (hasMatches) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "redactBannerContainer",
    )
    val bannerContent by animateColorAsState(
        targetValue = if (hasMatches) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "redactBannerContent",
    )

    MattarActionSheetContent(
        title = "Redact",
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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_redact_submitting),
                    progress = progress,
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
                            contentDescription = "Clear keyword",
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
                title = "Email addresses",
                checked = redactEmails,
                onCheckedChange = onRedactEmailsChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = "Phone numbers",
                checked = redactPhones,
                onCheckedChange = onRedactPhonesChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = "Tax IDs",
                checked = redactSsn,
                onCheckedChange = onRedactSsnChange,
                enabled = !isSubmitting,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            RedactPatternRow(
                title = "Credit card and account numbers",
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
            paneTitle = "Permanently redact matches",
            scrollable = true,
            title = { Text(stringResource(R.string.tools_redact_confirm_title)) },
            text = {
                val count = matchCount ?: 0
                val action = pluralStringResource(R.plurals.tools_redact_confirm_in_place, count, count, docName)
                Text("$action\n\n" + stringResource(R.string.redaction_document_warning))
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = "Redact permanently",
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
    progress: Float? = null,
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
        paneTitle = "Watermark",
    ) {
        WatermarkBatesToolboxSheetContent(
            docName = doc.name,
            preview = preview,
            onDismiss = onDismiss,
            onApplyWatermark = onApplyWatermark,
            onApplyBates = onApplyBates,
            onApplyWatermarkWithCopy = onApplyWatermarkWithCopy,
            onApplyBatesWithCopy = onApplyBatesWithCopy,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            progress = progress,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var saveAsCopy by remember { mutableStateOf(true) }

    // Tab 0: Watermark
    var wmText by remember { mutableStateOf("CONFIDENTIAL") }
    var wmDiagonal by remember { mutableStateOf(true) }
    var wmFontSize by remember { mutableFloatStateOf(44f) }
    var wmColor by remember { mutableIntStateOf(0xFF9E9E9E.toInt()) }

    // Tab 1: Bates Numbering
    var batesPrefix by remember { mutableStateOf("DOC-") }
    var batesSuffix by remember { mutableStateOf("") }
    var batesStart by remember { mutableStateOf("1") }
    var batesDigits by remember { mutableIntStateOf(6) }
    var batesPos by remember { mutableStateOf(BatesPosition.BottomRight) }

    val previewBates = "${batesPrefix}${String.format(Locale.ROOT, "%0${batesDigits}d", batesStart.toIntOrNull() ?: 1)}$batesSuffix"
    val watermarkSwatches = remember {
        buildList {
            add(MattarColorSwatch(0xFF9E9E9E.toInt(), "Gray"))
            addAll(MattarEditorSwatches.penPalette)
        }
    }
    val batesDigitOptions = remember { listOf(4, 5, 6, 8) }

    fun submitWatermark(asCopy: Boolean) {
        if (wmText.isBlank()) return
        if (dismissOnSubmit) onDismiss()
        val cfg = WatermarkConfig(text = wmText, fontSize = wmFontSize, colorArgb = wmColor, diagonal = wmDiagonal)
        onApplyWatermarkWithCopy?.invoke(cfg, asCopy) ?: onApplyWatermark(cfg)
    }

    fun submitBates(asCopy: Boolean) {
        if (dismissOnSubmit) onDismiss()
        val cfg = BatesNumberingConfig(
            prefix = batesPrefix,
            suffix = batesSuffix,
            startNumber = batesStart.toIntOrNull() ?: 1,
            numberOfDigits = batesDigits,
            position = batesPos,
        )
        onApplyBatesWithCopy?.invoke(cfg, asCopy) ?: onApplyBates(cfg)
    }

    MattarActionSheetContent(
        title = "Watermark",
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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(
                        if (selectedTab == 0) R.string.tools_watermark_submitting else R.string.tools_bates_submitting,
                    ),
                    progress = progress,
                    onCancel = onCancel,
                )
            } else if (selectedTab == 0) {
                MattarSheetPrimaryButton(
                    onClick = {
                        if (wmText.isNotBlank()) {
                            submitWatermark(if (showSaveDestinationToggle) saveAsCopy else true)
                        }
                    },
                    enabled = wmText.isNotBlank(),
                ) {
                    Icon(MaterialSymbols.BrandingWatermark, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (showSaveDestinationToggle && !saveAsCopy) {
                                R.string.tools_watermark_overwrite_action
                            } else {
                                R.string.tools_watermark_apply_action
                            },
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                MattarSheetPrimaryButton(
                    onClick = { submitBates(if (showSaveDestinationToggle) saveAsCopy else true) },
                    enabled = true,
                ) {
                    Icon(MaterialSymbols.BrandingWatermark, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (showSaveDestinationToggle && !saveAsCopy) {
                                R.string.tools_bates_overwrite_action
                            } else {
                                R.string.tools_bates_add_action
                            },
                            previewBates,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
    ) {
        ConnectedButtonGroup(
            options = listOf("Text watermark", "Page numbering"),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            enabled = !isSubmitting,
        )

        Spacer(Modifier.height(12.dp))

        // Live First-Page Preview with Watermark / Bates Overlay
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
                            contentDescription = "First page preview",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.FillBounds,
                        )
                    }

                    if (selectedTab == 0) {
                        val scaledFontSp = with(density) { (wmFontSize * scalePtToPx).coerceIn(8f, 34f).toSp() }
                        Text(
                            text = wmText.ifBlank { stringResource(R.string.tools_watermark_preview_fallback) },
                            color = Color(wmColor).copy(alpha = if (wmText.isBlank()) 0.14f else 0.34f),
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
                        val batesFontSp = with(density) { (10f * scalePtToPx).coerceIn(8f, 14f).toSp() }
                        Text(
                            text = previewBates,
                            color = LocalMattarExtendedColors.current.onDocumentPaper,
                            fontWeight = FontWeight.Bold,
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
                MattarSwitchRow(
                    title = "Diagonal 45° stamp",
                    checked = wmDiagonal,
                    onCheckedChange = { wmDiagonal = it },
                    enabled = !isSubmitting,
                    titleStyle = MaterialTheme.typography.bodyLarge,
                    titleFontWeight = FontWeight.Normal,
                    contentPadding = PaddingValues(vertical = 4.dp),
                )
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
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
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
    progress: Float? = null,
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
        paneTitle = "Digital certificate",
    ) {
        DigitalSignSheetContent(
            docName = doc.name,
            onDismiss = onDismiss,
            onCertifyDocument = onCertifyDocument,
            onCertifyDocumentWithCopy = onCertifyDocumentWithCopy,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isSubmitting = isSubmitting,
            progress = progress,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
            pageWidthPt = pageDimensions.first,
            pageHeightPt = pageDimensions.second,
        )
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
    pageWidthPt: Float = 612f,
    pageHeightPt: Float = 792f,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 0 = Import .p12 certificate, 1 = Local self-signed key
    var selectedMode by remember { mutableIntStateOf(0) }
    var saveAsCopy by remember { mutableStateOf(true) }

    var pkcs12Bytes by remember { mutableStateOf(initialPkcs12Bytes) }
    var pkcs12FileName by remember { mutableStateOf(initialPkcs12FileName) }
    var certPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var certInspection by remember { mutableStateOf<CertificateInspection?>(null) }
    var certError by remember { mutableStateOf<String?>(null) }

    var selfSignedSignerName by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("Contract approval") }
    var location by remember { mutableStateOf("") }
    var includeVisualStamp by remember { mutableStateOf(true) }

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
                runCatching {
                    val displayName = context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Selected certificate"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null && bytes.isNotEmpty()) displayName to bytes else null
                }.getOrNull()
            }
            if (loaded != null) {
                pkcs12Bytes?.fill(0)
                pkcs12FileName = loaded.first
                pkcs12Bytes = loaded.second
                certInspection = null
                certError = null
            } else {
                certError = "Unable to read the selected certificate file."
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
        title = "Digital certificate",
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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.tools_sign_submitting),
                    progress = progress,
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
            options = listOf("Import certificate", "On-device signature"),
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
                            contentDescription = if (passwordVisible) "Hide password" else "Show password",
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
            title = "Embed visible signature stamp on page 1",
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
    progress: Float? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    var saveAsCopy by remember(doc.id) { mutableStateOf(true) }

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
        errorMessage = errorMessage,
        footer = {
            if (isSubmitting) {
                ToolboxSheetProgressSection(
                    statusLabel = stringResource(R.string.viewer_protect_unlocking),
                    progress = progress,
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
