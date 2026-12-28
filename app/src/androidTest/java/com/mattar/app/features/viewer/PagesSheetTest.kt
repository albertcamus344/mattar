package com.mattar.app.features.viewer

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PagesSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectionControlsRotationAndProtectsLastPage() {
        val rotations = mutableListOf<Pair<Int, Int>>()
        compose.setContent {
            MattarTheme {
                PagesSheet(
                    session = null,
                    version = 0,
                    pageCount = 2,
                    onDismiss = {},
                    onRotate = { index, angle -> rotations.add(index to angle) },
                    canUndo = false,
                    onUndo = {},
                    onDelete = {},
                    onMove = { _, _ -> },
                )
            }
        }
        val delete = compose.onNodeWithContentDescription("Delete selected pages")
        delete.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Page 2").performClick().assertIsOn()
        compose.onNodeWithText("Selected 1").assertExists()
        compose.onNodeWithContentDescription("Rotate selected pages counterclockwise").performClick()
        compose.onNodeWithContentDescription("Rotate selected pages clockwise").performClick()
        compose.runOnIdle { assertEquals(listOf(1 to -90, 1 to 90), rotations) }
        compose.onNodeWithContentDescription("Page 1").performClick()
        delete.assertIsNotEnabled()
    }
}
