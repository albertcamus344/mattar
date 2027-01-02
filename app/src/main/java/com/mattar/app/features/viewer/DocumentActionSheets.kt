package com.mattar.app.features.viewer

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import androidx.core.graphics.createBitmap
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.AccessibleIconAction
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DeleteSavedSignatureDialog
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarActionSheetContent
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarCheckboxRow
import com.mattar.app.designsystem.components.MattarCheckboxSelectionRow
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarExposedDropdownMenu
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarSelectableOptionRow
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.mattarTextFieldColors
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.features.tools.SaveDestinationSection
import com.mattar.app.features.tools.ToolboxSheetProgressSection
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.StampType
import com.mattar.app.model.TextMarkupType
import com.mattar.app.model.formatFormDateMillis
import com.mattar.app.pdf.AnnotationDeleteRef
import com.mattar.app.pdf.AnnotationDeleteType
import androidx.compose.foundation.Canvas as ComposeCanvas

private val sheetTextFieldColors
    @Composable get() = mattarTextFieldColors()

// =================================================================================================
// 1. SignaturePadSheet (Draw + Type Signature/Initials)
// =================================================================================================

private enum class TypedSigStyle(val label: String, val typeface: android.graphics.Typeface, val skewX: Float) {
    Script("Script", android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.ITALIC), -0.32f),
    Classic("Serif", android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD_ITALIC), -0.14f),
    Modern("Sans", android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.ITALIC), -0.18f),
    Mono("Mono", android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD), 0f),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignaturePadSheet(
    isInitials: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Bitmap, Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val extended = com.mattar.app.designsystem.theme.LocalMattarExtendedColors.current
    var inputMode by remember { mutableIntStateOf(0) } // 0 = Draw, 1 = Type
    var strokeColor by remember { mutableStateOf(Color(MattarEditorSwatches.signaturePalette.first().argb)) }
    var strokeWidthPt by remember { mutableFloatStateOf(4.5f) }
    var typedName by remember { mutableStateOf("") }
    var typedStyle by remember { mutableStateOf(TypedSigStyle.Script) }
    var saveToLibrary by remember { mutableStateOf(true) }

    val strokes = remember { mutableStateListOf<CachedStroke>() }
    val activeStrokeBuffer = remember { IncrementalStrokeBuffer() }

    val canConfirm = if (inputMode == 0) strokes.isNotEmpty() else typedName.isNotBlank()

    val sheetTitle = stringResource(if (isInitials) R.string.viewer_create_initials_title else R.string.viewer_create_signature_title)
    MattarActionSheetScaffold(
        title = sheetTitle,
        subtitle = if (inputMode == 0) null else stringResource(R.string.viewer_create_signature_type_subtitle),
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(
            if (isInitials) {
                R.string.viewer_close_initials_creator_cd
            } else {
                R.string.viewer_close_signature_creator_cd
            },
        ),
        paneTitle = sheetTitle,
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        footer = {
            MattarSheetPrimaryButton(
                label = stringResource(
                    if (isInitials) R.string.viewer_signature_use_initials else R.string.viewer_signature_use_signature,
                ),
                onClick = {
                    val bitmap = if (inputMode == 0) {
                        if (strokes.isEmpty()) return@MattarSheetPrimaryButton
                        renderStrokesToBitmap(strokes.map { it.points }, strokeColor, strokeWidthPt)
                    } else {
                        if (typedName.isBlank()) return@MattarSheetPrimaryButton
                        renderTypedSignatureToBitmap(typedName.trim(), strokeColor, typedStyle)
                    }
                    onConfirm(bitmap, saveToLibrary)
                    onDismiss()
                },
                enabled = canConfirm,
            )
        },
    ) {
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.viewer_signature_mode_draw),
                stringResource(R.string.viewer_signature_mode_type),
            ),
            selectedIndex = inputMode,
            onSelect = { inputMode = it },
        )

        Spacer(Modifier.height(14.dp))

        if (inputMode == 0) {
            // Signature drawing canvas container
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(extended.documentPaper)
                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.medium),
            ) {
                ComposeCanvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(strokeColor, strokeWidthPt, activeStrokeBuffer) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    activeStrokeBuffer.start(offset)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    activeStrokeBuffer.append(change.position)
                                },
                                onDragEnd = {
                                    activeStrokeBuffer.finish()?.let { strokes.add(it) }
                                },
                                onDragCancel = { activeStrokeBuffer.cancel() },
                            )
                        },
                ) {
                    // Subtle signing baseline
                    val baseY = size.height * 0.76f
                    drawLine(
                        color = scheme.outlineVariant,
                        start = Offset(24.dp.toPx(), baseY),
                        end = Offset(size.width - 24.dp.toPx(), baseY),
                        strokeWidth = 1.dp.toPx(),
                    )
                    val strokeStyle = Stroke(
                        width = strokeWidthPt,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )
                    strokes.forEach { stroke ->
                        drawPath(
                            path = stroke.path,
                            color = strokeColor,
                            style = strokeStyle,
                        )
                    }
                    drawIncrementalActiveStroke(
                        buffer = activeStrokeBuffer,
                        color = strokeColor,
                        strokeWidthPx = strokeWidthPt,
                    )
                }

                if (strokes.isEmpty() && !activeStrokeBuffer.hasActiveStroke) {
                    Text(
                        stringResource(
                            if (isInitials) R.string.viewer_draw_initials_hint else R.string.viewer_sign_here_hint,
                        ),
                        color = extended.onDocumentPaperVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = {
                            if (strokes.isNotEmpty()) {
                                strokes.removeAt(strokes.lastIndex)
                            }
                        },
                        enabled = strokes.isNotEmpty(),
                    ) {
                        Icon(
                            MaterialSymbols.Undo,
                            contentDescription = stringResource(R.string.viewer_signature_undo_stroke_cd),
                            tint = if (strokes.isNotEmpty()) {
                                extended.onDocumentPaperVariant
                            } else {
                                extended.onDocumentPaperVariant.copy(alpha = 0.35f)
                            },
                        )
                    }
                    IconButton(
                        onClick = {
                            strokes.clear()
                            activeStrokeBuffer.clear()
                        },
                        enabled = strokes.isNotEmpty() || activeStrokeBuffer.hasActiveStroke,
                    ) {
                        Icon(
                            MaterialSymbols.Delete,
                            contentDescription = stringResource(R.string.common_clear),
                            tint = if (strokes.isNotEmpty() || activeStrokeBuffer.hasActiveStroke) {
                                extended.onDocumentPaperVariant
                            } else {
                                extended.onDocumentPaperVariant.copy(alpha = 0.35f)
                            },
                        )
                    }
                }
            }
        } else {
            // Typed signature creator with live rendered preview
            MattarOutlinedTextField(
                value = typedName,
                onValueChange = { typedName = it.take(if (isInitials) 6 else 36) },
                label = {
                    Text(
                        stringResource(
                            if (isInitials) R.string.viewer_your_initials_label else R.string.viewer_full_name_label,
                        ),
                    )
                },
                placeholder = {
                    Text(
                        stringResource(
                            if (isInitials) R.string.viewer_initials_placeholder else R.string.viewer_full_name_placeholder,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                colors = sheetTextFieldColors,
                singleLine = true,
            )

            Spacer(Modifier.height(10.dp))

            val previewBmp = remember(typedName, typedStyle, strokeColor) {
                if (typedName.isBlank()) {
                    null
                } else {
                    renderTypedSignatureToBitmap(typedName, strokeColor, typedStyle)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(extended.documentPaper)
                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.medium),
                contentAlignment = Alignment.Center,
            ) {
                if (previewBmp != null) {
                    Image(
                        bitmap = previewBmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.viewer_signature_typed_preview_cd),
                        modifier = Modifier.fillMaxSize().padding(10.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(stringResource(R.string.viewer_signature_preview), color = extended.onDocumentPaperVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }

            Spacer(Modifier.height(10.dp))

            val typedStyles = remember { TypedSigStyle.entries }
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                options = typedStyles.map { it.label },
                selectedIndex = typedStyles.indexOf(typedStyle).coerceAtLeast(0),
                onSelect = { idx -> typedStyle = typedStyles[idx] },
            )
        }

        Spacer(Modifier.height(14.dp))

        // Ink palette row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MattarEditorSwatches.signaturePalette.forEach { swatch ->
                val color = Color(swatch.argb)
                AccessibleColorSwatch(
                    color = color,
                    selected = strokeColor == color,
                    contentDescription = stringResource(R.string.viewer_signature_ink_color_cd, swatch.label),
                    onClick = { strokeColor = color },
                    visualSize = 28.dp,
                    unselectedVisualSize = 28.dp,
                )
            }
        }

        if (inputMode == 0) {
            Spacer(Modifier.height(10.dp))
            val widthOptions = remember { listOf(2.5f to "Thin", 4.5f to "Medium", 7f to "Thick") }
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                options = widthOptions.map { it.second },
                selectedIndex = widthOptions.indexOfFirst { it.first == strokeWidthPt }.coerceAtLeast(0),
                onSelect = { idx -> strokeWidthPt = widthOptions[idx].first },
            )
        }

        Spacer(Modifier.height(10.dp))

        MattarCheckboxRow(
            title = stringResource(if (isInitials) R.string.viewer_signature_save_initials_title else R.string.viewer_signature_save_signature_title),
            checked = saveToLibrary,
            onCheckedChange = { saveToLibrary = it },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        )
    }
}

private fun renderTypedSignatureToBitmap(
    text: String,
    color: Color,
    style: TypedSigStyle,
): Bitmap {
    val width = 640
    val height = 240
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.argb(
            255,
            (color.red * 255).toInt(),
            (color.green * 255).toInt(),
            (color.blue * 255).toInt(),
        )
        typeface = style.typeface
        textSkewX = style.skewX
        textAlign = Paint.Align.CENTER
        textSize = 110f
    }
    val measured = paint.measureText(text).coerceAtLeast(1f)
    val maxTextWidth = width * 0.86f
    if (measured > maxTextWidth) {
        paint.textSize = (paint.textSize * (maxTextWidth / measured)).coerceAtLeast(36f)
    }
    val fm = paint.fontMetrics
    val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
    canvas.drawText(text, width / 2f, baseline, paint)
    return bitmap
}

private fun renderStrokesToBitmap(
    strokes: List<List<Offset>>,
    color: Color,
    strokeWidthPt: Float,
): Bitmap {
    val width = 600
    val height = 280
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)

    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = Float.MIN_VALUE
    var maxY = Float.MIN_VALUE

    strokes.forEach { stroke ->
        stroke.forEach { pt ->
            if (pt.x < minX) minX = pt.x
            if (pt.x > maxX) maxX = pt.x
            if (pt.y < minY) minY = pt.y
            if (pt.y > maxY) maxY = pt.y
        }
    }

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.argb(
            (color.alpha * 255).toInt(),
            (color.red * 255).toInt(),
            (color.green * 255).toInt(),
            (color.blue * 255).toInt(),
        )
        strokeWidth = strokeWidthPt * 1.8f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    val srcW = (maxX - minX).coerceAtLeast(10f)
    val srcH = (maxY - minY).coerceAtLeast(10f)
    val scale = (width * 0.82f / srcW).coerceAtMost(height * 0.82f / srcH)
    val offsetX = (width - srcW * scale) / 2f - minX * scale
    val offsetY = (height - srcH * scale) / 2f - minY * scale

    strokes.forEach { stroke ->
        if (stroke.size >= 2) {
            val androidPath = android.graphics.Path()
            androidPath.moveTo(stroke[0].x * scale + offsetX, stroke[0].y * scale + offsetY)
            for (i in 1 until stroke.size - 1) {
                val p0 = stroke[i]
                val p1 = stroke[i + 1]
                val midX = ((p0.x + p1.x) / 2f) * scale + offsetX
                val midY = ((p0.y + p1.y) / 2f) * scale + offsetY
                androidPath.quadTo(p0.x * scale + offsetX, p0.y * scale + offsetY, midX, midY)
            }
            val last = stroke.last()
            androidPath.lineTo(last.x * scale + offsetX, last.y * scale + offsetY)
            canvas.drawPath(androidPath, paint)
        }
    }

    return bitmap
}

// =================================================================================================
// 2. FillAndSignPickerSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FillAndSignPickerSheet(
    savedSignatures: List<SavedSignature>,
    initialIsInitials: Boolean = false,
    getCachedBitmap: (String) -> Bitmap? = { null },
    loadBitmapAsync: suspend (SavedSignature) -> Bitmap?,
    onDismiss: () -> Unit,
    onDrawNew: (Boolean) -> Unit,
    onImportImage: () -> Unit = {},
    onSelectSignature: (Bitmap) -> Unit,
    onDeleteSignature: (SavedSignature) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var selectedTab by remember { mutableIntStateOf(if (initialIsInitials) 1 else 0) }
    var pendingDeleteSignature by remember { mutableStateOf<SavedSignature?>(null) }
    val sigsOnly = remember(savedSignatures) { savedSignatures.filter { !it.isInitials } }
    val initialsOnly = remember(savedSignatures) { savedSignatures.filter { it.isInitials } }
    val activeList = if (selectedTab == 0) sigsOnly else initialsOnly
    val dismissSheet = {
        pendingDeleteSignature = null
        onDismiss()
    }

    LaunchedEffect(savedSignatures, pendingDeleteSignature) {
        val pending = pendingDeleteSignature
        if (pending != null && savedSignatures.none { it.id == pending.id }) {
            pendingDeleteSignature = null
        }
    }

    val signaturesTitle = stringResource(R.string.viewer_signatures_title)
    MattarActionSheetScaffold(
        title = signaturesTitle,
        onDismissRequest = dismissSheet,
        closeContentDescription = stringResource(R.string.viewer_close_signatures_cd),
        paneTitle = signaturesTitle,
        bodyVerticalArrangement = Arrangement.spacedBy(14.dp),
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MattarSheetPrimaryButton(
                    onClick = {
                        dismissSheet()
                        onDrawNew(selectedTab == 1)
                    },
                    fillMaxWidth = false,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(MaterialSymbols.Draw, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (selectedTab == 0) R.string.viewer_draw_or_type else R.string.viewer_create_initials,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }

                MattarSheetSecondaryButton(
                    onClick = {
                        dismissSheet()
                        onImportImage()
                    },
                    fillMaxWidth = false,
                ) {
                    Icon(MaterialSymbols.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.viewer_image), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    ) {
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.viewer_tab_signatures_count, sigsOnly.size),
                stringResource(R.string.viewer_tab_initials_count, initialsOnly.size),
            ),
            selectedIndex = selectedTab,
            onSelect = {
                selectedTab = it
                pendingDeleteSignature = null
            },
        )

        if (activeList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(scheme.surfaceContainerLow),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(
                        if (selectedTab == 0) R.string.viewer_no_saved_signatures else R.string.viewer_no_saved_initials,
                    ),
                    color = scheme.onSurfaceVariant,
                )
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(activeList, key = { it.id }) { sig ->
                    val bmp by produceState<Bitmap?>(initialValue = getCachedBitmap(sig.id), key1 = sig.id) {
                        if (value == null) {
                            value = loadBitmapAsync(sig)
                        }
                    }
                    val imageBitmap = remember(bmp) { bmp?.asImageBitmap() }
                    Box(
                        modifier = Modifier
                            .size(if (selectedTab == 0) 168.dp else 112.dp, 96.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(LocalMattarExtendedColors.current.documentPaper)
                            .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.medium)
                            .clickable(enabled = bmp != null) {
                                bmp?.let { loaded ->
                                    onDismiss()
                                    onSelectSignature(loaded)
                                }
                            },
                    ) {
                        if (imageBitmap != null) {
                            Image(
                                bitmap = imageBitmap,
                                contentDescription = stringResource(if (selectedTab == 0) R.string.viewer_signatures_item_signature_cd else R.string.viewer_signatures_item_initials_cd),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(10.dp),
                                contentScale = ContentScale.Fit,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(scheme.surfaceContainerLow),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    MaterialSymbols.Draw,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = { pendingDeleteSignature = sig },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(48.dp),
                        ) {
                            Icon(
                                MaterialSymbols.Close,
                                contentDescription = stringResource(if (selectedTab == 0) R.string.viewer_signatures_delete_signature_cd else R.string.viewer_signatures_delete_initials_cd),
                                tint = com.mattar.app.designsystem.theme.LocalMattarExtendedColors.current.onDocumentPaperVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    val deleteSig = pendingDeleteSignature
    if (deleteSig != null) {
        DeleteSavedSignatureDialog(
            isInitials = deleteSig.isInitials,
            onConfirm = {
                pendingDeleteSignature = null
                onDeleteSignature(deleteSig)
            },
            onDismiss = { pendingDeleteSignature = null },
        )
    }
}

// =================================================================================================
// 3. StampPickerSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StampPickerSheet(
    onDismiss: () -> Unit,
    onSelectStamp: (StampType, String?) -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var customText by remember { mutableStateOf("") }
    var selectedCustomStampType by remember { mutableStateOf(StampType.APPROVED) }
    val stampsTitle = stringResource(R.string.viewer_rubber_stamps_title)

    MattarActionSheetScaffold(
        title = stampsTitle,
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(R.string.viewer_close_rubber_stamps_cd),
        paneTitle = stampsTitle,
        bodyVerticalArrangement = Arrangement.spacedBy(14.dp),
        footer = if (selectedTab == 1) {
            {
                MattarSheetPrimaryButton(
                    label = stringResource(R.string.viewer_stamp_place_custom),
                    onClick = {
                        if (customText.isNotBlank()) {
                            onSelectStamp(selectedCustomStampType, customText.uppercase())
                            onDismiss()
                        }
                    },
                    enabled = customText.isNotBlank(),
                )
            }
        } else {
            null
        },
    ) {
        ConnectedButtonGroup(
            options = listOf(
                stringResource(R.string.viewer_stamp_tab_presets),
                stringResource(R.string.viewer_stamp_tab_custom),
            ),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
        )

        when (selectedTab) {
            0 -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StampType.entries.chunked(2).forEach { rowStamps ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowStamps.forEach { stamp ->
                                val color = Color(stamp.colorArgb)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(color.copy(alpha = 0.14f))
                                        .border(2.dp, color, MaterialTheme.shapes.medium)
                                        .clickable(role = Role.Button) {
                                            onSelectStamp(stamp, null)
                                            onDismiss()
                                        }
                                        .padding(vertical = 16.dp, horizontal = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        stamp.label,
                                        color = color,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelLarge,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            if (rowStamps.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            1 -> {
                val customStampStyles = remember { StampType.entries.distinctBy { it.colorArgb } }
                val previewColor = Color(selectedCustomStampType.colorArgb)

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MattarOutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it.take(30) },
                        label = { Text(stringResource(R.string.viewer_stamp_label)) },
                        placeholder = { Text(stringResource(R.string.viewer_stamp_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        colors = sheetTextFieldColors,
                        singleLine = true,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.viewer_stamp_color),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            customStampStyles.forEach { style ->
                                AccessibleColorSwatch(
                                    color = Color(style.colorArgb),
                                    selected = selectedCustomStampType == style,
                                    contentDescription = stringResource(R.string.viewer_stamp_color_cd, style.label),
                                    onClick = { selectedCustomStampType = style },
                                    modifier = Modifier.testTag("custom_stamp_color_${style.name}"),
                                )
                            }
                        }
                    }

                    // Live preview matching placed PDF stamp color
                    if (customText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(previewColor.copy(alpha = 0.14f))
                                .border(2.dp, previewColor, MaterialTheme.shapes.medium)
                                .padding(vertical = 18.dp)
                                .testTag("custom_stamp_preview"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                customText.uppercase(),
                                color = previewColor,
                                fontWeight = FontWeight.Black,
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

// =================================================================================================
// 4. StickyNoteSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickyNoteSheet(
    existingNote: PdfNoteAnnotation? = null,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    var text by remember(existingNote?.id) { mutableStateOf(existingNote?.contents.orEmpty()) }
    var selectedColorArgb by remember(existingNote?.id) {
        mutableIntStateOf(existingNote?.color ?: MattarEditorSwatches.stickyNotePalette.first().argb)
    }

    val colors = MattarEditorSwatches.stickyNotePalette

    MattarActionSheetScaffold(
        title = stringResource(if (existingNote != null) R.string.viewer_sticky_note_edit_title else R.string.viewer_sticky_note_title),
        subtitle = existingNote?.let { stringResource(R.string.viewer_page_number_label, it.pageIndex + 1) },
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(R.string.viewer_close_sticky_note_cd),
        paneTitle = stringResource(R.string.viewer_sticky_note_title),
        bodyVerticalArrangement = Arrangement.spacedBy(0.dp),
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existingNote != null && onDelete != null) {
                    TextButton(
                        onClick = {
                            onDelete()
                            onDismiss()
                        },
                    ) {
                        Icon(MaterialSymbols.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                    }
                }
                MattarSheetPrimaryButton(
                    label = stringResource(
                        if (existingNote != null) R.string.viewer_note_update else R.string.viewer_note_save,
                    ),
                    onClick = {
                        if (text.isNotBlank()) {
                            onSave(text.trim(), selectedColorArgb)
                            onDismiss()
                        }
                    },
                    fillMaxWidth = false,
                    modifier = Modifier.weight(1f),
                    enabled = text.isNotBlank(),
                )
            }
        },
    ) {
        MattarOutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.viewer_note_comment_label)) },
            placeholder = { Text(stringResource(R.string.viewer_note_placeholder)) },
            modifier = Modifier
                .fillMaxWidth()
                .height(130.dp),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            maxLines = 6,
        )

        Spacer(Modifier.height(14.dp))

        Text(stringResource(R.string.viewer_note_accent_color), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            colors.forEach { swatch ->
                AccessibleColorSwatch(
                    color = Color(swatch.argb),
                    selected = selectedColorArgb == swatch.argb,
                    contentDescription = stringResource(R.string.viewer_note_color_cd, swatch.label),
                    onClick = { selectedColorArgb = swatch.argb },
                    visualSize = 32.dp,
                    unselectedVisualSize = 32.dp,
                )
            }
        }
    }
}

// =================================================================================================
// 5. CommentsSheet (All 5 Annotation Types, Real-Time Search, Inline Note Edit & Offline Export)
// =================================================================================================

enum class AnnotationExportFormat(
    val extension: String,
    val mimeType: String,
) {
    MARKDOWN("md", "text/markdown"),
    PLAIN_TEXT("txt", "text/plain"),
}

private enum class CommentTypeFilter(@param:StringRes val labelRes: Int) {
    All(R.string.viewer_comments_filter_all),
    Notes(R.string.viewer_comments_filter_notes),
    Highlights(R.string.viewer_comments_filter_highlights),
    Underlines(R.string.viewer_comments_filter_underlines),
    Strikeouts(R.string.viewer_comments_filter_strikeouts),
    Drawings(R.string.viewer_comments_filter_drawings),
    Shapes(R.string.viewer_comments_filter_shapes),
    Stamps(R.string.viewer_comments_filter_stamps),
    FreeText(R.string.viewer_comments_filter_freetext),
}

internal sealed class CommentEntry(
    val id: String,
    val pageIndex: Int,
    val colorArgb: Int,
) {
    class Note(val note: PdfNoteAnnotation) : CommentEntry("note_${note.id}", note.pageIndex, note.color)

    class Markup(val markup: PdfTextMarkupAnnotation) : CommentEntry("markup_${markup.id}", markup.pageIndex, markup.color)

    class Ink(val ink: PdfInkAnnotation) : CommentEntry(
        "ink_${ink.id}",
        ink.pageIndex,
        ink.paths.firstOrNull()?.color ?: 0xFF1D4ED8.toInt(),
    )

    class Shape(val shape: PdfShapeAnnotation) : CommentEntry("shape_${shape.id}", shape.pageIndex, shape.strokeColor)

    class Stamp(val stamp: PdfStampAnnotation) : CommentEntry(
        "stamp_${stamp.id}",
        stamp.pageIndex,
        stamp.colorArgb ?: stamp.stampType.colorArgb,
    )

    class FreeText(val freeText: PdfFreeTextAnnotation) : CommentEntry(
        "freetext_${freeText.id}",
        freeText.pageIndex,
        freeText.textColor,
    )
}

private fun CommentEntry.toDeleteRef(): AnnotationDeleteRef = when (this) {
    is CommentEntry.Note -> AnnotationDeleteRef(note.pageIndex, note.id, AnnotationDeleteType.NOTE)
    is CommentEntry.Markup -> AnnotationDeleteRef(markup.pageIndex, markup.id, AnnotationDeleteType.MARKUP)
    is CommentEntry.Ink -> AnnotationDeleteRef(ink.pageIndex, ink.id, AnnotationDeleteType.INK)
    is CommentEntry.Shape -> AnnotationDeleteRef(shape.pageIndex, shape.id, AnnotationDeleteType.SHAPE)
    is CommentEntry.Stamp -> AnnotationDeleteRef(stamp.pageIndex, stamp.id, AnnotationDeleteType.STAMP)
    is CommentEntry.FreeText -> AnnotationDeleteRef(freeText.pageIndex, freeText.id, AnnotationDeleteType.FREE_TEXT)
}

internal fun formatAnnotationsExport(
    resources: Resources,
    documentName: String,
    notes: List<PdfNoteAnnotation> = emptyList(),
    markups: List<PdfTextMarkupAnnotation> = emptyList(),
    inks: List<PdfInkAnnotation> = emptyList(),
    shapes: List<PdfShapeAnnotation> = emptyList(),
    stamps: List<PdfStampAnnotation> = emptyList(),
    freeTexts: List<PdfFreeTextAnnotation> = emptyList(),
    format: AnnotationExportFormat = AnnotationExportFormat.MARKDOWN,
): String {
    val entries = buildList {
        notes.forEach { add(CommentEntry.Note(it)) }
        markups.forEach { add(CommentEntry.Markup(it)) }
        inks.forEach { add(CommentEntry.Ink(it)) }
        shapes.forEach { add(CommentEntry.Shape(it)) }
        stamps.forEach { add(CommentEntry.Stamp(it)) }
        freeTexts.forEach { add(CommentEntry.FreeText(it)) }
    }.sortedBy { it.pageIndex }

    val title = documentName.ifBlank { resources.getString(R.string.viewer_comments_export_default_doc) }
    val sb = StringBuilder()
    when (format) {
        AnnotationExportFormat.MARKDOWN -> {
            sb.appendLine(resources.getString(R.string.viewer_comments_export_markdown_heading, title))
            sb.appendLine()
            if (entries.isEmpty()) {
                sb.appendLine(resources.getString(R.string.viewer_comments_export_markdown_empty))
            } else {
                entries.groupBy { it.pageIndex }.toSortedMap().forEach { (pageIdx, pageEntries) ->
                    sb.appendLine(resources.getString(R.string.viewer_comments_export_markdown_page, pageIdx + 1))
                    sb.appendLine()
                    pageEntries.forEach { entry ->
                        val (label, body) = exportEntryLabelAndBody(resources, entry)
                        if (body.isNotBlank()) {
                            sb.appendLine("- **$label:** $body")
                        } else {
                            sb.appendLine("- **$label**")
                        }
                    }
                    sb.appendLine()
                }
            }
        }
        AnnotationExportFormat.PLAIN_TEXT -> {
            val heading = resources.getString(R.string.viewer_comments_export_plain_heading, title)
            sb.appendLine(heading)
            sb.appendLine("=".repeat(heading.length))
            sb.appendLine()
            if (entries.isEmpty()) {
                sb.appendLine(resources.getString(R.string.viewer_comments_export_plain_empty))
            } else {
                entries.groupBy { it.pageIndex }.toSortedMap().forEach { (pageIdx, pageEntries) ->
                    sb.appendLine(resources.getString(R.string.viewer_page_number_label, pageIdx + 1))
                    pageEntries.forEach { entry ->
                        val (label, body) = exportEntryLabelAndBody(resources, entry)
                        if (body.isNotBlank()) {
                            sb.appendLine("  [$label] $body")
                        } else {
                            sb.appendLine("  [$label]")
                        }
                    }
                    sb.appendLine()
                }
            }
        }
    }
    return sb.toString().trimEnd() + "\n"
}

private fun exportEntryLabelAndBody(resources: Resources, entry: CommentEntry): Pair<String, String> = when (entry) {
    is CommentEntry.Note -> resources.getString(R.string.viewer_comments_export_label_sticky_note) to entry.note.contents.trim()
    is CommentEntry.Markup -> {
        val label = when (entry.markup.type) {
            TextMarkupType.HIGHLIGHT -> resources.getString(R.string.viewer_comments_export_label_highlight)
            TextMarkupType.UNDERLINE -> resources.getString(R.string.viewer_comments_export_label_underline)
            TextMarkupType.STRIKEOUT -> resources.getString(R.string.viewer_comments_export_label_strikethrough)
        }
        label to entry.markup.contents.trim()
    }
    is CommentEntry.Ink -> {
        val count = entry.ink.paths.size
        resources.getString(R.string.viewer_comments_export_label_drawing) to
            resources.getQuantityString(R.plurals.viewer_comment_stroke_count, count, count)
    }
    is CommentEntry.Shape -> resources.getString(R.string.viewer_comments_export_label_shape) to entry.shape.type.name
    is CommentEntry.Stamp -> resources.getString(R.string.viewer_comments_export_label_stamp) to (entry.stamp.customText?.takeIf { it.isNotBlank() } ?: entry.stamp.stampType.label)
    is CommentEntry.FreeText -> resources.getString(R.string.viewer_comments_export_label_freetext) to entry.freeText.contents.trim()
}

internal fun commentEntryMatchesQuery(entry: CommentEntry, query: String): Boolean {
    val q = query.trim().lowercase(java.util.Locale.US)
    if (q.isEmpty()) return true
    val pageText = "page ${entry.pageIndex + 1}"
    if (pageText.contains(q) || "${entry.pageIndex + 1}" == q) return true
    return when (entry) {
        is CommentEntry.Note ->
            "sticky note".contains(q) || entry.note.contents.lowercase(java.util.Locale.US).contains(q)
        is CommentEntry.Markup -> {
            val typeLabel = when (entry.markup.type) {
                TextMarkupType.HIGHLIGHT -> "highlight"
                TextMarkupType.UNDERLINE -> "underline"
                TextMarkupType.STRIKEOUT -> "strikethrough strikeout"
            }
            typeLabel.contains(q) || entry.markup.contents.lowercase(java.util.Locale.US).contains(q)
        }
        is CommentEntry.Ink -> "drawing ink stroke".contains(q)
        is CommentEntry.Shape ->
            "shape".contains(q) || entry.shape.type.name.lowercase(java.util.Locale.US).contains(q)
        is CommentEntry.Stamp -> {
            val label = (entry.stamp.customText?.takeIf { it.isNotBlank() } ?: entry.stamp.stampType.label)
                .lowercase(java.util.Locale.US)
            "stamp".contains(q) || label.contains(q)
        }
        is CommentEntry.FreeText ->
            "freetext free text box".contains(q) || entry.freeText.contents.lowercase(java.util.Locale.US).contains(q)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(
    notes: List<PdfNoteAnnotation>,
    markups: List<PdfTextMarkupAnnotation>,
    onJumpToNote: (PdfNoteAnnotation) -> Unit,
    onJumpToMarkup: (PdfTextMarkupAnnotation) -> Unit,
    onDeleteNote: (PdfNoteAnnotation) -> Unit,
    onDeleteMarkup: (PdfTextMarkupAnnotation) -> Unit,
    onDismiss: () -> Unit,
    inks: List<PdfInkAnnotation> = emptyList(),
    shapes: List<PdfShapeAnnotation> = emptyList(),
    stamps: List<PdfStampAnnotation> = emptyList(),
    freeTexts: List<PdfFreeTextAnnotation> = emptyList(),
    documentName: String = "",
    onJumpToInk: (PdfInkAnnotation) -> Unit = {},
    onJumpToShape: (PdfShapeAnnotation) -> Unit = {},
    onJumpToStamp: (PdfStampAnnotation) -> Unit = {},
    onJumpToFreeText: (PdfFreeTextAnnotation) -> Unit = {},
    onEditNote: ((PdfNoteAnnotation) -> Unit)? = null,
    onEditMarkupNote: ((PdfTextMarkupAnnotation) -> Unit)? = null,
    onDeleteInk: (PdfInkAnnotation) -> Unit = {},
    onDeleteShape: (PdfShapeAnnotation) -> Unit = {},
    onDeleteStamp: (PdfStampAnnotation) -> Unit = {},
    onDeleteFreeText: (PdfFreeTextAnnotation) -> Unit = {},
    isLoading: Boolean = false,
    onExportAnnotations: ((AnnotationExportFormat, String) -> Unit)? = null,
    onClearAnnotations: ((List<AnnotationDeleteRef>) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var typeFilter by remember { mutableStateOf(CommentTypeFilter.All) }
    var colorFilter by remember { mutableStateOf<Int?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showExportDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    val allEntries = remember(notes, markups, inks, shapes, stamps, freeTexts) {
        buildList {
            notes.forEach { add(CommentEntry.Note(it)) }
            markups.forEach { add(CommentEntry.Markup(it)) }
            inks.forEach { add(CommentEntry.Ink(it)) }
            shapes.forEach { add(CommentEntry.Shape(it)) }
            stamps.forEach { add(CommentEntry.Stamp(it)) }
            freeTexts.forEach { add(CommentEntry.FreeText(it)) }
        }.sortedBy { it.pageIndex }
    }
    val distinctColors = remember(allEntries) {
        allEntries.map { it.colorArgb or (0xFF shl 24) }.distinct()
    }
    val filteredEntries = remember(allEntries, typeFilter, colorFilter, searchQuery) {
        allEntries.filter { entry ->
            val typeOk = when (typeFilter) {
                CommentTypeFilter.All -> true
                CommentTypeFilter.Notes -> entry is CommentEntry.Note
                CommentTypeFilter.Highlights -> entry is CommentEntry.Markup && entry.markup.type == TextMarkupType.HIGHLIGHT
                CommentTypeFilter.Underlines -> entry is CommentEntry.Markup && entry.markup.type == TextMarkupType.UNDERLINE
                CommentTypeFilter.Strikeouts -> entry is CommentEntry.Markup && entry.markup.type == TextMarkupType.STRIKEOUT
                CommentTypeFilter.Drawings -> entry is CommentEntry.Ink
                CommentTypeFilter.Shapes -> entry is CommentEntry.Shape
                CommentTypeFilter.Stamps -> entry is CommentEntry.Stamp
                CommentTypeFilter.FreeText -> entry is CommentEntry.FreeText
            }
            val colorOk = colorFilter == null || (entry.colorArgb or (0xFF shl 24)) == colorFilter
            val searchOk = commentEntryMatchesQuery(entry, searchQuery)
            typeOk && colorOk && searchOk
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        bottomPadding = 16.dp,
        paneTitle = stringResource(R.string.viewer_comments_title),
    ) {
        val commentsListState = rememberLazyListState()
        Column(modifier = Modifier.fillMaxWidth()) {
            val hasActiveFilter = typeFilter != CommentTypeFilter.All ||
                colorFilter != null ||
                searchQuery.isNotBlank()
            val showClearAction = filteredEntries.isNotEmpty() && onClearAnnotations != null
            val showExportAction = filteredEntries.isNotEmpty() && onExportAnnotations != null

            MattarSheetHeader(
                title = stringResource(R.string.viewer_comments_title),
                subtitle = if (isLoading && allEntries.isEmpty()) {
                    stringResource(R.string.viewer_comments_loading)
                } else {
                    pluralStringResource(R.plurals.viewer_comments_count, allEntries.size, allEntries.size)
                },
                onDismiss = onDismiss,
                trailingAction = if (showExportAction && !showClearAction) {
                    {
                        TextButton(
                            onClick = { showExportDialog = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("comments_export_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.viewer_comments_export_action),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                            )
                        }
                    }
                } else {
                    null
                },
            )

            if (showClearAction) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { showClearConfirmDialog = true },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("comments_clear_button"),
                    ) {
                        Text(
                            text = stringResource(
                                if (hasActiveFilter) {
                                    R.string.viewer_comments_clear_filtered_action
                                } else {
                                    R.string.viewer_comments_clear_all_action
                                },
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.error,
                        )
                    }
                    if (showExportAction) {
                        TextButton(
                            onClick = { showExportDialog = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("comments_export_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.viewer_comments_export_action),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(
                state = commentsListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .alwaysVerticalStretchOverscroll {
                        commentsListState.canScrollForward || commentsListState.canScrollBackward
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "comments_search_header") {
                    MattarOutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = stringResource(R.string.viewer_comments_search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = MaterialSymbols.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = scheme.onSurfaceVariant,
                            )
                        },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.testTag("comments_search_clear"),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Close,
                                        contentDescription = stringResource(R.string.viewer_comments_search_clear_cd),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("comments_search_field"),
                    )
                }

                item(key = "comments_type_filters") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(CommentTypeFilter.entries, key = { it.name }) { filter ->
                            MattarFilterChip(
                                label = stringResource(filter.labelRes),
                                selected = typeFilter == filter,
                                onClick = { typeFilter = filter },
                            )
                        }
                    }
                }

                if (distinctColors.size > 1) {
                    item(key = "comments_color_filters") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            item(key = "all_colors") {
                                MattarFilterChip(
                                    label = stringResource(R.string.viewer_comments_filter_all_colors),
                                    selected = colorFilter == null,
                                    onClick = { colorFilter = null },
                                )
                            }
                            items(distinctColors, key = { it }) { argb ->
                                val selected = colorFilter == argb
                                val colorHex = String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)
                                AccessibleColorSwatch(
                                    color = Color(argb),
                                    selected = selected,
                                    contentDescription = stringResource(R.string.viewer_comments_filter_color_cd, colorHex),
                                    onClick = { colorFilter = if (selected) null else argb },
                                )
                            }
                        }
                    }
                }

                if (isLoading && allEntries.isEmpty()) {
                    item(key = "comments_loading_state") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .height(120.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(scheme.surfaceContainerLow)
                                .testTag("comments_loading_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                com.mattar.app.designsystem.components.MiniLoader(size = 18.dp)
                                Text(
                                    text = stringResource(R.string.viewer_comments_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (filteredEntries.isEmpty()) {
                    item(key = "comments_empty_state") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .height(120.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(scheme.surfaceContainerLow),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(
                                    if (allEntries.isEmpty()) {
                                        R.string.viewer_comments_empty
                                    } else {
                                        R.string.viewer_comments_empty_filtered
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(filteredEntries, key = { it.id }) { entry ->
                        val title = when (entry) {
                            is CommentEntry.Note -> "Sticky note"
                            is CommentEntry.Markup -> when (entry.markup.type) {
                                TextMarkupType.HIGHLIGHT -> "Highlight"
                                TextMarkupType.UNDERLINE -> "Underline"
                                TextMarkupType.STRIKEOUT -> "Strikethrough"
                            }
                            is CommentEntry.Ink -> stringResource(R.string.viewer_comments_type_drawing)
                            is CommentEntry.Shape -> stringResource(R.string.viewer_comments_type_shape)
                            is CommentEntry.Stamp -> stringResource(R.string.viewer_comments_type_stamp)
                            is CommentEntry.FreeText -> stringResource(R.string.viewer_comments_export_label_freetext)
                        }
                        val subtitle = when (entry) {
                            is CommentEntry.Note -> entry.note.contents.ifBlank { "Empty note" }
                            is CommentEntry.Markup -> entry.markup.contents.ifBlank {
                                "${entry.markup.type.label} on page ${entry.markup.pageIndex + 1}"
                            }
                            is CommentEntry.Ink -> pluralStringResource(
                                R.plurals.viewer_comments_drawing_subtitle,
                                entry.ink.paths.size,
                                entry.ink.paths.size,
                                entry.ink.pageIndex + 1,
                            )
                            is CommentEntry.Shape -> stringResource(
                                R.string.viewer_comments_shape_subtitle,
                                entry.shape.type.name,
                                entry.shape.pageIndex + 1,
                            )
                            is CommentEntry.Stamp -> stringResource(
                                R.string.viewer_comments_stamp_subtitle,
                                entry.stamp.customText?.takeIf { it.isNotBlank() } ?: entry.stamp.stampType.label,
                                entry.stamp.pageIndex + 1,
                            )
                            is CommentEntry.FreeText -> entry.freeText.contents.ifBlank {
                                stringResource(R.string.viewer_comments_freetext_empty_preview)
                            }
                        }
                        val canEditNote = (entry is CommentEntry.Note && onEditNote != null) ||
                            (entry is CommentEntry.Markup && onEditMarkupNote != null)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(scheme.surfaceContainerLow)
                                .clickable {
                                    onDismiss()
                                    when (entry) {
                                        is CommentEntry.Note -> onJumpToNote(entry.note)
                                        is CommentEntry.Markup -> onJumpToMarkup(entry.markup)
                                        is CommentEntry.Ink -> onJumpToInk(entry.ink)
                                        is CommentEntry.Shape -> onJumpToShape(entry.shape)
                                        is CommentEntry.Stamp -> onJumpToStamp(entry.stamp)
                                        is CommentEntry.FreeText -> onJumpToFreeText(entry.freeText)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(entry.colorArgb or (0xFF shl 24))),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.viewer_comments_page_bullet, entry.pageIndex + 1),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (canEditNote) {
                                AccessibleIconAction(
                                    icon = MaterialSymbols.Edit,
                                    contentDescription = stringResource(R.string.viewer_comments_edit_note_cd),
                                    onClick = {
                                        when (entry) {
                                            is CommentEntry.Note -> onEditNote?.invoke(entry.note)
                                            is CommentEntry.Markup -> onEditMarkupNote?.invoke(entry.markup)
                                            else -> Unit
                                        }
                                    },
                                    visualSize = 36.dp,
                                    iconSize = 18.dp,
                                    contentColor = scheme.primary,
                                    modifier = Modifier.testTag("comment_edit_${entry.id}"),
                                )
                            }
                            AccessibleIconAction(
                                icon = MaterialSymbols.Delete,
                                contentDescription = stringResource(R.string.viewer_comments_delete_annotation_cd),
                                onClick = {
                                    when (entry) {
                                        is CommentEntry.Note -> onDeleteNote(entry.note)
                                        is CommentEntry.Markup -> onDeleteMarkup(entry.markup)
                                        is CommentEntry.Ink -> onDeleteInk(entry.ink)
                                        is CommentEntry.Shape -> onDeleteShape(entry.shape)
                                        is CommentEntry.Stamp -> onDeleteStamp(entry.stamp)
                                        is CommentEntry.FreeText -> onDeleteFreeText(entry.freeText)
                                    }
                                },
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

    if (showClearConfirmDialog && onClearAnnotations != null && filteredEntries.isNotEmpty()) {
        val hasActiveFilter = typeFilter != CommentTypeFilter.All ||
            colorFilter != null ||
            searchQuery.isNotBlank()
        val clearTitle = stringResource(
            if (hasActiveFilter) {
                R.string.viewer_comments_clear_filtered_title
            } else {
                R.string.viewer_comments_clear_all_title
            },
        )
        val clearActionLabel = stringResource(
            if (hasActiveFilter) {
                R.string.viewer_comments_clear_filtered_action
            } else {
                R.string.viewer_comments_clear_all_action
            },
        )
        MattarAlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            paneTitle = clearTitle,
            title = {
                Text(
                    text = clearTitle,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
            },
            text = {
                Text(
                    text = pluralStringResource(
                        R.plurals.viewer_comments_clear_confirm_body,
                        filteredEntries.size,
                        filteredEntries.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = clearActionLabel,
                    onClick = {
                        val refs = filteredEntries.map { it.toDeleteRef() }
                        showClearConfirmDialog = false
                        onClearAnnotations(refs)
                    },
                    modifier = Modifier.testTag("comments_clear_confirm"),
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirmDialog = false },
                    modifier = Modifier.testTag("comments_clear_cancel"),
                ) {
                    Text(
                        text = stringResource(R.string.common_cancel),
                        color = scheme.onSurfaceVariant,
                    )
                }
            },
        )
    }

    if (showExportDialog && onExportAnnotations != null && filteredEntries.isNotEmpty()) {
        val exportTitle = stringResource(R.string.viewer_comments_export_title)
        val exportedNotes = filteredEntries.filterIsInstance<CommentEntry.Note>().map { it.note }
        val exportedMarkups = filteredEntries.filterIsInstance<CommentEntry.Markup>().map { it.markup }
        val exportedInks = filteredEntries.filterIsInstance<CommentEntry.Ink>().map { it.ink }
        val exportedShapes = filteredEntries.filterIsInstance<CommentEntry.Shape>().map { it.shape }
        val exportedStamps = filteredEntries.filterIsInstance<CommentEntry.Stamp>().map { it.stamp }
        val exportedFreeTexts = filteredEntries.filterIsInstance<CommentEntry.FreeText>().map { it.freeText }
        val resources = LocalResources.current
        MattarModalBottomSheet(
            onDismissRequest = { showExportDialog = false },
            paneTitle = exportTitle,
        ) {
            MattarSheetHeader(
                title = exportTitle,
                onDismiss = { showExportDialog = false },
            )
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MattarSheetSecondaryButton(
                    onClick = {
                        showExportDialog = false
                        val formatted = formatAnnotationsExport(
                            resources = resources,
                            documentName = documentName,
                            notes = exportedNotes,
                            markups = exportedMarkups,
                            inks = exportedInks,
                            shapes = exportedShapes,
                            stamps = exportedStamps,
                            freeTexts = exportedFreeTexts,
                            format = AnnotationExportFormat.MARKDOWN,
                        )
                        onExportAnnotations(AnnotationExportFormat.MARKDOWN, formatted)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("comments_export_markdown"),
                ) {
                    Text(stringResource(R.string.viewer_comments_export_markdown))
                }
                MattarSheetSecondaryButton(
                    onClick = {
                        showExportDialog = false
                        val formatted = formatAnnotationsExport(
                            resources = resources,
                            documentName = documentName,
                            notes = exportedNotes,
                            markups = exportedMarkups,
                            inks = exportedInks,
                            shapes = exportedShapes,
                            stamps = exportedStamps,
                            freeTexts = exportedFreeTexts,
                            format = AnnotationExportFormat.PLAIN_TEXT,
                        )
                        onExportAnnotations(AnnotationExportFormat.PLAIN_TEXT, formatted)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("comments_export_plain_text"),
                ) {
                    Text(stringResource(R.string.viewer_comments_export_plain_text))
                }
            }
        }
    }
}

@Composable
fun MarkupNoteDialog(
    markup: PdfTextMarkupAnnotation,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var noteText by remember(markup.id) { mutableStateOf(markup.contents) }
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_markup_note_title),
        title = {
            Text(
                text = stringResource(R.string.viewer_markup_note_title),
                color = scheme.onSurface,
            )
        },
        text = {
            MattarOutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = {
                    Text(stringResource(R.string.viewer_markup_note_placeholder))
                },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("markup_note_input"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(noteText)
                    onDismiss()
                },
                modifier = Modifier.testTag("markup_note_save"),
            ) {
                Text(
                    text = stringResource(R.string.common_save),
                    color = scheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = scheme.onSurfaceVariant)
            }
        },
    )
}

// =================================================================================================
// 6. ProtectDocumentSheet
// =================================================================================================

private enum class PasswordStrength(val label: String, val fraction: Float) {
    NONE("", 0f),
    WEAK("Weak password", 0.33f),
    FAIR("Fair password", 0.66f),
    STRONG("Strong password", 1f),
}

private fun evaluatePasswordStrength(password: String): PasswordStrength {
    if (password.isEmpty()) return PasswordStrength.NONE
    var score = 0
    if (password.length >= 8) score++
    if (password.length >= 12) score++
    if (password.any { it.isUpperCase() } && password.any { it.isLowerCase() }) score++
    if (password.any { it.isDigit() }) score++
    if (password.any { !it.isLetterOrDigit() }) score++
    return when {
        password.length < 6 || score <= 1 -> PasswordStrength.WEAK
        score <= 3 -> PasswordStrength.FAIR
        else -> PasswordStrength.STRONG
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProtectDocumentSheet(
    onDismiss: () -> Unit,
    onProtect: (EncryptionConfig, Boolean) -> Unit,
    docId: String = "",
    docName: String = "",
    isAlreadyProtected: Boolean = false,
    onRemovePassword: (() -> Unit)? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    MattarModalBottomSheet(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        paneTitle = stringResource(R.string.viewer_protect_pdf_title),
    ) {
        ProtectDocumentSheetContent(
            onDismiss = onDismiss,
            onProtect = onProtect,
            docId = docId,
            docName = docName,
            isAlreadyProtected = isAlreadyProtected,
            onRemovePassword = onRemovePassword,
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
internal fun ProtectDocumentSheetContent(
    onDismiss: () -> Unit,
    onProtect: (EncryptionConfig, Boolean) -> Unit,
    docId: String = "",
    docName: String = "",
    isAlreadyProtected: Boolean = false,
    onRemovePassword: (() -> Unit)? = null,
    isSubmitting: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val extendedColors = LocalMattarExtendedColors.current
    val draftKey = docId.ifBlank { docName }
    var userPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            userPassword = ""
            confirmPassword = ""
            showPassword = false
        }
    }
    var attemptedSubmit by remember { mutableStateOf(false) }
    val passwordFocusRequester = remember { FocusRequester() }
    val confirmFocusRequester = remember { FocusRequester() }
    var canPrint by rememberSaveable(draftKey) { mutableStateOf(true) }
    var canExtract by rememberSaveable(draftKey) { mutableStateOf(false) }
    var canModify by rememberSaveable(draftKey) { mutableStateOf(false) }
    var saveAsCopy by rememberSaveable(draftKey) { mutableStateOf(true) }
    var showRemovePasswordConfirm by remember { mutableStateOf(false) }
    var isUnlockingSubmission by remember { mutableStateOf(false) }

    LaunchedEffect(isSubmitting) {
        if (!isSubmitting) {
            isUnlockingSubmission = false
        }
    }

    val passwordRequiredError = if (attemptedSubmit && userPassword.isBlank()) "Enter a password to protect this PDF" else null
    val passwordsMismatch = (confirmPassword.isNotEmpty() || attemptedSubmit) && userPassword != confirmPassword
    val confirmError = if (passwordsMismatch) "Passwords do not match" else null
    val isValid = userPassword.isNotBlank() && userPassword == confirmPassword
    val visualTransform = if (showPassword) VisualTransformation.None else PasswordVisualTransformation()
    val reducedMotion = LocalReducedMotion.current
    val strength = remember(userPassword) { evaluatePasswordStrength(userPassword) }
    val strengthProgress by animateFloatAsState(
        targetValue = strength.fraction,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "protect_strength_progress",
    )
    val strengthColor by animateColorAsState(
        targetValue = when (strength) {
            PasswordStrength.NONE -> scheme.outlineVariant
            PasswordStrength.WEAK -> scheme.error
            PasswordStrength.FAIR -> scheme.tertiary
            PasswordStrength.STRONG -> extendedColors.success
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "protect_strength_color",
    )

    fun dispatchProtect(copy: Boolean) {
        isUnlockingSubmission = false
        if (dismissOnSubmit) onDismiss()
        onProtect(
            EncryptionConfig(
                userPassword = userPassword,
                canPrint = canPrint,
                canExtractContent = canExtract,
                canModify = canModify,
            ),
            copy,
        )
    }

    MattarActionSheetContent(
        title = stringResource(R.string.viewer_protect_pdf_title),
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        closeEnabled = !isSubmitting,
        closeContentDescription = stringResource(R.string.viewer_close_protect_pdf_cd),
        leadingIcon = {
            Icon(
                imageVector = MaterialSymbols.Lock,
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
                    statusLabel = stringResource(
                        if (isUnlockingSubmission) R.string.viewer_protect_unlocking else R.string.viewer_protect_locking,
                    ),
                    progress = progress,
                    isCancelling = isCancelling,
                    onCancel = onCancel,
                )
            } else {
                MattarSheetPrimaryButton(
                    onClick = {
                        attemptedSubmit = true
                        when {
                            userPassword.isBlank() -> passwordFocusRequester.requestFocus()
                            userPassword != confirmPassword -> confirmFocusRequester.requestFocus()
                            else -> dispatchProtect(copy = saveAsCopy)
                        }
                    },
                    enabled = isValid,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (saveAsCopy) R.string.viewer_protect_save_locked_copy else R.string.viewer_protect_overwrite_action,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (isAlreadyProtected && onRemovePassword != null) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(12.dp))
                    MattarSheetSecondaryButton(
                        onClick = { showRemovePasswordConfirm = true },
                        isDestructive = true,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.viewer_protect_remove_password),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        },
    ) {
        MattarOutlinedTextField(
            value = userPassword,
            onValueChange = { userPassword = it },
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.viewer_protect_open_password)) },
            errorText = passwordRequiredError,
            visualTransformation = visualTransform,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
            ),
            trailingIcon = {
                IconButton(
                    onClick = { showPassword = !showPassword },
                    enabled = !isSubmitting,
                ) {
                    Icon(
                        imageVector = if (showPassword) MaterialSymbols.VisibilityOff else MaterialSymbols.Visibility,
                        contentDescription = stringResource(if (showPassword) R.string.common_hide_password else R.string.common_show_password),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(passwordFocusRequester),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )

        AnimatedVisibility(
            visible = userPassword.isNotEmpty(),
            enter = if (reducedMotion) {
                EnterTransition.None
            } else {
                expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.fastEffectsSpec())
            },
            exit = if (reducedMotion) {
                ExitTransition.None
            } else {
                shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(strengthProgress.coerceIn(0f, 1f))
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(strengthColor),
                    )
                }
                Text(
                    text = strength.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = strengthColor,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        MattarOutlinedTextField(
            value = confirmPassword,
            onValueChange = { confirmPassword = it },
            enabled = !isSubmitting,
            label = { Text(stringResource(R.string.viewer_protect_confirm_password)) },
            errorText = confirmError,
            visualTransformation = visualTransform,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(confirmFocusRequester),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )

        // Grouped permissions card
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.viewer_protect_document_permissions),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = scheme.surfaceContainerLow,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ProtectPermissionToggleRow(
                        title = stringResource(R.string.viewer_protect_allow_printing_title),
                        checked = canPrint,
                        onCheckedChange = { canPrint = it },
                        enabled = !isSubmitting,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = scheme.surfaceContainer,
                    )
                    ProtectPermissionToggleRow(
                        title = stringResource(R.string.viewer_protect_allow_copying_title),
                        checked = canExtract,
                        onCheckedChange = { canExtract = it },
                        enabled = !isSubmitting,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = scheme.surfaceContainer,
                    )
                    ProtectPermissionToggleRow(
                        title = stringResource(R.string.viewer_protect_allow_editing_title),
                        checked = canModify,
                        onCheckedChange = { canModify = it },
                        enabled = !isSubmitting,
                    )
                }
            }
        }

        SaveDestinationSection(
            saveAsCopy = saveAsCopy,
            onSaveAsCopyChange = { saveAsCopy = it },
            wrappedInCard = true,
            enabled = !isSubmitting,
        )
    }

    if (showRemovePasswordConfirm && onRemovePassword != null) {
        MattarAlertDialog(
            onDismissRequest = { showRemovePasswordConfirm = false },
            paneTitle = stringResource(R.string.viewer_protect_remove_password_title),
            title = { Text(stringResource(R.string.viewer_protect_remove_password_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.viewer_protect_remove_password_body)) },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = stringResource(R.string.components_remove),
                    onClick = {
                        showRemovePasswordConfirm = false
                        isUnlockingSubmission = true
                        if (dismissOnSubmit) onDismiss()
                        onRemovePassword()
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showRemovePasswordConfirm = false }) {
                    Text(stringResource(R.string.common_cancel), color = scheme.onSurfaceVariant)
                }
            },
        )
    }
}

@Composable
private fun ProtectPermissionToggleRow(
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
        leadingCheckbox = false,
        titleFontWeight = FontWeight.Medium,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    )
}

// =================================================================================================
// 7. DocumentMetadataSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentMetadataSheet(
    metadata: DocumentMetadata,
    onDismiss: () -> Unit,
    onSave: (DocumentMetadata) -> Unit,
    sizeBytes: Long? = null,
    pageCount: Int? = null,
    isEncrypted: Boolean = false,
) {
    var title by remember(metadata) { mutableStateOf(metadata.title) }
    var author by remember(metadata) { mutableStateOf(metadata.author) }
    var subject by remember(metadata) { mutableStateOf(metadata.subject) }
    var keywords by remember(metadata) { mutableStateOf(metadata.keywords) }
    var creator by remember(metadata) { mutableStateOf(metadata.creator) }

    val propertiesTitle = stringResource(R.string.viewer_document_properties_title)
    MattarActionSheetScaffold(
        title = propertiesTitle,
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(R.string.viewer_close_document_properties_cd),
        paneTitle = propertiesTitle,
        bodyVerticalArrangement = Arrangement.spacedBy(8.dp),
        footer = {
            MattarSheetPrimaryButton(
                onClick = {
                    onSave(
                        metadata.copy(
                            title = title,
                            author = author,
                            subject = subject,
                            keywords = keywords,
                        ),
                    )
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.viewer_metadata_save_details), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
            }
        },
    ) {
        if (sizeBytes != null || pageCount != null || isEncrypted) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val summaryParts = buildList {
                if (pageCount != null && pageCount > 0) add(com.mattar.app.model.pageLabel(context, pageCount))
                if (sizeBytes != null && sizeBytes >= 0L) add(com.mattar.app.model.formatBytes(sizeBytes))
                if (isEncrypted) add("Password protected")
            }
            if (summaryParts.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isEncrypted) {
                        Icon(
                            imageVector = MaterialSymbols.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = summaryParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        MattarOutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text(stringResource(R.string.viewer_metadata_title_label)) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )
        MattarOutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text(stringResource(R.string.viewer_metadata_author_label)) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )
        MattarOutlinedTextField(
            value = subject,
            onValueChange = { subject = it },
            label = { Text(stringResource(R.string.viewer_metadata_subject_label)) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )
        MattarOutlinedTextField(
            value = keywords,
            onValueChange = { keywords = it },
            label = { Text(stringResource(R.string.viewer_metadata_keywords_label)) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = sheetTextFieldColors,
            singleLine = true,
        )
    }
}

// =================================================================================================
// 8. FillAcroFormSheet
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FillAcroFormSheet(
    fields: List<AcroFormFieldInfo>,
    onDismiss: () -> Unit,
    onUpdateField: (String, String) -> Unit,
    onResetAllFields: (() -> Unit)? = null,
) {
    var selectedField by remember { mutableStateOf<AcroFormFieldInfo?>(null) }
    val hasMutableFields = remember(fields) { fields.any { it.isMutableNonSignature } }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_form_fields_title),
    ) {
        val formFieldsListState = rememberLazyListState()
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            MattarSheetHeader(
                title = stringResource(R.string.viewer_form_fields_title),
                subtitle = pluralStringResource(R.plurals.viewer_form_fields_count, fields.size, fields.size),
                onDismiss = onDismiss,
                closeContentDescription = stringResource(R.string.viewer_close_form_fields_cd),
                trailingAction = if (onResetAllFields != null && hasMutableFields) {
                    {
                        TextButton(
                            onClick = onResetAllFields,
                            modifier = Modifier.testTag("form_sheet_clear_all_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.viewer_menu_clear_form),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                } else {
                    null
                },
            )

            Spacer(Modifier.height(10.dp))

            if (fields.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.viewer_form_no_fillable_fields), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = formFieldsListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .alwaysVerticalStretchOverscroll {
                            formFieldsListState.canScrollForward || formFieldsListState.canScrollBackward
                        },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = fields,
                        key = { index, field -> "${field.fullyQualifiedName}_${field.pageIndex}_$index" },
                    ) { _, field ->
                        val isCheckbox = field.isCheckbox
                        val isChecked = isAcroFormCheckboxChecked(field.value)
                        val kindLabel = stringResource(field.fieldKind.labelRes())
                        val checkboxStateLabel = stringResource(
                            if (isChecked) R.string.form_field_checkbox_checked else R.string.form_field_checkbox_unchecked,
                        )
                        if (isCheckbox) {
                            MattarCheckboxSelectionRow(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    onUpdateField(field.fullyQualifiedName, if (checked) "Yes" else "Off")
                                },
                                leadingCheckbox = false,
                                shape = MaterialTheme.shapes.medium,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                contentPadding = PaddingValues(14.dp),
                                modifier = Modifier.testTag("form_checkbox_${field.fullyQualifiedName}"),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        field.partialName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        stringResource(R.string.viewer_form_kind_and_page, kindLabel, field.pageIndex + 1),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        checkboxStateLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .clickable(role = Role.Button) {
                                        selectedField = field
                                    }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        field.partialName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        stringResource(R.string.viewer_form_kind_and_page, kindLabel, field.pageIndex + 1),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (field.value.isNotBlank()) {
                                        Text(
                                            stringResource(R.string.viewer_form_value_prefix, field.value),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                Icon(MaterialSymbols.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    selectedField?.let { f ->
        QuickEditFormFieldDialog(
            field = f,
            onDismiss = { selectedField = null },
            onSave = { newVal ->
                onUpdateField(f.fullyQualifiedName, newVal)
                selectedField = null
            },
        )
    }
}

@StringRes
internal fun AcroFormFieldKind.labelRes(): Int = when (this) {
    AcroFormFieldKind.TEXT -> R.string.form_field_kind_text
    AcroFormFieldKind.DATE -> R.string.form_field_kind_date
    AcroFormFieldKind.CHECKBOX -> R.string.form_field_kind_checkbox
    AcroFormFieldKind.RADIO -> R.string.form_field_kind_radio
    AcroFormFieldKind.DROPDOWN -> R.string.form_field_kind_dropdown
    AcroFormFieldKind.LIST -> R.string.form_field_kind_list
    AcroFormFieldKind.SIGNATURE -> R.string.form_field_kind_signature
    AcroFormFieldKind.BUTTON -> R.string.form_field_kind_button
    AcroFormFieldKind.GENERIC -> R.string.form_field_kind_generic
}

// =================================================================================================
// 9. QuickEditFormFieldDialog
// =================================================================================================

internal fun isAcroFormCheckboxChecked(value: String?): Boolean {
    val trimmed = value?.trim() ?: return false
    return trimmed.equals("yes", ignoreCase = true) ||
        trimmed.equals("true", ignoreCase = true) ||
        trimmed.equals("on", ignoreCase = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickEditFormFieldDialog(
    field: AcroFormFieldInfo,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    fieldIndex: Int? = null,
    totalFields: Int = 0,
    onPrevField: ((String) -> Unit)? = null,
    onNextField: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val isCheckbox = field.isCheckbox
    val radioChoices = field.options.ifEmpty { field.exportValues }
    val isRadio = field.isRadio
    val isComboBox = field.isDropdown
    val isListBox = field.isList

    var value by remember(field.fullyQualifiedName) { mutableStateOf(field.value) }
    var isChecked by remember(field.fullyQualifiedName) {
        mutableStateOf(isAcroFormCheckboxChecked(field.value))
    }
    var selectedMulti by remember(field.fullyQualifiedName) {
        mutableStateOf(
            field.value.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
        )
    }
    var dropdownExpanded by remember(field.fullyQualifiedName) { mutableStateOf(false) }
    var showDatePicker by remember(field.fullyQualifiedName) { mutableStateOf(false) }

    fun currentOutputValue(): String = when {
        isCheckbox -> if (isChecked) "Yes" else "Off"
        isListBox && field.isMultiSelect -> selectedMulti.joinToString(", ")
        else -> value
    }

    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_form_edit_field_title),
        scrollable = true,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.viewer_form_edit_field_title), color = scheme.onSurface, fontWeight = FontWeight.Bold)
                    if (fieldIndex != null && totalFields > 1) {
                        Text(
                            text = stringResource(R.string.viewer_form_field_progress, fieldIndex + 1, totalFields),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                if (fieldIndex != null && totalFields > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onPrevField?.invoke(currentOutputValue()) },
                            enabled = onPrevField != null && fieldIndex > 0,
                            modifier = Modifier.testTag("form_field_prev"),
                        ) {
                            Icon(MaterialSymbols.ChevronLeft, contentDescription = stringResource(R.string.viewer_form_previous_field_cd))
                        }
                        IconButton(
                            onClick = { onNextField?.invoke(currentOutputValue()) },
                            enabled = onNextField != null && fieldIndex < totalFields - 1,
                            modifier = Modifier.testTag("form_field_next"),
                        ) {
                            Icon(MaterialSymbols.ChevronRight, contentDescription = stringResource(R.string.viewer_form_next_field_cd))
                        }
                    }
                }
            }
        },
        text = {
            Column {
                Text(
                    text = field.partialName.ifBlank { field.fullyQualifiedName },
                    color = scheme.primary,
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(8.dp))

                when {
                    isCheckbox -> {
                        MattarCheckboxSelectionRow(
                            checked = isChecked,
                            onCheckedChange = { isChecked = it },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        ) {
                            Text(
                                stringResource(
                                    if (isChecked) R.string.viewer_form_checkbox_checked_yes else R.string.viewer_form_checkbox_unchecked_no,
                                ),
                                color = scheme.onSurface,
                            )
                        }
                    }
                    isRadio -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            itemsIndexed(
                                items = radioChoices,
                                key = { index, opt -> "${opt}_$index" },
                            ) { _, opt ->
                                val selected = value.equals(opt, ignoreCase = true)
                                MattarSelectableOptionRow(
                                    selected = selected,
                                    onClick = { value = opt },
                                    role = Role.RadioButton,
                                    showRadioButton = true,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                                ) {
                                    Text(opt, color = scheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    isComboBox -> {
                        ExposedDropdownMenuBox(
                            expanded = dropdownExpanded,
                            onExpandedChange = { dropdownExpanded = !dropdownExpanded },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MattarOutlinedTextField(
                                value = value,
                                onValueChange = { if (field.isEditableCombo) value = it },
                                readOnly = !field.isEditableCombo,
                                label = { Text(stringResource(R.string.viewer_form_select_option)) },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(
                                        type = if (field.isEditableCombo) {
                                            ExposedDropdownMenuAnchorType.PrimaryEditable
                                        } else {
                                            ExposedDropdownMenuAnchorType.PrimaryNotEditable
                                        },
                                    ),
                                shape = MaterialTheme.shapes.medium,
                                colors = sheetTextFieldColors,
                                singleLine = true,
                            )
                            MattarExposedDropdownMenu(
                                expanded = dropdownExpanded,
                                onDismissRequest = { dropdownExpanded = false },
                            ) {
                                field.options.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option) },
                                        onClick = {
                                            value = option
                                            dropdownExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                    isListBox -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .then(if (!field.isMultiSelect) Modifier.selectableGroup() else Modifier),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            itemsIndexed(
                                items = field.options,
                                key = { index, option -> "${option}_$index" },
                            ) { _, option ->
                                val selected = if (field.isMultiSelect) option in selectedMulti else value == option
                                val rowBg = if (selected) scheme.primaryContainer else Color.Transparent
                                val rowContentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface
                                if (field.isMultiSelect) {
                                    MattarCheckboxSelectionRow(
                                        checked = selected,
                                        onCheckedChange = { checked ->
                                            selectedMulti = if (checked) selectedMulti + option else selectedMulti - option
                                        },
                                        shape = MaterialTheme.shapes.small,
                                        containerColor = rowBg,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    ) {
                                        Text(option, color = rowContentColor, style = MaterialTheme.typography.bodyMedium)
                                    }
                                } else {
                                    MattarSelectableOptionRow(
                                        selected = selected,
                                        onClick = { value = option },
                                        role = Role.RadioButton,
                                        showRadioButton = false,
                                        shape = MaterialTheme.shapes.small,
                                        containerColor = rowBg,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    ) {
                                        Text(option, color = rowContentColor, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        MattarOutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            label = {
                                Text(
                                    stringResource(
                                        if (field.isDateField) R.string.form_field_kind_date else R.string.viewer_form_field_value_label,
                                    ),
                                )
                            },
                            placeholder = field.dateFormatHint?.let { hint -> { Text(hint) } },
                            trailingIcon = if (field.isDateField) {
                                {
                                    IconButton(onClick = { showDatePicker = true }) {
                                        Icon(MaterialSymbols.DateRange, contentDescription = stringResource(R.string.viewer_form_pick_date_cd), tint = scheme.primary)
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = sheetTextFieldColors,
                            singleLine = !field.isDateField,
                            keyboardOptions = KeyboardOptions(
                                imeAction = if (onNextField != null && fieldIndex != null && fieldIndex < totalFields - 1) {
                                    ImeAction.Next
                                } else {
                                    ImeAction.Done
                                },
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { onNextField?.invoke(currentOutputValue()) },
                                onDone = {
                                    val out = currentOutputValue()
                                    onSave(out)
                                    onDismiss()
                                },
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val out = currentOutputValue()
                onSave(out)
                onDismiss()
            }) {
                Text(stringResource(R.string.common_save), color = scheme.primary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = scheme.onSurfaceVariant)
            }
        },
    )

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            value = formatFormDateMillis(millis, field.dateFormatHint)
                        }
                        showDatePicker = false
                    },
                ) {
                    Text(stringResource(R.string.common_ok), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

// =================================================================================================
// 11. RedactConfirmDialog
// =================================================================================================

@Composable
fun RedactConfirmDialog(
    pageNumber: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_redact_confirm_pane_title),
        scrollable = true,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.errorContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(MaterialSymbols.Security, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.viewer_redact_confirm_title, pageNumber), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Text(
                stringResource(
                    R.string.viewer_redact_confirm_body,
                    stringResource(R.string.redaction_document_warning),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            MattarDestructiveDialogButton(
                label = stringResource(R.string.tools_catalog_redact_title),
                onClick = {
                    onConfirm()
                    onDismiss()
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}
