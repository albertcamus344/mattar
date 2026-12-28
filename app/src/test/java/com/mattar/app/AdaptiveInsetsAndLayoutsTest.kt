package com.mattar.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.MattarNavigationRail
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.create.CreateScreen
import com.mattar.app.features.settings.ProfileSettingsSheet
import com.mattar.app.features.tools.CropRectState
import com.mattar.app.features.tools.CropToolFullScreenContent
import com.mattar.app.features.tools.ToolsScreen
import com.mattar.app.model.AppTab
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.ThemeMode
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.navigation.navHostDisplayCutoutSides
import com.mattar.app.navigation.navHostNavigationBarSides
import com.mattar.app.pdf.PagePreviewResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1024dp-h900dp")
class AdaptiveInsetsAndLayoutsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-adaptive-1",
        name = "Quarterly.pdf",
        filePath = "/tmp/Quarterly.pdf",
        sizeBytes = 128_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun navHostInsets_restrictToEndAndAddBottomWhenRailVisible() {
        assertEquals(WindowInsetsSides.End, navHostDisplayCutoutSides(showNavigationRail = true))
        assertEquals(WindowInsetsSides.Horizontal, navHostDisplayCutoutSides(showNavigationRail = false))

        assertEquals(
            WindowInsetsSides.End + WindowInsetsSides.Bottom,
            navHostNavigationBarSides(showNavigationRail = true),
        )
        assertEquals(WindowInsetsSides.Horizontal, navHostNavigationBarSides(showNavigationRail = false))
    }

    @Test
    fun mattarNavigationRail_scrollsInShortLandscapeWindowToReachAllTabs() {
        var selectedTab by mutableStateOf(AppTab.Home)

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(width = 120.dp, height = 180.dp)) {
                    MattarNavigationRail(
                        selected = selectedTab,
                        onSelect = { selectedTab = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("nav_rail_tools")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(AppTab.Tools, selectedTab) }

        composeRule.onNodeWithTag("nav_rail_home")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(AppTab.Home, selectedTab) }
    }

    @Test
    fun cropToolScreen_pageChevronsMeet48dpMinimumTouchTarget() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 411.dp, height = 891.dp)) {
                    CropToolFullScreenContent(
                        doc = sampleDoc,
                        preview = preview,
                        currentPageIndex = 1,
                        onChangePage = {},
                        initialCropRect = CropRectState(),
                        onDismiss = {},
                        onApply = { _, _, _, _, _ -> },
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Previous page")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Next page")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        previewBmp.recycle()
    }

    @Test
    fun cropToolScreen_usesSideBySideLayoutInCompactLandscapeKeepingPreviewAndActionsUsable() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)
        var applied = false

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 891.dp, height = 411.dp)) {
                    CropToolFullScreenContent(
                        doc = sampleDoc,
                        preview = preview,
                        currentPageIndex = 1,
                        onChangePage = {},
                        initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                        showSaveDestinationToggle = true,
                        onDismiss = {},
                        onApply = { _, _, _, _, _ -> applied = true },
                    )
                }
            }
        }

        // Preview stage keeps generous width and height in landscape
        composeRule.onNodeWithTag("crop_page_stage")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(160.dp)
            .assertHeightIsAtLeast(160.dp)

        // Cancel and Apply crop remain pinned and clickable on the side control rail
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Apply crop").assertIsDisplayed().performClick()
        assertTrue(applied)

        previewBmp.recycle()
    }

    @Test
    fun cropToolScreen_compactHeightPortraitKeepsPreviewVisibleAndApplyReachable() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)
        var applied = false

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                Box(modifier = Modifier.size(width = 411.dp, height = 440.dp)) {
                    CropToolFullScreenContent(
                        doc = sampleDoc,
                        preview = preview,
                        currentPageIndex = 0,
                        onChangePage = {},
                        initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                        showSaveDestinationToggle = true,
                        onDismiss = {},
                        onApply = { _, _, _, _, _ -> applied = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("crop_page_stage")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(160.dp)
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Apply crop").assertIsDisplayed().performClick()
        assertTrue(applied)

        previewBmp.recycle()
    }

    @Test
    fun createScreen_adaptsToFourColumnsAndCentersMaxWidthOnTablet() {
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(width = 1000.dp, height = 800.dp)) {
                    CreateScreen(
                        documents = listOf(sampleDoc),
                        onMakeCopy = {},
                        onMergeDocuments = {},
                        onExtractPages = {},
                        onImportExternalUris = { _, _ -> },
                        onBlankPage = {},
                        onImportFile = {},
                        onImages = {},
                        onOpenScanner = {},
                    )
                }
            }
        }

        val scanBounds = composeRule.onNodeWithText("Scan").getUnclippedBoundsInRoot()
        val convertBounds = composeRule.onNodeWithText("Convert").getUnclippedBoundsInRoot()
        val imagesBounds = composeRule.onNodeWithText("Images").getUnclippedBoundsInRoot()
        val mergeBounds = composeRule.onNodeWithText("Merge").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected all 4 quick actions on a single row at tablet width",
            abs(scanBounds.top.value - mergeBounds.top.value) < 4f &&
                abs(convertBounds.top.value - imagesBounds.top.value) < 4f,
        )
        assertTrue(
            "Expected CreateScreen content to be horizontally centered within max width (left=${scanBounds.left})",
            scanBounds.left > 100.dp,
        )
        assertTrue(
            "Expected CreateScreen content to be capped below full tablet width (right=${mergeBounds.right})",
            mergeBounds.right < 900.dp,
        )
    }

    @Test
    fun createScreen_usesTwoColumnsOnCompactPhone() {
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(width = 411.dp, height = 800.dp)) {
                    CreateScreen(
                        documents = listOf(sampleDoc),
                        onMakeCopy = {},
                        onMergeDocuments = {},
                        onExtractPages = {},
                        onImportExternalUris = { _, _ -> },
                        onBlankPage = {},
                        onImportFile = {},
                        onImages = {},
                        onOpenScanner = {},
                    )
                }
            }
        }

        val scanBounds = composeRule.onNodeWithText("Scan").getUnclippedBoundsInRoot()
        val convertBounds = composeRule.onNodeWithText("Convert").getUnclippedBoundsInRoot()
        val imagesBounds = composeRule.onNodeWithText("Images").getUnclippedBoundsInRoot()

        assertTrue(
            "Expected first two tiles on the same row on compact width",
            abs(scanBounds.top.value - convertBounds.top.value) < 4f,
        )
        assertTrue(
            "Expected third tile on the second row on compact width",
            imagesBounds.top > scanBounds.bottom,
        )
    }

    @Test
    fun toolsScreen_centersWidthCappedContentOnTablet() {
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(width = 1000.dp, height = 800.dp)) {
                    ToolsScreen(documents = listOf(sampleDoc))
                }
            }
        }

        val pagesHeaderBounds = composeRule.onNodeWithText("Pages").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected ToolsScreen content to be centered within max width on tablet (left=${pagesHeaderBounds.left})",
            pagesHeaderBounds.left > 100.dp,
        )
    }

    @Test
    fun profileSettingsSheet_wrapsFourOptionGroupsToTwoByTwoOn360dpPhone() {
        var profile by mutableStateOf(UserProfilePreferences())

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(width = 360.dp, height = 780.dp)) {
                    ProfileSettingsSheet(
                        profile = profile,
                        savedSignatures = emptyList(),
                        onUpdateProfile = { transform -> profile = transform(profile) },
                        onDeleteSignature = {},
                        onLoadSignatureBitmap = { null },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Theme picker radio dialog -> 4-option Theme mode displays all options cleanly on 360dp width
        composeRule.onNodeWithTag("settings_theme_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("theme_mode_system").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_light").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_dark").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_amoled").assertIsDisplayed()
        composeRule.onNodeWithText("AMOLED").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()

        composeRule.onNodeWithTag("theme_mode_amoled").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(ThemeMode.AMOLED.key, profile.themeMode) }

        // Default opening mode radio dialog -> 4-option Default opening mode displays Read/Edit/Annotate/Sign
        composeRule.onNodeWithTag("settings_opening_mode_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_mode_read").assertIsDisplayed()
        composeRule.onNodeWithTag("editor_mode_edit").assertIsDisplayed()
        composeRule.onNodeWithTag("editor_mode_annotate").assertIsDisplayed()
        composeRule.onNodeWithTag("editor_mode_sign").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()

        composeRule.onNodeWithTag("editor_mode_sign").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(EditorMode.Sign, profile.defaultEditorMode) }
    }
}
