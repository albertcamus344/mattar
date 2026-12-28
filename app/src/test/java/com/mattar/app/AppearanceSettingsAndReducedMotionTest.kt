package com.mattar.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.MorphingLoader
import com.mattar.app.designsystem.components.PredictiveBackContainer
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.settings.AppearanceSettingsPage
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
                AppearanceSettingsPage(
                    profile = profile,
                    onUpdateProfile = { transform -> profile = transform(profile) },
                )
            }
        }
        composeRule.waitForIdle()

        // Tap AMOLED theme mode pill
        composeRule.onNodeWithTag("theme_mode_amoled").performClick()
        composeRule.waitForIdle()
        assertEquals(ThemeMode.AMOLED.key, profile.themeMode)
        composeRule.onNodeWithTag("theme_mode_amoled").assertIsSelected()

        // Tap every AccentPalette swatch and verify persistence
        AccentPalette.entries.forEach { palette ->
            val tag = "accent_palette_${palette.key.lowercase()}"
            composeRule.onNodeWithTag(tag).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(palette.key, profile.accentPalette)
            composeRule.onNodeWithTag(tag).assertIsSelected()
        }

        // Toggle Reduce motion switch (scroll into view in LazyColumn first)
        composeRule.onNodeWithTag("appearance_settings_list")
            .performScrollToNode(hasTestTag("settings_reduce_motion_switch"))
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
                                .springClick(onClick = { clickCount++ }),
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
}
