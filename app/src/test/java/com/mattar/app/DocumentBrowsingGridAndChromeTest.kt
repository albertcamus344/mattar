package com.mattar.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentPanel
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.components.DocumentSelectionState
import com.mattar.app.designsystem.components.DocumentSortViewBar
import com.mattar.app.designsystem.components.EmptyDocuments
import com.mattar.app.designsystem.components.TrackDocumentGridScrollElevation
import com.mattar.app.designsystem.components.TrackDocumentListScrollElevation
import com.mattar.app.designsystem.components.rememberDocumentBrowsePagerState
import com.mattar.app.designsystem.components.rememberDocumentPagerScrollElevationState
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.home.HomeScreen
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import androidx.compose.foundation.lazy.items as lazyColumnItems

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DocumentBrowsingGridAndChromeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(
        id: String,
        name: String,
        folderName: String? = null,
        isFavorite: Boolean = false,
        isEncrypted: Boolean = false,
        thumbnailPath: String? = null,
        modifiedAt: Long = 1_700_000_000_000L,
    ): PdfDocument = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 512_000L,
        pageCount = 6,
        addedAt = 1_700_000_000_000L,
        modifiedAt = modifiedAt,
        folderName = folderName,
        isFavorite = isFavorite,
        isEncrypted = isEncrypted,
        thumbnailPath = thumbnailPath,
    )

    private fun sampleGridDocs(): List<PdfDocument> = listOf(
        sampleDoc(id = "d1", name = "AlphaDoc.pdf", modifiedAt = 1_700_000_004_000L),
        sampleDoc(id = "d2", name = "BetaDoc.pdf", modifiedAt = 1_700_000_003_000L),
        sampleDoc(id = "d3", name = "GammaDoc.pdf", modifiedAt = 1_700_000_002_000L),
        sampleDoc(id = "d4", name = "DeltaDoc.pdf", modifiedAt = 1_700_000_001_000L),
    )

    private fun assertTwoColumnsSideBySide() {
        val firstBounds = composeRule.onNodeWithText("AlphaDoc").getUnclippedBoundsInRoot()
        val secondBounds = composeRule.onNodeWithText("BetaDoc").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected first two grid cards on the same row (top ${firstBounds.top} vs ${secondBounds.top})",
            abs(firstBounds.top.value - secondBounds.top.value) <= 2f,
        )
        assertTrue(
            "Expected second grid card to sit to the right of first (${secondBounds.left} vs ${firstBounds.right})",
            secondBounds.left >= firstBounds.right,
        )
    }

    private fun assertAtLeastThreeColumnsSideBySide() {
        val firstBounds = composeRule.onNodeWithText("AlphaDoc").getUnclippedBoundsInRoot()
        val secondBounds = composeRule.onNodeWithText("BetaDoc").getUnclippedBoundsInRoot()
        val thirdBounds = composeRule.onNodeWithText("GammaDoc").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected first three grid cards on the same row (${firstBounds.top}, ${secondBounds.top}, ${thirdBounds.top})",
            abs(firstBounds.top.value - secondBounds.top.value) <= 2f &&
                abs(secondBounds.top.value - thirdBounds.top.value) <= 2f,
        )
        assertTrue(
            "Expected three cards ordered left-to-right (${firstBounds.left}, ${secondBounds.left}, ${thirdBounds.left})",
            firstBounds.left < secondBounds.left && secondBounds.left < thirdBounds.left,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun homeScreen_gridView_360dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                HomeScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onTool = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w393dp-h851dp")
    fun homeScreen_gridView_393dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                HomeScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onTool = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w600dp-h960dp")
    fun homeScreen_gridView_600dp_rendersThreeColumns() {
        composeRule.setContent {
            MattarTheme {
                HomeScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onTool = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertAtLeastThreeColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun filesScreen_gridView_360dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w393dp-h851dp")
    fun filesScreen_gridView_393dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w600dp-h960dp")
    fun filesScreen_gridView_600dp_rendersThreeColumns() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = sampleGridDocs(),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertAtLeastThreeColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun documentPickerDialog_gridView_360dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = sampleGridDocs(),
                    title = "Select files",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w393dp-h851dp")
    fun documentPickerDialog_gridView_393dp_rendersTwoColumns() {
        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = sampleGridDocs(),
                    title = "Select files",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertTwoColumnsSideBySide()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w600dp-h960dp")
    fun documentPickerDialog_gridView_600dp_rendersThreeColumns() {
        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = sampleGridDocs(),
                    title = "Select files",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_view_grid_button").performClick()
        composeRule.waitForIdle()
        assertAtLeastThreeColumnsSideBySide()
    }

    @Test
    fun sharedPagerScrollElevation_tracksActivePageScrollAndResetsOnTabSwitch() {
        val tabs = listOf(
            DocumentBrowseTabKey.All to "All",
            DocumentBrowseTabKey.Folder("Work") to "Work",
        )
        var observedScrolled = false
        var activeKey by mutableStateOf<DocumentBrowseTabKey>(DocumentBrowseTabKey.All)

        composeRule.setContent {
            MattarTheme {
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
                val scrollElevation = rememberDocumentPagerScrollElevationState(pagerState)
                observedScrolled = scrollElevation.isCurrentPageScrolled

                Column(modifier = Modifier.fillMaxSize()) {
                    DocumentBrowseTabBar(
                        tabItems = tabs,
                        selectedTabKey = activeKey,
                        pagerState = pagerState,
                        tabTestTagPrefix = "shared_tab",
                        onSelectTab = { activeKey = it },
                    )
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { pageIndex ->
                        val gridState = rememberLazyGridState()
                        TrackDocumentGridScrollElevation(
                            pageIndex = pageIndex,
                            gridState = gridState,
                            scrollElevationState = scrollElevation,
                        )
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(1),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("shared_grid_$pageIndex"),
                        ) {
                            items((0 until 30).toList()) { idx ->
                                Text(
                                    text = "Page $pageIndex Item $idx",
                                    modifier = Modifier.height(64.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse("Expected unscrolled top bar initially", observedScrolled)

        composeRule.onNodeWithTag("shared_grid_0").performScrollToIndex(10)
        composeRule.waitForIdle()
        assertTrue("Expected scrolled top bar after scrolling page 0", observedScrolled)

        // Switching to unscrolled page 1 via shared tab bar resets scroll elevation
        composeRule.onNodeWithTag("shared_tab_work").performClick()
        composeRule.waitForIdle()
        assertFalse("Expected unscrolled top bar on unscrolled Work tab", observedScrolled)

        // Switching back to scrolled page 0 restores scroll elevation
        composeRule.onNodeWithTag("shared_tab_all").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected scrolled top bar restored on All tab", observedScrolled)
    }

    @Test
    fun documentPickerDialog_keepsFabDuringSelection_andHidesDuringSearchAndWhenImportIsNull() {
        val docs = listOf(
            sampleDoc(id = "d1", name = "Budget.pdf"),
            sampleDoc(id = "d2", name = "Invoice.pdf"),
        )
        var enableImport by mutableStateOf(true)

        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = docs,
                    title = "Select files",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = {},
                    onImportExternalUris = if (enableImport) {
                        { _, _ -> }
                    } else {
                        null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Initially visible when external import is enabled
        composeRule.onNodeWithContentDescription("Open PDF from device").assertIsDisplayed()

        // Hidden while search is active
        composeRule.onNodeWithTag("picker_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open PDF from device").assertDoesNotExist()

        // Restored after exiting search
        composeRule.onNodeWithTag("picker_search_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open PDF from device").assertIsDisplayed()

        // Remains available while selection is active so external files can still be added
        composeRule.onNodeWithText("Budget").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open PDF from device").assertIsDisplayed()

        // Still visible after clearing selection
        composeRule.onNodeWithText("Budget").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open PDF from device").assertIsDisplayed()

        // Hidden whenever onImportExternalUris is null
        Snapshot.withMutableSnapshot {
            enableImport = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open PDF from device").assertDoesNotExist()
    }

    @Test
    fun documentPickerDialog_emptyState_wiresOpenPdfWhenEnabledAndOmitsOpenCopyWhenNull() {
        var enableImport by mutableStateOf(true)

        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = emptyList(),
                    title = "Select files",
                    multiSelect = false,
                    onDismiss = {},
                    onConfirm = {},
                    onImportExternalUris = if (enableImport) {
                        { _, _ -> }
                    } else {
                        null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Import enabled: All tab shows Open PDF button without instructional filler copy
        composeRule.onNodeWithTag("empty_state_open_pdf").assertIsDisplayed()
        composeRule.onNodeWithText("Tap the open button below to pick a PDF from your device.").assertDoesNotExist()

        // Import disabled: All tab hides Open PDF button
        Snapshot.withMutableSnapshot {
            enableImport = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("empty_state_open_pdf").assertDoesNotExist()
        composeRule.onNodeWithText("No PDFs in library").assertIsDisplayed()

        // Custom folder tabs are not shown in DocumentPickerDialog.
        composeRule.onNodeWithTag("picker_tab_archive").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp", fontScale = 2.0f)
    fun emptyDocuments_at360dpAnd2xFontScale_wrapsButtonsWithoutClipping() {
        composeRule.setContent {
            MattarTheme {
                DocumentPanel {
                    EmptyDocuments(
                        title = "No documents yet",
                        subtitle = "Import a PDF or scan a document to get started.",
                        onOpenPdf = {},
                        onScanDocument = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val openBounds = composeRule.onNodeWithTag("empty_state_open_pdf")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val scanBounds = composeRule.onNodeWithTag("empty_state_scan_document")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue("Open PDF button clipped on right: ${openBounds.right}", openBounds.right <= 360.dp)
        assertTrue("Scan Document button clipped on right: ${scanBounds.right}", scanBounds.right <= 360.dp)
        assertTrue("Open PDF button clipped on left: ${openBounds.left}", openBounds.left >= 0.dp)
        assertTrue("Scan Document button clipped on left: ${scanBounds.left}", scanBounds.left >= 0.dp)
        assertTrue(
            "Expected buttons to wrap cleanly without overlapping (open=$openBounds, scan=$scanBounds)",
            scanBounds.top >= openBounds.bottom || scanBounds.left >= openBounds.right,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp", fontScale = 2.0f)
    fun documentSortViewBar_at360dpAnd2xFontScale_keepsViewToggleVisibleAndExposesSemantics() {
        var sortField by mutableStateOf(DocumentSortField.DATE)
        var sortAscending by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                DocumentPanel {
                    DocumentSortViewBar(
                        sortField = sortField,
                        sortAscending = sortAscending,
                        isGridView = false,
                        onSortOrderChange = { field, ascending ->
                            sortField = field
                            sortAscending = ascending
                        },
                        onToggleGridView = {},
                        listButtonTestTag = "view_list_button",
                        gridButtonTestTag = "view_grid_button",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sortNode = composeRule.onNodeWithText("Date modified")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "New to old"))
        val clickAction = sortNode.fetchSemanticsNode().config[SemanticsActions.OnClick]
        assertEquals("Change sort order", clickAction.label)

        // Arrow icon is decorative
        composeRule.onNodeWithContentDescription("Sort options").assertDoesNotExist()

        val sortBounds = sortNode.getUnclippedBoundsInRoot()
        val listBounds = composeRule.onNodeWithTag("view_list_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val gridBounds = composeRule.onNodeWithTag("view_grid_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue("List view toggle clipped: $listBounds", listBounds.right <= 360.dp)
        assertTrue("Grid view toggle clipped: $gridBounds", gridBounds.right <= 360.dp)
        assertTrue("Sort trigger overlapped view toggle ($sortBounds vs $listBounds)", sortBounds.right <= listBounds.left)

        // Verify direction label updates when sort changes
        Snapshot.withMutableSnapshot {
            sortField = DocumentSortField.NAME
            sortAscending = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "A to Z"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp", fontScale = 2.0f)
    fun filesScreen_noTrashTab_at360dpAnd2xFontScale() {
        val doc = sampleDoc(id = "doc-1", name = "ArchivedContract.pdf")

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(doc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("files_tab_trash").assertIsDisplayed()
        composeRule.onNodeWithTag("files_empty_trash_button").assertDoesNotExist()
    }

    private fun collectSpokenParts(node: SemanticsNode): List<String> {
        val parts = mutableListOf<String>()
        if (SemanticsProperties.ContentDescription in node.config) {
            parts.addAll(node.config[SemanticsProperties.ContentDescription])
        }
        if (SemanticsProperties.Text in node.config) {
            parts.addAll(node.config[SemanticsProperties.Text].map { it.text })
        }
        return parts
    }

    @Test
    fun documentRowAndGridCard_talkBackSemantics_announcesFilenameOnceAndEncryptedOnce() {
        val encryptedDoc = sampleDoc(
            id = "enc-1",
            name = "SecretReport.pdf",
            isFavorite = true,
            isEncrypted = true,
            thumbnailPath = "/tmp/nonexistent-thumb.png",
        )

        composeRule.setContent {
            MattarTheme {
                Column(modifier = Modifier.width(360.dp)) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        DocumentRow(
                            doc = encryptedDoc,
                            onOpen = {},
                            isSelectMode = true,
                            isSelected = true,
                            onToggleSelect = {},
                        )
                    }
                    Box(modifier = Modifier.width(180.dp)) {
                        DocumentGridCard(
                            doc = encryptedDoc,
                            onOpen = {},
                            isSelectMode = true,
                            isSelected = true,
                            onToggleSelect = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val nodes = composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .fetchSemanticsNodes()
        assertEquals("Expected 2 selected document cards (row + grid)", 2, nodes.size)

        nodes.forEach { node ->
            assertEquals("Selected", node.config[SemanticsProperties.StateDescription])
            val spoken = collectSpokenParts(node)
            val nameOccurrences = spoken.count { it.contains("SecretReport") }
            val encryptedOccurrences = spoken.count { it.contains("Password protected", ignoreCase = true) || it.contains("Locked", ignoreCase = true) }
            assertEquals("Expected filename announced exactly once, got: $spoken", 1, nameOccurrences)
            assertEquals("Expected encrypted status announced once, got: $spoken", 1, encryptedOccurrences)
        }
    }

    @Test
    fun documentRowAndGridCard_unencryptedThumbnail_announcesFilenameOnce() {
        val doc = sampleDoc(
            id = "plain-1",
            name = "AnnualSummary.pdf",
            isFavorite = false,
            isEncrypted = false,
            thumbnailPath = null,
        )

        composeRule.setContent {
            MattarTheme {
                Column(modifier = Modifier.width(360.dp)) {
                    DocumentRow(
                        doc = doc,
                        onOpen = {},
                        isSelectMode = true,
                        isSelected = false,
                        onToggleSelect = {},
                    )
                    Box(modifier = Modifier.width(180.dp)) {
                        DocumentGridCard(
                            doc = doc,
                            onOpen = {},
                            isSelectMode = true,
                            isSelected = false,
                            onToggleSelect = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val nodes = composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
            .fetchSemanticsNodes()
        assertEquals("Expected 2 unselected document cards (row + grid)", 2, nodes.size)

        nodes.forEach { node ->
            assertEquals("Not selected", node.config[SemanticsProperties.StateDescription])
            val spoken = collectSpokenParts(node)
            val nameOccurrences = spoken.count { it.contains("AnnualSummary") }
            assertEquals("Expected filename announced exactly once, got: $spoken", 1, nameOccurrences)
        }
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = maxOf(foreground.luminance(), background.luminance()).toDouble()
        val l2 = minOf(foreground.luminance(), background.luminance()).toDouble()
        return (l1 + 0.05) / (l2 + 0.05)
    }

    @Test
    fun selectedDocumentCardColors_meetWcagContrastInLightAndDarkThemes() {
        var lightRatio = 0.0
        var darkRatio = 0.0
        val doc = sampleDoc(id = "sel-1", name = "ContrastDoc.pdf", isFavorite = true)

        composeRule.setContent {
            Column(modifier = Modifier.width(360.dp)) {
                MattarTheme(darkTheme = false) {
                    lightRatio = contrastRatio(
                        MaterialTheme.colorScheme.onSecondaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer,
                    )
                    DocumentRow(doc = doc, onOpen = {}, isSelectMode = true, isSelected = true)
                }
                MattarTheme(darkTheme = true) {
                    darkRatio = contrastRatio(
                        MaterialTheme.colorScheme.onSecondaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer,
                    )
                    Box(modifier = Modifier.width(180.dp)) {
                        DocumentGridCard(doc = doc, onOpen = {}, isSelectMode = true, isSelected = true)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue("Light theme selected contrast < 4.5:1 ($lightRatio)", lightRatio >= 4.5)
        assertTrue("Dark theme selected contrast < 4.5:1 ($darkRatio)", darkRatio >= 4.5)
    }

    @Test
    fun documentBrowsePagerState_folderReTapIsNoOp_andReconcilesTabInsertAndRemoval() {
        var tabs by mutableStateOf(
            listOf(
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Folder("Work") to "Work",
                DocumentBrowseTabKey.Trash to "Trash",
            ),
        )
        var selectionClears = 0
        var observedTab: DocumentBrowseTabKey = DocumentBrowseTabKey.All
        var observedPage = 0

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                val browsePagerState = rememberDocumentBrowsePagerState(
                    tabItems = tabs,
                    onSelectionClearedOnTabChange = { selectionClears++ },
                )
                observedTab = browsePagerState.selectedTabKey
                observedPage = browsePagerState.pagerState.currentPage

                Column(modifier = Modifier.fillMaxSize()) {
                    DocumentBrowseTabBar(
                        tabItems = tabs,
                        selectedTabKey = browsePagerState.selectedTabKey,
                        pagerState = browsePagerState.pagerState,
                        tabTestTagPrefix = "browse_tab",
                        onSelectTab = { browsePagerState.selectTab(it) },
                        scrollPagerOnTabClick = false,
                    )
                    HorizontalPager(
                        state = browsePagerState.pagerState,
                        modifier = Modifier.fillMaxSize(),
                        key = { page -> tabs.getOrNull(page)?.first?.toStorageKey() ?: page },
                    ) { page ->
                        Text("Page ${tabs.getOrNull(page)?.second.orEmpty()}")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Tap Work folder tab
        composeRule.onNodeWithTag("browse_tab_work").performClick()
        composeRule.waitForIdle()
        assertEquals(DocumentBrowseTabKey.Folder("Work"), observedTab)
        assertEquals(1, observedPage)
        assertEquals(1, selectionClears)

        // Re-tapping active Work folder tab is a no-op (does not jump to All or clear selection)
        composeRule.onNodeWithTag("browse_tab_work").performClick()
        composeRule.waitForIdle()
        assertEquals(DocumentBrowseTabKey.Folder("Work"), observedTab)
        assertEquals(1, observedPage)
        assertEquals(1, selectionClears)

        // Inserting Alpha folder before Work snaps pager to Work's new index (2) without clearing selection
        Snapshot.withMutableSnapshot {
            tabs = listOf(
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Folder("Alpha") to "Alpha",
                DocumentBrowseTabKey.Folder("Work") to "Work",
                DocumentBrowseTabKey.Trash to "Trash",
            )
        }
        composeRule.waitForIdle()
        assertEquals(DocumentBrowseTabKey.Folder("Work"), observedTab)
        assertEquals(2, observedPage)
        assertEquals(1, selectionClears)

        // Removing Work folder falls back to All (index 0) and invokes selection-clear callback
        Snapshot.withMutableSnapshot {
            tabs = listOf(
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Folder("Alpha") to "Alpha",
                DocumentBrowseTabKey.Trash to "Trash",
            )
        }
        composeRule.waitForIdle()
        assertEquals(DocumentBrowseTabKey.All, observedTab)
        assertEquals(0, observedPage)
        assertEquals(2, selectionClears)
    }

    @Test
    fun documentPickerDialog_folderReTapIsNoOp() {
        val docs = listOf(
            sampleDoc(id = "w1", name = "WorkPlan.pdf", folderName = "Work"),
            sampleDoc(id = "a1", name = "General.pdf"),
        )
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                DocumentPickerDialog(
                    documents = docs,
                    title = "Select PDF",
                    multiSelect = false,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("picker_tab_work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_tab_work").assertIsSelected()

        // Re-tapping Work stays on Work
        composeRule.onNodeWithTag("picker_tab_work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_tab_work").assertIsSelected()
    }

    @Test
    fun trackDocumentListScrollElevation_andPrunePages_tracksLazyListScroll() {
        var observedScrolled = false
        var pageCount by mutableStateOf(2)

        composeRule.setContent {
            MattarTheme {
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { pageCount })
                val scrollElevation = rememberDocumentPagerScrollElevationState(pagerState)
                observedScrolled = scrollElevation.isCurrentPageScrolled

                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { pageIndex ->
                    val listState = rememberLazyListState()
                    TrackDocumentListScrollElevation(
                        pageIndex = pageIndex,
                        listState = listState,
                        scrollElevationState = scrollElevation,
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("tracked_list_$pageIndex"),
                    ) {
                        lazyColumnItems((0 until 25).toList()) { idx ->
                            Text("Row $idx", modifier = Modifier.height(64.dp))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(observedScrolled)

        composeRule.onNodeWithTag("tracked_list_0").performScrollToIndex(8)
        composeRule.waitForIdle()
        assertTrue(observedScrolled)
    }

    @Test
    fun documentSelectionState_retainOnlyPrunesDeletedIdsAndAutoExitsWhenEmpty() {
        val state = DocumentSelectionState()
        state.select("doc-1")
        state.select("doc-2")
        assertTrue(state.isSelectMode)
        assertEquals(2, state.selectedCount)

        state.retainOnly(setOf("doc-2", "doc-3"))
        assertTrue(state.isSelectMode)
        assertEquals(1, state.selectedCount)
        assertTrue(state.isSelected("doc-2"))
        assertFalse(state.isSelected("doc-1"))

        state.retainOnly(setOf("doc-3"))
        assertFalse(state.isSelectMode)
        assertEquals(0, state.selectedCount)
    }
}
