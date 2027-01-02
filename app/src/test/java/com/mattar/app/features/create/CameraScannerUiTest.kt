package com.mattar.app.features.create

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.camera.core.ImageCapture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScanExportStage
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.MattarDarkSurfaceTheme
import com.mattar.app.designsystem.theme.MattarExtendedColors
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.create.scanner.AutoScanModeButton
import com.mattar.app.features.create.scanner.AutoScanPhase
import com.mattar.app.features.create.scanner.AutoScanTracker
import com.mattar.app.features.create.scanner.CameraScannerState
import com.mattar.app.features.create.scanner.CameraScannerViewfinderScreen
import com.mattar.app.features.create.scanner.CapturedPageFlyOverlay
import com.mattar.app.features.create.scanner.CropHandle
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LiveDocumentOverlayCanvas
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.create.scanner.ScannerStatusHint
import com.mattar.app.features.create.scanner.ShutterButton
import com.mattar.app.features.create.scanner.computeCapturedFlyCardSize
import com.mattar.app.features.create.scanner.formatCropHandleReadout
import com.mattar.app.features.create.scanner.mapQuadRawToRotated
import com.mattar.app.features.create.scanner.nudgeDocumentQuad
import com.mattar.app.features.create.scanner.rawToVisualQuadIndex
import com.mattar.app.features.create.scanner.resolveMagnifierLoupeCorner
import com.mattar.app.features.create.scanner.visualToRawQuadIndex
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraScannerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun scannerSourceFiles_containZeroHardcodedHexColorLiterals() {
        val repoRoot = File(System.getProperty("user.dir") ?: ".").let { dir ->
            if (File(dir, "app/src/main").exists()) dir else dir.parentFile ?: dir
        }
        val files = listOf(
            File(repoRoot, "app/src/main/java/com/mattar/app/features/create/CameraScannerSheet.kt"),
            File(repoRoot, "app/src/main/java/com/mattar/app/features/create/scanner/ScannerComponents.kt"),
        )
        val hexRegex = Regex("""Color\(0x[0-9A-Fa-f]+\)""")
        files.forEach { file ->
            assertTrue("Expected source file to exist: ${file.absolutePath}", file.exists())
            val matches = hexRegex.findAll(file.readText()).map { it.value }.toList()
            assertTrue(
                "Expected 0 hardcoded Color(0x...) literals in ${file.name}, found: $matches",
                matches.isEmpty(),
            )
        }
    }

    @Test
    fun darkViewfinderTheme_staysDarkInLightModeAndTracksAccentPalette() {
        var oceanScheme: ColorScheme? = null
        var emeraldScheme: ColorScheme? = null
        var oceanExtended: MattarExtendedColors? = null

        composeRule.setContent {
            MattarTheme(
                themeMode = "light",
                useDynamicColor = false,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                MattarDarkSurfaceTheme {
                    oceanScheme = MaterialTheme.colorScheme
                    oceanExtended = LocalMattarExtendedColors.current
                    LiveDocumentOverlayCanvas(
                        quad = DocumentQuad.DEFAULT_INSET,
                        detected = true,
                        phase = AutoScanPhase.HOLD_STEADY,
                        showGrid = true,
                    )
                    AutoScanModeButton(
                        autoEnabled = true,
                        isLockingOn = true,
                        onClick = {},
                    )
                }
            }
            MattarTheme(
                themeMode = "light",
                useDynamicColor = false,
                accentPalette = AccentPalette.EMERALD_TEAL.key,
            ) {
                MattarDarkSurfaceTheme {
                    emeraldScheme = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        val ocean = requireNotNull(oceanScheme)
        val emerald = requireNotNull(emeraldScheme)
        val extended = requireNotNull(oceanExtended)
        assertTrue(
            "Viewfinder surface must remain dark even in Light mode",
            ocean.surfaceContainerLowest.luminance() < 0.12f,
        )
        assertNotEquals(
            "Changing accent palette must update dark viewfinder primary token",
            ocean.primary,
            emerald.primary,
        )
        assertNotEquals(
            "Changing accent palette must update dark viewfinder primaryContainer token",
            ocean.primaryContainer,
            emerald.primaryContainer,
        )
        assertEquals(Color(0xFF34D399), extended.success)
    }

    @Test
    fun statusBadgeLabel_isConciseAndNeverExposesInternalDewarpDiagnostics() {
        val dummyBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            val flatPage = ScannedPageItem(
                rawBitmap = dummyBmp,
                cleanPage = false,
                flattenPage = true,
                removeFingers = false,
                autoCropConfidence = 0.88f,
            )
            val appContext = RuntimeEnvironment.getApplication()
            val flatLabelRes = buildScanStatusBadgeLabel(
                page = flatPage,
                dewarpStatus = DewarpStatus.ALREADY_FLAT,
                fingersDetected = false,
            )
            assertEquals(R.string.scanner_status_badge_auto_cropped, flatLabelRes)
            val flatLabel = appContext.getString(flatLabelRes!!)
            assertEquals("Auto-cropped", flatLabel)
            assertFalse(flatLabel.contains("Dewarp", ignoreCase = true))
            assertFalse(flatLabel.contains("%"))

            val enhancedPage = flatPage.copy(cleanPage = true)
            val enhancedLabelRes = buildScanStatusBadgeLabel(
                page = enhancedPage,
                dewarpStatus = DewarpStatus.NOT_REQUESTED,
                fingersDetected = false,
            )
            assertEquals(R.string.scanner_status_badge_enhanced, enhancedLabelRes)
            assertEquals("Enhanced", appContext.getString(enhancedLabelRes!!))

            val plainPage = ScannedPageItem(
                rawBitmap = dummyBmp,
                cleanPage = false,
                flattenPage = false,
                removeFingers = false,
                autoCropConfidence = 0.0f,
            )
            assertNull(
                buildScanStatusBadgeLabel(
                    page = plainPage,
                    dewarpStatus = DewarpStatus.NOT_REQUESTED,
                    fingersDetected = false,
                ),
            )
        } finally {
            dummyBmp.recycle()
        }
    }

    @Test
    fun studioTopHud_doesNotOverlapComparePillOnNarrowPhoneViewport() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                Box(modifier = Modifier.width(320.dp)) {
                    ScanPreviewTopHud(
                        statusLabel = "Enhanced",
                        compareOriginal = false,
                        onToggleCompare = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val statusBounds = composeRule.onNodeWithText("Enhanced").getUnclippedBoundsInRoot()
        val compareBounds = composeRule.onNodeWithText("Compare").getUnclippedBoundsInRoot()
        assertTrue(
            "Status badge right (${statusBounds.right}) must sit left of Compare pill left (${compareBounds.left})",
            statusBounds.right <= compareBounds.left,
        )
    }

    @Test
    fun studioCropToolPanel_rendersSingleRowDockAndTopRightRotateControls() {
        var autoClicks = 0
        var fullClicks = 0
        var splitClicks = 0
        var nudgeToggles = 0
        var rotLeftClicks = 0
        var rotRightClicks = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                androidx.compose.foundation.layout.Column(modifier = Modifier.width(320.dp)) {
                    ScanCropRotateControls(
                        onRotateLeft = { rotLeftClicks++ },
                        onRotateRight = { rotRightClicks++ },
                    )
                    ScanCropToolPanel(
                        onAutoCrop = { autoClicks++ },
                        onFullFrame = { fullClicks++ },
                        onSplitSpread = { splitClicks++ },
                        nudgeExpanded = false,
                        onToggleNudge = { nudgeToggles++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val autoBounds = composeRule.onNodeWithText("Auto").getUnclippedBoundsInRoot()
        val fullBounds = composeRule.onNodeWithText("Full").getUnclippedBoundsInRoot()
        val splitBounds = composeRule.onNodeWithText("Split").getUnclippedBoundsInRoot()
        val nudgeBounds = composeRule.onNodeWithText("Nudge").getUnclippedBoundsInRoot()

        // Single compact row: Auto, Full, Split, Nudge left-to-right without horizontal overlap
        assertTrue(autoBounds.right <= fullBounds.left)
        assertTrue(fullBounds.right <= splitBounds.left)
        assertTrue(splitBounds.right <= nudgeBounds.left)
        assertTrue(autoBounds.height >= 48.dp)
        assertTrue(fullBounds.height >= 48.dp)
        assertTrue(splitBounds.height >= 48.dp)
        assertTrue(nudgeBounds.height >= 48.dp)

        // Compact 48dp rotate icon buttons
        val rotLeftNode = composeRule.onNodeWithContentDescription("Rotate left 90 degrees").assertIsDisplayed()
        val rotRightNode = composeRule.onNodeWithContentDescription("Rotate right 90 degrees").assertIsDisplayed()
        val rotLeftBounds = rotLeftNode.getUnclippedBoundsInRoot()
        val rotRightBounds = rotRightNode.getUnclippedBoundsInRoot()
        assertTrue(rotLeftBounds.width >= 48.dp && rotLeftBounds.height >= 48.dp)
        assertTrue(rotRightBounds.width >= 48.dp && rotRightBounds.height >= 48.dp)

        composeRule.onNodeWithText("Auto").performClick()
        composeRule.onNodeWithText("Full").performClick()
        composeRule.onNodeWithText("Split").performClick()
        composeRule.onNodeWithText("Nudge").performClick()
        rotLeftNode.performClick()
        rotRightNode.performClick()
        assertEquals(1, autoClicks)
        assertEquals(1, fullClicks)
        assertEquals(1, splitClicks)
        assertEquals(1, nudgeToggles)
        assertEquals(1, rotLeftClicks)
        assertEquals(1, rotRightClicks)
    }

    @Test
    fun permissionFallback_switchesGrantCameraToOpenSettingsWhenPermanentlyDenied() {
        var requested = 0
        var openedSettings = 0
        var sampleClicks = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                ScannerPermissionFallback(
                    hasCameraPermission = false,
                    isPermanentlyDenied = false,
                    onRequestPermission = { requested++ },
                    onOpenSettings = { openedSettings++ },
                    onSampleScan = { sampleClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Grant camera").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sample scan").assertIsDisplayed().performClick()
        assertEquals(1, requested)
        assertEquals(0, openedSettings)
        assertEquals(1, sampleClicks)
    }

    @Test
    fun permissionFallback_permanentlyDeniedShowsOpenSettings() {
        var openedSettings = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                ScannerPermissionFallback(
                    hasCameraPermission = false,
                    isPermanentlyDenied = true,
                    onRequestPermission = {},
                    onOpenSettings = { openedSettings++ },
                    onSampleScan = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Open Settings").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sample scan").assertIsDisplayed()
        assertEquals(1, openedSettings)
    }

    @Test
    fun discardConfirmDialog_displaysPageCountAndHandlesKeepOrDiscard() {
        var kept = 0
        var discarded = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                DiscardScanConfirmDialog(
                    pageCount = 3,
                    onKeepScanning = { kept++ },
                    onConfirmDiscard = { discarded++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Discard scan?").assertIsDisplayed()
        composeRule.onNodeWithText("You have 3 captured pages. Closing now will discard this scan session.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Keep scanning").performClick()
        composeRule.onNodeWithText("Discard").performClick()
        assertEquals(1, kept)
        assertEquals(1, discarded)
    }

    @Test
    fun cameraScannerSheet_closeWithZeroPagesExitsImmediatelyWithoutDialog() {
        var dismissed = 0

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = { dismissed++ },
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Close scanner").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissed)
        composeRule.onNodeWithText("Discard scan?").assertDoesNotExist()
    }

    @Test
    fun cameraScannerSheet_singlePageDeleteShowsUndoAndClosePromptsDiscard() {
        var dismissed = 0

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = { dismissed++ },
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        // Capture a sample page -> enters Review Studio
        composeRule.onNodeWithText("Sample scan").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Delete page"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Single-page Studio: Delete is available, reorder chevrons are hidden
        composeRule.onNodeWithContentDescription("Delete page").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Move page earlier").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Move page later").assertDoesNotExist()

        // Delete the only page -> Undo snackbar appears at root
        composeRule.onNodeWithContentDescription("Delete page").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Undo"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Page 1 deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        // Tapping Undo restores Page 1 cleanly back into Review Studio
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Delete page"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Return to viewfinder with 1 captured page -> Close prompts discard confirmation
        composeRule.onNodeWithContentDescription("Back to camera").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close scanner").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Discard scan?").assertIsDisplayed()
        composeRule.onNodeWithText("You have 1 captured page. Closing now will discard this scan session.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Keep scanning").performClick()
        composeRule.waitForIdle()
        assertEquals(0, dismissed)

        // Tapping Close again and confirming Discard exits
        composeRule.onNodeWithContentDescription("Close scanner").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun captureErrorBanner_displaysMessageAndInvokesRetryAndDismiss() {
        var retries = 0
        var dismissals = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                ScannerCaptureErrorBanner(
                    message = "Couldn't capture page. Hold steady and try again.",
                    onRetry = { retries++ },
                    onDismiss = { dismissals++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Couldn't capture page. Hold steady and try again.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("Dismiss error").assertIsDisplayed().performClick()
        assertEquals(1, retries)
        assertEquals(1, dismissals)
    }

    @Test
    fun permissionFallback_hidesSampleScanInReleaseModeAndOffersGalleryAndRetryCamera() {
        var retried = 0
        var imported = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                ScannerPermissionFallback(
                    hasCameraPermission = true,
                    isPermanentlyDenied = false,
                    cameraError = UiText.DynamicString("Camera hardware busy"),
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onRetryCamera = { retried++ },
                    onImportFromGallery = { imported++ },
                    onSampleScan = {},
                    showSampleScan = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sample scan").assertDoesNotExist()
        composeRule.onNodeWithText("Camera hardware busy", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Couldn't start the camera", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Retry camera").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Import from gallery").assertIsDisplayed().performClick()
        assertEquals(1, retried)
        assertEquals(1, imported)
    }

    @Test
    fun shutterAutoScanAndStudioToolButton_exposeAccessibilitySemanticsAndMin48DpTargets() {
        var shutterClicks = 0
        var autoClicks = 0
        var toolClicks = 0

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                androidx.compose.foundation.layout.Column {
                    ShutterButton(
                        isCapturing = false,
                        autoScanProgress = 0f,
                        autoScanActive = false,
                        onClick = { shutterClicks++ },
                        enabled = false,
                    )
                    AutoScanModeButton(
                        autoEnabled = true,
                        isLockingOn = true,
                        onClick = { autoClicks++ },
                    )
                    ScanToolButton(
                        label = "Clean",
                        icon = MaterialSymbols.CleaningServices,
                        selected = false,
                        badgeActive = true,
                        onClick = { toolClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Disabled shutter button must advertise Role.Button, "Camera unavailable" state, and ignore clicks
        composeRule.onNodeWithContentDescription("Capture page")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Camera unavailable"))
            .assertIsNotEnabled()
            .performClick()
        assertEquals(0, shutterClicks)

        // AutoScanModeButton must advertise Role.Switch, dynamic state, and >= 48dp bounds
        val autoNode = composeRule.onNodeWithContentDescription("Auto-scan mode")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Auto-scan locking on"))
        val autoBounds = autoNode.getUnclippedBoundsInRoot()
        assertTrue(autoBounds.right - autoBounds.left >= 48.dp)
        assertTrue(autoBounds.bottom - autoBounds.top >= 48.dp)
        autoNode.performClick()
        assertEquals(1, autoClicks)

        // ScanToolButton must advertise Role.Tab, "Active" state when badgeActive=true, and >= 48dp height
        val toolNode = composeRule.onNodeWithText("Clean")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active"))
        val toolBounds = toolNode.getUnclippedBoundsInRoot()
        assertTrue(toolBounds.bottom - toolBounds.top >= 48.dp)
        toolNode.performClick()
        assertEquals(1, toolClicks)
    }

    @Test
    fun liveDocumentOverlayAndAutoScanButton_gateIdleAnimationsWithZeroRecompositions() {
        var detected by mutableStateOf(false)
        var showCheckmark by mutableStateOf(false)
        var phase by mutableStateOf(AutoScanPhase.SEARCHING)
        var secondaryQuad by mutableStateOf<DocumentQuad?>(null)
        var autoEnabled by mutableStateOf(false)
        var isLockingOn by mutableStateOf(false)
        var hostRecompositions = 0
        var overlayDraws = 0
        var buttonDraws = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MattarTheme(themeMode = "dark", reduceMotion = false) {
                hostRecompositions++
                SideEffect { }
                androidx.compose.foundation.layout.Column {
                    LiveDocumentOverlayCanvas(
                        quad = DocumentQuad.DEFAULT_INSET,
                        detected = detected,
                        phase = phase,
                        showGrid = true,
                        secondaryQuad = secondaryQuad,
                        showCheckmark = showCheckmark,
                        spineX = if (secondaryQuad != null) 0.5f else null,
                        modifier = Modifier
                            .size(200.dp)
                            .drawWithContent {
                                overlayDraws++
                                drawContent()
                            },
                    )
                    AutoScanModeButton(
                        autoEnabled = autoEnabled,
                        isLockingOn = isLockingOn,
                        onClick = { autoEnabled = !autoEnabled },
                        modifier = Modifier.drawWithContent {
                            buttonDraws++
                            drawContent()
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Idle (!detected) overlay + manual (!autoEnabled) button: zero recompositions or draws across frame advances
        val idleRecompositions = hostRecompositions
        val idleOverlayDraws = overlayDraws
        val idleButtonDraws = buttonDraws
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        assertEquals(
            "Idle overlay and manual auto-scan button must trigger zero recompositions",
            idleRecompositions,
            hostRecompositions,
        )
        assertEquals(
            "Idle (!detected) LiveDocumentOverlayCanvas must not invalidate draw across frames",
            idleOverlayDraws,
            overlayDraws,
        )
        assertEquals(
            "Manual (!autoEnabled) AutoScanModeButton must not invalidate draw across frames",
            idleButtonDraws,
            buttonDraws,
        )

        // Confirmed overlay (detected = true, showCheckmark = true): settles and stops ticking
        Snapshot.withMutableSnapshot {
            detected = true
            showCheckmark = true
            phase = AutoScanPhase.ALREADY_SCANNED
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        val confirmedRecompositions = hostRecompositions
        val confirmedOverlayDraws = overlayDraws
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        assertEquals(
            "Confirmed overlay must trigger zero recompositions after settling",
            confirmedRecompositions,
            hostRecompositions,
        )
        assertEquals(
            "Confirmed overlay must not invalidate draw after settling",
            confirmedOverlayDraws,
            overlayDraws,
        )

        // Active sweep (2-page spread) + active auto-scan button: animates in draw phase without recomposing host
        Snapshot.withMutableSnapshot {
            showCheckmark = false
            phase = AutoScanPhase.HOLD_STEADY
            secondaryQuad = DocumentQuad(
                topLeft = NormalizedPoint(0.52f, 0.14f),
                topRight = NormalizedPoint(0.92f, 0.16f),
                bottomRight = NormalizedPoint(0.90f, 0.86f),
                bottomLeft = NormalizedPoint(0.52f, 0.84f),
            )
            autoEnabled = true
            isLockingOn = true
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val activeHostRecompositions = hostRecompositions
        repeat(10) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        assertEquals(
            "Active sweep and ring animations must not trigger host recompositions",
            activeHostRecompositions,
            hostRecompositions,
        )
        composeRule.onNodeWithContentDescription("Auto-scan mode")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Auto-scan locking on"))

        // Toggling isLockingOn updates wave amplitude state cleanly without breaking semantics
        Snapshot.withMutableSnapshot {
            isLockingOn = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Auto-scan mode")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Auto-scan on"))
    }

    @Test
    fun studioCropToolPanel_nudgeToolbarAndNudgeDocumentQuadAcrossRotations() {
        var nudgedDx = 0
        var nudgedDy = 0
        var selectedHandle = CropHandle.TOP_LEFT
        var fineStep = false

        val asymmetricQuad = DocumentQuad(
            topLeft = NormalizedPoint(0.10f, 0.15f),
            topRight = NormalizedPoint(0.84f, 0.22f),
            bottomRight = NormalizedPoint(0.90f, 0.78f),
            bottomLeft = NormalizedPoint(0.18f, 0.88f),
        )
        val readout = formatCropHandleReadout(asymmetricQuad, rotationDeg = 0, handle = CropHandle.TOP_LEFT)
        assertEquals("Top-left: 10% across, 15% down", readout)

        // Verify visualToRawQuadIndex / rawToVisualQuadIndex round-trip including negative & >360 angles
        for (rot in listOf(-90, 0, 90, 180, 270, 450)) {
            for (idx in 0 until 4) {
                val rawIdx = visualToRawQuadIndex(idx, rot)
                assertEquals(
                    "rawToVisual(visualToRaw($idx, $rot), $rot) must round-trip",
                    idx,
                    rawToVisualQuadIndex(rawIdx, rot),
                )
            }
        }

        // Verify exact visual corner/edge readouts and nudged coordinates across 0, 90, 180, and 270 degrees
        val cornerDeltas = mapOf(
            CropHandle.TOP_LEFT to (0.03f to 0.04f),
            CropHandle.TOP_RIGHT to (-0.03f to 0.04f),
            CropHandle.BOTTOM_RIGHT to (-0.03f to -0.04f),
            CropHandle.BOTTOM_LEFT to (0.03f to -0.04f),
        )
        val edgeDeltas = mapOf(
            CropHandle.TOP_EDGE to (0f to 0.03f),
            CropHandle.RIGHT_EDGE to (-0.03f to 0f),
            CropHandle.BOTTOM_EDGE to (0f to -0.03f),
            CropHandle.LEFT_EDGE to (0.03f to 0f),
        )

        for (rot in listOf(0, 90, 180, 270)) {
            val beforeDisplayPts = mapQuadRawToRotated(asymmetricQuad, rot).points()

            for ((handle, delta) in cornerDeltas) {
                val (dx, dy) = delta
                val expectedRawIdx = visualToRawQuadIndex(handle.cornerIndex!!, rot)
                val expectedPt = beforeDisplayPts[expectedRawIdx]
                val expectedReadout =
                    "${handle.label}: ${(expectedPt.x * 100f).roundToInt()}% across, " +
                        "${(expectedPt.y * 100f).roundToInt()}% down"
                assertEquals(
                    "Corner readout mismatch for $handle at rotation=$rot",
                    expectedReadout,
                    formatCropHandleReadout(asymmetricQuad, rot, handle),
                )

                val nudgedCorner = nudgeDocumentQuad(
                    rawQuad = asymmetricQuad,
                    rotationDeg = rot,
                    handle = handle,
                    dxNorm = dx,
                    dyNorm = dy,
                )
                assertNotNull("Corner nudge should succeed for $handle at rotation=$rot", nudgedCorner)
                assertTrue("Nudged quad must stay convex for $handle at rotation=$rot", nudgedCorner!!.isConvex())

                val afterDisplayPts = mapQuadRawToRotated(nudgedCorner, rot).points()
                for (i in 0 until 4) {
                    if (i == expectedRawIdx) {
                        assertEquals(beforeDisplayPts[i].x + dx, afterDisplayPts[i].x, 1e-4f)
                        assertEquals(beforeDisplayPts[i].y + dy, afterDisplayPts[i].y, 1e-4f)
                    } else {
                        assertEquals(beforeDisplayPts[i].x, afterDisplayPts[i].x, 1e-4f)
                        assertEquals(beforeDisplayPts[i].y, afterDisplayPts[i].y, 1e-4f)
                    }
                }
            }

            for ((handle, delta) in edgeDeltas) {
                val (dx, dy) = delta
                val rawEdgeStart = visualToRawQuadIndex(handle.edgeIndex!!, rot)
                val rawEdgeEnd = (rawEdgeStart + 1) % 4
                val midX = (beforeDisplayPts[rawEdgeStart].x + beforeDisplayPts[rawEdgeEnd].x) * 0.5f
                val midY = (beforeDisplayPts[rawEdgeStart].y + beforeDisplayPts[rawEdgeEnd].y) * 0.5f
                val expectedReadout =
                    "${handle.label}: ${(midX * 100f).roundToInt()}% across, " +
                        "${(midY * 100f).roundToInt()}% down"
                assertEquals(
                    "Edge readout mismatch for $handle at rotation=$rot",
                    expectedReadout,
                    formatCropHandleReadout(asymmetricQuad, rot, handle),
                )

                val nudgedEdge = nudgeDocumentQuad(
                    rawQuad = asymmetricQuad,
                    rotationDeg = rot,
                    handle = handle,
                    dxNorm = dx,
                    dyNorm = dy,
                )
                assertNotNull("Edge nudge should succeed for $handle at rotation=$rot", nudgedEdge)
                assertTrue("Nudged edge quad must stay convex for $handle at rotation=$rot", nudgedEdge!!.isConvex())

                val afterDisplayPts = mapQuadRawToRotated(nudgedEdge, rot).points()
                for (i in 0 until 4) {
                    if (i == rawEdgeStart || i == rawEdgeEnd) {
                        assertEquals(beforeDisplayPts[i].x + dx, afterDisplayPts[i].x, 1e-4f)
                        assertEquals(beforeDisplayPts[i].y + dy, afterDisplayPts[i].y, 1e-4f)
                    } else {
                        assertEquals(beforeDisplayPts[i].x, afterDisplayPts[i].x, 1e-4f)
                        assertEquals(beforeDisplayPts[i].y, afterDisplayPts[i].y, 1e-4f)
                    }
                }
            }
        }

        // Collapse top-left past bottom-right -> must be rejected (null)
        val invalid = nudgeDocumentQuad(
            rawQuad = asymmetricQuad,
            rotationDeg = 0,
            handle = CropHandle.TOP_LEFT,
            dxNorm = 0.95f,
            dyNorm = 0.95f,
        )
        assertNull("Non-convex or collapsed quad nudge must be rejected", invalid)

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                Box(modifier = Modifier.width(360.dp)) {
                    ScanCropNudgePopover(
                        selectedHandle = selectedHandle,
                        onSelectedHandleChange = { selectedHandle = it },
                        fineStep = fineStep,
                        onToggleFineStep = { fineStep = !fineStep },
                        handleReadout = readout,
                        onNudge = { dx, dy ->
                            nudgedDx = dx
                            nudgedDy = dy
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(readout).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertIsDisplayed().performClick()
        assertEquals(1, nudgedDx)
        assertEquals(0, nudgedDy)

        composeRule.onNodeWithContentDescription("Nudge Top-left down").assertIsDisplayed().performClick()
        assertEquals(0, nudgedDx)
        assertEquals(1, nudgedDy)

        composeRule.onNodeWithText("5%").assertIsDisplayed().performClick()
        assertTrue("Tapping step chip must toggle fine step", fineStep)
    }

    @Test
    fun magnifierLoupeCorner_staysHiddenAtRestAndShowsOnlyDuringDragOrActiveNudge() {
        // At rest with TOP_LEFT selected: loupe must remain hidden (-1) across all rotations
        for (rot in listOf(0, 90, 180, 270)) {
            assertEquals(
                -1,
                resolveMagnifierLoupeCorner(
                    activeCorner = -1,
                    selectedHandle = CropHandle.TOP_LEFT,
                    showMagnifierLoupe = false,
                    rotationDeg = rot,
                ),
            )
            // Active corner drag: activeCorner is already a raw index, so loupe shows on dragged corner
            assertEquals(
                2,
                resolveMagnifierLoupeCorner(
                    activeCorner = 2,
                    selectedHandle = CropHandle.TOP_LEFT,
                    showMagnifierLoupe = false,
                    rotationDeg = rot,
                ),
            )
            // Edge handle while nudging: loupe stays hidden (-1)
            assertEquals(
                -1,
                resolveMagnifierLoupeCorner(
                    activeCorner = -1,
                    selectedHandle = CropHandle.TOP_EDGE,
                    showMagnifierLoupe = true,
                    rotationDeg = rot,
                ),
            )
        }

        // Active popover/keyboard nudge maps visual corner handle to rotated raw index
        assertEquals(
            0,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_LEFT,
                showMagnifierLoupe = true,
                rotationDeg = 0,
            ),
        )
        assertEquals(
            3,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_LEFT,
                showMagnifierLoupe = true,
                rotationDeg = 90,
            ),
        )
        assertEquals(
            2,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_LEFT,
                showMagnifierLoupe = true,
                rotationDeg = 180,
            ),
        )
        assertEquals(
            1,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_LEFT,
                showMagnifierLoupe = true,
                rotationDeg = 270,
            ),
        )
        assertEquals(
            1,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_RIGHT,
                showMagnifierLoupe = true,
                rotationDeg = 0,
            ),
        )
        assertEquals(
            0,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_RIGHT,
                showMagnifierLoupe = true,
                rotationDeg = 90,
            ),
        )
        assertEquals(
            3,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_RIGHT,
                showMagnifierLoupe = true,
                rotationDeg = 180,
            ),
        )
        assertEquals(
            2,
            resolveMagnifierLoupeCorner(
                activeCorner = -1,
                selectedHandle = CropHandle.TOP_RIGHT,
                showMagnifierLoupe = true,
                rotationDeg = 270,
            ),
        )
    }

    @Test
    fun permissionFallback_wrapsButtonsCleanlyInFlowRowOn360DpPhone() {
        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                Box(modifier = Modifier.width(360.dp)) {
                    ScannerPermissionFallback(
                        hasCameraPermission = false,
                        isPermanentlyDenied = false,
                        onRequestPermission = {},
                        onOpenSettings = {},
                        onImportFromGallery = {},
                        onSampleScan = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val grantBounds = composeRule.onNodeWithText("Grant camera").assertIsDisplayed().getUnclippedBoundsInRoot()
        val galleryBounds = composeRule.onNodeWithText("Import from gallery").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Grant camera button must be >= 48dp tall", grantBounds.height >= 48.dp)
        assertTrue("Import from gallery button must be >= 48dp tall", galleryBounds.height >= 48.dp)
        assertTrue(
            "Import from gallery must not clip past 360dp viewport (right=${galleryBounds.right})",
            galleryBounds.right <= 360.dp,
        )
        assertTrue(
            "Buttons must either sit side-by-side without overlap or wrap cleanly onto separate rows",
            grantBounds.right <= galleryBounds.left || grantBounds.bottom <= galleryBounds.top,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun cameraScannerSheet_cropModePortraitMaximizesCanvasAndTogglesNudgePopover() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sample scan").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Crop"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Enter Crop mode
        composeRule.onNodeWithText("Crop").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("crop_canvas")).fetchSemanticsNodes().isNotEmpty()
        }

        // Filmstrip is hidden in Crop mode; canvas retains >= 320dp (>= 50% of 640dp)
        composeRule.onNodeWithContentDescription("Delete page").assertDoesNotExist()
        val canvasBounds = composeRule.onNodeWithTag("crop_canvas").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Crop canvas height >= 320dp on 360x640dp portrait, got ${canvasBounds.height}",
            canvasBounds.height >= 320.dp,
        )

        // Rotate controls remain directly accessible in Crop mode
        composeRule.onNodeWithContentDescription("Rotate left 90 degrees").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rotate right 90 degrees").assertIsDisplayed()

        // Nudge popover is closed at rest, opens on Nudge tap, and dismisses on outside tap or tool switch
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertDoesNotExist()
        composeRule.onNodeWithText("Nudge").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertIsDisplayed()
        composeRule.onNodeWithText("5%").assertIsDisplayed()

        composeRule.onNodeWithTag("crop_nudge_dismiss_scrim").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertDoesNotExist()

        // Re-open Nudge popover and switch tool -> popover dismisses cleanly
        composeRule.onNodeWithText("Nudge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertIsDisplayed()
        composeRule.onNodeWithText("Filters").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Nudge Top-left right").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun cameraScannerSheet_cropModeLandscapePreservesMin180DpCanvasHeight() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sample scan").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Crop"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("Crop").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("crop_canvas")).fetchSemanticsNodes().isNotEmpty()
        }

        val canvasBounds = composeRule.onNodeWithTag("crop_canvas").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Crop canvas height >= 180dp in 640x360dp landscape, got ${canvasBounds.height}",
            canvasBounds.height >= 180.dp,
        )
        composeRule.onNodeWithText("Auto").assertIsDisplayed()
        composeRule.onNodeWithText("Full").assertIsDisplayed()
        composeRule.onNodeWithText("Split").assertIsDisplayed()
        composeRule.onNodeWithText("Nudge").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rotate left 90 degrees").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rotate right 90 degrees").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun cameraScannerSheet_previewDoubleTapZoomDoesNotTriggerCompareOriginal() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sample scan").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Scanned page preview"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Before double-tap: Compare pill shows enhanced state
        composeRule.onNodeWithContentDescription("Compare original")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Showing enhanced"))

        // Double-tap preview image to zoom: must NOT flip compareOriginal to true
        composeRule.onNodeWithContentDescription("Scanned page preview").performTouchInput {
            doubleClick()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Compare original")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Showing enhanced"))

        // Dedicated Compare pill still toggles between enhanced and original views cleanly
        composeRule.onNodeWithContentDescription("Compare original").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Compare original")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Showing original"))
        composeRule.onNodeWithContentDescription("Compare original").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Compare original")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Showing enhanced"))
    }

    @Test
    fun studioRenderQueue_routesResultsToActivePageStateHolderAfterPageSwitch() {
        var activePageId by androidx.compose.runtime.mutableStateOf("page-1")
        var activeSig by androidx.compose.runtime.mutableStateOf(1)

        composeRule.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var renderedLabel by androidx.compose.runtime.remember(activePageId) {
                androidx.compose.runtime.mutableStateOf("unrendered-$activePageId")
            }
            val latestPageId by androidx.compose.runtime.rememberUpdatedState(activePageId)
            val latestSig by androidx.compose.runtime.rememberUpdatedState(activeSig)
            val latestOnResult by androidx.compose.runtime.rememberUpdatedState<(Pair<String, Int>, String) -> Unit>(
                { (reqPageId, reqSig), label ->
                    if (latestPageId == reqPageId && latestSig == reqSig) {
                        renderedLabel = label
                    }
                },
            )
            val queue = androidx.compose.runtime.remember(scope) {
                com.mattar.app.features.create.scanner.ScanRenderQueue<Pair<String, Int>, String>(
                    scope = scope,
                    workerDispatcher = kotlinx.coroutines.Dispatchers.Default,
                    debounceMs = 5L,
                    render = { (pageId, sig) -> "rendered-$pageId-$sig" },
                    onResult = { req, result, _ ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            latestOnResult(req, result)
                        }
                    },
                )
            }
            androidx.compose.runtime.DisposableEffect(queue) {
                onDispose { queue.close() }
            }
            androidx.compose.runtime.LaunchedEffect(activePageId, activeSig) {
                queue.submit(activePageId to activeSig, debounce = false)
            }
            androidx.compose.material3.Text(renderedLabel)
        }

        // Wait for Page 1 to render
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("rendered-page-1-1"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Switch to Page 2 and edit its signature -> must update Page 2's remember(activePageId) state holder!
        composeRule.runOnIdle {
            activePageId = "page-2"
            activeSig = 2
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("rendered-page-2-2"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("rendered-page-2-2").assertIsDisplayed()
    }

    @Test
    fun savingHidesAllEditingControlsAndRestoresThemOnFailure() {
        var finish: ((Boolean) -> Unit)? = null
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = { error("Failed export must leave the scan open") },
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, onFinished -> finish = onFinished },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save PDF")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save PDF").performClick()
        composeRule.onNodeWithText("Saving PDF…").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.waitForIdle()
            finish != null
        }
        composeRule.onNodeWithContentDescription("Delete page").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Scan another page").assertDoesNotExist()
        composeRule.onNodeWithText("Save PDF").assertDoesNotExist()
        composeRule.runOnIdle { requireNotNull(finish)(false) }
        composeRule.onNodeWithContentDescription("Delete page").assertIsDisplayed()
        composeRule.onNodeWithText("Save PDF").assertIsDisplayed()
    }

    @Test
    fun darkViewfinderTheme_updatesSystemBarAppearanceInLightModeAndRestoresOnDispose() {
        var showDarkSurface by mutableStateOf(true)
        var capturedView: android.view.View? = null

        composeRule.setContent {
            MattarTheme(themeMode = "light", useDynamicColor = false) {
                capturedView = LocalView.current
                if (showDarkSurface) {
                    MattarDarkSurfaceTheme {
                        Box(modifier = Modifier.width(10.dp))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val view = requireNotNull(capturedView)
        val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .first()
        val controller = WindowCompat.getInsetsController(activity.window, view)
        assertFalse(
            "Status bar icons must be light (isAppearanceLightStatusBars = false) over dark viewfinder",
            controller.isAppearanceLightStatusBars,
        )
        assertFalse(
            "Navigation bar icons must be light (isAppearanceLightNavigationBars = false) over dark viewfinder",
            controller.isAppearanceLightNavigationBars,
        )

        composeRule.runOnIdle { showDarkSurface = false }
        composeRule.waitForIdle()
        assertTrue(
            "Status bar icons must restore to dark (isAppearanceLightStatusBars = true) after disposal",
            controller.isAppearanceLightStatusBars,
        )
        assertTrue(
            "Navigation bar icons must restore to dark (isAppearanceLightNavigationBars = true) after disposal",
            controller.isAppearanceLightNavigationBars,
        )
    }

    @Test
    fun studioFilmstrip_pinsActionDockWith48DpTargetsAndAutoScrollsOn10PageScan() {
        val dummyBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            val pages = List(10) { idx ->
                ScannedPageItem(
                    id = "page-$idx",
                    rawBitmap = dummyBmp,
                )
            }
            var currentIdx by mutableStateOf(0)
            var addClicks = 0
            var deleteClicks = 0
            val listState = LazyListState()

            composeRule.setContent {
                MattarTheme(themeMode = "light") {
                    Box(modifier = Modifier.width(360.dp)) {
                        ScanFilmstrip(
                            pages = pages,
                            currentIdx = currentIdx,
                            listState = listState,
                            onSelectPage = { currentIdx = it },
                            onSwapPage = { _, _ -> },
                            onAddPage = { addClicks++ },
                            onDeletePage = { deleteClicks++ },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Add and Delete dock controls must be immediately visible and >= 48dp without scrolling thumbnails.
            // Arrow reorder buttons are removed in favor of drag-and-drop.
            listOf(
                "Scan another page",
                "Delete page",
            ).forEach { desc ->
                val node = composeRule.onNodeWithContentDescription(desc).assertIsDisplayed()
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue("$desc width must be >= 48dp, was ${bounds.right - bounds.left}", bounds.right - bounds.left >= 48.dp)
                assertTrue("$desc height must be >= 48dp, was ${bounds.bottom - bounds.top}", bounds.bottom - bounds.top >= 48.dp)
            }
            composeRule.onNodeWithContentDescription("Move page earlier").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Move page later").assertDoesNotExist()

            // Selecting page 10 must auto-scroll the filmstrip so index 9 is visible.
            composeRule.runOnIdle { currentIdx = 9 }
            composeRule.waitForIdle()
            assertTrue(
                "Filmstrip must auto-scroll to bring page 10 (index 9) into view, visible=${listState.layoutInfo.visibleItemsInfo.map { it.index }}",
                listState.layoutInfo.visibleItemsInfo.any { it.index == 9 },
            )

            composeRule.onNodeWithContentDescription("Scan another page").performClick()
            composeRule.onNodeWithContentDescription("Delete page").performClick()
            assertEquals(1, addClicks)
            assertEquals(1, deleteClicks)
        } finally {
            dummyBmp.recycle()
        }
    }

    @Test
    fun scanExportOptionsDialog_usesConnectedButtonGroupsMattarSwitchAndScrollsAt200PercentFontScale() {
        var confirmed: ScanExportOptions? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2f)) {
                MattarTheme(themeMode = "light") {
                    ScanExportOptionsDialog(
                        options = ScanExportOptions(),
                        onDismiss = {},
                        onConfirm = { confirmed = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("A4").assertIsOn()
        composeRule.onNodeWithText("Letter").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Letter").assertIsOn()
        composeRule.onNodeWithText("A4").assertIsOff()

        composeRule.onNodeWithText("Compact").performClick()
        composeRule.onNodeWithText("Searchable PDF").performScrollTo().performClick()
        composeRule.onNodeWithText("Apply").performClick()
        composeRule.waitForIdle()

        assertEquals(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.COMPACT,
                embedOcrText = true,
            ),
            confirmed,
        )
    }

    @Test
    fun scanExportOptionsDialog_saveAsDefaultInvokesCallbackOnlyWhenEnabled() {
        var confirmed: ScanExportOptions? = null
        var savedDefault: ScanExportOptions? = null

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                ScanExportOptionsDialog(
                    options = ScanExportOptions(
                        pageSize = ScanPdfPageSize.A4,
                        quality = ScanPdfQuality.STANDARD,
                        embedOcrText = false,
                    ),
                    onDismiss = {},
                    onSaveAsDefault = { savedDefault = it },
                    onConfirm = { confirmed = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("High").performClick()
        composeRule.onNodeWithText("Searchable PDF").performScrollTo().performClick()
        composeRule.onNodeWithTag("scan_export_save_as_default_switch").performScrollTo().performClick()
        composeRule.onNodeWithText("Apply").performClick()
        composeRule.waitForIdle()

        val expected = ScanExportOptions(
            pageSize = ScanPdfPageSize.A4,
            quality = ScanPdfQuality.HIGH,
            embedOcrText = true,
        )
        assertEquals(expected, confirmed)
        assertEquals(expected, savedDefault)
    }

    @Test
    fun studioToolbar_displaysExportBadgeOnlyWhenOptionsDifferFromDefaults() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Export settings"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("export_options_active_badge").assertDoesNotExist()

        // Enable a non-default option -> badge appears.
        composeRule.onNodeWithContentDescription("Export settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Letter").performClick()
        composeRule.onNodeWithText("Apply").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Export settings")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Custom export settings active"))
        val badgeNode = composeRule.onNodeWithTag("export_options_active_badge", useUnmergedTree = true)
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()
        assertTrue("Badge must have positive size, got $badgeBounds", badgeBounds.right > badgeBounds.left && badgeBounds.bottom > badgeBounds.top)

        // Restore default option -> badge disappears.
        composeRule.onNodeWithContentDescription("Export settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("A4").performClick()
        composeRule.onNodeWithText("Apply").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_options_active_badge", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun savingOverlay_displaysLivePerPageRenderAndOcrProgressWithPoliteLiveRegion() {
        var progressCallback: ((ScanExportProgress) -> Unit)? = null
        var finishCallback: ((Boolean) -> Unit)? = null

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(false) },
                    onSaveScannedPdfWithProgress = { _, _, _, onProgress, onFinished ->
                        progressCallback = onProgress
                        finishCallback = onFinished
                    },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save PDF")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save PDF").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.waitForIdle()
            progressCallback != null && finishCallback != null
        }

        val politeMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

        composeRule.runOnIdle {
            requireNotNull(progressCallback)(
                ScanExportProgress(
                    completedPages = 0,
                    totalPages = 2,
                    currentPage = 1,
                    stage = ScanExportStage.RENDERING,
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Rendering page 1 of 2…")
            .assertIsDisplayed()
            .assert(hasAnyAncestor(politeMatcher))

        composeRule.runOnIdle {
            requireNotNull(progressCallback)(
                ScanExportProgress(
                    completedPages = 0,
                    totalPages = 2,
                    currentPage = 1,
                    stage = ScanExportStage.OCR,
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Running OCR on page 1 of 2…")
            .assertIsDisplayed()
            .assert(hasAnyAncestor(politeMatcher))

        composeRule.runOnIdle {
            requireNotNull(progressCallback)(
                ScanExportProgress(
                    completedPages = 2,
                    totalPages = 2,
                    currentPage = 2,
                    stage = ScanExportStage.FINALIZING,
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Finalizing PDF…").assertIsDisplayed()

        composeRule.runOnIdle { requireNotNull(finishCallback)(false) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save PDF").assertIsDisplayed()
    }

    @Test
    fun computeFittedViewfinderSize_fitsBothAxesForLandscapeAndPortraitWithoutOverflow() {
        val compactLandscape = computeFittedViewfinderSize(
            availableWidth = 520.dp,
            availableHeight = 340.dp,
            isLandscape = true,
        )
        assertTrue(compactLandscape.width <= 520.dp)
        assertTrue(compactLandscape.height <= 340.dp)
        assertEquals(4f / 3f, compactLandscape.width.value / compactLandscape.height.value, 0.01f)

        val ultraWideLandscape = computeFittedViewfinderSize(
            availableWidth = 800.dp,
            availableHeight = 300.dp,
            isLandscape = true,
        )
        assertEquals(400f, ultraWideLandscape.width.value, 0.5f)
        assertEquals(300f, ultraWideLandscape.height.value, 0.5f)

        val portrait = computeFittedViewfinderSize(
            availableWidth = 360.dp,
            availableHeight = 520.dp,
            isLandscape = false,
        )
        assertEquals(360f, portrait.width.value, 0.5f)
        assertEquals(480f, portrait.height.value, 0.5f)
        assertEquals(3f / 4f, portrait.width.value / portrait.height.value, 0.01f)

        val shortPortrait = computeFittedViewfinderSize(
            availableWidth = 360.dp,
            availableHeight = 400.dp,
            isLandscape = false,
        )
        assertEquals(300f, shortPortrait.width.value, 0.5f)
        assertEquals(400f, shortPortrait.height.value, 0.5f)
    }

    @Test
    fun capturedPageFlyOverlay_boundsSingleAndSpreadCardsInsideLandscapeContainer() {
        val singleSize = computeCapturedFlyCardSize(
            containerWidth = 480.dp,
            containerHeight = 300.dp,
            isSpread = false,
        )
        assertTrue("Single card width must fit container", singleSize.width <= 480.dp)
        assertTrue("Single card height must fit container", singleSize.height <= 300.dp)
        assertEquals(0.72f, singleSize.width.value / singleSize.height.value, 0.01f)

        val spreadSize = computeCapturedFlyCardSize(
            containerWidth = 480.dp,
            containerHeight = 300.dp,
            isSpread = true,
        )
        assertTrue("Spread card width must fit container", spreadSize.width <= 480.dp)
        assertTrue("Spread card height + offset must fit container", spreadSize.height + 20.dp <= 300.dp)

        val bmp1 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val bmp2 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                MattarTheme(themeMode = "dark") {
                    Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                        CapturedPageFlyOverlay(
                            bitmaps = listOf(bmp1, bmp2),
                            animationKey = 1,
                            onFinished = {},
                            flyToEnd = true,
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(160L)
            val primaryBounds = composeRule.onNodeWithTag("captured_fly_card_primary", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val secondaryBounds = composeRule.onNodeWithTag("captured_fly_card_secondary", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertTrue("Primary spread card must stay within 300dp height: $primaryBounds", primaryBounds.top >= 0.dp && primaryBounds.bottom <= 300.dp)
            assertTrue("Secondary spread card must stay within 300dp height: $secondaryBounds", secondaryBounds.top >= 0.dp && secondaryBounds.bottom <= 300.dp)
        } finally {
            composeRule.mainClock.autoAdvance = true
            bmp1.recycle()
            bmp2.recycle()
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun cameraScannerSheet_landscapeArrangesViewfinderAndControlRailSideBySide() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("camera_landscape_layout").assertIsDisplayed()
        val viewfinderBounds = composeRule.onNodeWithTag("camera_viewfinder_card").assertIsDisplayed().getUnclippedBoundsInRoot()
        val dockBounds = composeRule.onNodeWithTag("camera_control_dock").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Viewfinder right (${viewfinderBounds.right}) must sit left of trailing control rail (${dockBounds.left})",
            viewfinderBounds.right <= dockBounds.left,
        )
        assertTrue(
            "Viewfinder must fit inside 360dp landscape height (bottom=${viewfinderBounds.bottom})",
            viewfinderBounds.bottom <= 360.dp,
        )
        assertTrue(
            "Control rail must fit inside 360dp landscape height (bottom=${dockBounds.bottom})",
            dockBounds.bottom <= 360.dp,
        )
        composeRule.onNodeWithContentDescription("Capture page").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Auto-scan mode").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Import photos as scanned document pages").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun cameraScannerSheet_compactLandscapeStudioExposesLeadingPageStripWithUndoAndHidesInCrop() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.waitForIdle()

        // Capture first page -> enters compact landscape Scan Studio
        composeRule.onNodeWithText("Sample scan").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("scan_vertical_page_strip")).fetchSemanticsNodes().isNotEmpty()
        }

        val stripBounds = composeRule.onNodeWithTag("scan_vertical_page_strip").assertIsDisplayed().getUnclippedBoundsInRoot()
        val previewBounds = composeRule.onNodeWithContentDescription("Scanned page preview").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Leading vertical page strip (${stripBounds.right}) must sit left of preview (${previewBounds.left})",
            stripBounds.right <= previewBounds.left,
        )

        // Add a second page from the leading vertical page strip
        composeRule.onNodeWithContentDescription("Scan another page").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Sample scan")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Sample scan").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Delete page"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Add and delete page actions are available with >= 48dp touch targets; arrow reorder buttons removed
        listOf(
            "Scan another page",
            "Delete page",
        ).forEach { desc ->
            val bounds = composeRule.onNodeWithContentDescription(desc).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$desc width >= 48dp", bounds.width >= 48.dp)
            assertTrue("$desc height >= 48dp", bounds.height >= 48.dp)
        }
        composeRule.onNodeWithContentDescription("Move page earlier").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Move page later").assertDoesNotExist()

        // Delete with undo without rotating to portrait
        composeRule.onNodeWithContentDescription("Delete page").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Undo")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Delete page"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Switching to Crop hides the leading vertical page strip
        composeRule.onNodeWithText("Crop").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("crop_canvas")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scan_vertical_page_strip").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Delete page").assertDoesNotExist()
    }

    @Test
    fun studioFilmstrip_verticalModePins48DpDockAndAutoScrollsOn10PageScan() {
        val dummyBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            val pages = List(10) { idx ->
                ScannedPageItem(
                    id = "page-$idx",
                    rawBitmap = dummyBmp,
                )
            }
            var currentIdx by mutableStateOf(0)
            val listState = LazyListState()

            composeRule.setContent {
                MattarTheme(themeMode = "light") {
                    Box(modifier = Modifier.size(width = 120.dp, height = 300.dp)) {
                        ScanFilmstrip(
                            pages = pages,
                            currentIdx = currentIdx,
                            listState = listState,
                            isVertical = true,
                            onSelectPage = { currentIdx = it },
                            onSwapPage = { _, _ -> },
                            onAddPage = {},
                            onDeletePage = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("scan_vertical_page_strip").assertIsDisplayed()
            listOf(
                "Scan another page",
                "Delete page",
            ).forEach { desc ->
                val bounds = composeRule.onNodeWithContentDescription(desc).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue("$desc width >= 48dp", bounds.width >= 48.dp)
                assertTrue("$desc height >= 48dp", bounds.height >= 48.dp)
            }
            composeRule.onNodeWithContentDescription("Move page earlier").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Move page later").assertDoesNotExist()

            composeRule.runOnIdle { currentIdx = 9 }
            composeRule.waitForIdle()
            assertTrue(
                "Vertical filmstrip must auto-scroll to bring page 10 (index 9) into view",
                listState.layoutInfo.visibleItemsInfo.any { it.index == 9 },
            )
        } finally {
            dummyBmp.recycle()
        }
    }

    @Test
    fun studioFilmstrip_exposesMergedTabSemanticsAndScalesAddButtonAt200Percent() {
        val dummyBmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        try {
            val pages = (1..3).map { idx ->
                ScannedPageItem(
                    id = "a11y_page_$idx",
                    rawBitmap = dummyBmp,
                )
            }
            var currentIdx by mutableStateOf(0)
            val listState = LazyListState()

            composeRule.setContent {
                com.mattar.app.testing.MattarA11yTestHost(fontScale = 2.0f) {
                    Box(modifier = Modifier.size(width = 360.dp, height = 280.dp)) {
                        ScanFilmstrip(
                            pages = pages,
                            currentIdx = currentIdx,
                            listState = listState,
                            onSelectPage = { currentIdx = it },
                            onSwapPage = { _, _ -> },
                            onAddPage = {},
                            onDeletePage = {},
                            isVertical = true,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Merged thumbnail tab semantics with selected state
            composeRule.onNodeWithContentDescription("Page 1")
                .assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))
                .assertIsSelected()
            composeRule.onNodeWithContentDescription("Page 2")
                .assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))
                .assertIsNotSelected()
                .performClick()
            composeRule.waitForIdle()
            assertEquals(1, currentIdx)
            composeRule.onNodeWithContentDescription("Page 2").assertIsSelected()

            // Pinned Add button expands cleanly beyond 48dp at 200% font scale without clipping
            val addBounds = composeRule.onNodeWithContentDescription("Scan another page")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Add button width >= 48dp at 200% scale, was ${addBounds.width}", addBounds.width >= 48.dp)
            assertTrue("Add button height >= 48dp at 200% scale, was ${addBounds.height}", addBounds.height >= 48.dp)
        } finally {
            dummyBmp.recycle()
        }
    }

    @Test
    fun studioCropToolPanel_keeps48dpButtonsAndEllipsisAt200PercentScale() {
        composeRule.setContent {
            com.mattar.app.testing.MattarA11yTestHost(darkTheme = true, fontScale = 2.0f) {
                Box(modifier = Modifier.width(320.dp)) {
                    ScanCropToolPanel(
                        onAutoCrop = {},
                        onFullFrame = {},
                        onSplitSpread = {},
                        nudgeExpanded = false,
                        onToggleNudge = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        listOf("Auto", "Full", "Split", "Nudge").forEach { label ->
            val bounds = composeRule.onNodeWithText(label)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("$label height >= 48dp at 200% scale", bounds.height >= 48.dp)
        }
    }

    @Test
    fun savingOverlay_cancelButtonCancelsExportSuppressesErrorAndKeepsPagesIntact() {
        var finishCallback: ((Boolean) -> Unit)? = null
        var cancelInvokedCount = 0

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = { error("Cancelling export must keep scanner open") },
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(false) },
                    onSaveScannedPdfWithProgress = { _, _, _, _, onFinished ->
                        finishCallback = onFinished
                    },
                    onCancelScannedPdfExport = {
                        cancelInvokedCount++
                        finishCallback?.invoke(false)
                    },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save PDF")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save PDF").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.waitForIdle()
            finishCallback != null
        }

        val cancelButton = composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        val cancelBounds = cancelButton.getUnclippedBoundsInRoot()
        assertTrue("Cancel button height must be >= 48dp", cancelBounds.height >= 48.dp)
        cancelButton.performClick()
        composeRule.waitForIdle()

        assertEquals("Cancel callback must be invoked once", 1, cancelInvokedCount)
        composeRule.onNodeWithText("Save PDF").assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't save PDF.").assertDoesNotExist()
    }

    @Test
    fun studioHudStrip_sitsAbovePreviewAndShowsLabeledActionControlsAndLazyFilters() {
        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = {},
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(true) },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save PDF")).fetchSemanticsNodes().isNotEmpty()
        }

        val hudBounds = composeRule.onNodeWithTag("scan_preview_hud_strip")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val previewBounds = composeRule.onNodeWithTag("scan_preview_canvas_box")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "HUD strip bottom (${hudBounds.bottom}) must sit above preview canvas top (${previewBounds.top})",
            hudBounds.bottom <= previewBounds.top,
        )

        composeRule.onNodeWithTag("scan_filter_lazy_row")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))

        listOf(
            "Options" to composeRule.onNodeWithContentDescription("Export settings"),
            "Retake" to composeRule.onNodeWithContentDescription("Retake page"),
            "Delete" to composeRule.onNodeWithContentDescription("Delete page"),
        ).forEach { (label, node) ->
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            val bounds = node.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$label touch target width (${bounds.width}) must be >= 48dp", bounds.width >= 48.dp)
            assertTrue("$label touch target height (${bounds.height}) must be >= 48dp", bounds.height >= 48.dp)
        }
    }

    @Test
    fun scannerStatusHint_allEntriesResolveToLocalizedNonBlankStrings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ScannerStatusHint.entries.isNotEmpty())
        for (hint in ScannerStatusHint.entries) {
            val resolved = context.getString(hint.labelRes)
            assertTrue("Expected non-blank string for $hint", resolved.isNotBlank())
            assertFalse("Expected Unicode ellipsis rather than '...' for $hint", resolved.contains("..."))
            assertEquals("Expected localized default string to match fallbackText for $hint", hint.fallbackText, resolved)
        }
    }

    @Test
    fun cameraScannerViewfinderScreen_displaysLocalizedStatusHintFromLiveHintKind() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = CameraScannerState(
            initialHasCameraPermission = true,
            initialExportOptions = ScanExportOptions(),
            initialOutputTitle = "Scan.pdf",
        ).apply {
            liveHint = "RAW_UNLOCALIZED_FALLBACK"
            liveHintKind = ScannerStatusHint.SCANNING_TWO_PAGES
        }
        val pageCache = ScannerPageCache(context.cacheDir)
        try {
            composeRule.setContent {
                MattarTheme(themeMode = "light") {
                    CameraScannerViewfinderScreen(
                        state = state,
                        pageCache = pageCache,
                        autoScanTracker = AutoScanTracker(),
                        imageCapture = ImageCapture.Builder().build(),
                        animatedFlashAlpha = 0f,
                        onRequestClose = {},
                        onTriggerCapture = {},
                        onIngestCapturedBitmap = { _, _ -> },
                        onLaunchGalleryPicker = {},
                        onRequestCameraPermission = {},
                    )
                }
            }
            composeRule.onNodeWithTag("scanner_status_pill").assertIsDisplayed()
            composeRule.onNodeWithText(
                context.getString(ScannerStatusHint.SCANNING_TWO_PAGES.labelRes),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            composeRule.onNodeWithText("RAW_UNLOCALIZED_FALLBACK", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                state.liveHintKind = ScannerStatusHint.HOLD_PHONE_STEADY
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(
                context.getString(ScannerStatusHint.HOLD_PHONE_STEADY.labelRes),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        } finally {
            pageCache.clear()
        }
    }

    @Test
    fun permissionFallback_displaysMappedStringResourceMessagesDirectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cases = listOf(
            R.string.error_camera_busy,
            R.string.error_camera_unavailable,
            R.string.error_camera_permission,
        )
        var currentRes by mutableStateOf(cases.first())

        composeRule.setContent {
            MattarTheme(themeMode = "dark") {
                ScannerPermissionFallback(
                    hasCameraPermission = true,
                    isPermanentlyDenied = false,
                    cameraError = UiText.StringResource(currentRes),
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onSampleScan = {},
                    showSampleScan = false,
                )
            }
        }

        cases.forEach { resId ->
            composeRule.runOnUiThread { currentRes = resId }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(context.getString(resId)).assertIsDisplayed()
        }
    }

    @Test
    fun saveScannedPdfWithProgressAndError_displaysForwardedStorageErrorOnScannerSnackbar() {
        val forwardedError = "Not enough storage space. Free up at least 20 MB and try again."

        composeRule.setContent {
            MattarTheme(themeMode = "light") {
                CameraScannerSheet(
                    onDismiss = { error("Failed export must keep scanner open") },
                    onDecodeUri = { null },
                    onSaveScannedPdf = { _, _, cb -> cb(false) },
                    onSaveScannedPdfWithProgressAndError = { _, _, _, _, onFinished ->
                        onFinished(false, forwardedError)
                    },
                )
            }
        }
        composeRule.onNodeWithText("Sample scan").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save PDF")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save PDF").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText(forwardedError)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(forwardedError).assertIsDisplayed()
    }

    @Test
    fun viewfinderControls_expose48dpTargetsSelectableGroupAndSingleImportButtonNode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = CameraScannerState(
            initialHasCameraPermission = true,
            initialExportOptions = ScanExportOptions(),
            initialOutputTitle = "Scan.pdf",
        )
        val pageCache = ScannerPageCache(context.cacheDir)
        try {
            composeRule.setContent {
                MattarTheme(themeMode = "light") {
                    CameraScannerViewfinderScreen(
                        state = state,
                        pageCache = pageCache,
                        autoScanTracker = AutoScanTracker(),
                        imageCapture = ImageCapture.Builder().build(),
                        animatedFlashAlpha = 0f,
                        onRequestClose = {},
                        onTriggerCapture = {},
                        onIngestCapturedBitmap = { _, _ -> },
                        onLaunchGalleryPicker = {},
                        onRequestCameraPermission = {},
                    )
                }
            }
            composeRule.waitForIdle()

            // Mode selector container exposes selectableGroup() and pills have >= 48dp height + selected semantics
            composeRule.onNodeWithTag("scanner_capture_mode_selector")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            val documentMode = composeRule.onNodeWithTag("scanner_mode_document")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsSelected()
            val bookMode = composeRule.onNodeWithTag("scanner_mode_book")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsNotSelected()
            assertTrue("Document mode pill height must be >= 48dp", documentMode.getUnclippedBoundsInRoot().height >= 48.dp)
            assertTrue("Book mode pill height must be >= 48dp", bookMode.getUnclippedBoundsInRoot().height >= 48.dp)

            // Import control exposes a single Role.Button node with >= 48dp target
            val importNode = composeRule.onNodeWithContentDescription(
                context.getString(R.string.scanner_import_photos_cd),
            )
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            val importBounds = importNode.getUnclippedBoundsInRoot()
            assertTrue("Import control width must be >= 48dp", importBounds.width >= 48.dp)
            assertTrue("Import control height must be >= 48dp", importBounds.height >= 48.dp)
        } finally {
            pageCache.clear()
        }
    }

    @Test
    fun filmstripActionDock_verticalStacksButtonsVerticallyWith48dpTargetsAndAlignedStripWidth() {
        val dummyBmp = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        try {
            val pages = listOf(ScannedPageItem(rawBitmap = dummyBmp))
            composeRule.setContent {
                MattarTheme(themeMode = "dark") {
                    ScanFilmstrip(
                        pages = pages,
                        currentIdx = 0,
                        onSelectPage = {},
                        onSwapPage = { _, _ -> },
                        onAddPage = {},
                        onDeletePage = {},
                        onRetakePage = {},
                        isVertical = true,
                    )
                }
            }
            composeRule.waitForIdle()

            val inDock = hasAnyAncestor(hasTestTag("scan_filmstrip_action_dock"))
            val addBounds = composeRule.onNode(
                androidx.compose.ui.test.hasContentDescription("Scan another page") and inDock,
            )
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val retakeBounds = composeRule.onNode(
                androidx.compose.ui.test.hasContentDescription("Retake page") and inDock,
            )
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val deleteBounds = composeRule.onNode(
                androidx.compose.ui.test.hasContentDescription("Delete page") and inDock,
            )
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

            assertTrue("Add button >= 48dp x 48dp", addBounds.width >= 48.dp && addBounds.height >= 48.dp)
            assertTrue("Retake button >= 48dp x 48dp", retakeBounds.width >= 48.dp && retakeBounds.height >= 48.dp)
            assertTrue("Delete button >= 48dp x 48dp", deleteBounds.width >= 48.dp && deleteBounds.height >= 48.dp)
            assertTrue(
                "Vertical dock must stack Add above Retake (${addBounds.bottom} <= ${retakeBounds.top})",
                addBounds.bottom <= retakeBounds.top,
            )
            assertTrue(
                "Vertical dock must stack Retake above Delete (${retakeBounds.bottom} <= ${deleteBounds.top})",
                retakeBounds.bottom <= deleteBounds.top,
            )
        } finally {
            dummyBmp.recycle()
        }
    }

    @Test
    fun scanFilmstrip_exposesCustomAccessibilityReorderActionsAndCallsOnSwapPage() {
        val dummyBmp = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        try {
            var pages by mutableStateOf(
                listOf(
                    ScannedPageItem(rawBitmap = dummyBmp),
                    ScannedPageItem(rawBitmap = dummyBmp),
                    ScannedPageItem(rawBitmap = dummyBmp),
                ),
            )
            val swaps = mutableListOf<Pair<Int, Int>>()

            composeRule.setContent {
                MattarTheme(themeMode = "dark") {
                    ScanFilmstrip(
                        pages = pages,
                        currentIdx = 0,
                        onSelectPage = {},
                        onSwapPage = { from, to -> swaps.add(from to to) },
                        onAddPage = {},
                        onDeletePage = {},
                        onRetakePage = {},
                    )
                }
            }
            composeRule.waitForIdle()

            val page1Actions = composeRule.onNodeWithContentDescription("Page 1")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertFalse(page1Actions.contains("Move earlier"))
            assertTrue(page1Actions.contains("Move later"))

            val page2Actions = composeRule.onNodeWithContentDescription("Page 2")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertTrue(page2Actions.contains("Move earlier"))
            assertTrue(page2Actions.contains("Move later"))

            val page3Actions = composeRule.onNodeWithContentDescription("Page 3")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertTrue(page3Actions.contains("Move earlier"))
            assertFalse(page3Actions.contains("Move later"))

            val moveLaterPage1 = composeRule.onNodeWithContentDescription("Page 1")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .first { it.label == "Move later" }
            val moveEarlierPage3 = composeRule.onNodeWithContentDescription("Page 3")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .first { it.label == "Move earlier" }
            composeRule.runOnUiThread {
                moveLaterPage1.action()
                moveEarlierPage3.action()
            }
            composeRule.runOnIdle {
                assertEquals(listOf(0 to 1, 2 to 1), swaps)
            }

            // Single page should not advertise reorder custom actions
            composeRule.runOnUiThread {
                pages = pages.take(1)
            }
            composeRule.waitForIdle()
            val singlePageNode = composeRule.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
            assertFalse(SemanticsActions.CustomActions in singlePageNode.config)
        } finally {
            dummyBmp.recycle()
        }
    }
}
