package com.mattar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.components.ActionTile
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.MorphingLoader
import com.mattar.app.designsystem.components.SegmentedTabSwitch
import com.mattar.app.designsystem.components.ViewModeButtonGroup
import com.mattar.app.designsystem.theme.MattarTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DesignSystemComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun mattarTheme_providesMotionScheme() {
        var resolvedScheme: MotionScheme? = null

        composeRule.setContent {
            MattarTheme {
                resolvedScheme = MaterialTheme.motionScheme
            }
        }
        composeRule.waitForIdle()

        val actual = requireNotNull(resolvedScheme)
        val expected = MotionScheme.expressive()
        assertEquals(
            expected.defaultSpatialSpec<Float>(),
            actual.defaultSpatialSpec<Float>(),
        )
        assertEquals(
            expected.fastEffectsSpec<Float>(),
            actual.fastEffectsSpec<Float>(),
        )
    }

    @Test
    fun progressAndLoaders_preserveAccessibilityAndComposeCleanly() {
        composeRule.setContent {
            MattarTheme {
                Column {
                    MattarProgressBar(progress = 0.65f)
                    MattarProgressBar(progress = null)
                    MorphingLoader()
                    MiniLoader()
                    MiniLoader(contentDescription = "Saving document")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Progress 65 percent").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Operation in progress").assertIsDisplayed()
        composeRule
            .onAllNodesWithContentDescription("Loading")
            .assertCountEquals(2)
        composeRule.onNodeWithContentDescription("Saving document").assertIsDisplayed()
    }

    @Test
    fun connectedButtonGroups_andActionTile_invokeCallbacksAndPreserveTags() {
        var selectedOption = 0
        var selectedTab = 0
        var isGridView = false
        var tileClicked = false

        composeRule.setContent {
            MattarTheme {
                Column {
                    ConnectedButtonGroup(
                        options = listOf("Standard", "Compact", "Large"),
                        selectedIndex = selectedOption,
                        onSelect = { selectedOption = it },
                        itemTestTag = { _, label -> "group_${label.lowercase()}" },
                    )
                    SegmentedTabSwitch(
                        tabs = listOf("Pages", "Outline"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                    )
                    ViewModeButtonGroup(
                        isGridView = isGridView,
                        onToggleGridView = { isGridView = it },
                        listButtonTestTag = "test_list_btn",
                        gridButtonTestTag = "test_grid_btn",
                    )
                    ActionTile(
                        icon = MaterialSymbols.CallMerge,
                        label = "Merge PDF",
                        onClick = { tileClicked = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_compact").performClick()
        assertEquals(1, selectedOption)

        composeRule.onNodeWithText("Outline").performClick()
        assertEquals(1, selectedTab)

        composeRule.onNodeWithTag("test_grid_btn").performClick()
        assertTrue(isGridView)

        composeRule.onNodeWithText("Merge PDF").performClick()
        assertTrue(tileClicked)
    }

    @Test
    fun materialSymbols_allPropertiesBuildValidImageVectors() {
        val getters = MaterialSymbols::class.java.methods.filter { method ->
            method.name.startsWith("get") &&
                method.parameterCount == 0 &&
                method.returnType == ImageVector::class.java
        }
        assertTrue("Expected at least 115 MaterialSymbols, found ${getters.size}", getters.size >= 115)

        getters.forEach { getter ->
            val vector = getter.invoke(MaterialSymbols) as? ImageVector
            assertNotNull("MaterialSymbols.${getter.name} returned null", vector)
            assertTrue(
                "MaterialSymbols.${getter.name} has empty vector root",
                vector!!.root.size > 0,
            )
        }
    }
}
