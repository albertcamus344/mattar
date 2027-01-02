package com.mattar.app.features.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.UserPreferencesStore
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.TwoPageSpreadMapping
import com.mattar.app.features.viewer.viewport.resolveLayoutModeForEditorMode
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfViewLayoutMode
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
class TwoPageSpreadAndReadSelectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hoistedReadSelectionState_clearsOnModeTransitionAndClearHelper() {
        val uiState = ViewerUiState(openOrganizerOnStart = false)
        uiState.readSelectionPageIndex = 2
        uiState.readSelectionAnchorPdf = Offset(100f, 200f)

        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = EditorMode.Annotate,
        )

        assertNull(uiState.readSelectionPageIndex)
        assertNull(uiState.readSelectionResult)
        assertNull(uiState.readSelectionAnchorPdf)
    }

    @Test
    fun twoPageSpreadMapping_handlesCoverSeparateAndPairedFromStart() {
        // 1-page document
        assertEquals(1, TwoPageSpreadMapping.spreadCountFor(1, coverSeparate = true))
        assertEquals(1, TwoPageSpreadMapping.spreadCountFor(1, coverSeparate = false))
        assertEquals(0 to null, TwoPageSpreadMapping.spreadPagesFor(0, 1, coverSeparate = true))
        assertEquals(0 to null, TwoPageSpreadMapping.spreadPagesFor(0, 1, coverSeparate = false))

        // 5-page document with cover separate: [0], [1,2], [3,4]
        assertEquals(3, TwoPageSpreadMapping.spreadCountFor(5, coverSeparate = true))
        assertEquals(0 to null, TwoPageSpreadMapping.spreadPagesFor(0, 5, coverSeparate = true))
        assertEquals(1 to 2, TwoPageSpreadMapping.spreadPagesFor(1, 5, coverSeparate = true))
        assertEquals(3 to 4, TwoPageSpreadMapping.spreadPagesFor(2, 5, coverSeparate = true))
        assertEquals(0, TwoPageSpreadMapping.spreadIndexForPage(0, 5, coverSeparate = true))
        assertEquals(1, TwoPageSpreadMapping.spreadIndexForPage(1, 5, coverSeparate = true))
        assertEquals(1, TwoPageSpreadMapping.spreadIndexForPage(2, 5, coverSeparate = true))
        assertEquals(2, TwoPageSpreadMapping.spreadIndexForPage(3, 5, coverSeparate = true))
        assertEquals(2, TwoPageSpreadMapping.spreadIndexForPage(4, 5, coverSeparate = true))
        assertEquals(3, TwoPageSpreadMapping.canonicalPageForSpread(2, 5, coverSeparate = true))

        // 4-page document with cover separate: [0], [1,2], [3]
        assertEquals(3, TwoPageSpreadMapping.spreadCountFor(4, coverSeparate = true))
        assertEquals(3 to null, TwoPageSpreadMapping.spreadPagesFor(2, 4, coverSeparate = true))

        // 5-page document paired from start: [0,1], [2,3], [4]
        assertEquals(3, TwoPageSpreadMapping.spreadCountFor(5, coverSeparate = false))
        assertEquals(0 to 1, TwoPageSpreadMapping.spreadPagesFor(0, 5, coverSeparate = false))
        assertEquals(2 to 3, TwoPageSpreadMapping.spreadPagesFor(1, 5, coverSeparate = false))
        assertEquals(4 to null, TwoPageSpreadMapping.spreadPagesFor(2, 5, coverSeparate = false))
        assertEquals(0, TwoPageSpreadMapping.spreadIndexForPage(1, 5, coverSeparate = false))
        assertEquals(1, TwoPageSpreadMapping.spreadIndexForPage(2, 5, coverSeparate = false))
        assertEquals(2, TwoPageSpreadMapping.spreadIndexForPage(4, 5, coverSeparate = false))
        assertEquals(2, TwoPageSpreadMapping.canonicalPageForSpread(1, 5, coverSeparate = false))
    }

    @Test
    fun preferencesStore_persistsTwoPageSpreadCoverToggleAndRestoresAfterReflow() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = UserPreferencesStore(app)
        store.updateProfile {
            it.copy(
                pdfViewLayoutMode = PdfViewLayoutMode.TWO_PAGE_SPREAD.key,
                twoPageCoverSeparate = false,
            )
        }
        assertEquals(PdfViewLayoutMode.TWO_PAGE_SPREAD.key, store.profile.value.pdfViewLayoutMode)
        assertEquals(PdfViewLayoutMode.TWO_PAGE_SPREAD.key, store.profile.value.lastFixedPdfViewLayoutMode)
        assertFalse(store.profile.value.twoPageCoverSeparate)

        // Entering Reflow preserves TWO_PAGE_SPREAD as lastFixedPdfViewLayoutMode
        store.updateProfile { it.copy(pdfViewLayoutMode = PdfViewLayoutMode.REFLOW.key) }
        assertEquals(PdfViewLayoutMode.TWO_PAGE_SPREAD.key, store.profile.value.lastFixedPdfViewLayoutMode)

        val restored = resolveLayoutModeForEditorMode(
            currentLayout = PdfViewLayoutMode.REFLOW,
            lastFixedLayout = PdfViewLayoutMode.fixedFromKey(store.profile.value.lastFixedPdfViewLayoutMode),
            editorMode = EditorMode.Edit,
        )
        assertEquals(PdfViewLayoutMode.TWO_PAGE_SPREAD, restored)

        // Reloading from SharedPreferences restores both values
        val reloaded = UserPreferencesStore(app)
        assertEquals(PdfViewLayoutMode.REFLOW.key, reloaded.profile.value.pdfViewLayoutMode)
        assertEquals(PdfViewLayoutMode.TWO_PAGE_SPREAD.key, reloaded.profile.value.lastFixedPdfViewLayoutMode)
        assertFalse(reloaded.profile.value.twoPageCoverSeparate)
    }

    @Test
    fun viewSettingsSheet_displaysTwoPageSpreadWithoutClippingAndShowsCoverToggle() {
        var selectedLayout = PdfViewLayoutMode.TWO_PAGE_SPREAD
        var coverSeparate = true

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.fillMaxSize()) {
                    ViewSettingsSheet(
                        pageColorTheme = PdfPageColorTheme.DAY,
                        layoutMode = selectedLayout,
                        fitToWidthLocked = false,
                        twoPageCoverSeparate = coverSeparate,
                        onTwoPageCoverSeparateChange = { coverSeparate = it },
                        onPageColorThemeChange = {},
                        onLayoutModeChange = { selectedLayout = it },
                        onFitToWidthLockedChange = {},
                        onDismiss = {},
                    )
                }
            }
        }

        listOf(
            "view_layout_continuous",
            "view_layout_horizontal",
            "view_layout_two_page_spread",
            "view_layout_reflow",
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Layout option $tag must fit within 360dp viewport (right=${bounds.right})",
                bounds.right <= 360.dp,
            )
        }

        composeRule.onNodeWithTag("view_two_page_cover_separate_switch")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertFalse("Clicking cover-separate switch should toggle preference to false", coverSeparate)
    }
}
