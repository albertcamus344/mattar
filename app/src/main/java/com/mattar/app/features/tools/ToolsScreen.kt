package com.mattar.app.features.tools

import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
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
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
    val icon: ImageVector,
    @param:StringRes val categoryRes: Int,
)

internal object ToolsCatalog {
    @StringRes val CATEGORY_PAGES_RES: Int = R.string.tools_category_pages

    @StringRes val CATEGORY_CONVERT_RES: Int = R.string.tools_category_convert

    @StringRes val CATEGORY_SECURITY_RES: Int = R.string.tools_category_security

    @StringRes val CATEGORY_SIGN_RES: Int = R.string.tools_category_sign

    val categories: List<Int> = listOf(
        CATEGORY_PAGES_RES,
        CATEGORY_CONVERT_RES,
        CATEGORY_SECURITY_RES,
        CATEGORY_SIGN_RES,
    )

    val items: List<ToolItem>
        get() = listOf(
            // Category: Pages
            ToolItem(
                key = "organize",
                titleRes = R.string.tools_catalog_organize_title,
                subtitleRes = R.string.tools_catalog_organize_subtitle,
                icon = MaterialSymbols.PageOrganizer,
                categoryRes = CATEGORY_PAGES_RES,
            ),
            ToolItem(
                key = "crop",
                titleRes = R.string.tools_catalog_crop_title,
                subtitleRes = R.string.tools_catalog_crop_subtitle,
                icon = MaterialSymbols.Crop,
                categoryRes = CATEGORY_PAGES_RES,
            ),
            ToolItem(
                key = "merge",
                titleRes = R.string.tools_catalog_merge_title,
                subtitleRes = R.string.tools_catalog_merge_subtitle,
                icon = MaterialSymbols.CallMerge,
                categoryRes = CATEGORY_PAGES_RES,
            ),
            ToolItem(
                key = "split",
                titleRes = R.string.tools_catalog_split_title,
                subtitleRes = R.string.tools_catalog_split_subtitle,
                icon = MaterialSymbols.CallSplit,
                categoryRes = CATEGORY_PAGES_RES,
            ),
            ToolItem(
                key = "compress",
                titleRes = R.string.tools_catalog_compress_title,
                subtitleRes = R.string.tools_catalog_compress_subtitle,
                icon = MaterialSymbols.Compress,
                categoryRes = CATEGORY_PAGES_RES,
            ),
            // Category: Convert
            ToolItem(
                key = "convert",
                titleRes = R.string.tools_catalog_convert_title,
                subtitleRes = R.string.tools_catalog_convert_subtitle,
                icon = MaterialSymbols.SwapHoriz,
                categoryRes = CATEGORY_CONVERT_RES,
            ),
            ToolItem(
                key = "ocr",
                titleRes = R.string.tools_catalog_ocr_title,
                subtitleRes = R.string.tools_catalog_ocr_subtitle,
                icon = MaterialSymbols.DocumentScanner,
                categoryRes = CATEGORY_CONVERT_RES,
            ),
            ToolItem(
                key = "image_pdf",
                titleRes = R.string.tools_catalog_image_pdf_title,
                subtitleRes = R.string.tools_catalog_image_pdf_subtitle,
                icon = MaterialSymbols.PhotoLibrary,
                categoryRes = CATEGORY_CONVERT_RES,
            ),
            // Category: Security
            ToolItem(
                key = "protect",
                titleRes = R.string.tools_catalog_protect_title,
                subtitleRes = R.string.tools_catalog_protect_subtitle,
                icon = MaterialSymbols.Lock,
                categoryRes = CATEGORY_SECURITY_RES,
            ),
            ToolItem(
                key = "unlock",
                titleRes = R.string.tools_catalog_unlock_title,
                subtitleRes = R.string.tools_catalog_unlock_subtitle,
                icon = MaterialSymbols.LockOpen,
                categoryRes = CATEGORY_SECURITY_RES,
            ),
            ToolItem(
                key = "redact",
                titleRes = R.string.tools_catalog_redact_title,
                subtitleRes = R.string.tools_catalog_redact_subtitle,
                icon = MaterialSymbols.InkEraser,
                categoryRes = CATEGORY_SECURITY_RES,
            ),
            ToolItem(
                key = "watermark",
                titleRes = R.string.tools_catalog_watermark_title,
                subtitleRes = R.string.tools_catalog_watermark_subtitle,
                icon = MaterialSymbols.BrandingWatermark,
                categoryRes = CATEGORY_SECURITY_RES,
            ),
            // Category: Sign
            ToolItem(
                key = "sign",
                titleRes = R.string.tools_catalog_sign_title,
                subtitleRes = R.string.tools_catalog_sign_subtitle,
                icon = MaterialSymbols.InkPen,
                categoryRes = CATEGORY_SIGN_RES,
            ),
            ToolItem(
                key = "digital_sign",
                titleRes = R.string.tools_catalog_digital_sign_title,
                subtitleRes = R.string.tools_catalog_digital_sign_subtitle,
                icon = MaterialSymbols.VerifiedUser,
                categoryRes = CATEGORY_SIGN_RES,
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
            title = stringResource(R.string.tools_screen_title),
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
                                title = stringResource(R.string.tools_recently_used),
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
                                                label = stringResource(tool.titleRes),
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
                ToolsCatalog.categories.forEach { catRes ->
                    val toolsInCat = allTools.filter { it.categoryRes == catRes }
                    if (toolsInCat.isNotEmpty()) {
                        item(key = "section_$catRes") {
                            Column(
                                modifier = contentWidthModifier
                                    .animateItem(
                                        fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                        placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        fadeOutSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                                    ),
                            ) {
                                MattarSegmentedSection(title = stringResource(catRes)) {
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
                                                title = stringResource(tool.titleRes),
                                                subtitle = stringResource(tool.subtitleRes),
                                                grouped = true,
                                                showChevron = false,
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
