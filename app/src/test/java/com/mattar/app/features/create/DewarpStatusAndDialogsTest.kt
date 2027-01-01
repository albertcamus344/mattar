package com.mattar.app.features.create

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.components.DeleteSavedSignatureDialog
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.navigation.CrashRecoveryDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DewarpStatusAndDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shouldShowAlreadyFlatSubtitle_onlyTrueWhenFlattenEnabledAndAlreadyFlat() {
        assertTrue(shouldShowAlreadyFlatSubtitle(flattenPage = true, dewarpStatus = DewarpStatus.ALREADY_FLAT))

        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = true, dewarpStatus = DewarpStatus.NOT_REQUESTED))
        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = true, dewarpStatus = DewarpStatus.PENDING))
        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = true, dewarpStatus = DewarpStatus.APPLIED))
        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = true, dewarpStatus = DewarpStatus.UNAVAILABLE))

        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = false, dewarpStatus = DewarpStatus.ALREADY_FLAT))
        assertFalse(shouldShowAlreadyFlatSubtitle(flattenPage = false, dewarpStatus = DewarpStatus.PENDING))
    }

    @Test
    fun deleteSavedSignatureDialog_usesLocalizedTitlesWithoutFillerBody() {
        composeRule.setContent {
            MattarTheme {
                DeleteSavedSignatureDialog(
                    isInitials = true,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete initials?").assertIsDisplayed()
        composeRule.onNodeWithText("Documents already signed are not affected.", substring = true).assertDoesNotExist()
    }

    @Test
    fun crashRecoveryDialog_restoreAndDiscardAreDistinctFromSessionDismiss() {
        var restoreCount = 0
        var discardCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme {
                CrashRecoveryDialog(
                    documentName = "Contract.pdf",
                    summary = "2 unsaved edits",
                    onRestore = { restoreCount++ },
                    onDiscard = { discardCount++ },
                    onDismissForSession = { dismissCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unsaved edits found").assertIsDisplayed()
        composeRule.onNodeWithText("Restore").performClick()
        assertEquals(1, restoreCount)
        assertEquals(0, discardCount)
        assertEquals(0, dismissCount)
    }
}
