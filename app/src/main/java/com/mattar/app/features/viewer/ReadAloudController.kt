package com.mattar.app.features.viewer

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.features.viewer.viewport.buildReflowPageContent
import com.mattar.app.model.PdfTextBlock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume

data class ReadAloudUiState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val currentPageIndex: Int = 0,
    val pageCount: Int = 0,
    val paragraphIndex: Int = 0,
    val paragraphCount: Int = 0,
    val speechRate: Float = 1.0f,
)

interface ReadAloudSpeechEngine {
    interface Listener {
        fun onUtteranceDone(utteranceId: String)

        fun onUtteranceError(utteranceId: String)
    }

    suspend fun ensureInitialized(): Boolean

    fun setListener(listener: Listener?)

    fun speak(text: String, utteranceId: String, speechRate: Float): Boolean

    fun stop()

    fun shutdown()
}

internal class AndroidTextToSpeechEngine(
    private val context: Context,
    private val ttsFactory: (Context, TextToSpeech.OnInitListener) -> TextToSpeech = { appContext, onInit ->
        TextToSpeech(appContext, onInit)
    },
) : ReadAloudSpeechEngine {
    private var tts: TextToSpeech? = null
    private var initialized = false
    private var listener: ReadAloudSpeechEngine.Listener? = null

    override fun setListener(listener: ReadAloudSpeechEngine.Listener?) {
        this.listener = listener
    }

    override suspend fun ensureInitialized(): Boolean {
        if (initialized && tts != null) return true
        return suspendCancellableCoroutine { cont ->
            var engineRef: TextToSpeech? = null
            var pendingSyncStatus: Int? = null
            var finished = false

            fun cleanupEngine(instance: TextToSpeech?) {
                if (tts === instance) {
                    tts = null
                }
                initialized = false
                runCatching { instance?.stop() }
                runCatching { instance?.shutdown() }
            }

            fun completeInit(status: Int, instance: TextToSpeech?) {
                if (finished) return
                finished = true
                if (status == TextToSpeech.SUCCESS && instance != null && cont.isActive) {
                    configureOfflineVoice(instance)
                    instance.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) {
                                if (utteranceId != null) {
                                    listener?.onUtteranceDone(utteranceId)
                                }
                            }

                            @Deprecated("Deprecated in Android API 21")
                            override fun onError(utteranceId: String?) {
                                if (utteranceId != null) {
                                    listener?.onUtteranceError(utteranceId)
                                }
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (utteranceId != null) {
                                    listener?.onUtteranceError(utteranceId)
                                }
                            }
                        },
                    )
                    tts = instance
                    initialized = true
                    cont.resume(true)
                } else {
                    cleanupEngine(instance)
                    if (cont.isActive) cont.resume(false)
                }
            }

            val engine = try {
                ttsFactory(context.applicationContext) { status ->
                    val instance = engineRef
                    if (instance == null) {
                        pendingSyncStatus = status
                    } else {
                        completeInit(status, instance)
                    }
                }
            } catch (e: Exception) {
                runCatching { android.util.Log.w("ReadAloudController", "TextToSpeech initialization failed", e) }
                finished = true
                cleanupEngine(null)
                if (cont.isActive) cont.resume(false)
                null
            }
            engineRef = engine
            val syncStatus = pendingSyncStatus
            if (engine != null && syncStatus != null) {
                completeInit(syncStatus, engine)
            }
            cont.invokeOnCancellation {
                if (!initialized) {
                    finished = true
                    cleanupEngine(engineRef)
                }
            }
        }
    }

    private fun configureOfflineVoice(engine: TextToSpeech) {
        val defaultLocale = Locale.getDefault()
        runCatching { engine.language = defaultLocale }
        val currentVoice = runCatching { engine.voice }.getOrNull()
        if (currentVoice == null || currentVoice.isNetworkConnectionRequired) {
            val offlineVoices = runCatching { engine.voices }
                .getOrNull()
                ?.filter { !it.isNetworkConnectionRequired }
                .orEmpty()
            val bestOffline = offlineVoices.firstOrNull {
                it.locale?.language.equals(defaultLocale.language, ignoreCase = true) &&
                    it.locale?.country.equals(defaultLocale.country, ignoreCase = true)
            } ?: offlineVoices.firstOrNull {
                it.locale?.language.equals(defaultLocale.language, ignoreCase = true)
            } ?: offlineVoices.firstOrNull()
            if (bestOffline != null) {
                runCatching { engine.voice = bestOffline }
            }
        }
    }

    override fun speak(text: String, utteranceId: String, speechRate: Float): Boolean {
        val instance = tts ?: return false
        runCatching { instance.setSpeechRate(speechRate) }
        val params = Bundle()
        val result = runCatching {
            instance.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        return result == TextToSpeech.SUCCESS
    }

    override fun stop() {
        runCatching { tts?.stop() }
    }

    override fun shutdown() {
        listener = null
        val instance = tts
        tts = null
        initialized = false
        runCatching {
            instance?.stop()
            instance?.shutdown()
        }
    }
}

class ReadAloudController(
    private val scope: CoroutineScope,
    private val speechEngine: ReadAloudSpeechEngine,
    private val loadPageBlocks: suspend (pageIndex: Int) -> Result<List<PdfTextBlock>>,
    private val extractPageText: suspend (pageIndex: Int) -> String,
    private val getPageWidthPt: (pageIndex: Int) -> Float,
    private val onNavigateToPage: (pageIndex: Int) -> Unit,
    private val onNotify: (String) -> Unit,
    private val noReadableTextMessage: String,
    private val ttsUnavailableMessage: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(ReadAloudUiState())
    val state: StateFlow<ReadAloudUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var currentParagraphs: List<String> = emptyList()
    private var activeUtteranceId: String? = null
    private var utteranceSequence: Long = 0L
    private var currentPageCount: Int = 0

    init {
        speechEngine.setListener(
            object : ReadAloudSpeechEngine.Listener {
                override fun onUtteranceDone(utteranceId: String) {
                    scope.launch {
                        handleUtteranceCompleted(utteranceId)
                    }
                }

                override fun onUtteranceError(utteranceId: String) {
                    scope.launch {
                        handleUtteranceCompleted(utteranceId)
                    }
                }
            },
        )
    }

    fun start(startPageIndex: Int, pageCount: Int) {
        if (pageCount <= 0) {
            onNotify(noReadableTextMessage)
            return
        }
        activeJob?.cancel()
        speechEngine.stop()
        activeUtteranceId = null
        currentPageCount = pageCount
        val clampedPage = startPageIndex.coerceIn(0, pageCount - 1)
        _state.value = _state.value.copy(
            isActive = true,
            isPlaying = false,
            isLoading = true,
            currentPageIndex = clampedPage,
            pageCount = pageCount,
            paragraphIndex = 0,
            paragraphCount = 0,
        )
        activeJob = scope.launch {
            val ready = speechEngine.ensureInitialized()
            if (!ready) {
                stop()
                onNotify(ttsUnavailableMessage)
                return@launch
            }
            loadAndSpeakFromPage(startPage = clampedPage, navigateToPage = false)
        }
    }

    fun togglePlayPause() {
        val current = _state.value
        if (!current.isActive || current.isLoading) return
        if (current.isPlaying) {
            activeUtteranceId = null
            speechEngine.stop()
            _state.value = current.copy(isPlaying = false)
        } else {
            if (currentParagraphs.isEmpty()) {
                start(current.currentPageIndex, currentPageCount)
            } else {
                speakCurrentParagraph()
            }
        }
    }

    fun nextParagraph() {
        val current = _state.value
        if (!current.isActive || current.isLoading) return
        val nextIdx = current.paragraphIndex + 1
        if (nextIdx < currentParagraphs.size) {
            _state.value = current.copy(paragraphIndex = nextIdx)
            if (current.isPlaying) {
                speakCurrentParagraph()
            }
        } else if (current.currentPageIndex + 1 < currentPageCount) {
            activeJob?.cancel()
            activeUtteranceId = null
            speechEngine.stop()
            activeJob = scope.launch {
                loadAndSpeakFromPage(
                    startPage = current.currentPageIndex + 1,
                    navigateToPage = true,
                    autoPlay = current.isPlaying,
                )
            }
        }
    }

    fun previousParagraph() {
        val current = _state.value
        if (!current.isActive || current.isLoading) return
        val prevIdx = current.paragraphIndex - 1
        if (prevIdx >= 0 && currentParagraphs.isNotEmpty()) {
            _state.value = current.copy(paragraphIndex = prevIdx)
            if (current.isPlaying) {
                speakCurrentParagraph()
            }
        } else if (current.currentPageIndex > 0) {
            activeJob?.cancel()
            activeUtteranceId = null
            speechEngine.stop()
            activeJob = scope.launch {
                loadPreviousReadablePage(
                    fromPage = current.currentPageIndex - 1,
                    autoPlay = current.isPlaying,
                )
            }
        }
    }

    fun cycleSpeed() {
        val current = _state.value
        val nextRate = nextSpeedPreset(current.speechRate)
        _state.value = current.copy(speechRate = nextRate)
        if (current.isActive && current.isPlaying && currentParagraphs.isNotEmpty()) {
            speakCurrentParagraph()
        }
    }

    fun setSpeed(rate: Float) {
        val clamped = clampSpeed(rate)
        val current = _state.value
        _state.value = current.copy(speechRate = clamped)
        if (current.isActive && current.isPlaying && currentParagraphs.isNotEmpty()) {
            speakCurrentParagraph()
        }
    }

    fun stop() {
        activeJob?.cancel()
        activeJob = null
        activeUtteranceId = null
        currentParagraphs = emptyList()
        speechEngine.stop()
        _state.value = _state.value.copy(
            isActive = false,
            isPlaying = false,
            isLoading = false,
            paragraphIndex = 0,
            paragraphCount = 0,
        )
    }

    fun shutdown() {
        stop()
        speechEngine.shutdown()
    }

    private suspend fun loadAndSpeakFromPage(
        startPage: Int,
        navigateToPage: Boolean,
        autoPlay: Boolean = true,
    ) {
        _state.value = _state.value.copy(isLoading = true)
        var page = startPage
        while (page < currentPageCount) {
            val paragraphs = extractParagraphsForPage(page)
            if (paragraphs.isNotEmpty()) {
                currentParagraphs = paragraphs
                val moved = navigateToPage || page != _state.value.currentPageIndex
                _state.value = _state.value.copy(
                    isLoading = false,
                    currentPageIndex = page,
                    paragraphIndex = 0,
                    paragraphCount = paragraphs.size,
                    isPlaying = autoPlay,
                )
                if (moved) {
                    onNavigateToPage(page)
                }
                if (autoPlay) {
                    speakCurrentParagraph()
                }
                return
            }
            page += 1
        }
        stop()
        onNotify(noReadableTextMessage)
    }

    private suspend fun loadPreviousReadablePage(
        fromPage: Int,
        autoPlay: Boolean,
    ) {
        _state.value = _state.value.copy(isLoading = true)
        var page = fromPage
        while (page >= 0) {
            val paragraphs = extractParagraphsForPage(page)
            if (paragraphs.isNotEmpty()) {
                currentParagraphs = paragraphs
                _state.value = _state.value.copy(
                    isLoading = false,
                    currentPageIndex = page,
                    paragraphIndex = paragraphs.lastIndex,
                    paragraphCount = paragraphs.size,
                    isPlaying = autoPlay,
                )
                onNavigateToPage(page)
                if (autoPlay) {
                    speakCurrentParagraph()
                }
                return
            }
            page -= 1
        }
        _state.value = _state.value.copy(isLoading = false)
    }

    private suspend fun extractParagraphsForPage(pageIndex: Int): List<String> = withContext(ioDispatcher) {
        val blocks = loadPageBlocks(pageIndex).getOrNull().orEmpty()
        val pageWidthPt = getPageWidthPt(pageIndex).coerceAtLeast(100f)
        val reflow = buildReflowPageContent(
            pageIndex = pageIndex,
            blocks = blocks,
            pageWidthPt = pageWidthPt,
        )
        val reflowParagraphs = reflow.paragraphs
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
        if (reflowParagraphs.isNotEmpty()) {
            return@withContext reflowParagraphs
        }
        val rawText = runSuspendCatching { extractPageText(pageIndex) }.getOrDefault("")
        splitFallbackParagraphs(rawText)
    }

    private fun speakCurrentParagraph() {
        val current = _state.value
        val text = currentParagraphs.getOrNull(current.paragraphIndex)
        if (text.isNullOrBlank()) {
            stop()
            return
        }
        val utteranceId = "mattar_ra_${++utteranceSequence}"
        activeUtteranceId = utteranceId
        _state.value = current.copy(isPlaying = true)
        val ok = speechEngine.speak(text, utteranceId, current.speechRate)
        if (!ok) {
            activeUtteranceId = null
            _state.value = _state.value.copy(isPlaying = false)
        }
    }

    private fun handleUtteranceCompleted(utteranceId: String) {
        if (utteranceId != activeUtteranceId) return
        val current = _state.value
        if (!current.isActive || !current.isPlaying) return
        val nextIdx = current.paragraphIndex + 1
        if (nextIdx < currentParagraphs.size) {
            _state.value = current.copy(paragraphIndex = nextIdx)
            speakCurrentParagraph()
        } else if (current.currentPageIndex + 1 < currentPageCount) {
            activeJob?.cancel()
            activeJob = scope.launch {
                loadAndSpeakFromPage(
                    startPage = current.currentPageIndex + 1,
                    navigateToPage = true,
                    autoPlay = true,
                )
            }
        } else {
            stop()
        }
    }

    companion object {
        val SPEED_PRESETS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

        fun clampSpeed(rate: Float): Float = rate.coerceIn(SPEED_PRESETS.first(), SPEED_PRESETS.last())

        fun nextSpeedPreset(current: Float): Float {
            val idx = SPEED_PRESETS.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
            return if (idx < 0 || idx >= SPEED_PRESETS.lastIndex) {
                SPEED_PRESETS.first()
            } else {
                SPEED_PRESETS[idx + 1]
            }
        }

        internal fun splitFallbackParagraphs(rawText: String): List<String> {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return emptyList()
            val byBlankLine = trimmed
                .split(Regex("\\n\\s*\\n+"))
                .map { it.replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() }
            if (byBlankLine.isNotEmpty()) return byBlankLine
            return listOf(trimmed.replace(Regex("\\s+"), " "))
        }
    }
}
