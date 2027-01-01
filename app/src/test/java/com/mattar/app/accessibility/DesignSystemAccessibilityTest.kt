package com.mattar.app.accessibility

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DelayedIndicator
import com.mattar.app.designsystem.components.DocumentSortViewBar
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSelectableOptionCard
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.DocumentSortField
import com.mattar.app.testing.MattarA11yTestHost
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DesignSystemAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun accessibleColorSwatch_meets48dpTargetAndRadioSemantics() {
        var selectedIndex by mutableIntStateOf(0)
        val swatches = listOf(
            Color(0xFFEF4444) to "Red",
            Color(0xFF3B82F6) to "Blue",
        )

        composeRule.setContent {
            MattarA11yTestHost {
                Row(modifier = Modifier.selectableGroup().padding(16.dp)) {
                    swatches.forEachIndexed { index, (color, name) ->
                        AccessibleColorSwatch(
                            color = color,
                            selected = selectedIndex == index,
                            contentDescription = name,
                            onClick = { selectedIndex = index },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val redNode = composeRule.onNodeWithContentDescription("Red")
        val blueNode = composeRule.onNodeWithContentDescription("Blue")

        redNode
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        blueNode
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, selectedIndex)
        blueNode.assertIsSelected()
        redNode.assertIsNotSelected()
    }

    @Test
    fun expressiveTabSwitch_singleTabAnnouncementAnd200PercentFontScale() {
        var selected by mutableIntStateOf(0)

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                Column(modifier = Modifier.padding(16.dp)) {
                    ConnectedButtonGroup(
                        options = listOf("Draw", "Type"),
                        selectedIndex = selected,
                        onSelect = { selected = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Each tab label must appear once (no duplicate foreground/background text nodes).
        composeRule.onAllNodesWithText("Draw").assertCountEquals(1)
        composeRule.onAllNodesWithText("Type").assertCountEquals(1)

        composeRule.onNodeWithText("Draw")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.On))

        composeRule.onNodeWithText("Type")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.Off))
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, selected)
        composeRule.onNodeWithText("Type")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.On))
    }

    @Test
    fun mattarOutlinedTextField_exposesSemanticErrorWhenErrorTextProvided() {
        var showError by mutableStateOf(true)

        composeRule.setContent {
            MattarA11yTestHost {
                var value by remember { mutableStateOf("") }
                MattarOutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Password") },
                    errorText = if (showError) "Enter a password" else null,
                    modifier = Modifier.testTag("password_field"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("password_field")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a password"))
        composeRule.onNodeWithText("Enter a password").assertIsDisplayed()

        composeRule.runOnIdle { showError = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("password_field")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun filterChip_meets48dpHeightAndScalesAt200PercentFont() {
        var selected by mutableStateOf(false)

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                MattarFilterChip(
                    selected = selected,
                    onClick = { selected = !selected },
                    label = "Recent",
                    modifier = Modifier.testTag("recent_chip"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recent_chip")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(true, selected)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun mattarModalBottomSheetAndDialog_exposePaneTitles() {
        composeRule.setContent {
            MattarA11yTestHost {
                MattarModalBottomSheet(
                    onDismissRequest = {},
                    paneTitle = "Export options",
                ) {
                    Text("Export body")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Export options"),
        ).assertExists()
    }

    @Test
    fun mattarAlertDialog_exposesPaneTitle() {
        composeRule.setContent {
            MattarA11yTestHost {
                MattarAlertDialog(
                    onDismissRequest = {},
                    paneTitle = "Delete confirmation",
                    title = { Text("Delete file?") },
                    text = { Text("This cannot be undone.") },
                    confirmButton = {
                        TextButton(onClick = {}) { Text("Delete") }
                    },
                    dismissButton = {
                        TextButton(onClick = {}) { Text("Cancel") }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Delete confirmation"),
        ).assertExists()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).assertExists()
    }

    @Test
    fun mattarAlertDialog_defaultsToScrollableAt200PercentFontScale() {
        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                MattarAlertDialog(
                    onDismissRequest = {},
                    paneTitle = "Long confirmation",
                    title = { Text("Confirm action") },
                    text = {
                        Text(
                            "This is a long explanatory dialog body intended to verify that MattarAlertDialog defaults to scrollable = true at 200% font scale so buttons remain reachable.",
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {}) { Text("Confirm") }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Long confirmation"),
        ).assertExists()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).assertExists()
        composeRule.onNodeWithText("Confirm").assertIsDisplayed()
    }

    @Test
    fun expressiveProgressAndMiniLoader_usePlainDescriptionsUnderReducedMotion() {
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                Column {
                    MattarProgressBar(progress = 0.5f)
                    MiniLoader()
                    MiniLoader(contentDescription = "Saving changes")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Progress 50 percent").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Loading").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Saving changes").assertIsDisplayed()
    }

    @Test
    fun documentSortViewBarAndSelectableCard_renderAndToggleCleanlyUnderReducedMotion() {
        var sortAscending by mutableStateOf(false)
        var isGridView by mutableStateOf(false)
        var cardSelected by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                Column(modifier = Modifier.padding(16.dp)) {
                    DocumentSortViewBar(
                        sortField = DocumentSortField.NAME,
                        sortAscending = sortAscending,
                        isGridView = isGridView,
                        onSortOrderChange = { _, asc -> sortAscending = asc },
                        onToggleGridView = { isGridView = it },
                        listButtonTestTag = "sort_list_btn",
                        gridButtonTestTag = "sort_grid_btn",
                    )
                    MattarSelectableOptionCard(
                        title = "High quality",
                        subtitle = "Best for printing",
                        selected = cardSelected,
                        onClick = { cardSelected = !cardSelected },
                        modifier = Modifier.testTag("reduced_motion_option_card"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reduced_motion_option_card")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reduced_motion_option_card").assertIsSelected()

        composeRule.runOnIdle { sortAscending = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sort_grid_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, isGridView)
    }

    @Test
    fun delayedIndicator_rendersImmediatelyAfterDelayUnderReducedMotion() {
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    DelayedIndicator(delayMillis = 0L) {
                        Text("Delayed content ready")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Delayed content ready").assertIsDisplayed()
    }

    @Test
    fun loadingOverlay_rendersStatusAndSubtitleUnderReducedMotion() {
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    LoadingOverlay(
                        status = "Opening report",
                        subtitle = "Preparing pages",
                        progress = 0.5f,
                        delayMillis = 0L,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Opening report. Preparing pages").assertIsDisplayed()
    }

    @Test
    fun animatedUiSourceFiles_honorLocalReducedMotion() {
        val workingDir = File(System.getProperty("user.dir") ?: ".")
        val srcRoot = listOf(
            File(workingDir, "src/main/java/com/mattar/app"),
            File(workingDir, "app/src/main/java/com/mattar/app"),
        ).firstOrNull { it.isDirectory }
        assertTrue("Expected Android main source root under ${workingDir.absolutePath}", srcRoot != null)

        val animationApiRegex = Regex("""\b(animate[A-Z]\w*AsState|AnimatedVisibility|AnimatedContent)\b""")
        val offendingFiles = srcRoot!!.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                animationApiRegex.containsMatchIn(text) && !text.contains("LocalReducedMotion")
            }
            .map { it.relativeTo(srcRoot).path }
            .sorted()
            .toList()

        assertEquals(
            "All animated Compose UI files must honor LocalReducedMotion",
            emptyList<String>(),
            offendingFiles,
        )
    }
}
