package com.mattar.app.features.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.editor.InPlaceTextEditor
import com.mattar.app.features.viewer.viewport.*
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class EditorAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val block = PdfTextBlock("p1", 0, "A readable paragraph", 12f, 24f, 250f, 60f, 12f, "Helvetica", 1)

    @Test fun paragraphCanBeFoundAndActivated() {
        var activated = false
        compose.enableAccessibilityChecks()
        compose.setContent {
            val density = LocalDensity.current
            val scope = PageOverlayHostScopeImpl(0, 360.dp, 640.dp, density.density, 1f, density, PageGeometry(0, 360f, 640f))
            MattarTheme { Box(Modifier.fillMaxSize()) { AccessibleTextBlock(block, scope, 0) { activated = true } } }
        }
        compose.onNodeWithText(block.text).assertHasClickAction().tryPerformAccessibilityChecks()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        compose.runOnIdle { assertTrue(activated) }
    }

    @Test fun keyboardCanActivateParagraph() {
        var activated = false
        compose.enableAccessibilityChecks()
        compose.setContent {
            val density = LocalDensity.current
            val scope = PageOverlayHostScopeImpl(0, 360.dp, 640.dp, density.density, 1f, density, PageGeometry(0, 360f, 640f))
            MattarTheme {
                Box(Modifier.fillMaxSize()) {
                    AccessibleTextBlock(block, scope, 0) { }
                    AccessibleTextBlock(block.copy(id = "p2", text = "Second paragraph", y = 120f), scope, 1) { activated = true }
                }
            }
        }
        compose.onNodeWithText(block.text).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(block.text).performKeyInput {
            keyDown(Key.Tab)
            keyUp(Key.Tab)
        }
        compose.onNodeWithText("Second paragraph").assertIsFocused()
            .performKeyInput {
                keyDown(Key.Enter)
                keyUp(Key.Enter)
            }
        compose.runOnIdle { assertTrue(activated) }
    }

    @Test fun visibleEditorSupportsTextSelectionInsertionAndCommit() {
        var committed = ""
        compose.enableAccessibilityChecks()
        compose.setContent {
            MattarTheme {
                Box(Modifier.fillMaxSize()) {
                    InPlaceTextEditor(
                        block, LocalDensity.current.density, true, true, block.defaultFormatting(),
                        onCommit = { committed = it },
                    )
                }
            }
        }
        val editor = compose.onNode(hasSetTextAction())
        editor.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString("Hello world"))) }
        editor.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(6, 11, false)) }
        editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(6, 11)))
        editor.performSemanticsAction(SemanticsActions.InsertTextAtCursor) { assertTrue(it(AnnotatedString("PDF"))) }
        editor.performImeAction()
        compose.runOnIdle { assertEquals("Hello PDF", committed) }
    }

    @Test fun accessibleSheetEditsAndAppliesWithAccessibilityChecks() {
        var committed = ""
        compose.enableAccessibilityChecks()
        compose.setContent {
            MattarTheme { TextEditSheet(block, {}, { text, _ -> committed = text }, {}) }
        }
        val editor = compose.onNode(hasSetTextAction())
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        editor.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString("Accessible edit"))) }
        compose.onNodeWithText("Apply").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .tryPerformAccessibilityChecks()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        compose.runOnIdle { assertEquals("Accessible edit", committed) }
    }

    @Test fun vectorStyleSheetSwatchesPassAccessibilityChecks() {
        var selectedFill: Int? = null
        val vector = PdfVectorBlock(
            id = "v1",
            pageIndex = 0,
            leftPt = 10f,
            topPt = 10f,
            rightPt = 100f,
            bottomPt = 80f,
            fillColorArgb = 0xFF2563EB.toInt(),
            strokeColorArgb = 0xFF111827.toInt(),
            strokeWidthPt = 2f,
        )
        compose.enableAccessibilityChecks()
        compose.setContent {
            MattarTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    VectorStyleSheet(vector = vector, onFillChange = { selectedFill = it })
                }
            }
        }
        compose.onNodeWithContentDescription("Red Fill color")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        compose.runOnIdle { assertEquals(0xFFDC2626.toInt(), selectedFill) }
    }

    @Test fun quickEditFormFieldCheckboxPassesAccessibilityChecks() {
        var saved = ""
        val field = AcroFormFieldInfo(
            fullyQualifiedName = "consent",
            partialName = "Consent",
            fieldType = "Checkbox",
            value = "false",
        )
        compose.enableAccessibilityChecks()
        compose.setContent {
            MattarTheme {
                QuickEditFormFieldDialog(field = field, onDismiss = {}, onSave = { saved = it })
            }
        }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("Yes", saved) }
    }

    @Test fun protectDocumentSheetErrorsPassAccessibilityChecks() {
        compose.enableAccessibilityChecks()
        compose.setContent {
            MattarTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    ProtectDocumentSheetContent(onDismiss = {}, onProtect = { _, _ -> }, docName = "Report.pdf")
                }
            }
        }
        compose.onNodeWithContentDescription("Close protect PDF").assertExists()
        compose.onNodeWithText("Open password").performScrollTo().performTextInput("Str0ng!Pass")
        compose.onNodeWithText("Confirm password").performScrollTo().performTextInput("Mismatch")
        compose.onNodeWithText("Passwords do not match").performScrollTo().assertIsDisplayed()
    }
}
