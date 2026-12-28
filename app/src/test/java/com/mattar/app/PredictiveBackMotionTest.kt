package com.mattar.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.MattarFullScreenDialog
import com.mattar.app.designsystem.components.PredictiveBackContainer
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.designsystem.theme.MattarTheme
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
class PredictiveBackMotionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun predictiveBackVisualState_atZeroProgress_isIdleWithIdentityTransform() {
        val state = MattarMotion.predictiveBackVisualState(0f)

        assertFalse(state.isActive)
        assertEquals(1f, state.scale, 1e-4f)
        assertEquals(0.dp, state.translationXDp)
    }

    @Test
    fun predictiveBackVisualState_matchesAndroidDefaultScaleAndDirectionalShiftAtFullProgress() {
        val leftEdge = MattarMotion.predictiveBackVisualState(1f, BackEventCompat.EDGE_LEFT)
        val rightEdge = MattarMotion.predictiveBackVisualState(1f, BackEventCompat.EDGE_RIGHT)

        assertTrue(leftEdge.isActive)
        assertTrue(rightEdge.isActive)
        assertEquals(1f, leftEdge.scale, 1e-4f)
        assertEquals(1f, rightEdge.scale, 1e-4f)
        assertEquals(MattarMotion.PredictiveBack.ContainerMaxTranslation, leftEdge.translationXDp)
        assertEquals(-MattarMotion.PredictiveBack.ContainerMaxTranslation, rightEdge.translationXDp)
    }

    @Test
    fun predictiveBackVisualState_usesStandardDecelerateCurveMonotonically() {
        val quarter = MattarMotion.predictiveBackVisualState(0.25f, BackEventCompat.EDGE_LEFT)
        val half = MattarMotion.predictiveBackVisualState(0.5f, BackEventCompat.EDGE_LEFT)
        val threeQuarters = MattarMotion.predictiveBackVisualState(0.75f, BackEventCompat.EDGE_LEFT)
        val full = MattarMotion.predictiveBackVisualState(1f, BackEventCompat.EDGE_LEFT)

        // Decelerate curve responds faster early and slows smoothly toward commit
        val linearHalfTranslation = MattarMotion.PredictiveBack.ContainerMaxTranslation * 0.5f
        assertTrue(
            "Decelerate curve should exceed linear midpoint at 0.5 progress",
            half.translationXDp > linearHalfTranslation,
        )
        assertTrue(quarter.translationXDp < half.translationXDp)
        assertTrue(half.translationXDp < threeQuarters.translationXDp)
        assertTrue(threeQuarters.translationXDp < full.translationXDp)
        assertEquals(1f, quarter.scale, 1e-4f)
        assertEquals(1f, half.scale, 1e-4f)
        assertEquals(1f, threeQuarters.scale, 1e-4f)
        assertEquals(1f, full.scale, 1e-4f)
    }

    @Test
    fun predictiveBackVisualState_clampsOutOfRangeProgress() {
        val negative = MattarMotion.predictiveBackVisualState(-0.5f)
        val overflow = MattarMotion.predictiveBackVisualState(1.8f)

        assertFalse(negative.isActive)
        assertEquals(1f, negative.scale, 1e-4f)
        assertEquals(0.dp, negative.translationXDp)
        assertTrue(overflow.isActive)
        assertEquals(1f, overflow.scale, 1e-4f)
        assertEquals(MattarMotion.PredictiveBack.ContainerMaxTranslation, overflow.translationXDp)
    }

    @Test
    fun predictiveBackContainer_cancellationDoesNotInvokeOnBack_andCompletionInvokesOnBack() {
        var backCount by mutableIntStateOf(0)

        composeRule.setContent {
            MattarTheme {
                PredictiveBackContainer(
                    enabled = true,
                    onBack = { backCount++ },
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Text("Overlay Content")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Overlay Content").assertIsDisplayed()

        val dispatcher = composeRule.activity.onBackPressedDispatcher
        // Start a predictive back gesture and cancel it
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0.05f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(20f, 0f, 0.35f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertEquals(0, backCount)
        composeRule.onNodeWithText("Overlay Content").assertIsDisplayed()

        // Start a predictive back gesture and commit it
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0.05f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(40f, 0f, 0.65f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(1, backCount)
        composeRule.onNodeWithText("Overlay Content").assertIsDisplayed()
    }

    @Test
    fun predictiveBackContainer_disabledStateDoesNotInterceptBack() {
        var enabled by mutableStateOf(false)
        var backCount by mutableIntStateOf(0)

        composeRule.setContent {
            MattarTheme {
                PredictiveBackContainer(
                    enabled = enabled,
                    onBack = { backCount++ },
                ) {
                    Text("Settings Hub")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Settings Hub").assertIsDisplayed()
        assertEquals(0, backCount)

        enabled = true
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(1, backCount)
    }

    @Test
    fun mattarFullScreenDialog_rendersContentAndHandlesPredictiveBack() {
        var showDialog by mutableStateOf(true)
        var dismissCount by mutableIntStateOf(0)
        var dialogDispatcher: OnBackPressedDispatcher? = null

        composeRule.setContent {
            MattarTheme {
                if (showDialog) {
                    MattarFullScreenDialog(
                        onDismissRequest = {
                            dismissCount++
                            showDialog = false
                        },
                    ) {
                        dialogDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                        Box(modifier = Modifier.fillMaxSize()) {
                            Text("Full Screen Dialog Content")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Full Screen Dialog Content").assertIsDisplayed()
        assertEquals(0, dismissCount)

        val dispatcher = requireNotNull(dialogDispatcher) {
            "Dialog OnBackPressedDispatcher should be available inside MattarFullScreenDialog"
        }

        // Start a predictive back gesture inside the dialog and cancel it
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0.05f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(20f, 0f, 0.35f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithText("Full Screen Dialog Content").assertIsDisplayed()

        // Start a predictive back gesture inside the dialog and commit it
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0.05f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(40f, 0f, 0.65f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        assertFalse(showDialog)
    }
}
