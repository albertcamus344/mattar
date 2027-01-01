package com.mattar.app.features.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.designsystem.components.ActionTile
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarSegmentedCard
import com.mattar.app.designsystem.components.MattarSegmentedSection
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.SectionHeader
import com.mattar.app.designsystem.components.ToolRow
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.theme.segmentedGroupItemShape
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument

private val ToolsContentMaxWidth = 760.dp

internal data class ToolItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val category: String,
)

internal object ToolsCatalog {
    const val CATEGORY_PAGES = "Pages"
    const val CATEGORY_OPTIMIZE = "Optimize"
    const val CATEGORY_CONVERT = "Convert"
    const val CATEGORY_SECURITY = "Security"
    const val CATEGORY_SIGN = "Sign"

    val categories: List<String> = listOf(
        CATEGORY_PAGES,
        CATEGORY_OPTIMIZE,
        CATEGORY_CONVERT,
        CATEGORY_SECURITY,
        CATEGORY_SIGN,
    )

    val items: List<ToolItem>
        get() = listOf(
            // Category: Pages
            ToolItem(
                key = "organize",
                title = "Organize",
                subtitle = "Reorder, rotate, or delete pages",
                icon = MaterialSymbols.PageOrganizer,
                category = CATEGORY_PAGES,
            ),
            ToolItem(
                key = "crop",
                title = "Crop",
                subtitle = "Trim page margins",
                icon = MaterialSymbols.Crop,
                category = CATEGORY_PAGES,
            ),
            ToolItem(
                key = "merge",
                title = "Merge",
                subtitle = "Combine multiple PDFs",
                icon = MaterialSymbols.CallMerge,
                category = CATEGORY_PAGES,
            ),
            ToolItem(
                key = "split",
                title = "Split",
                subtitle = "Split by range or extract pages",
                icon = MaterialSymbols.CallSplit,
                category = CATEGORY_PAGES,
            ),
            // Category: Optimize
            ToolItem(
                key = "compress",
                title = "Compress",
                subtitle = "Reduce file size",
                icon = MaterialSymbols.Compress,
                category = CATEGORY_OPTIMIZE,
            ),
            // Category: Convert
            ToolItem(
                key = "convert",
                title = "Convert",
                subtitle = "Export Word, spreadsheet, text, or images",
                icon = MaterialSymbols.SwapHoriz,
                category = CATEGORY_CONVERT,
            ),
            ToolItem(
                key = "image_pdf",
                title = "Images",
                subtitle = "Turn photos into a PDF",
                icon = MaterialSymbols.Image,
                category = CATEGORY_CONVERT,
            ),
            ToolItem(
                key = "ocr",
                title = "Scan text",
                subtitle = "Extract text or make searchable",
                icon = MaterialSymbols.DocumentScanner,
                category = CATEGORY_CONVERT,
            ),
            // Category: Security
            ToolItem(
                key = "protect",
                title = "Protect",
                subtitle = "Lock with a password",
                icon = MaterialSymbols.Lock,
                category = CATEGORY_SECURITY,
            ),
            ToolItem(
                key = "unlock",
                title = "Unlock",
                subtitle = "Remove password protection",
                icon = MaterialSymbols.LockOpen,
                category = CATEGORY_SECURITY,
            ),
            ToolItem(
                key = "redact",
                title = "Redact",
                subtitle = "Permanently remove private text",
                icon = MaterialSymbols.InkEraser,
                category = CATEGORY_SECURITY,
            ),
            ToolItem(
                key = "watermark",
                title = "Watermark",
                subtitle = "Add stamps and page numbers",
                icon = MaterialSymbols.BrandingWatermark,
                category = CATEGORY_SECURITY,
            ),
            // Category: Sign
            ToolItem(
                key = "sign",
                title = "Sign",
                subtitle = "Fill forms and place signatures",
                icon = MaterialSymbols.InkPen,
                category = CATEGORY_SIGN,
            ),
            ToolItem(
                key = "digital_sign",
                title = "Digital certificate",
                subtitle = "Certify with a certificate file or device key",
                icon = MaterialSymbols.VerifiedUser,
                category = CATEGORY_SIGN,
            ),
        )

    fun find(key: String): ToolItem? = items.firstOrNull { it.key == key }
}

@Composable
fun ToolsScreen(
    modifier: Modifier = Modifier,
    vm: AppViewModel? = null,
    documents: List<PdfDocument> = emptyList(),
    onOpenDocumentWithMode: (PdfDocument, EditorMode) -> Unit = { _, _ -> },
    onMergeDocuments: ((List<PdfDocument>) -> Unit)? = null,
    onCompressDocument: ((PdfDocument) -> Unit)? = null,
    onSplitDocument: ((PdfDocument) -> Unit)? = null,
    onRedactDocument: ((PdfDocument) -> Unit)? = null,
    onTool: (String) -> Unit = {},
    onLaunchTool: ((String) -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    initialToolKey: String? = null,
    onConsumedInitialTool: () -> Unit = {},
) {
    var activePicker by rememberSaveable { mutableStateOf<String?>(null) }

    // Fallback local sheet host when ToolsScreen is rendered standalone (e.g. unit tests).
    val toolboxHostState = rememberToolboxSheetHostState(documents = documents)

    val allTools = remember { ToolsCatalog.items }

    fun handleToolClick(key: String) {
        if (onLaunchTool != null) {
            onLaunchTool(key)
            return
        }
        vm?.prefsStore?.recordToolUsed(key)
        when (key) {
            "image_pdf" -> toolboxHostState.openImagePdf()
            in ToolDocumentPickerCatalog.documentBackedToolKeys -> {
                activePicker = key
            }
            else -> onTool(key)
        }
    }

    LaunchedEffect(initialToolKey) {
        if (initialToolKey != null) {
            handleToolClick(initialToolKey)
            onConsumedInitialTool()
        }
    }

    val recentToolKeys = if (vm != null) {
        val state by vm.prefsStore.recentTools.collectAsStateWithLifecycle()
        state
    } else {
        emptyList()
    }

    val recentTools = remember(recentToolKeys, allTools) {
        recentToolKeys.mapNotNull { key -> allTools.firstOrNull { it.key == key } }.take(4)
    }

    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8 }
    }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.surfaceContainer)
            .statusBarsPadding(),
    ) {
        MattarTopAppBar(
            title = "Tools",
            isScrolled = isScrolled,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            val recentColumns = when {
                maxWidth >= 740.dp -> 4
                maxWidth >= 600.dp -> 3
                else -> 2
            }
            val contentWidthModifier = Modifier
                .widthIn(max = ToolsContentMaxWidth)
                .fillMaxWidth()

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
                    Spacer(Modifier.height(6.dp))
                }

                // "Recently used" section — only appears when tools have actually been used
                if (recentTools.isNotEmpty()) {
                    item(key = "section_recent_tools") {
                        Column(
                            modifier = contentWidthModifier
                                .animateItem(
                                    fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                    placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                    fadeOutSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                ),
                        ) {
                            SectionHeader(
                                title = "Recently used",
                                grouped = true,
                                topPadding = 8.dp,
                                bottomPadding = 12.dp,
                            )
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                recentTools.chunked(recentColumns).forEach { rowTools ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        rowTools.forEach { tool ->
                                            ActionTile(
                                                icon = tool.icon,
                                                label = tool.title,
                                                modifier = Modifier.weight(1f),
                                                onClick = { handleToolClick(tool.key) },
                                            )
                                        }
                                        repeat(recentColumns - rowTools.size) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                }

                // Categorized tools in unified segmented cards
                ToolsCatalog.categories.forEach { cat ->
                    val toolsInCat = allTools.filter { it.category == cat }
                    if (toolsInCat.isNotEmpty()) {
                        item(key = "section_$cat") {
                            Column(
                                modifier = contentWidthModifier
                                    .animateItem(
                                        fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                        placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        fadeOutSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                    ),
                            ) {
                                MattarSegmentedSection(title = cat) {
                                    toolsInCat.forEachIndexed { idx, tool ->
                                        val itemShape = segmentedGroupItemShape(
                                            index = idx,
                                            count = toolsInCat.size,
                                        )
                                        MattarSegmentedCard(
                                            index = idx,
                                            count = toolsInCat.size,
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                        ) {
                                            ToolRow(
                                                icon = tool.icon,
                                                title = tool.title,
                                                subtitle = tool.subtitle,
                                                grouped = true,
                                                shape = itemShape,
                                                onClick = { handleToolClick(tool.key) },
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(96.dp)) }
            }
        }
    }

    if (onLaunchTool == null) {
        // Fallback local picker & sheet host when ToolsScreen is rendered standalone.
        ToolDocumentPickerHost(
            activeToolKey = activePicker,
            onDismiss = { activePicker = null },
            toolboxHostState = toolboxHostState,
            vm = vm,
            documents = documents,
            onOpenDocumentWithMode = onOpenDocumentWithMode,
            onMergeDocuments = onMergeDocuments,
            onCompressDocument = onCompressDocument,
            onSplitDocument = onSplitDocument,
            onRedactDocument = onRedactDocument,
        )

        ToolboxSheetHost(
            state = toolboxHostState,
            vm = vm,
            documents = documents,
            onOpenDocumentWithMode = onOpenDocumentWithMode,
            onCompressCompleted = { onOpenDocumentWithMode(it, EditorMode.Read) },
            onProtectCompleted = { onOpenDocumentWithMode(it, EditorMode.Read) },
        )
    }
}
