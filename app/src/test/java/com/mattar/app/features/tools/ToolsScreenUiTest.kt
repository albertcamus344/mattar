package com.mattar.app.features.tools

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.MattarTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ToolsScreenUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysSingleConceptCategoriesWithoutCountBadges() {
        composeRule.setContent {
            MattarTheme(darkTheme = false) {
                ToolsScreen()
            }
        }

        // Combined category titles must not exist
        composeRule.onNodeWithText("Optimize and convert").assertDoesNotExist()
        composeRule.onNodeWithText("Security and signing").assertDoesNotExist()

        // Count badges ("4", "3", "1") must not be displayed next to section headers
        composeRule.onNodeWithText("4").assertDoesNotExist()
        composeRule.onNodeWithText("3").assertDoesNotExist()
        composeRule.onNodeWithText("1").assertDoesNotExist()

        // All 4 clean single-concept category headers are reachable and displayed
        val context = ApplicationProvider.getApplicationContext<Context>()
        val listNode = composeRule.onNode(hasScrollAction())
        for (categoryRes in ToolsCatalog.categories) {
            val headerMatcher = hasText(context.getString(categoryRes)) and isHeading()
            listNode.performScrollToNode(headerMatcher)
            composeRule.onNode(headerMatcher).assertIsDisplayed()
        }

        // Re-check count badge absence after scrolling through all categories
        composeRule.onNodeWithText("4").assertDoesNotExist()
    }
}
