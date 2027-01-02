package com.mattar.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.MorphingLoader
import com.mattar.app.designsystem.components.PredictiveBackContainer
import com.mattar.app.designsystem.components.springContainerClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.settings.ProfileSettingsSheet
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.ThemeMode
import com.mattar.app.model.UserProfilePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppearanceSettingsAndReducedMotionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun appearanceSettingsPage_persistsAmoledAccentPalettesAndReduceMotion() {
        var profile by mutableStateOf(
            UserProfilePreferences(
                themeMode = ThemeMode.DARK.key,
                useDynamicColor = false,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
                reduceMotion = false,
            ),
        )

        composeRule.setContent {
            MattarTheme(
                themeMode = profile.themeMode,
                useDynamicColor = profile.useDynamicColor,
                accentPalette = profile.accentPalette,
                reduceMotion = profile.reduceMotion,
            ) {
                ProfileSettingsSheet(
                    profile = profile,
                    savedSignatures = emptyList(),
                    onUpdateProfile = { transform -> profile = transform(profile) },
                    onDeleteSignature = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Open Theme dialog and pick AMOLED
        composeRule.onNodeWithTag("settings_theme_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_mode_amoled").performClick()
        composeRule.waitForIdle()
        assertEquals(ThemeMode.AMOLED.key, profile.themeMode)

        // Open Accent color dialog for every AccentPalette swatch and verify persistence
        AccentPalette.entries.forEach { palette ->
            composeRule.onNodeWithTag("settings_accent_color_row").performClick()
            composeRule.waitForIdle()
            val tag = "accent_palette_${palette.key.lowercase()}"
            composeRule.onNodeWithTag(tag).performClick()
            composeRule.waitForIdle()
            assertEquals(palette.key, profile.accentPalette)
        }

        // Toggle Reduce motion switch
        composeRule.onNodeWithTag("settings_reduce_motion_switch").performClick()
        composeRule.waitForIdle()
        assertTrue(profile.reduceMotion)
    }

    @Test
    fun reducedMotion_staticLoadersProgressBackHandlerAndSpringClickWorkCleanly() {
        var backCount by mutableIntStateOf(0)
        var clickCount by mutableIntStateOf(0)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                PredictiveBackContainer(
                    enabled = true,
                    onBack = { backCount++ },
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        MattarProgressBar(progress = 0.42f)
                        MattarProgressBar(progress = null)
                        MorphingLoader()
                        MiniLoader()
                        Box(
                            modifier = Modifier
                                .testTag("reduced_motion_spring_target")
                                .springContainerClick(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    onClick = { clickCount++ },
                                ),
                        ) {
                            Text("Tap Action")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Progress 42 percent").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Operation in progress").assertIsDisplayed()
        composeRule
            .onAllNodesWithContentDescription("Loading")
            .assertCountEquals(2)

        composeRule.onNodeWithTag("reduced_motion_spring_target").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clickCount)

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(1, backCount)
    }

    @Test
    fun accentColorRow_disabledWhenDynamicColorOn_enablesWhenOff_andAboutVersionStaysEnabled() {
        var profile by mutableStateOf(
            UserProfilePreferences(
                themeMode = ThemeMode.DARK.key,
                useDynamicColor = true,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
                reduceMotion = false,
            ),
        )

        composeRule.setContent {
            MattarTheme(
                themeMode = profile.themeMode,
                useDynamicColor = profile.useDynamicColor,
                accentPalette = profile.accentPalette,
                reduceMotion = profile.reduceMotion,
            ) {
                ProfileSettingsSheet(
                    profile = profile,
                    savedSignatures = emptyList(),
                    onUpdateProfile = { transform -> profile = transform(profile) },
                    onDeleteSignature = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_accent_color_row")
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithText("Turn off Dynamic color to choose an accent")
            .assertIsDisplayed()

        // Tapping disabled row must not open Accent color picker dialog
        composeRule.onNodeWithTag("settings_accent_color_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("accent_palette_${AccentPalette.OCEAN_BLUE.key.lowercase()}").assertDoesNotExist()

        // Turning off Dynamic color re-enables the Accent color row
        composeRule.onNodeWithTag("settings_dynamic_color_switch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_accent_color_row")
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithTag("settings_accent_color_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("accent_palette_${AccentPalette.OCEAN_BLUE.key.lowercase()}").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_radio_dialog_dismiss").performClick()
        composeRule.waitForIdle()

        // Static informational About version row remains enabled
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasText("v${BuildConfig.VERSION_NAME}", substring = true))
        composeRule.onNodeWithText("v${BuildConfig.VERSION_NAME}", substring = true)
            .assertIsDisplayed()
            .assertIsEnabled()
    }
}
