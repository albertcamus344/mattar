package com.mattar.app.features.viewer

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.testing.assertMinTouchTarget48dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ReadAloudControllerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSpeechEngine(
        private val initSucceeds: Boolean = true,
    ) : ReadAloudSpeechEngine {
        private var activeListener: ReadAloudSpeechEngine.Listener? = null
        val spoken = mutableListOf<Triple<String, String, Float>>()
        var stopCount = 0
        var shutdownCount = 0

        override suspend fun ensureInitialized(): Boolean = initSucceeds

        override fun setListener(listener: ReadAloudSpeechEngine.Listener?) {
            activeListener = listener
        }

        override fun speak(text: String, utteranceId: String, speechRate: Float): Boolean {
            spoken.add(Triple(text, utteranceId, speechRate))
            return true
        }

        override fun stop() {
            stopCount++
        }

        override fun shutdown() {
            shutdownCount++
        }

        fun completeLastUtterance() {
            val last = spoken.lastOrNull() ?: return
            activeListener?.onUtteranceDone(last.second)
        }
    }

    private fun makeBlock(page: Int, y: Float, text: String) = PdfTextBlock(
        id = "b_${page}_$y",
        pageIndex = page,
        x = 72f,
        y = y,
        width = 450f,
        height = 18f,
        text = text,
        fontSize = 12f,
        fontName = "Helvetica",
        lineCount = 1,
    )

    @Test
    fun controller_queuesParagraphsSkipsScannedPagesAndAdvancesPages() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = FakeSpeechEngine()
        val navigatedPages = mutableListOf<Int>()
        val notifications = mutableListOf<String>()

        val blocksByPage = mapOf(
            0 to listOf(
                makeBlock(0, 100f, "First paragraph on page one."),
                makeBlock(0, 180f, "Second paragraph on page one."),
            ),
            1 to emptyList(), // Scanned / image-only page
            2 to listOf(
                makeBlock(2, 100f, "Paragraph on page three."),
            ),
        )

        val controller = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = engine,
            loadPageBlocks = { page -> Result.success(blocksByPage[page].orEmpty()) },
            extractPageText = { "" },
            getPageWidthPt = { 612f },
            onNavigateToPage = { navigatedPages.add(it) },
            onNotify = { notifications.add(it) },
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )

        controller.start(startPageIndex = 0, pageCount = 3)
        advanceUntilIdle()

        assertTrue(controller.state.value.isActive)
        assertTrue(controller.state.value.isPlaying)
        assertEquals(0, controller.state.value.currentPageIndex)
        assertEquals(0, controller.state.value.paragraphIndex)
        assertEquals(1, engine.spoken.size)
        assertEquals("First paragraph on page one.", engine.spoken.last().first)

        // Complete first paragraph -> advances to second paragraph on page 0
        engine.completeLastUtterance()
        advanceUntilIdle()
        assertEquals(1, controller.state.value.paragraphIndex)
        assertEquals("Second paragraph on page one.", engine.spoken.last().first)

        // Complete second paragraph -> skips empty page 1, navigates to page 2
        engine.completeLastUtterance()
        advanceUntilIdle()
        assertEquals(2, controller.state.value.currentPageIndex)
        assertEquals(listOf(2), navigatedPages)
        assertEquals("Paragraph on page three.", engine.spoken.last().first)

        // Complete final paragraph -> stops cleanly
        engine.completeLastUtterance()
        advanceUntilIdle()
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun controller_fallsBackToExtractTextAndCyclesSpeedPresets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = FakeSpeechEngine()
        val controller = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = engine,
            loadPageBlocks = { Result.success(emptyList()) },
            extractPageText = { "Fallback paragraph one.\n\nFallback paragraph two." },
            getPageWidthPt = { 612f },
            onNavigateToPage = {},
            onNotify = {},
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )

        controller.start(startPageIndex = 0, pageCount = 1)
        advanceUntilIdle()
        assertEquals("Fallback paragraph one.", engine.spoken.last().first)
        assertEquals(1.0f, controller.state.value.speechRate, 0.001f)

        controller.cycleSpeed()
        assertEquals(1.25f, controller.state.value.speechRate, 0.001f)
        assertEquals(1.25f, engine.spoken.last().third, 0.001f)

        controller.togglePlayPause()
        assertFalse(controller.state.value.isPlaying)
        controller.togglePlayPause()
        assertTrue(controller.state.value.isPlaying)

        assertEquals(0.75f, ReadAloudController.clampSpeed(0.1f), 0.001f)
        assertEquals(2.0f, ReadAloudController.clampSpeed(5.0f), 0.001f)
        assertEquals(0.75f, ReadAloudController.nextSpeedPreset(2.0f), 0.001f)

        controller.shutdown()
        assertEquals(1, engine.shutdownCount)
    }

    @Test
    fun controller_notifiesWhenTtsUnavailableOrNoReadableText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val notifications = mutableListOf<String>()

        val unavailableController = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = FakeSpeechEngine(initSucceeds = false),
            loadPageBlocks = { Result.success(emptyList()) },
            extractPageText = { "Some text" },
            getPageWidthPt = { 612f },
            onNavigateToPage = {},
            onNotify = { notifications.add(it) },
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )
        unavailableController.start(0, 1)
        advanceUntilIdle()
        assertEquals(listOf("No TTS"), notifications)
        assertFalse(unavailableController.state.value.isActive)

        val emptyController = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = FakeSpeechEngine(initSucceeds = true),
            loadPageBlocks = { Result.success(emptyList()) },
            extractPageText = { "" },
            getPageWidthPt = { 612f },
            onNavigateToPage = {},
            onNotify = { notifications.add(it) },
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )
        emptyController.start(0, 2)
        advanceUntilIdle()
        assertEquals(listOf("No TTS", "No text"), notifications)
        assertFalse(emptyController.state.value.isActive)
    }

    @Test
    fun controller_propagatesCancellationDuringExtractPageText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = FakeSpeechEngine()
        val notifications = mutableListOf<String>()
        val startedPage0 = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val visitedPages = mutableListOf<Int>()

        val controller = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = engine,
            loadPageBlocks = { Result.success(emptyList()) },
            extractPageText = { page ->
                visitedPages.add(page)
                if (page == 0) {
                    startedPage0.complete(Unit)
                    gate.await()
                }
                "Should not be reached"
            },
            getPageWidthPt = { 612f },
            onNavigateToPage = {},
            onNotify = { notifications.add(it) },
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )

        controller.start(startPageIndex = 0, pageCount = 3)
        testScheduler.runCurrent()
        assertTrue(startedPage0.isCompleted)

        // Stopping Read Aloud cancels the in-flight extractPageText coroutine.
        // CancellationException must propagate instead of being swallowed and continuing to page 1.
        controller.stop()
        advanceUntilIdle()

        assertEquals(listOf(0), visitedPages)
        assertTrue(notifications.isEmpty())
        assertTrue(engine.spoken.isEmpty())
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.isLoading)

        // Direct CancellationException thrown by extractPageText must also propagate cleanly.
        val directPages = mutableListOf<Int>()
        val directController = ReadAloudController(
            scope = TestScope(dispatcher),
            speechEngine = FakeSpeechEngine(),
            loadPageBlocks = { Result.success(emptyList()) },
            extractPageText = { page ->
                directPages.add(page)
                throw CancellationException("aborted")
            },
            getPageWidthPt = { 612f },
            onNavigateToPage = {},
            onNotify = { notifications.add(it) },
            noReadableTextMessage = "No text",
            ttsUnavailableMessage = "No TTS",
            ioDispatcher = dispatcher,
        )
        directController.start(startPageIndex = 0, pageCount = 3)
        advanceUntilIdle()

        assertEquals(listOf(0), directPages)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun readAloudMiniPlayer_meetsTouchTargetsAndInvokesAllControls() {
        var prevClicks = 0
        var playPauseClicks = 0
        var nextClicks = 0
        var speedClicks = 0
        var stopClicks = 0

        composeRule.setContent {
            MattarTheme {
                ReadAloudMiniPlayer(
                    state = ReadAloudUiState(
                        isActive = true,
                        isPlaying = true,
                        currentPageIndex = 0,
                        pageCount = 4,
                        paragraphIndex = 1,
                        paragraphCount = 3,
                        speechRate = 1.25f,
                    ),
                    onPrevious = { prevClicks++ },
                    onTogglePlayPause = { playPauseClicks++ },
                    onNext = { nextClicks++ },
                    onCycleSpeed = { speedClicks++ },
                    onStop = { stopClicks++ },
                )
            }
        }

        listOf(
            "read_aloud_prev",
            "read_aloud_play_pause",
            "read_aloud_next",
            "read_aloud_speed",
            "read_aloud_stop",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertMinTouchTarget48dp()
                .performClick()
        }

        assertEquals(1, prevClicks)
        assertEquals(1, playPauseClicks)
        assertEquals(1, nextClicks)
        assertEquals(1, speedClicks)
        assertEquals(1, stopClicks)
    }
}
