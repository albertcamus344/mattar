package com.mattar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.RenameDocumentDialog
import com.mattar.app.designsystem.components.mattarTextFieldColors
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.SearchHit
import com.mattar.app.features.SearchPage
import com.mattar.app.features.viewer.DocumentSearchState
import com.mattar.app.features.viewer.rememberDocumentSearch
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SheetAndDialogChromeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun mattarModalBottomSheet_rendersContentAndScrollableBody() {
        composeRule.setContent {
            MattarTheme {
                MattarActionSheetScaffold(
                    title = "Shared Sheet Title",
                    onDismissRequest = {},
                ) {
                    Text("Scrollable Body Content")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Shared Sheet Title").assertIsDisplayed()
        composeRule.onNodeWithText("Scrollable Body Content").assertIsDisplayed()
    }

    @Test
    fun mattarAlertDialog_rendersTitleBodyPaneTitleDefaultScrollAndConfirmAction() {
        var confirmed = false
        composeRule.setContent {
            MattarTheme {
                MattarAlertDialog(
                    onDismissRequest = {},
                    paneTitle = "Overwrite original PDF",
                    title = { Text("Overwrite original PDF?") },
                    text = { Text("This action replaces the original file.") },
                    confirmButton = {
                        TextButton(onClick = { confirmed = true }) {
                            Text("Overwrite")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {}) {
                            Text("Cancel")
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Overwrite original PDF"),
        ).assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).assertExists()
        composeRule.onNodeWithText("Overwrite original PDF?").assertIsDisplayed()
        composeRule.onNodeWithText("Overwrite").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun mattarSheetPrimaryButton_enforcesMinHeightAndDestructiveMode() {
        var primaryClicks = 0
        var destructiveClicks = 0

        composeRule.setContent {
            MattarTheme {
                Column {
                    MattarSheetPrimaryButton(
                        onClick = { primaryClicks++ },
                        modifier = Modifier.testTag("primary_sheet_btn"),
                    ) {
                        Text("Apply")
                    }
                    MattarSheetPrimaryButton(
                        onClick = { destructiveClicks++ },
                        isDestructive = true,
                        modifier = Modifier.testTag("destructive_sheet_btn"),
                    ) {
                        Text("Replace workspace")
                    }
                    MattarSheetPrimaryButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.testTag("disabled_sheet_btn"),
                    ) {
                        Text("Disabled")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("primary_sheet_btn")
            .assertHeightIsAtLeast(52.dp)
            .performClick()
        composeRule.onNodeWithTag("destructive_sheet_btn")
            .assertHeightIsAtLeast(52.dp)
            .performClick()
        composeRule.onNodeWithTag("disabled_sheet_btn").assertIsNotEnabled()

        assertEquals(1, primaryClicks)
        assertEquals(1, destructiveClicks)
    }

    @Test
    fun expressiveTabSwitch_appliesOptionalPerTabTestTags() {
        var selected = 0
        composeRule.setContent {
            MattarTheme {
                ConnectedButtonGroup(
                    options = listOf("Find", "Replace"),
                    selectedIndex = selected,
                    onSelect = { selected = it },
                    itemTestTag = { index, _ ->
                        if (index == 0) "find_mode_tab" else "replace_mode_tab"
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("find_mode_tab").assertIsDisplayed()
        composeRule.onNodeWithTag("replace_mode_tab").performClick()
        assertEquals(1, selected)
    }

    @Test
    fun inlineSearchCancelsSupersededQueriesAndNavigatesAcrossWindows() {
        val calls = mutableListOf<Pair<String, Int>>()
        var query by mutableStateOf("")
        lateinit var state: DocumentSearchState
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            state = rememberDocumentSearch(query, false, 0) { text, _, _, offset ->
                calls.add(text to offset)
                val count = if (offset == 0) 200 else 1
                SearchPage(List(count) { SearchHit(0, text, offset + it) }, hasMore = offset == 0)
            }
        }

        // Publish each input before advancing the paused frame clock.
        fun update(block: () -> Unit) {
            composeRule.runOnUiThread {
                block()
                Snapshot.sendApplyNotifications()
            }
        }
        update { query = "old" }
        composeRule.mainClock.advanceTimeBy(120)
        update { query = "new" }
        composeRule.mainClock.advanceTimeBy(160)
        assertEquals(emptyList<Pair<String, Int>>(), calls)
        composeRule.mainClock.advanceTimeBy(120)
        assertEquals(listOf("new" to 0), calls)
        update { repeat(200) { state.nextMatch() } }
        composeRule.mainClock.advanceTimeBy(64)
        assertEquals(200, state.page.hits[state.activeIndex].matchStart)
        update { state.previousMatch() }
        composeRule.mainClock.advanceTimeBy(300)
        assertEquals(199, state.page.hits[state.activeIndex].matchStart)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun inlineSearchSelectMatchClampsAndUpdatesActiveIndex() {
        lateinit var state: DocumentSearchState
        composeRule.setContent {
            state = rememberDocumentSearch("Alpha", false, 0) { _, _, _, _ ->
                SearchPage(
                    hits = listOf(
                        SearchHit(0, "Alpha 1", 0),
                        SearchHit(1, "Alpha 2", 0),
                        SearchHit(2, "Alpha 3", 0),
                    ),
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(350)
        composeRule.waitForIdle()

        assertEquals(0, state.activeIndex)
        state.selectMatch(2)
        assertEquals(2, state.activeIndex)
        state.selectMatch(99)
        assertEquals(2, state.activeIndex)
        state.selectMatch(-5)
        assertEquals(0, state.activeIndex)
    }

    @Test
    fun mattarSheetSecondaryButton_enforcesMinHeightAndDestructiveMode() {
        var secondaryClicks = 0
        var destructiveClicks = 0

        composeRule.setContent {
            MattarTheme {
                Column {
                    MattarSheetSecondaryButton(
                        onClick = { secondaryClicks++ },
                        modifier = Modifier.testTag("secondary_sheet_btn"),
                    ) {
                        Text("Cancel")
                    }
                    MattarSheetSecondaryButton(
                        onClick = { destructiveClicks++ },
                        isDestructive = true,
                        modifier = Modifier.testTag("destructive_secondary_btn"),
                    ) {
                        Text("Remove password")
                    }
                    MattarSheetSecondaryButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.testTag("disabled_secondary_btn"),
                    ) {
                        Text("Disabled")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("secondary_sheet_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("destructive_secondary_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("disabled_secondary_btn").assertIsNotEnabled()

        assertEquals(1, secondaryClicks)
        assertEquals(1, destructiveClicks)
    }

    @Test
    fun mattarTextFieldColors_usesWcagOutlineUnfocusedBorderInLightAndDarkThemes() {
        var lightColors: TextFieldColors? = null
        var darkColors: TextFieldColors? = null
        var lightSurfaceLow: Color? = null
        var darkSurfaceLow: Color? = null
        var lightOutline: Color? = null
        var darkOutline: Color? = null

        composeRule.setContent {
            Column {
                MattarTheme(darkTheme = false) {
                    lightColors = mattarTextFieldColors()
                    lightSurfaceLow = MaterialTheme.colorScheme.surfaceContainerLow
                    lightOutline = MaterialTheme.colorScheme.outline
                }
                MattarTheme(darkTheme = true) {
                    darkColors = mattarTextFieldColors()
                    darkSurfaceLow = MaterialTheme.colorScheme.surfaceContainerLow
                    darkOutline = MaterialTheme.colorScheme.outline
                }
            }
        }
        composeRule.waitForIdle()

        val light = requireNotNull(lightColors)
        val dark = requireNotNull(darkColors)
        assertEquals(lightOutline, light.unfocusedIndicatorColor)
        assertEquals(lightSurfaceLow, light.unfocusedContainerColor)
        assertEquals(lightSurfaceLow, light.focusedContainerColor)

        assertEquals(darkOutline, dark.unfocusedIndicatorColor)
        assertEquals(darkSurfaceLow, dark.unfocusedContainerColor)
        assertEquals(darkSurfaceLow, dark.focusedContainerColor)
    }

    @Test
    fun renameDocumentDialog_stripsPdfSuffix_usesSentenceCaseCopy_andSetsPaneTitle() {
        val doc = samplePdfDocument(id = "doc-1", name = "Quarterly Report.pdf")

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = doc,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Rename document").assertIsDisplayed()
        composeRule.onNodeWithText("Document name").assertIsDisplayed()
        composeRule.onNodeWithText("Quarterly Report").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Rename document"),
        ).assertIsDisplayed()
    }

    @Test
    fun renameDocumentDialog_trimsValidInput_invokesOnConfirmAndOnDismiss() {
        val doc = samplePdfDocument(id = "doc-2", name = "Draft.pdf")
        var confirmedName: String? = null
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = doc,
                    onConfirm = { confirmedName = it },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Draft").performTextReplacement("   Final Proposal   ")
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()

        assertEquals("Final Proposal", confirmedName)
        assertEquals(1, dismissCount)
    }

    @Test
    fun renameDocumentDialog_disablesConfirmOnBlankOrWhitespaceInput() {
        val doc = samplePdfDocument(id = "doc-3", name = "Notes.pdf")
        var confirmedName: String? = null
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = doc,
                    onConfirm = { confirmedName = it },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Notes").performTextReplacement("    ")
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.waitForIdle()

        assertNull(confirmedName)
        assertEquals(0, dismissCount)

        composeRule.onNodeWithText("    ").performTextClearance()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.waitForIdle()

        assertNull(confirmedName)
        assertEquals(0, dismissCount)
    }

    @Test
    fun renameDocumentDialog_imeDoneSubmitsTrimmedName() {
        val doc = samplePdfDocument(id = "doc-3b", name = "Draft.pdf")
        var confirmedName: String? = null
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = doc,
                    onConfirm = { confirmedName = it },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Draft").performTextReplacement("  Contract v2  ")
        composeRule.onNodeWithText("  Contract v2  ").performImeAction()
        composeRule.waitForIdle()

        assertEquals("Contract v2", confirmedName)
        assertEquals(1, dismissCount)
    }

    @Test
    fun renameDocumentDialog_cancelDismissesWithoutConfirming() {
        val doc = samplePdfDocument(id = "doc-4", name = "Invoice.pdf")
        var confirmedName: String? = null
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = doc,
                    onConfirm = { confirmedName = it },
                    onDismiss = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invoice").performTextReplacement("Modified Invoice")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        assertNull(confirmedName)
        assertEquals(1, dismissCount)
    }

    @Test
    fun renameDocumentDialog_resetsInputWhenDocumentIdChanges() {
        var currentDoc by mutableStateOf(samplePdfDocument(id = "doc-a", name = "Alpha.pdf"))

        composeRule.setContent {
            MattarTheme {
                RenameDocumentDialog(
                    document = currentDoc,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Alpha").performTextReplacement("Unsaved Edit")
        composeRule.onNodeWithText("Unsaved Edit").assertIsDisplayed()

        composeRule.runOnUiThread {
            currentDoc = samplePdfDocument(id = "doc-b", name = "Beta.pdf")
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Beta").assertIsDisplayed()
    }

    @Test
    fun expressiveSwitchRow_exposesSingleSwitchNodeMeets48dpAndTogglesOnRowClick() {
        var checked by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                MattarSwitchRow(
                    title = "Lock fit to width",
                    subtitle = "Prevent horizontal drift while scrolling",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag("expressive_switch_row"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        ).assertCountEquals(1)

        val row = composeRule.onNodeWithTag("expressive_switch_row")
        row.assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        composeRule.waitForIdle()
        assertTrue(checked)
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun mattarDestructiveDialogButton_enforces48dpMinHeightAndRespectsEnabled() {
        var confirmClicks = 0

        composeRule.setContent {
            MattarTheme {
                Column {
                    MattarDestructiveDialogButton(
                        label = "Delete forever",
                        onClick = { confirmClicks++ },
                        modifier = Modifier.testTag("destructive_dialog_btn"),
                    )
                    MattarDestructiveDialogButton(
                        label = "Disabled delete",
                        onClick = { confirmClicks++ },
                        enabled = false,
                        modifier = Modifier.testTag("disabled_destructive_dialog_btn"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("destructive_dialog_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("disabled_destructive_dialog_btn")
            .assertIsNotEnabled()

        assertEquals(1, confirmClicks)
    }

    @Test
    fun sourceScan_noRawMaterialSwitchCallsOutsideMattarSwitch() {
        val mainSrcDir = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        ).firstOrNull { it.isDirectory }
        requireNotNull(mainSrcDir) { "Could not locate app/src/main/java from ${File(".").absolutePath}" }

        val rawSwitchRegex = Regex("""(?<![A-Za-z0-9_])Switch\s*\(""")
        val violations = mutableListOf<String>()
        mainSrcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "MattarSwitch.kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && rawSwitchRegex.containsMatchIn(line)) {
                        violations += "${file.relativeTo(mainSrcDir)}:${index + 1}: $trimmed"
                    }
                }
            }

        assertTrue(
            "Expected zero raw Switch( calls outside MattarSwitch.kt, found:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun sourceScan_noRawAlertDialogOrProgressIndicatorsInFeaturePackages() {
        val mainSrcDir = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        ).firstOrNull { it.isDirectory }
        requireNotNull(mainSrcDir) { "Could not locate app/src/main/java from ${File(".").absolutePath}" }

        val targetDirs = listOf(
            File(mainSrcDir, "com/mattar/app/features"),
            File(mainSrcDir, "com/mattar/app/navigation"),
        ).filter { it.isDirectory }
        assertTrue("Expected feature/navigation source directories to exist", targetDirs.isNotEmpty())

        val rawPrimitiveRegex = Regex("""(?<![A-Za-z0-9_])(AlertDialog|LinearProgressIndicator|CircularProgressIndicator)\s*\(""")
        val violations = mutableListOf<String>()
        targetDirs.forEach { dir ->
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    file.readLines().forEachIndexed { index, line ->
                        val trimmed = line.trim()
                        if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && rawPrimitiveRegex.containsMatchIn(line)) {
                            violations += "${file.relativeTo(mainSrcDir)}:${index + 1}: $trimmed"
                        }
                    }
                }
        }

        assertTrue(
            "Expected zero raw AlertDialog/LinearProgressIndicator/CircularProgressIndicator calls in features/navigation, found:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun samplePdfDocument(id: String, name: String) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 1024L,
        pageCount = 1,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )
}
