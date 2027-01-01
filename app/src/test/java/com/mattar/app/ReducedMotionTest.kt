package com.mattar.app

import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCardSkeleton
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.DocumentRowSkeleton
import com.mattar.app.designsystem.components.MattarBottomBar
import com.mattar.app.designsystem.components.MattarNavigationRail
import com.mattar.app.designsystem.components.springContainerSelectable
import com.mattar.app.designsystem.theme.MattarDarkSurfaceTheme
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.create.scanner.AutoScanModeButton
import com.mattar.app.features.create.scanner.AutoScanPhase
import com.mattar.app.features.create.scanner.CapturedPageFlyOverlay
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LiveDocumentOverlayCanvas
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.settings.ProfileSettingsSheet
import com.mattar.app.features.viewer.AnnotateToolStrip
import com.mattar.app.features.viewer.EditorModeMenuButton
import com.mattar.app.features.viewer.EditorViewSplitButton
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.AppTab
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.ThemeMode
import com.mattar.app.model.UserProfilePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ReducedMotionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun mattarMotion_reducedMotionSchemeReturnsSnapSpecsAndShimmerSpec() {
        val reduced = MattarMotion.reducedMotionScheme
        assertTrue(reduced.defaultSpatialSpec<Float>() is SnapSpec)
        assertTrue(reduced.fastSpatialSpec<Float>() is SnapSpec)
        assertTrue(reduced.slowSpatialSpec<Float>() is SnapSpec)
        assertTrue(reduced.defaultEffectsSpec<Float>() is SnapSpec)
        assertTrue(reduced.fastEffectsSpec<Float>() is SnapSpec)
        assertTrue(reduced.slowEffectsSpec<Float>() is SnapSpec)

        assertSame(reduced, MattarMotion.motionScheme(reducedMotion = true))
        assertNotSame(reduced, MattarMotion.motionScheme(reducedMotion = false))

        val shimmer = MattarMotion.shimmerSpec()
        assertEquals(RepeatMode.Reverse, shimmer.repeatMode)
        val tween = shimmer.animation as? TweenSpec<Float>
        assertTrue("Expected TweenSpec for shimmerSpec()", tween != null)
        assertEquals(850, tween!!.durationMillis)
        assertEquals(LinearEasing, tween.easing)
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun mattarThemeAndDarkSurfaceTheme_switchMotionSchemeForInAppAndSystemReducedMotion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalScale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        try {
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            var lightNormalScheme: MotionScheme? = null
            var darkSurfaceNormalScheme: MotionScheme? = null
            var lightReducedScheme: MotionScheme? = null
            var darkSurfaceReducedScheme: MotionScheme? = null

            composeRule.setContent {
                MattarTheme(themeMode = ThemeMode.LIGHT.key, reduceMotion = false) {
                    lightNormalScheme = MaterialTheme.motionScheme
                    MattarDarkSurfaceTheme {
                        darkSurfaceNormalScheme = MaterialTheme.motionScheme
                    }
                }
                MattarTheme(themeMode = ThemeMode.LIGHT.key, reduceMotion = true) {
                    lightReducedScheme = MaterialTheme.motionScheme
                    MattarDarkSurfaceTheme {
                        darkSurfaceReducedScheme = MaterialTheme.motionScheme
                    }
                }
            }
            composeRule.waitForIdle()

            assertNotSame(MattarMotion.reducedMotionScheme, lightNormalScheme)
            assertNotSame(MattarMotion.reducedMotionScheme, darkSurfaceNormalScheme)
            assertSame(MattarMotion.reducedMotionScheme, lightReducedScheme)
            assertSame(MattarMotion.reducedMotionScheme, darkSurfaceReducedScheme)

            // Simulate Android Remove animations (ANIMATOR_DURATION_SCALE == 0f)
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            context.contentResolver.notifyChange(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                null,
            )
            composeRule.waitForIdle()

            assertSame(MattarMotion.reducedMotionScheme, lightNormalScheme)
            assertSame(MattarMotion.reducedMotionScheme, darkSurfaceNormalScheme)
        } finally {
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }

    @Test
    fun documentSkeletons_renderStaticUnderReducedMotionAndShimmerUnderNormalMotion() {
        var reducedMotion by mutableStateOf(true)
        composeRule.setContent {
            MattarTheme(reduceMotion = reducedMotion) {
                Column {
                    DocumentRowSkeleton(modifier = Modifier.testTag("row_skeleton"))
                    DocumentGridCardSkeleton(modifier = Modifier.testTag("grid_skeleton"))
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("row_skeleton").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_skeleton").assertIsDisplayed()

        // Switch to normal motion and verify centralized shimmer renders cleanly
        reducedMotion = false
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithTag("row_skeleton").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_skeleton").assertIsDisplayed()
    }

    @Test
    fun springContainerSelectableAndNavigationChrome_updateImmediatelyUnderReducedMotion() {
        var itemSelected by mutableStateOf(false)
        var selectedTab by mutableStateOf(AppTab.Home)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .size(width = 120.dp, height = 48.dp)
                            .testTag("selectable_chip")
                            .springContainerSelectable(
                                selected = itemSelected,
                                shape = RoundedCornerShape(12.dp),
                                color = Color.LightGray,
                                onClick = { itemSelected = !itemSelected },
                            ),
                    ) {
                        Text("Filter")
                    }
                    MattarBottomBar(
                        selected = selectedTab,
                        onSelect = { selectedTab = it },
                    )
                    MattarNavigationRail(
                        selected = selectedTab,
                        onSelect = { selectedTab = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("selectable_chip").performClick()
        composeRule.waitForIdle()
        assertTrue(itemSelected)
        composeRule.onNodeWithTag("selectable_chip").assertIsSelected()

        composeRule.onNodeWithTag("nav_rail_files").performClick()
        composeRule.waitForIdle()
        assertEquals(AppTab.Files, selectedTab)
        composeRule.onNodeWithTag("nav_rail_files").assertIsSelected()
    }

    @Test
    fun scannerComponents_renderStaticAndCompleteFlyOverlayReliablyUnderReducedMotion() {
        var finishedCount by mutableIntStateOf(0)
        var animationKey by mutableIntStateOf(1)
        var autoEnabled by mutableStateOf(true)
        val dummyBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val quad = DocumentQuad(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.9f, 0.1f),
            bottomRight = NormalizedPoint(0.9f, 0.9f),
            bottomLeft = NormalizedPoint(0.1f, 0.9f),
        )

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                MattarTheme(reduceMotion = true) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LiveDocumentOverlayCanvas(
                            quad = quad,
                            detected = true,
                            phase = AutoScanPhase.ALIGNING,
                            showGrid = true,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("scanner_overlay"),
                        )
                        AutoScanModeButton(
                            autoEnabled = autoEnabled,
                            isLockingOn = true,
                            onClick = { autoEnabled = !autoEnabled },
                            modifier = Modifier.testTag("auto_scan_btn"),
                        )
                        CapturedPageFlyOverlay(
                            bitmaps = listOf(dummyBitmap),
                            animationKey = animationKey,
                            onFinished = { finishedCount++ },
                        )
                    }
                }
            }
            // One frame is enough for LaunchedEffect under reduced motion (no 230ms+ glide delay)
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertEquals(1, finishedCount)

            // Subsequent capture increments animationKey and still completes reliably
            Snapshot.withMutableSnapshot { animationKey = 2 }
            composeRule.mainClock.advanceTimeBy(32L)
            composeRule.waitForIdle()
            assertEquals(2, finishedCount)

            composeRule.onNodeWithTag("scanner_overlay").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Auto-scan mode").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertFalse(autoEnabled)
        } finally {
            dummyBitmap.recycle()
        }
    }

    @Test
    fun scannerComponents_triggerZeroRecompositionsAcrossFramesUnderReducedMotion() {
        var hostRecompositions = 0
        var overlayDraws = 0
        var buttonDraws = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                hostRecompositions++
                Box(modifier = Modifier.fillMaxSize()) {
                    LiveDocumentOverlayCanvas(
                        quad = DocumentQuad.DEFAULT_INSET,
                        detected = true,
                        phase = AutoScanPhase.HOLD_STEADY,
                        showGrid = true,
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                overlayDraws++
                                drawContent()
                            },
                    )
                    AutoScanModeButton(
                        autoEnabled = true,
                        isLockingOn = true,
                        onClick = {},
                        modifier = Modifier.drawWithContent {
                            buttonDraws++
                            drawContent()
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val settledRecompositions = hostRecompositions
        val settledOverlayDraws = overlayDraws
        val settledButtonDraws = buttonDraws
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()

        assertEquals(
            "Reduced-motion scanner overlay and auto-scan button must not recompose across frames",
            settledRecompositions,
            hostRecompositions,
        )
        assertEquals(
            "Reduced-motion LiveDocumentOverlayCanvas must not invalidate draw across frames",
            settledOverlayDraws,
            overlayDraws,
        )
        assertEquals(
            "Reduced-motion AutoScanModeButton must not invalidate draw across frames",
            settledButtonDraws,
            buttonDraws,
        )
    }

    @Test
    fun profileSettingsSheet_switchesDestinationsCleanlyUnderReducedMotion() {
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                ProfileSettingsSheet(
                    profile = UserProfilePreferences(reduceMotion = true),
                    savedSignatures = emptyList(),
                    onUpdateProfile = {},
                    onDeleteSignature = {},
                    onLoadSignatureBitmap = { null },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_category_storage").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_theme_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_mode_system").assertIsDisplayed()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_theme_row").assertIsDisplayed()
    }

    @Test
    fun documentPickerDialog_dismissesImmediatelyUnderReducedMotionAndPreservesDelayUnderNormalMotion() {
        val sampleDoc = PdfDocument(
            id = "doc-1",
            name = "Contract.pdf",
            filePath = "/tmp/Contract.pdf",
            sizeBytes = 64_000L,
            pageCount = 4,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
        )

        var reducedDismissed = false
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                DocumentPickerDialog(
                    documents = listOf(sampleDoc),
                    title = "Select PDF",
                    multiSelect = false,
                    onDismiss = { reducedDismissed = true },
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select PDF").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_close_button").assertIsDisplayed()

        // Closing under reduced motion invokes onDismiss immediately without 300ms delay
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("picker_close_button").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue("DocumentPickerDialog must dismiss immediately under reduced motion", reducedDismissed)
    }

    @Test
    fun documentPickerDialog_keepsNormalMotionDismissBehaviorWhenReducedMotionDisabled() {
        val sampleDoc = PdfDocument(
            id = "doc-2",
            name = "Invoice.pdf",
            filePath = "/tmp/Invoice.pdf",
            sizeBytes = 32_000L,
            pageCount = 1,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
        )

        var normalDismissed = false
        composeRule.setContent {
            MattarTheme(reduceMotion = false) {
                DocumentPickerDialog(
                    documents = listOf(sampleDoc),
                    title = "Select PDF",
                    multiSelect = false,
                    onDismiss = { normalDismissed = true },
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Select PDF").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_close_button").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("picker_close_button").performClick()
        composeRule.mainClock.advanceTimeBy(50L)
        assertFalse("Normal motion should wait for exit transition before onDismiss", normalDismissed)

        composeRule.mainClock.advanceTimeBy(400L)
        assertTrue("Normal motion should invoke onDismiss after transition duration", normalDismissed)
    }

    @Test
    fun documentBrowseTabBar_switchesPagerPageImmediatelyUnderReducedMotion() {
        val tabs = listOf(
            DocumentBrowseTabKey.All to "All",
            DocumentBrowseTabKey.Recent to "Recent",
            DocumentBrowseTabKey.Starred to "Favorites",
            DocumentBrowseTabKey.Folder("Invoices") to "Invoices",
        )
        var selectedTab by mutableStateOf<DocumentBrowseTabKey>(DocumentBrowseTabKey.All)
        lateinit var capturedPagerState: PagerState

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
                capturedPagerState = pagerState
                Column(modifier = Modifier.fillMaxSize()) {
                    DocumentBrowseTabBar(
                        tabItems = tabs,
                        selectedTabKey = selectedTab,
                        pagerState = pagerState,
                        tabTestTagPrefix = "browse_tab",
                        onSelectTab = { selectedTab = it },
                    )
                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                        Text("Page $page")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, capturedPagerState.currentPage)

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("browse_tab_invoices").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        assertEquals(DocumentBrowseTabKey.Folder("Invoices"), selectedTab)
        assertEquals(
            "DocumentBrowseTabBar should jump immediately to target page under reduced motion",
            3,
            capturedPagerState.currentPage,
        )
        assertEquals(0f, capturedPagerState.currentPageOffsetFraction, 0.001f)
        composeRule.onNodeWithTag("browse_tab_invoices").assertIsSelected()
    }

    @Test
    fun viewerAnnotateStripAndSplitButton_updateImmediatelyUnderReducedMotion() {
        var activeTool by mutableStateOf(AnnotateTool.Highlight)
        var hasTuneButton by mutableStateOf(true)
        var splitExpanded by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                Column(modifier = Modifier.fillMaxSize()) {
                    AnnotateToolStrip(
                        activeTool = activeTool,
                        highlighterColor = 0xFFFFFF00.toInt(),
                        penColor = 0xFF000000.toInt(),
                        underlineColor = 0xFFEF4444.toInt(),
                        strikeoutColor = 0xFFEF4444.toInt(),
                        shapeColor = 0xFF3B82F6.toInt(),
                        onSelectTool = { tool, _ -> activeTool = tool },
                        hasCompanionTuneButton = hasTuneButton,
                    )
                    EditorViewSplitButton(
                        primaryMode = EditorMode.Annotate,
                        expanded = splitExpanded,
                        onPrimaryClick = {},
                        onToggleMenu = { splitExpanded = !splitExpanded },
                        onDismiss = { splitExpanded = false },
                        onSelectMode = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot {
            activeTool = AnnotateTool.Stamp
            hasTuneButton = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("annotate_toolbar_scroll").assertIsDisplayed()

        composeRule.onNodeWithTag("viewer_edit_split_menu").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        assertTrue("Split button menu should toggle expanded immediately", splitExpanded)
        composeRule.onNodeWithTag("split_menu_edit").assertIsDisplayed()
    }

    @Test
    fun editorModeMenuButton_togglesAndSelectsModeImmediatelyUnderReducedMotion() {
        var currentMode by mutableStateOf(EditorMode.Annotate)
        var expanded by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                EditorModeMenuButton(
                    currentMode = currentMode,
                    expanded = expanded,
                    onToggle = { expanded = !expanded },
                    onDismiss = { expanded = false },
                    onSelectMode = { mode ->
                        currentMode = mode
                        expanded = false
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_mode_switcher").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("viewer_mode_switcher").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        assertTrue("EditorModeMenuButton should toggle expanded immediately under reduced motion", expanded)
        composeRule.onNodeWithTag("mode_menu_edit").assertIsDisplayed()

        composeRule.onNodeWithTag("mode_menu_edit").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        assertEquals(EditorMode.Edit, currentMode)
        assertFalse("EditorModeMenuButton should collapse immediately after selecting a mode", expanded)
    }

    @Test
    fun documentPickerDialog_switchesCategoryTabsImmediatelyUnderReducedMotion() {
        val docs = listOf(
            PdfDocument(
                id = "doc-downloads",
                name = "Report.pdf",
                filePath = "/tmp/Report.pdf",
                sizeBytes = 2048L,
                pageCount = 2,
                addedAt = 1_700_000_000_000L,
                modifiedAt = 1_700_000_000_000L,
                folderName = "Downloads",
            ),
            PdfDocument(
                id = "doc-invoices",
                name = "Invoice-2026.pdf",
                filePath = "/tmp/Invoice-2026.pdf",
                sizeBytes = 4096L,
                pageCount = 1,
                addedAt = 1_700_000_100_000L,
                modifiedAt = 1_700_000_100_000L,
                folderName = "Invoices",
            ),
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

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Invoices").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("picker_tab_invoices").assertIsSelected()
        composeRule.onNodeWithText("Invoice-2026").assertIsDisplayed()
    }
}
