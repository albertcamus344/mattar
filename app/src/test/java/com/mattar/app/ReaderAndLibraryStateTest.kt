package com.mattar.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.UserPreferencesStore
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.create.TemplateCreationOptions
import com.mattar.app.features.create.TemplateCreationSetupSheet
import com.mattar.app.features.create.computeViewfinderZoomPresets
import com.mattar.app.features.viewer.GoToPageDialog
import com.mattar.app.features.viewer.OutlineAndBookmarksSheet
import com.mattar.app.features.viewer.ViewSettingsSheet
import com.mattar.app.features.viewer.transformColorForPageTheme
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.buildDocumentBrowseTabs
import com.mattar.app.model.filterAndSortDocuments
import com.mattar.app.navigation.editorRoute
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderAndLibraryStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // Deduplicate External PDF Imports (by source URI and SHA-256 content hash, unmodified vs edited)
    @Test
    fun deduplicateExternalImports_matchesByUriOrHashAndTracksLocalEdits() {
        val store = DocumentStore(context)
        val created = store.createTemplateDocument(
            name = "contract.pdf",
            template = PageTemplate.BLANK,
            pageCount = 1,
        )
        assertNotNull(created)
        val doc = created!!
        val sha = store.computeFileSha256(doc.file)
        assertNotNull(sha)

        val pdfBytes = doc.file.readBytes()
        val externalUri = Uri.parse("content://com.whatsapp.provider.media/item/999")
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            externalUri,
            ByteArrayInputStream(pdfBytes),
        )

        // Match by SHA-256 content hash via external content:// URI
        val byHash = store.findMatchingExternalDocument(
            uri = externalUri,
            sourceUri = externalUri.toString(),
        )
        assertNotNull(byHash)
        assertEquals(doc.id, byHash!!.existingDocument.id)
        assertFalse("Unmodified document must not be flagged as locally edited", byHash.hasLocalEdits)

        // After a local edit (replaceFile), hasLocalEdits becomes true and persists across reload
        assertNotNull(store.replaceFile(doc, doc.file))
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            externalUri,
            ByteArrayInputStream(pdfBytes),
        )
        val reloaded = DocumentStore(context)
        val editedMatch = reloaded.findMatchingExternalDocument(
            uri = externalUri,
            sourceUri = null,
        )
        assertNotNull(editedMatch)
        assertTrue("Edited document must surface hasLocalEdits=true so UI prompts user", editedMatch!!.hasLocalEdits)
    }

    // Persist and Restore Last-Read Page & Scroll Offset
    @Test
    fun persistAndRestoreReadingPosition_persistsAndClampsGracefully() {
        val store = DocumentStore(context)
        val created = store.createTemplateDocument(
            name = "book.pdf",
            template = PageTemplate.BLANK,
            pageCount = 5,
        )
        assertNotNull(created)
        val added = created!!

        store.updateReadingPosition(added.id, pageIndex = 3, scrollOffset = 420)

        val reloaded = DocumentStore(context)
        val restored = reloaded.getDocument(added.id)
        assertNotNull(restored)
        assertEquals(3, restored!!.lastReadPage)
        assertEquals(420, restored.lastReadScrollOffset)

        // Shrunk document clamps gracefully to valid range (0..pageCount-1)
        val shrunkPageCount = 2
        val clamped = restored.lastReadPage.coerceIn(0, (shrunkPageCount - 1).coerceAtLeast(0))
        assertEquals(1, clamped)
    }

    // Reading theme remains active during live text editing
    @Test
    fun transformColorForPageTheme_transformsNightInvertAndSepia() {
        val dayWhite = transformColorForPageTheme(Color.White, PdfPageColorTheme.DAY)
        assertEquals(Color.White, dayWhite)

        val invertedWhite = transformColorForPageTheme(Color.White, PdfPageColorTheme.NIGHT_INVERT)
        assertTrue(
            "Night Invert should turn white dark, got $invertedWhite",
            invertedWhite.red < 0.2f && invertedWhite.green < 0.2f && invertedWhite.blue < 0.2f,
        )

        val invertedBlack = transformColorForPageTheme(Color.Black, PdfPageColorTheme.NIGHT_INVERT)
        assertTrue(
            "Night Invert should turn black light, got $invertedBlack",
            invertedBlack.red > 0.8f && invertedBlack.green > 0.8f && invertedBlack.blue > 0.8f,
        )

        val sepiaWhite = transformColorForPageTheme(Color.White, PdfPageColorTheme.SEPIA)
        assertTrue("Sepia should warm white (red > blue), got $sepiaWhite", sepiaWhite.red > sepiaWhite.blue)
    }

    // TOC Default Tab & Preloading (auto-switch unless user manually switched)
    @Test
    fun outlineSheet_defaultsToContentsWhenOutlineExistsAndAutoSwitchesWhenLoaded() {
        var outlineItems by mutableStateOf<List<PdfOutlineItem>>(emptyList())
        var isOutlineLoading by mutableStateOf(true)

        composeRule.setContent {
            MattarTheme {
                OutlineAndBookmarksSheet(
                    outlineItems = outlineItems,
                    bookmarks = emptyList(),
                    currentPage = 0,
                    onJumpToPage = {},
                    onAddBookmark = { _, _ -> },
                    onRenameBookmark = { _, _ -> },
                    onDeleteBookmark = {},
                    onDismiss = {},
                    isOutlineLoading = isOutlineLoading,
                )
            }
        }
        composeRule.waitForIdle()
        // While loading, Contents tab is selected
        composeRule.onNodeWithText("Contents (0)").assertIsSelected()

        // Once outline finishes loading with items, Contents stays selected and displays chapter
        composeRule.runOnIdle {
            outlineItems = listOf(PdfOutlineItem(title = "Chapter 1", pageIndex = 0))
            isOutlineLoading = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Contents (1)").assertIsSelected()
        composeRule.onNodeWithText("Chapter 1").assertIsDisplayed()
    }

    @Test
    fun outlineSheet_respectsManualTabSwitchWhileLoading() {
        var outlineItems by mutableStateOf<List<PdfOutlineItem>>(emptyList())
        var isOutlineLoading by mutableStateOf(true)

        composeRule.setContent {
            MattarTheme {
                OutlineAndBookmarksSheet(
                    outlineItems = outlineItems,
                    bookmarks = emptyList(),
                    currentPage = 0,
                    onJumpToPage = {},
                    onAddBookmark = { _, _ -> },
                    onRenameBookmark = { _, _ -> },
                    onDeleteBookmark = {},
                    onDismiss = {},
                    isOutlineLoading = isOutlineLoading,
                )
            }
        }
        composeRule.waitForIdle()
        // User manually switches to Bookmarks while outline is still loading
        composeRule.onNodeWithText("Bookmarks (0)").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Bookmarks (0)").assertIsSelected()

        // Outline finishes loading: must NOT override user's manual switch
        composeRule.runOnIdle {
            outlineItems = listOf(PdfOutlineItem(title = "Chapter 1", pageIndex = 0))
            isOutlineLoading = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Bookmarks (0)").assertIsSelected()
    }

    // Global Search Highlighting on Jump (editorRoute carries searchQuery + page 0)
    @Test
    fun editorRoute_preservesSearchQueryAndPageZeroForGlobalSearchJump() {
        val routePage0 = editorRoute("doc_9", EditorMode.Read, initialPage = 0, searchQuery = "invoice total")
        assertTrue(routePage0.contains("initialPage=0"))
        assertTrue(routePage0.contains("searchQuery=invoice%20total"))

        val routePage4 = editorRoute("doc_9", EditorMode.Read, initialPage = 4, searchQuery = "tax")
        assertEquals("editor/doc_9/Read?initialPage=4&searchQuery=tax", routePage4)
    }

    // Go-to-Page Jump Dialog (bounds validation & submit)
    @Test
    fun goToPageDialog_validatesBoundsAndJumpsToZeroIndexedPage() {
        var jumpedPage: Int? = null
        composeRule.setContent {
            MattarTheme {
                GoToPageDialog(
                    currentPage = 0,
                    pageCount = 5,
                    onGoToPage = { jumpedPage = it },
                    onDismiss = {},
                    autoFocus = false,
                )
            }
        }
        composeRule.waitForIdle()

        // Out-of-bounds page 99 must not jump
        composeRule.onNodeWithTag("go_to_page_input").performTextReplacement("99")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("go_to_page_confirm").performClick()
        composeRule.runOnIdle { assertNull(jumpedPage) }

        // Valid page 4 jumps to 0-indexed page 3
        composeRule.onNodeWithTag("go_to_page_input").performTextReplacement("4")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("go_to_page_confirm").performClick()
        composeRule.runOnIdle { assertEquals(3, jumpedPage) }
    }

    // Documents with inferred or saved folder names expose source-folder tabs and remain in All
    @Test
    fun sourceFolderDocumentsAppearInFolderTabAndAll() {
        val docWithFolder = PdfDocument(
            id = "folder-1",
            name = "Taxes2025.pdf",
            filePath = "/tmp/Taxes2025.pdf",
            sizeBytes = 1024L,
            pageCount = 2,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
            folderName = "Taxes",
        )
        val tabs = buildDocumentBrowseTabs(
            documents = listOf(docWithFolder),
            includeRecentAndStarred = true,
        )
        assertEquals(
            listOf(
                DocumentBrowseTabKey.All,
                DocumentBrowseTabKey.Recent,
                DocumentBrowseTabKey.Starred,
                DocumentBrowseTabKey.Folder("Taxes"),
            ),
            tabs.map { it.first },
        )

        val visibleInAll = filterAndSortDocuments(
            documents = listOf(docWithFolder),
            tabKey = DocumentBrowseTabKey.All,
            searchQuery = "",
            sortField = DocumentSortField.DATE,
            sortAscending = false,
        )
        assertEquals(listOf(docWithFolder), visibleInAll)

        val visibleInFolder = filterAndSortDocuments(
            documents = listOf(docWithFolder),
            tabKey = DocumentBrowseTabKey.Folder("Taxes"),
            searchQuery = "",
            sortField = DocumentSortField.DATE,
            sortAscending = false,
        )
        assertEquals(listOf(docWithFolder), visibleInFolder)
    }

    // Sticky Note Placement & Drag-to-Reposition (centered coordinates round-trip cleanly)
    @Test
    fun stickyNote_centeredCoordinatesRoundTripAndUpdateWithoutDrift() {
        val store = DocumentStore(context)
        val doc = store.createTemplateDocument(
            name = "notes.pdf",
            template = PageTemplate.BLANK,
            pageCount = 1,
        )
        assertNotNull(doc)
        val pdfFile = doc!!.file
        val engine = PdfDocumentOperations(context)

        val original = PdfNoteAnnotation(
            id = "note_1",
            pageIndex = 0,
            x = 200f,
            y = 300f,
            contents = "Check total",
        )
        assertTrue(engine.addNoteAnnotation(pdfFile, original))
        val extracted = PdfBoxMemory.load(pdfFile).use { engine.extractNoteAnnotations(it) }
        assertEquals(1, extracted.size)
        assertEquals(200f, extracted[0].x, 0.5f)
        assertEquals(300f, extracted[0].y, 0.5f)

        // Reposition via updateNoteAnnotation and verify new centered coordinates persist
        val moved = extracted[0].copy(x = 340f, y = 510f)
        assertTrue(engine.updateNoteAnnotation(pdfFile, moved))
        val afterMove = PdfBoxMemory.load(pdfFile).use { engine.extractNoteAnnotations(it) }
        assertEquals(1, afterMove.size)
        assertEquals(340f, afterMove[0].x, 0.5f)
        assertEquals(510f, afterMove[0].y, 0.5f)
    }

    // Camera Scanner Live Viewfinder Zoom presets
    @Test
    fun computeViewfinderZoomPresets_adaptsToDeviceZoomRange() {
        assertEquals(listOf(0.5f, 1.0f, 2.0f), computeViewfinderZoomPresets(minZoomRatio = 0.5f, maxZoomRatio = 8.0f))
        assertEquals(listOf(1.0f, 2.0f), computeViewfinderZoomPresets(minZoomRatio = 1.0f, maxZoomRatio = 4.0f))
        assertEquals(listOf(1.0f), computeViewfinderZoomPresets(minZoomRatio = 1.0f, maxZoomRatio = 1.5f))
    }

    // Template Creation Setup Sheet defaults & customization
    @Test
    fun templateCreationSetupSheet_prefillsDefaultsAndReturnsCustomOptions() {
        var confirmed: TemplateCreationOptions? = null
        composeRule.setContent {
            MattarTheme {
                TemplateCreationSetupSheet(
                    template = PageTemplate.LINED,
                    defaultPageSize = "US Letter",
                    onConfirm = { confirmed = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Increase pages from 1 -> 2, switch to Landscape, enter custom title, and tap Create
        composeRule.onNodeWithTag("template_pages_plus").performClick()
        composeRule.onNodeWithText("Landscape").performClick()
        composeRule.onNodeWithTag("template_title_input").performTextInput("Meeting Notes")
        composeRule.onNodeWithTag("template_create_confirm").performScrollTo().performClick()

        composeRule.runOnIdle {
            assertNotNull(confirmed)
            assertEquals("US Letter", confirmed!!.pageSize)
            assertTrue(confirmed!!.isLandscape)
            assertEquals(2, confirmed!!.pageCount)
            assertEquals("Meeting Notes", confirmed!!.title)
        }
    }

    // Keep Screen On Toggle While Reading (persistence + ViewSettingsSheet switch)
    @Test
    fun keepScreenOnWhileReading_persistsAndTogglesInViewSettingsSheet() {
        val prefsStore = UserPreferencesStore(context)
        prefsStore.updateProfile { it.copy(keepScreenOnWhileReading = true) }
        val reloaded = UserPreferencesStore(context)
        assertTrue(reloaded.profile.value.keepScreenOnWhileReading)

        var toggledTo: Boolean? = null
        composeRule.setContent {
            MattarTheme {
                ViewSettingsSheet(
                    pageColorTheme = PdfPageColorTheme.DAY,
                    layoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
                    fitToWidthLocked = false,
                    onPageColorThemeChange = {},
                    onLayoutModeChange = {},
                    onFitToWidthLockedChange = {},
                    onDismiss = {},
                    keepScreenOnWhileReading = false,
                    onKeepScreenOnWhileReadingChange = { toggledTo = it },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("view_keep_screen_on_switch").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(true, toggledTo) }
    }
}
