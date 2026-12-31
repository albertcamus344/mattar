package com.mattar.app.features.create

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.ActionTile
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.SectionHeader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.springContainerClick
import com.mattar.app.designsystem.theme.groupSurface
import com.mattar.app.features.tools.ToolDocumentPickerCatalog
import com.mattar.app.features.tools.ToolsCatalog
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument

private data class QuickCreateAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

private val CreateContentMaxWidth = 760.dp

private enum class CreatePickerAction {
    Convert,
    Merge,
}

@Composable
fun CreateScreen(
    documents: List<PdfDocument>,
    onMakeCopy: (PdfDocument) -> Unit,
    onMergeDocuments: (List<PdfDocument>) -> Unit,
    onImportExternalUris: (List<Uri>, (List<PdfDocument>) -> Unit) -> Unit,
    onBlankPage: () -> Unit,
    onImages: (List<Uri>) -> Unit,
    onOpenScanner: () -> Unit,
    modifier: Modifier = Modifier,
    onConvertDocument: ((PdfDocument) -> Unit)? = null,
    onLaunchTool: ((String) -> Unit)? = null,
    onCreateTemplate: ((PageTemplate) -> Unit)? = null,
    onCreateTemplateWithOptions: ((PageTemplate, TemplateCreationOptions) -> Unit)? = null,
    defaultPageSize: String = "A4",
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
) {
    var activePicker by rememberSaveable { mutableStateOf<CreatePickerAction?>(null) }
    var pendingTemplateKey by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingTemplate = remember(pendingTemplateKey) {
        PageTemplate.entries.firstOrNull { it.key == pendingTemplateKey }
    }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        if (uris.isNotEmpty()) onImages(uris)
    }

    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8 }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .statusBarsPadding(),
    ) {
        MattarTopAppBar(
            title = "Create",
            isScrolled = isScrolled,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            val actionColumns = when {
                maxWidth >= 740.dp -> 4
                maxWidth >= 600.dp -> 3
                else -> 2
            }
            val templateColumns = if (maxWidth >= 600.dp) 3 else 2
            val contentWidthModifier = Modifier
                .widthIn(max = CreateContentMaxWidth)
                .fillMaxWidth()
            val convertTool = ToolsCatalog.find("convert")
            val imagesTool = ToolsCatalog.find("image_pdf")
            val mergeTool = ToolsCatalog.find("merge")
            val quickActions = listOf(
                QuickCreateAction(
                    icon = MaterialSymbols.DocumentScanner,
                    label = "Scan",
                    onClick = onOpenScanner,
                ),
                QuickCreateAction(
                    icon = convertTool?.icon ?: MaterialSymbols.SwapHoriz,
                    label = convertTool?.title ?: "Convert",
                    onClick = {
                        if (onLaunchTool != null) {
                            onLaunchTool("convert")
                        } else {
                            activePicker = CreatePickerAction.Convert
                        }
                    },
                ),
                QuickCreateAction(
                    icon = imagesTool?.icon ?: MaterialSymbols.Image,
                    label = imagesTool?.title ?: "Images",
                    onClick = {
                        if (onLaunchTool != null) {
                            onLaunchTool("image_pdf")
                        } else {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        }
                    },
                ),
                QuickCreateAction(
                    icon = mergeTool?.icon ?: MaterialSymbols.CallMerge,
                    label = mergeTool?.title ?: "Merge",
                    onClick = {
                        if (onLaunchTool != null) {
                            onLaunchTool("merge")
                        } else {
                            activePicker = CreatePickerAction.Merge
                        }
                    },
                ),
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .alwaysVerticalStretchOverscroll {
                        listState.canScrollForward || listState.canScrollBackward
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item {
                    Column(modifier = contentWidthModifier) {
                        Spacer(Modifier.height(6.dp))
                        SectionHeader(
                            title = "Quick actions",
                            grouped = true,
                            topPadding = 12.dp,
                            bottomPadding = 14.dp,
                        )
                    }
                }

                item {
                    Column(modifier = contentWidthModifier) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            quickActions.chunked(actionColumns).forEach { rowActions ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    rowActions.forEach { action ->
                                        ActionTile(
                                            icon = action.icon,
                                            label = action.label,
                                            modifier = Modifier.weight(1f),
                                            onClick = action.onClick,
                                        )
                                    }
                                    repeat(actionColumns - rowActions.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Column(modifier = contentWidthModifier) {
                        SectionHeader(
                            title = "Page templates",
                            grouped = true,
                            topPadding = 22.dp,
                            bottomPadding = 14.dp,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PageTemplate.entries.chunked(templateColumns).forEach { rowTemplates ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    rowTemplates.forEach { template ->
                                        PageTemplateTile(
                                            template = template,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                if (onCreateTemplateWithOptions != null || onCreateTemplate != null) {
                                                    pendingTemplateKey = template.key
                                                } else {
                                                    onBlankPage()
                                                }
                                            },
                                        )
                                    }
                                    repeat(templateColumns - rowTemplates.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(96.dp)) }
            }
        }
    }

    activePicker?.let { action ->
        val spec = ToolDocumentPickerCatalog.specFor(
            when (action) {
                CreatePickerAction.Convert -> "convert"
                CreatePickerAction.Merge -> "merge"
            },
        )
        DocumentPickerDialog(
            documents = documents,
            title = spec.title,
            multiSelect = spec.multiSelect,
            onDismiss = { activePicker = null },
            onImportExternalUris = onImportExternalUris,
            onConfirm = { selected ->
                val first = selected.firstOrNull() ?: return@DocumentPickerDialog
                activePicker = null
                when (action) {
                    CreatePickerAction.Convert -> onConvertDocument?.invoke(first) ?: onMakeCopy(first)
                    CreatePickerAction.Merge -> onMergeDocuments(selected)
                }
            },
        )
    }

    pendingTemplate?.let { chosenTemplate ->
        TemplateCreationSetupSheet(
            template = chosenTemplate,
            defaultPageSize = defaultPageSize,
            onConfirm = { options ->
                pendingTemplateKey = null
                if (onCreateTemplateWithOptions != null) {
                    onCreateTemplateWithOptions(chosenTemplate, options)
                } else {
                    onCreateTemplate?.invoke(chosenTemplate)
                }
            },
            onDismiss = { pendingTemplateKey = null },
        )
    }
}

@Composable
private fun PageTemplateTile(
    template: PageTemplate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val paperFill = if (isDark) scheme.surfaceContainer else scheme.surfaceContainerLowest
    val paperBorder = scheme.outlineVariant
    val patternColor = scheme.onSurfaceVariant

    Column(
        modifier = modifier
            .springContainerClick(
                shape = MaterialTheme.shapes.large,
                color = scheme.groupSurface,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("page_template_${template.key}")
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f),
        ) {
            PageTemplatePreviewCanvas(
                template = template,
                paperFill = paperFill,
                paperBorder = paperBorder,
                patternColor = patternColor,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            text = template.label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PageTemplatePreviewCanvas(
    template: PageTemplate,
    paperFill: Color,
    paperBorder: Color,
    patternColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 1.dp.toPx()
        val inset = strokeWidth * 0.5f + 1.dp.toPx()
        val paperLeft = inset
        val paperTop = inset
        val w = (size.width - inset * 2f).coerceAtLeast(1f)
        val h = (size.height - inset * 2f).coerceAtLeast(1f)
        val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())

        // Draw paper fill and crisp inset border inside canvas bounds so edges never clip.
        drawRoundRect(
            color = paperFill,
            topLeft = Offset(paperLeft, paperTop),
            size = Size(w, h),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = paperBorder,
            topLeft = Offset(paperLeft, paperTop),
            size = Size(w, h),
            cornerRadius = radius,
            style = Stroke(width = strokeWidth),
        )

        when (template) {
            PageTemplate.BLANK -> Unit
            PageTemplate.LINED -> {
                val padX = w * 0.10f
                val rows = 7
                val topY = paperTop + h * 0.16f
                val bottomY = paperTop + h * 0.86f
                val step = (bottomY - topY) / (rows - 1)
                val lineColor = patternColor.copy(alpha = 0.42f)
                for (i in 0 until rows) {
                    val y = topY + i * step
                    drawLine(
                        color = lineColor,
                        start = Offset(paperLeft + padX, y),
                        end = Offset(paperLeft + w - padX, y),
                        strokeWidth = strokeWidth,
                    )
                }
            }
            PageTemplate.GRID -> {
                val padX = w * 0.10f
                val padY = h * 0.08f
                val cols = 4
                val rows = 5
                val cellW = (w - padX * 2f) / cols
                val cellH = (h - padY * 2f) / rows
                val gridGap = w * 0.03f
                val lineColor = patternColor.copy(alpha = 0.45f)
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        drawRect(
                            color = lineColor,
                            topLeft = Offset(
                                paperLeft + padX + c * cellW + gridGap * 0.5f,
                                paperTop + padY + r * cellH + gridGap * 0.5f,
                            ),
                            size = Size(cellW - gridGap, cellH - gridGap),
                            style = Stroke(width = strokeWidth),
                        )
                    }
                }
            }
            PageTemplate.CORNELL -> {
                val padX = w * 0.10f
                val headerY = paperTop + h * 0.19f
                val summaryY = paperTop + h * 0.79f
                val cueX = paperLeft + w * 0.31f
                val lineColor = patternColor.copy(alpha = 0.55f)
                drawLine(lineColor, Offset(paperLeft + padX, headerY), Offset(paperLeft + w - padX, headerY), strokeWidth)
                drawLine(lineColor, Offset(paperLeft + padX, summaryY), Offset(paperLeft + w - padX, summaryY), strokeWidth)
                drawLine(lineColor, Offset(cueX, headerY), Offset(cueX, summaryY), strokeWidth)
            }
            PageTemplate.DOTTED -> {
                val cols = 4
                val rows = 6
                val padX = w * 0.18f
                val padY = h * 0.14f
                val stepX = (w - padX * 2f) / (cols - 1)
                val stepY = (h - padY * 2f) / (rows - 1)
                val dotColor = patternColor.copy(alpha = 0.55f)
                val dotRadius = 1.2.dp.toPx()
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        drawCircle(
                            color = dotColor,
                            radius = dotRadius,
                            center = Offset(paperLeft + padX + c * stepX, paperTop + padY + r * stepY),
                        )
                    }
                }
            }
            PageTemplate.CHECKLIST -> {
                val rows = 6
                val topY = paperTop + h * 0.12f
                val bottomY = paperTop + h * 0.82f
                val step = (bottomY - topY) / (rows - 1)
                val boxSize = w * 0.085f
                val boxLeft = paperLeft + w * 0.10f
                val lineStart = boxLeft + boxSize + w * 0.06f
                val lineEnd = paperLeft + w * 0.90f
                val boxColor = patternColor.copy(alpha = 0.58f)
                val lineColor = patternColor.copy(alpha = 0.40f)
                for (i in 0 until rows) {
                    val y = topY + i * step
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(boxLeft, y),
                        size = Size(boxSize, boxSize),
                        style = Stroke(width = strokeWidth),
                    )
                    drawLine(
                        color = lineColor,
                        start = Offset(lineStart, y + boxSize * 0.5f),
                        end = Offset(lineEnd, y + boxSize * 0.5f),
                        strokeWidth = strokeWidth,
                    )
                }
            }
        }
    }
}

data class TemplateCreationOptions(
    val pageSize: String = "A4",
    val isLandscape: Boolean = false,
    val pageCount: Int = 1,
    val title: String = "",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TemplateCreationSetupSheet(
    template: PageTemplate,
    defaultPageSize: String,
    onConfirm: (TemplateCreationOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var selectedPageSize by rememberSaveable(template.key, defaultPageSize) {
        mutableStateOf(if (defaultPageSize.equals("US Letter", ignoreCase = true)) "US Letter" else "A4")
    }
    var isLandscape by rememberSaveable(template.key) { mutableStateOf(false) }
    var pageCountText by rememberSaveable(template.key) { mutableStateOf("1") }
    var titleText by rememberSaveable(template.key) { mutableStateOf("") }
    val parsedPages = pageCountText.trim().toIntOrNull()?.coerceIn(1, 100) ?: 1

    com.mattar.app.designsystem.components.MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        scrollable = true,
        bottomPadding = 20.dp,
        paneTitle = "New ${template.label} document",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("template_setup_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            com.mattar.app.designsystem.components.MattarSheetHeader(
                title = "New ${template.label}",
                onDismiss = onDismiss,
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.create_paper_size),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                ConnectedButtonGroup(
                    options = listOf("A4", "US Letter"),
                    selectedIndex = if (selectedPageSize == "US Letter") 1 else 0,
                    onSelect = { idx -> selectedPageSize = if (idx == 1) "US Letter" else "A4" },
                    itemTestTag = { idx, _ -> if (idx == 1) "template_size_letter" else "template_size_a4" },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.create_orientation),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                ConnectedButtonGroup(
                    options = listOf("Portrait", "Landscape"),
                    selectedIndex = if (isLandscape) 1 else 0,
                    onSelect = { idx -> isLandscape = idx == 1 },
                    itemTestTag = { idx, _ -> if (idx == 1) "template_orient_landscape" else "template_orient_portrait" },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.editor_pages_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.FilledTonalIconButton(
                        onClick = { pageCountText = (parsedPages - 1).coerceAtLeast(1).toString() },
                        enabled = parsedPages > 1,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("template_pages_minus"),
                    ) {
                        Icon(
                            imageVector = com.mattar.app.designsystem.components.MaterialSymbols.Remove,
                            contentDescription = "Decrease pages",
                        )
                    }
                    com.mattar.app.designsystem.components.MattarOutlinedTextField(
                        value = pageCountText,
                        onValueChange = { next ->
                            if (next.all { it.isDigit() } && next.length <= 3) {
                                pageCountText = next
                            }
                        },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        ),
                        modifier = Modifier
                            .width(72.dp)
                            .testTag("template_pages_input"),
                    )
                    androidx.compose.material3.FilledTonalIconButton(
                        onClick = { pageCountText = (parsedPages + 1).coerceAtMost(100).toString() },
                        enabled = parsedPages < 100,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("template_pages_plus"),
                    ) {
                        Icon(
                            imageVector = com.mattar.app.designsystem.components.MaterialSymbols.Add,
                            contentDescription = "Increase pages",
                        )
                    }
                }
            }

            com.mattar.app.designsystem.components.MattarOutlinedTextField(
                value = titleText,
                onValueChange = { titleText = it },
                label = { Text(stringResource(R.string.create_document_title_label)) },
                placeholder = {
                    Text(
                        if (template == PageTemplate.BLANK) {
                            stringResource(R.string.create_untitled_placeholder)
                        } else {
                            stringResource(R.string.create_template_note_placeholder, template.label)
                        },
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("template_title_input"),
            )

            androidx.compose.material3.Button(
                onClick = {
                    onConfirm(
                        TemplateCreationOptions(
                            pageSize = selectedPageSize,
                            isLandscape = isLandscape,
                            pageCount = parsedPages,
                            title = titleText.trim(),
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("template_create_confirm"),
            ) {
                Text(stringResource(R.string.create_action), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
