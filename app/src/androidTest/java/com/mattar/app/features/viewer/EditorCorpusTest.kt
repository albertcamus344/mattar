package com.mattar.app.features.viewer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfTextBlock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EditorCorpusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun pendingOrRejectedSaveKeepsTypedTextAvailableForCorrection() {
        val pending = mutableStateOf(false)
        var dismissals = 0
        var submitted = ""
        val block = PdfTextBlock("basic", 0, "Original text", 12f, 24f, 250f, 60f, 12f, "Helvetica", 1)
        compose.setContent {
            MattarTheme {
                TextEditSheet(
                    block, { dismissals++ }, { text, _ ->
                        submitted = text
                        pending.value = true
                    }, {},
                    dismissOnApply = false, applyInProgress = pending.value,
                )
            }
        }
        val editor = compose.onNode(hasSetTextAction())
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        editor.performTextReplacement("My unsaved correction")
        compose.onNodeWithText("Apply").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            .assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals("My unsaved correction", submitted)
            assertEquals(0, dismissals)
            pending.value = false // The writer rejected it; the user can correct and retry.
        }
        compose.onNode(hasSetTextAction()).assertTextContains("My unsaved correction")
        compose.onNodeWithText("Apply").assertIsEnabled()
    }
}
