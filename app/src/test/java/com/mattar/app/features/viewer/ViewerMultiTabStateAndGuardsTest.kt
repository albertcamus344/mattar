package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ViewerMultiTabStateAndGuardsTest {
    @Test
    fun viewerUiState_clearActiveFormDraft_clearsFieldNameAndDraftText() {
        val state = ViewerUiState(openOrganizerOnStart = false)
        state.activeFormFieldName = "applicant_name"
        state.activeFormDraftText = "Ada Lovelace"

        state.clearActiveFormDraft()

        assertNull(state.activeFormFieldName)
        assertEquals("", state.activeFormDraftText)
    }

    @Test
    fun viewerUiState_resetDocumentScopedState_clearsDocScopedStateAndPreservesSessionFlags() {
        val state = ViewerUiState(openOrganizerOnStart = true)

        // Document-scoped state
        state.selectedText = PdfTextBlock(
            id = "t1",
            pageIndex = 0,
            text = "Hello",
            x = 10f,
            y = 20f,
            width = 100f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        state.selectedImage = PdfImageBlock(
            id = "i1",
            pageIndex = 0,
            x = 10f,
            y = 20f,
            width = 80f,
            height = 60f,
            resourceName = "Im0",
        )
        state.selectedInkId = "ink-1"
        state.selectedShapeId = "shape-1"
        state.selectedStampId = "stamp-1"
        state.selectedMarkupId = "markup-1"
        state.selectedVector = PdfVectorBlock(
            id = "v1",
            pageIndex = 0,
            leftPt = 0f,
            topPt = 0f,
            rightPt = 50f,
            bottomPt = 50f,
            fillColorArgb = 0,
            strokeColorArgb = 0,
            strokeWidthPt = 1f,
        )
        state.showVectorStyle = true
        state.imageCropMode = true
        state.imageCropRectPt = RectF(0f, 0f, 40f, 40f)
        state.newTextDraft = NewTextDraft(
            id = "draft-1",
            pageIndex = 0,
            xPt = 20f,
            yPt = 30f,
            widthPt = 120f,
            text = "Note",
        )
        state.showSplitMenu = true
        state.showModePicker = true
        state.showStylePopover = true
        state.showPageZoomPopover = true
        state.showMore = true
        state.showPages = true
        state.showInlineSearch = true
        state.inlineSearchQuery = "budget"
        state.inlineSearchMatchCase = true
        state.inlineSearchMatchWholeWord = true
        state.appliedInitialPageDocId = "doc-1"
        state.appliedInitialSearchDocId = "doc-1|budget"
        state.focusedGlobalSearchKey = "doc-1|budget|2"
        state.showSignaturePad = true
        state.showFillSignPicker = true
        state.showStampPicker = true
        state.showStickyNote = true
        state.showMetadata = true
        state.showFillAcroForm = true
        state.showClearFormConfirm = true
        state.showShareOptions = true
        state.showGoToPageDialog = true
        state.showOutlineBookmarks = true
        state.showComments = true
        state.activeFormFieldName = "email"
        state.activeFormDraftText = "ada@example.org"
        state.readChromeVisible = false
        state.readSelectionPageIndex = 2
        state.readSelectionAnchorPdf = Offset(10f, 20f)
        state.editingNote = PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 5f, y = 5f, contents = "Hi")
        state.trackedSignatureImageIds = setOf("sig-1")
        state.dismissFillFormChip = true
        state.dismissReadOnlyBanner = true
        state.activeInlineBannerMessage = "Read-only"
        state.lastImageCounts[0] = 3
        val priorClearNonce = state.readSelectionClearNonce

        // Session / route-level flags that must be preserved
        state.consumedInitialPageRoute = true
        state.consumedInitialSearchRoute = true
        state.showUnsaved = true
        state.pendingUnsavedAction = PendingUnsavedAction.CloseViewer(listOf("doc-1"))
        state.isSaving = true
        state.showOpenInNewTabPicker = true
        state.showViewSettings = true
        state.viewerContainerHeightDp = 720.dp
        state.viewerBackEdge = 1

        state.resetDocumentScopedState()

        // Verify document-scoped fields were reset
        assertNull(state.selectedText)
        assertNull(state.selectedImage)
        assertNull(state.selectedInkId)
        assertNull(state.selectedShapeId)
        assertNull(state.selectedStampId)
        assertNull(state.selectedMarkupId)
        assertNull(state.selectedVector)
        assertFalse(state.showVectorStyle)
        assertFalse(state.imageCropMode)
        assertNull(state.imageCropRectPt)
        assertNull(state.newTextDraft)
        assertFalse(state.showSplitMenu)
        assertFalse(state.showModePicker)
        assertFalse(state.showStylePopover)
        assertFalse(state.showPageZoomPopover)
        assertFalse(state.showMore)
        assertFalse(state.showPages)
        assertFalse(state.showInlineSearch)
        assertEquals("", state.inlineSearchQuery)
        assertFalse(state.inlineSearchMatchCase)
        assertFalse(state.inlineSearchMatchWholeWord)
        assertNull(state.appliedInitialPageDocId)
        assertNull(state.appliedInitialSearchDocId)
        assertNull(state.focusedGlobalSearchKey)
        assertFalse(state.showSignaturePad)
        assertFalse(state.showFillSignPicker)
        assertFalse(state.showStampPicker)
        assertFalse(state.showStickyNote)
        assertFalse(state.showMetadata)
        assertFalse(state.showFillAcroForm)
        assertFalse(state.showClearFormConfirm)
        assertFalse(state.showShareOptions)
        assertFalse(state.showGoToPageDialog)
        assertFalse(state.showOutlineBookmarks)
        assertFalse(state.showComments)
        assertNull(state.activeFormFieldName)
        assertEquals("", state.activeFormDraftText)
        assertTrue(state.readChromeVisible)
        assertNull(state.readSelectionPageIndex)
        assertNull(state.readSelectionAnchorPdf)
        assertEquals(priorClearNonce + 1, state.readSelectionClearNonce)
        assertNull(state.editingNote)
        assertTrue(state.trackedSignatureImageIds.isEmpty())
        assertFalse(state.dismissFillFormChip)
        assertFalse(state.dismissReadOnlyBanner)
        assertNull(state.activeInlineBannerMessage)
        assertTrue(state.lastImageCounts.isEmpty())

        // Verify route/session-level flags were preserved
        assertTrue(state.consumedInitialPageRoute)
        assertTrue(state.consumedInitialSearchRoute)
        assertTrue(state.showUnsaved)
        assertEquals(PendingUnsavedAction.CloseViewer(listOf("doc-1")), state.pendingUnsavedAction)
        assertTrue(state.isSaving)
        assertTrue(state.showOpenInNewTabPicker)
        assertTrue(state.showViewSettings)
        assertEquals(720.dp, state.viewerContainerHeightDp)
        assertEquals(1, state.viewerBackEdge)
    }

    @Test
    fun viewerBackNavigationState_matchesShouldGuardViewerCloseForDirtyParkedTabsAndDrafts() {
        val cleanUiState = ViewerUiState(openOrganizerOnStart = false)

        // Clean Read mode with no parked dirty tabs -> Back does not intercept
        val cleanGuard = shouldGuardViewerClose(
            dirty = false,
            hasUnsavedCoordinatorChanges = false,
            hasUnsavedDraft = false,
            hasDirtyParkedTabs = false,
        )
        assertFalse(cleanGuard)
        val cleanNav = computeViewerBackNavigationState(
            uiState = cleanUiState,
            editorMode = EditorMode.Read,
            isEditingTextInPlace = false,
            shouldGuardClose = cleanGuard,
        )
        assertFalse(cleanNav.backInterceptorEnabled)
        assertFalse(cleanNav.willExitViewerOrModeOnBack)

        // Clean active tab in Read mode, but a parked tab is dirty -> Back MUST intercept & guard exit
        val parkedDirtyGuard = shouldGuardViewerClose(
            dirty = false,
            hasUnsavedCoordinatorChanges = false,
            hasUnsavedDraft = false,
            hasDirtyParkedTabs = true,
        )
        assertTrue(parkedDirtyGuard)
        val parkedDirtyNav = computeViewerBackNavigationState(
            uiState = cleanUiState,
            editorMode = EditorMode.Read,
            isEditingTextInPlace = false,
            shouldGuardClose = parkedDirtyGuard,
        )
        assertTrue(parkedDirtyNav.backInterceptorEnabled)
        assertTrue(parkedDirtyNav.willExitViewerOrModeOnBack)

        // Unsaved coordinator changes or unsaved form/text draft -> Back MUST intercept
        val draftGuard = shouldGuardViewerClose(
            dirty = false,
            hasUnsavedCoordinatorChanges = true,
            hasUnsavedDraft = false,
            hasDirtyParkedTabs = false,
        )
        assertTrue(draftGuard)
        val draftNav = computeViewerBackNavigationState(
            uiState = cleanUiState,
            editorMode = EditorMode.Read,
            isEditingTextInPlace = false,
            shouldGuardClose = draftGuard,
        )
        assertTrue(draftNav.backInterceptorEnabled)
        assertTrue(draftNav.willExitViewerOrModeOnBack)

        // When a transient popover is open, Back closes the popover instead of exiting viewer
        cleanUiState.showInlineSearch = true
        val popoverNav = computeViewerBackNavigationState(
            uiState = cleanUiState,
            editorMode = EditorMode.Read,
            isEditingTextInPlace = false,
            shouldGuardClose = parkedDirtyGuard,
        )
        assertTrue(popoverNav.backInterceptorEnabled)
        assertFalse(popoverNav.willExitViewerOrModeOnBack)
    }

    @Test
    fun viewportSnapshotSample_preservesExactCoordinatesAndZoomConversion() {
        val sample = ViewportSnapshotSample(
            currentPage = 4,
            scrollOffset = 312,
            zoomMilli = 1750,
            horizontalScroll = 88,
        )
        assertEquals(4, sample.currentPage)
        assertEquals(312, sample.scrollOffset)
        assertEquals(1.75f, sample.zoom, 0.0001f)
        assertEquals(88, sample.horizontalScroll)
    }
}
