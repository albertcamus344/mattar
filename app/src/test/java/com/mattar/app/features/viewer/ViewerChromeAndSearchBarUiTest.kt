package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.PdfDocumentSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ViewerChromeAndSearchBarUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun saveSplitButton_meets48dpTouchTargetsAndShowsSavingSpinner() {
        var isSaving by mutableStateOf(false)
        composeRule.setContent {
            MattarTheme {
                EditorTopBar(
                    title = "Budget.pdf",
                    mode = EditorMode.Annotate,
                    dirty = true,
                    isSaving = isSaving,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = true,
                    canRedo = false,
                    moreExpanded = false,
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = {},
                    onMoreDismiss = {},
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        val leadingBounds = composeRule.onNodeWithTag("viewer_save_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val trailingBounds = composeRule.onNodeWithTag("viewer_save_split_menu")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue("Leading save width < 48dp: ${leadingBounds.right - leadingBounds.left}", leadingBounds.right - leadingBounds.left >= 48.dp)
        assertTrue("Leading save height < 48dp: ${leadingBounds.bottom - leadingBounds.top}", leadingBounds.bottom - leadingBounds.top >= 48.dp)
        assertTrue("Trailing menu width < 48dp: ${trailingBounds.right - trailingBounds.left}", trailingBounds.right - trailingBounds.left >= 48.dp)
        assertTrue("Trailing menu height < 48dp: ${trailingBounds.bottom - trailingBounds.top}", trailingBounds.bottom - trailingBounds.top >= 48.dp)
        composeRule.onNodeWithTag("viewer_save_spinner").assertDoesNotExist()

        composeRule.runOnIdle { isSaving = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("viewer_save_spinner").assertIsDisplayed()
        composeRule.onNodeWithText("Saving").assertIsDisplayed()
        val moreBounds = composeRule.onNodeWithTag("viewer_more_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Top bar overflowed 360dp while saving: right=${moreBounds.right}", moreBounds.right <= 360.dp)
    }

    @Test
    fun inlineViewerSearchBar_allActionsMeet48dpTouchTargetsAt360dp() {
        var matchCaseToggles = 0
        var wholeWordToggles = 0
        var replaceClicks = 0
        var closeClicks = 0
        var matchCase by mutableStateOf(false)
        var matchWholeWord by mutableStateOf(false)

        composeRule.setContent {
            val searchState = remember { DocumentSearchState() }
            MattarTheme {
                InlineViewerSearchBar(
                    query = "budget",
                    matchCase = matchCase,
                    matchWholeWord = matchWholeWord,
                    search = searchState,
                    onQueryChange = {},
                    onToggleMatchCase = {
                        matchCase = !matchCase
                        matchCaseToggles++
                    },
                    onToggleMatchWholeWord = {
                        matchWholeWord = !matchWholeWord
                        wholeWordToggles++
                    },
                    onOpenReplace = { replaceClicks++ },
                    onClose = { closeClicks++ },
                    applyStatusBarPadding = true,
                )
            }
        }

        val actionTags = listOf(
            "viewer_inline_search_prev",
            "viewer_inline_search_next",
            "viewer_inline_search_close",
            "viewer_inline_search_match_case",
            "viewer_inline_search_whole_word",
            "viewer_inline_search_replace",
        )
        val boundsByTag = actionTags.associateWith { tag ->
            val bounds = composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue("$tag width < 48dp: $width", width >= 48.dp)
            assertTrue("$tag height < 48dp: $height", height >= 48.dp)
            assertTrue("$tag right edge overflowed 360dp: ${bounds.right}", bounds.right <= 360.dp)
            bounds
        }
        val replaceBounds = boundsByTag.getValue("viewer_inline_search_replace")
        val prevBounds = boundsByTag.getValue("viewer_inline_search_prev")
        assertTrue(
            "Replace chip overlapped Previous button: replace.right=${replaceBounds.right}, prev.left=${prevBounds.left}",
            replaceBounds.right <= prevBounds.left,
        )

        composeRule.onNodeWithTag("viewer_inline_search_match_case").performClick()
        composeRule.onNodeWithTag("viewer_inline_search_whole_word").performClick()
        composeRule.onNodeWithTag("viewer_inline_search_replace").performClick()
        composeRule.onNodeWithTag("viewer_inline_search_close").performClick()
        assertEquals(1, matchCaseToggles)
        assertEquals(1, wholeWordToggles)
        assertEquals(1, replaceClicks)
        assertEquals(1, closeClicks)
    }

    @Test
    fun inlineViewerSearchBar_prevNextRemainUnclippedAt360dpWith130PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val scaledDensity = remember(baseDensity) {
                Density(density = baseDensity.density, fontScale = 1.3f)
            }
            val searchState = remember { DocumentSearchState() }
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                MattarTheme {
                    InlineViewerSearchBar(
                        query = "invoice",
                        matchCase = true,
                        matchWholeWord = true,
                        search = searchState,
                        onQueryChange = {},
                        onToggleMatchCase = {},
                        onToggleMatchWholeWord = {},
                        onOpenReplace = {},
                        onClose = {},
                        applyStatusBarPadding = false,
                    )
                }
            }
        }

        listOf(
            "viewer_inline_search_prev",
            "viewer_inline_search_next",
            "viewer_inline_search_match_case",
            "viewer_inline_search_whole_word",
            "viewer_inline_search_replace",
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue("$tag width < 48dp at 1.3x font scale: $width", width >= 48.dp)
            assertTrue("$tag height < 48dp at 1.3x font scale: $height", height >= 48.dp)
            assertTrue("$tag right edge overflowed 360dp at 1.3x font scale: ${bounds.right}", bounds.right <= 360.dp)
        }
    }

    @Test
    fun applyViewerModeTransitionState_preservesActiveFormDraftWhenRequested() {
        val uiState = ViewerUiState(openOrganizerOnStart = false).apply {
            activeFormFieldName = "applicant.fullName"
            activeFormDraftText = "Ada Lovelace"
        }

        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = EditorMode.Edit,
            preserveActiveFormDraft = true,
        )
        assertEquals("applicant.fullName", uiState.activeFormFieldName)
        assertEquals("Ada Lovelace", uiState.activeFormDraftText)

        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = EditorMode.Read,
        )
        assertEquals(null, uiState.activeFormFieldName)
        assertEquals("", uiState.activeFormDraftText)
    }

    @Test
    fun shouldScrollReflowSearchToPage_skipsSamePageAndScrollsCrossPage() {
        assertFalse(shouldScrollReflowSearchToPage(hitPageIndex = 2, currentPageIndex = 2))
        assertTrue(shouldScrollReflowSearchToPage(hitPageIndex = 3, currentPageIndex = 2))
        assertTrue(shouldScrollReflowSearchToPage(hitPageIndex = 0, currentPageIndex = 1))
    }

    @Test
    fun shouldShowFillFormChip_hidesDuringInlineSearchAndRestoresWhenClosed() {
        assertTrue(
            shouldShowFillFormChip(
                mode = EditorMode.Read,
                readChromeVisible = true,
                hasFormFields = true,
                dismissed = false,
                showSplitMenu = false,
                showInlineSearch = false,
            ),
        )
        assertFalse(
            shouldShowFillFormChip(
                mode = EditorMode.Read,
                readChromeVisible = true,
                hasFormFields = true,
                dismissed = false,
                showSplitMenu = false,
                showInlineSearch = true,
            ),
        )
        assertFalse(
            shouldShowFillFormChip(
                mode = EditorMode.Read,
                readChromeVisible = true,
                hasFormFields = true,
                dismissed = true,
                showSplitMenu = false,
                showInlineSearch = false,
            ),
        )
        assertFalse(
            shouldShowFillFormChip(
                mode = EditorMode.Edit,
                readChromeVisible = true,
                hasFormFields = true,
                dismissed = false,
                showSplitMenu = false,
                showInlineSearch = false,
            ),
        )
    }

    @Test
    fun shouldGuardViewerClose_protectsDirtySessionAndAllowsCleanReadClose() {
        assertFalse(
            shouldGuardViewerClose(
                dirty = false,
                hasUnsavedCoordinatorChanges = false,
                hasUnsavedDraft = false,
            ),
        )
        assertTrue(
            shouldGuardViewerClose(
                dirty = true,
                hasUnsavedCoordinatorChanges = false,
                hasUnsavedDraft = false,
            ),
        )
        assertTrue(
            shouldGuardViewerClose(
                dirty = false,
                hasUnsavedCoordinatorChanges = true,
                hasUnsavedDraft = false,
            ),
        )
        assertTrue(
            shouldGuardViewerClose(
                dirty = false,
                hasUnsavedCoordinatorChanges = false,
                hasUnsavedDraft = true,
            ),
        )
    }

    @Test
    fun editorModeMenuButton_staysNormalSizedInEditModeAndOpensMenu() {
        var expanded by mutableStateOf(false)
        var selectedMode by mutableStateOf(EditorMode.Edit)
        composeRule.setContent {
            MattarTheme {
                Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                    EditorModeMenuButton(
                        currentMode = selectedMode,
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                        onDismiss = { expanded = false },
                        onSelectMode = {
                            selectedMode = it
                            expanded = false
                        },
                    )
                }
            }
        }

        val fabBounds = composeRule.onNodeWithTag("viewer_mode_switcher")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertEquals(56.dp, fabBounds.bottom - fabBounds.top)

        composeRule.onNodeWithTag("viewer_mode_switcher").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mode_menu_annotate").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_menu_edit").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_menu_sign").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(EditorMode.Sign, selectedMode)
    }

    @Test
    fun markupActionPill_allColorSwatchesMeasureAtLeast48dpAndTriggerRecolor() {
        val markup = PdfTextMarkupAnnotation(
            id = "markup-1",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 40f,
            y = 180f,
            width = 180f,
            height = 24f,
            color = 0xFFFFEB3B.toInt(),
        )
        var recoloredTo: Int? = null

        composeRule.setContent {
            val density = LocalDensity.current
            val hostScope = remember(density) {
                PageOverlayHostScopeImpl(
                    pageIndex = 0,
                    pageWidthDp = 360.dp,
                    pageHeightDp = 500.dp,
                    scaleFactor = 1f,
                    zoom = 1f,
                    density = density,
                    geometry = PageGeometry(pageIndex = 0, widthPt = 360f, heightPt = 500f),
                )
            }
            MattarTheme {
                Box(Modifier.size(width = 360.dp, height = 500.dp)) {
                    EditableTextMarkupOverlay(
                        markups = listOf(markup),
                        selectedMarkupId = markup.id,
                        hostScope = hostScope,
                        pageWidthDp = 360.dp,
                        pageHeightDp = 500.dp,
                        onSelectMarkup = {},
                        onRecolorMarkup = { _, color -> recoloredTo = color },
                        onDeleteMarkup = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("markup_action_pill").assertIsDisplayed()
        for (index in 0 until 5) {
            val bounds = composeRule.onNodeWithTag("markup_swatch_$index")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val width = bounds.right - bounds.left
            val height = bounds.bottom - bounds.top
            assertTrue("markup_swatch_$index width < 48dp: $width", width >= 48.dp)
            assertTrue("markup_swatch_$index height < 48dp: $height", height >= 48.dp)
        }

        composeRule.onNodeWithTag("markup_swatch_1").performClick()
        assertEquals(0xFF69F0AE.toInt(), recoloredTo)
    }

    @Test
    fun applyViewerModeTransitionState_preservesSelectedMarkupIdOnlyWhenProvided() {
        val uiState = ViewerUiState(openOrganizerOnStart = false).apply {
            selectedMarkupId = "old-markup"
            selectedInkId = "ink-1"
            readChromeVisible = false
        }

        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = EditorMode.Annotate,
            preservedMarkupId = "target-markup-7",
        )
        assertEquals("target-markup-7", uiState.selectedMarkupId)
        assertNull(uiState.selectedInkId)
        assertEquals(EditorMode.Annotate, uiState.lastEditingMode)
        assertTrue(uiState.readChromeVisible)

        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = EditorMode.Read,
        )
        assertNull(uiState.selectedMarkupId)
    }

    @Test
    fun readModeOverlayTopBar_togglingChromeProducesZeroViewportShift() {
        val pageInfos = listOf(PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f))
        val bitmap = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val session = PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
        var readChromeVisible by mutableStateOf(true)

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val listState = remember { LazyListState() }
            val horizontalScrollState = remember { ScrollState(0) }
            val controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 1 },
                    scope = scope,
                )
            }
            MattarTheme {
                val motion = MaterialTheme.motionScheme
                Box(Modifier.size(width = 360.dp, height = 780.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 1,
                        version = 1,
                        controller = controller,
                        contentPadding = PaddingValues(top = 64.dp, bottom = 96.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("test_viewport_canvas"),
                    ) { _, _, _ -> }

                    AnimatedVisibility(
                        visible = readChromeVisible,
                        enter = slideInVertically(initialOffsetY = { -it }, animationSpec = motion.fastSpatialSpec()) +
                            fadeIn(animationSpec = motion.fastEffectsSpec()),
                        exit = slideOutVertically(targetOffsetY = { -it }, animationSpec = motion.fastSpatialSpec()) +
                            fadeOut(animationSpec = motion.fastEffectsSpec()),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(),
                    ) {
                        EditorTopBar(
                            title = "Overlay.pdf",
                            mode = EditorMode.Read,
                            dirty = false,
                            isSaving = false,
                            isSourceLinked = false,
                            isSourceWritable = false,
                            canUndo = false,
                            canRedo = false,
                            moreExpanded = false,
                            onBack = {},
                            onTitleClick = {},
                            onExitMode = {},
                            onSaveOnly = {},
                            onUndo = {},
                            onRedo = {},
                            onMoreClick = {},
                            onMoreDismiss = {},
                            onOutlineBookmarks = {},
                            onComments = {},
                            onViewSettings = {},
                            onSearchClick = {},
                            onExport = {},
                            onConvert = {},
                            onShare = {},
                            onPages = {},
                            onWatermark = {},
                            onProtect = {},
                            onMetadata = {},
                        )
                    }
                }
            }
        }

        val initialBounds = composeRule.onNodeWithTag("test_viewport_canvas").getUnclippedBoundsInRoot()

        composeRule.runOnIdle { readChromeVisible = false }
        composeRule.waitForIdle()
        val hiddenBounds = composeRule.onNodeWithTag("test_viewport_canvas").getUnclippedBoundsInRoot()
        assertEquals(initialBounds.top, hiddenBounds.top)
        assertEquals(initialBounds.bottom, hiddenBounds.bottom)

        composeRule.runOnIdle { readChromeVisible = true }
        composeRule.waitForIdle()
        val restoredBounds = composeRule.onNodeWithTag("test_viewport_canvas").getUnclippedBoundsInRoot()
        assertEquals(initialBounds.top, restoredBounds.top)
        assertEquals(initialBounds.bottom, restoredBounds.bottom)
    }
}
