package com.mattar.app.pdf

import android.graphics.Path
import android.graphics.RectF
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.features.viewer.viewport.rebaseInlineStyleOps
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.isCombiningMarkCodePoint
import com.mattar.app.model.resolvedBold
import com.mattar.app.model.resolvedItalic
import com.mattar.app.model.snapUtf16ToClusterBoundary
import com.mattar.app.model.snapUtf16ToCodePointBoundary
import com.mattar.app.model.unsupportedScriptIn
import com.mattar.app.model.utf16StyleRangeToScalars
import com.mattar.app.model.utf16ToScalarIndex
import com.mattar.app.pdf.scene.BaseRevisionFileStamp
import com.mattar.app.pdf.scene.DisplayListCodec
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One character of the live text, positioned in visual page points (origin top-left of the
 * CropBox, y down).
 */
data class LivePositionedGlyph(
    val charIndex: Int,
    val char: Char,
    /** Glyph origin on the baseline. */
    val xPt: Float,
    val baselinePt: Float,
    /** Length of the advance along the baseline. */
    val advancePt: Float,
    val fontSizePt: Float,
    val horizScale: Float,
    val rotationDegrees: Float,
    val colorArgb: Int,
    val renderMode: Int,
    val boundsPt: RectF,
    /**
     * Glyph outline. When [pathInPageSpace] is true it is already in visual page points; it is
     * only set on the first character of a glyph (ligatures cover several characters).
     */
    val normalizedPath: Path?,
    val isSerif: Boolean,
    val isMono: Boolean,
    val isBold: Boolean,
    val isItalic: Boolean,
    val pathInPageSpace: Boolean = false,
    val strokeColorArgb: Int = colorArgb,
    val strokeWidthPt: Float = 0f,
    val blendMode: Int = DisplayListCodec.BLEND_NORMAL,
) {
    val visualBoundsPt: RectF get() = boundsPt
}

/** Layout of the live text: glyphs, caret, selection and hit testing, all in page points. */
data class LiveGlyphLayout(
    val text: String,
    val glyphs: List<LivePositionedGlyph>,
    val caret: CaretGeometry,
    val selectionRectsPt: List<RectF>,
    val totalBoundsPt: RectF,
    val underlineSegmentsPt: List<Pair<Pair<Float, Float>, Pair<Float, Float>>> = emptyList(),
    /** Caret stop for every index `0..text.length` (selection handles, IME composition). */
    val caretStops: List<CaretGeometry> = emptyList(),
    val clipPaths: List<DisplayListCodec.ClipPathRecord> = emptyList(),
    /** Text background highlight rects from MTRD Section 7, painted underneath glyphs. */
    val highlightRectsPt: List<DisplayListCodec.HighlightRectRecord> = emptyList(),
) {
    val selectionRects: List<RectF> get() = selectionRectsPt

    /** Caret geometry at [index], or the main caret when stops aren't available. */
    fun caretAt(index: Int): CaretGeometry {
        val safe = snapUtf16ToCodePointBoundary(text, index)
        return caretStops.firstOrNull { it.charIndex == safe }
            ?: caretStops.lastOrNull { it.charIndex <= safe }
            ?: caretStops.getOrNull(safe)
            ?: caret
    }

    /** Boxes covering characters `start until end`, merged per baseline into clean line bands. */
    fun rangeRects(start: Int, end: Int): List<RectF> =
        coalesceGlyphSelectionRects(glyphs, start, end)

    /** Character index (`0..text.length`) for a tap at the given page point. */
    fun hitTestCharIndex(touchXPt: Float, touchYPt: Float): Int {
        if (glyphs.isEmpty() || text.isEmpty()) return 0
        val baseGlyphs = glyphs.filter { g ->
            val idx = g.charIndex
            idx !in text.indices || !isCombiningMarkCodePoint(text.codePointAt(idx))
        }.ifEmpty { glyphs }
        var bestIdx = 0
        var bestScore = Float.MAX_VALUE
        for (g in baseGlyphs) {
            val dy = when {
                touchYPt < g.boundsPt.top -> (g.boundsPt.top - touchYPt) * 4f
                touchYPt > g.boundsPt.bottom -> (touchYPt - g.boundsPt.bottom) * 4f
                else -> 0f
            }
            val midX = (g.boundsPt.left + g.boundsPt.right) * 0.5f
            val score = dy + abs(touchXPt - midX)
            if (score < bestScore) {
                bestScore = score
                val startIdx = snapUtf16ToClusterBoundary(text, g.charIndex, roundUp = false)
                bestIdx = if (touchXPt <= midX) {
                    startIdx
                } else {
                    val afterBase = if (g.charIndex < text.length) {
                        (g.charIndex + Character.charCount(text.codePointAt(g.charIndex))).coerceAtMost(text.length)
                    } else {
                        text.length
                    }
                    snapUtf16ToClusterBoundary(text, afterBase, roundUp = true)
                }
            }
        }
        return bestIdx.coerceIn(0, text.length)
    }

    /**
     * O(1) caret and selection update (DIRTY_SELECTION) that reuses cached [caretStops] and
     * [glyphs] without re-running paragraph shaping.
     */
    fun withSelection(caretIndex: Int, selectionRange: IntRange?): LiveGlyphLayout {
        val safeCaret = snapUtf16ToCodePointBoundary(text, caretIndex)
        val nextCaret = caretAt(safeCaret)
        val nextSelection = if (selectionRange != null && selectionRange.first < selectionRange.last) {
            val s = snapUtf16ToCodePointBoundary(text, selectionRange.first)
            val e = snapUtf16ToCodePointBoundary(text, selectionRange.last)
            coalesceGlyphSelectionRects(glyphs, min(s, e), max(s, e))
        } else {
            emptyList()
        }
        return copy(
            caret = nextCaret,
            selectionRectsPt = nextSelection,
        )
    }
}

/**
 * Merges selected glyphs sharing a visual baseline into one contiguous [RectF] highlight band
 * per line (matching Rust `ShapedTextLayout::with_selection`).
 */
private fun coalesceGlyphSelectionRects(
    glyphs: List<LivePositionedGlyph>,
    start: Int,
    end: Int,
): List<RectF> {
    if (start >= end || glyphs.isEmpty()) return emptyList()
    val out = ArrayList<RectF>()
    var activeRect: RectF? = null
    var activeBaseline = 0f
    var activeTol = 2f
    for (g in glyphs) {
        if (g.charIndex !in start until end) continue
        val tol = (g.fontSizePt * 0.45f).coerceAtLeast(2f)
        val cur = activeRect
        if (cur != null && abs(g.baselinePt - activeBaseline) <= max(activeTol, tol)) {
            cur.left = min(cur.left, g.boundsPt.left)
            cur.top = min(cur.top, g.boundsPt.top)
            cur.right = max(cur.right, g.boundsPt.right)
            cur.bottom = max(cur.bottom, g.boundsPt.bottom)
        } else {
            if (cur != null) out.add(cur)
            activeRect = RectF(g.boundsPt)
            activeBaseline = g.baselinePt
            activeTol = tol
        }
    }
    if (activeRect != null) out.add(activeRect)
    return out
}

/**
 * Native Rust `mattar-core` live editing session for one text block.
 *
 * Drives 1-page `3 Tr` underlay previews and MTRD v2 vector glyph
 * display lists from [NativePdfSession].
 */
class LivePdfGlyphSession internal constructor(
    val block: PdfTextBlock,
    /** Always 0 for the 1-page underlay preview PDF. */
    val renderCopyPageIndex: Int = 0,
    private val nativeSession: NativePdfSession? = null,
    private val nativeNodeId: String? = null,
    private val ownsNativeSession: Boolean = false,
    initialNativeDisplayList: ByteBuffer? = null,
    val sourceFile: File? = null,
    val baseRevisionStamp: BaseRevisionFileStamp? = sourceFile?.takeIf(File::exists)?.let(BaseRevisionFileStamp::capture),
    private val resolveUiText: (com.mattar.app.model.UiText) -> String = { uiText ->
        if (uiText is com.mattar.app.model.UiText.DynamicString) uiText.value else uiText.toString()
    },
) : Closeable {
    /** Result of compiling the live edited page via Rust `mattar-core` for PDFium preview. */
    sealed interface PreviewCompileResult {
        data class Compiled(
            val contentRevision: Long,
            val pdfRevision: Long,
            val pageIndex: Int,
            val pdfBytes: ByteArray,
        ) : PreviewCompileResult {
            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is Compiled) return false
                return contentRevision == other.contentRevision &&
                    pdfRevision == other.pdfRevision &&
                    pageIndex == other.pageIndex &&
                    pdfBytes.contentEquals(other.pdfBytes)
            }

            override fun hashCode(): Int {
                var result = contentRevision.hashCode()
                result = 31 * result + pdfRevision.hashCode()
                result = 31 * result + pageIndex
                result = 31 * result + pdfBytes.contentHashCode()
                return result
            }
        }

        data class Collision(
            val contentRevision: Long,
            val message: String,
        ) : PreviewCompileResult

        data class Failed(
            val contentRevision: Long,
            val message: String,
        ) : PreviewCompileResult

        data class Stale(
            val contentRevision: Long,
        ) : PreviewCompileResult
    }

    /** True when live typing and preview compilation run on native Rust `mattar-core`. */
    val isNativeRustActive: Boolean
        get() = nativeSession != null && nativeNodeId != null

    /**
     * Compiles the active page at the current Rust scene revision into a preview PDF payload
     * matching `compileSave`, gating against layout collisions and unsupported glyphs.
     * When [expectedRevision] is supplied and [latestContentRevision] has already advanced past it,
     * returns [PreviewCompileResult.Stale] without invoking `compilePreviewPage`.
     */
    fun compilePreviewPdf(expectedRevision: Long? = null): PreviewCompileResult = synchronized(lock) {
        val rev = latestContentRevision
        if (expectedRevision != null && rev != expectedRevision) {
            return@synchronized PreviewCompileResult.Stale(rev)
        }
        if (closed) {
            return@synchronized PreviewCompileResult.Failed(
                rev,
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_SESSION_CLOSED,
                    ).message,
                ),
            )
        }
        _unsupportedInputWarning.value?.let { msg ->
            return@synchronized PreviewCompileResult.Failed(rev, msg)
        }
        _flowCollisionWarning.value?.let { msg ->
            return@synchronized PreviewCompileResult.Collision(rev, msg)
        }
        val ns = nativeSession
        if (ns == null || nativeNodeId == null) {
            return@synchronized PreviewCompileResult.Failed(
                rev,
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_SESSION_UNAVAILABLE,
                    ).message,
                ),
            )
        }
        val preview = try {
            ns.compilePreviewPage(block.pageIndex)
        } catch (err: Throwable) {
            val isCollision = err.javaClass.simpleName == "LayoutCollision"
            val msg = resolveUiText(
                err.message?.takeIf { it.isNotBlank() }?.let {
                    com.mattar.app.features.viewer.ViewerErrorMapper.sanitizeForDisplay(it)
                } ?: if (isCollision) {
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_LAYOUT_COLLISION,
                    ).message
                } else {
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED,
                    ).message
                },
            )
            return@synchronized if (isCollision) {
                PreviewCompileResult.Collision(rev, msg)
            } else {
                PreviewCompileResult.Failed(rev, msg)
            }
        }
        if (preview == null) {
            return@synchronized PreviewCompileResult.Failed(
                rev,
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_PREVIEW_COMPILER_UNAVAILABLE,
                    ).message,
                ),
            )
        }
        PreviewCompileResult.Compiled(
            contentRevision = rev,
            pdfRevision = preview.revision,
            pageIndex = preview.pageIndex,
            pdfBytes = preview.pdfBytes,
        )
    }

    /** Result of synchronizing the live draft with native state before awaiting preview render. */
    sealed interface DraftSyncResult {
        data class Synced(val targetRevision: Long) : DraftSyncResult

        data class Blocked(val reason: String) : DraftSyncResult
    }

    private val _renderedContentRevision = MutableStateFlow(0L)

    /** Latest content revision confirmed rendered into the live PDFium preview bitmap. */
    val renderedContentRevision: StateFlow<Long> = _renderedContentRevision.asStateFlow()

    private val _isClosed = MutableStateFlow(false)

    /** True once [close] has been invoked on this session. */
    val isClosed: StateFlow<Boolean> = _isClosed.asStateFlow()

    fun markPreviewRendered(revision: Long) = synchronized(lock) {
        if (revision == latestContentRevision) {
            _renderedContentRevision.value = revision
        }
    }

    /**
     * Synchronizes the live native session to `(expectedText, expectedFormatting,
     * expectedInlineStyleOps)` and validates collisions, unsupported scripts, and edit fidelity,
     * releasing `lock` before the caller awaits asynchronous preview rendering.
     */
    private sealed interface SessionReadyState {
        data class Ready(
            val file: File,
            val session: NativePdfSession,
            val nodeId: String,
        ) : SessionReadyState

        data class Blocked(val reason: String) : SessionReadyState
    }

    private fun checkSessionReadyLocked(): SessionReadyState {
        if (closed) {
            return SessionReadyState.Blocked(
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_SESSION_CLOSED,
                    ).message,
                ),
            )
        }
        val file = sourceFile
        val ns = nativeSession
        val nid = nativeNodeId
        if (file == null || ns == null || nid == null) {
            return SessionReadyState.Blocked(
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_SESSION_UNAVAILABLE,
                    ).message,
                ),
            )
        }
        return SessionReadyState.Ready(file, ns, nid)
    }

    private fun checkCommitGuardsLocked(ns: NativePdfSession, nid: String): String? {
        _unsupportedInputWarning.value?.let { return it }
        val collisionMsg = _flowCollisionWarning.value ?: runCatching {
            ns.checkTextCollision(block.pageIndex, nid)
        }.getOrNull()
        if (collisionMsg != null) return collisionMsg
        return ns.checkTextEditFidelity(block.pageIndex, nid)
    }

    private fun sanitizeCompileFailure(err: Throwable): String = resolveUiText(
        err.message?.takeIf { it.isNotBlank() }?.let {
            com.mattar.app.features.viewer.ViewerErrorMapper.sanitizeForDisplay(it)
        } ?: com.mattar.app.features.viewer.ViewerErrorMapper.map(
            com.mattar.app.features.viewer.ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED,
        ).message,
    )

    fun syncDraftForCommit(
        expectedText: String,
        expectedFormatting: com.mattar.app.features.viewer.editor.TextFormattingState,
        expectedInlineStyleOps: List<InlineStyleOp>,
        expectedCaretIndex: Int,
    ): DraftSyncResult = synchronized(lock) {
        val ready = when (val state = checkSessionReadyLocked()) {
            is SessionReadyState.Blocked -> return@synchronized DraftSyncResult.Blocked(state.reason)
            is SessionReadyState.Ready -> state
        }
        val clampedFontScale = (expectedFormatting.fontSize / block.fontSize.coerceAtLeast(1f)).coerceIn(0.25f, 4f)
        val needsCatchup = lastNativeText != expectedText ||
            (lastNativeAlignment ?: block.alignment) != expectedFormatting.alignment ||
            lastNativeOps != expectedInlineStyleOps
        if (needsCatchup) {
            layoutLocked(
                liveText = expectedText,
                fontScale = clampedFontScale,
                colorOverride = expectedFormatting.color,
                alignment = expectedFormatting.alignment,
                bold = expectedFormatting.isBold,
                italic = expectedFormatting.isItalic,
                underline = expectedFormatting.isUnderline,
                caretIndex = expectedCaretIndex.coerceIn(0, expectedText.length),
                selectionRange = null,
                fontNameOverride = expectedFormatting.fontName.takeIf {
                    it.isNotBlank() && it != block.defaultFormatting().fontName
                },
                strikethrough = expectedFormatting.isStrikethrough,
                highlightColor = expectedFormatting.highlightColor,
                letterSpacingPt = expectedFormatting.letterSpacingPt,
                lineSpacingScale = expectedFormatting.lineSpacingScale,
                clearHighlight = expectedFormatting.highlightColor == null && block.highlightColorArgb != null,
                inlineStyleOps = expectedInlineStyleOps,
            )
        }
        return@synchronized try {
            checkCommitGuardsLocked(ready.session, ready.nodeId)?.let { reason ->
                return@synchronized DraftSyncResult.Blocked(reason)
            }
            DraftSyncResult.Synced(latestContentRevision)
        } catch (err: Throwable) {
            DraftSyncResult.Blocked(sanitizeCompileFailure(err))
        }
    }

    /**
     * Compiles the incremental PDF save bytes once the live preview for [expectedRevision] has
     * finished rendering and all native validation checks still pass.
     */
    fun compilePreparedCommit(
        expectedRevision: Long? = null,
    ): com.mattar.app.features.viewer.viewport.LiveCommitAttempt = synchronized(lock) {
        val ready = when (val state = checkSessionReadyLocked()) {
            is SessionReadyState.Blocked -> {
                return@synchronized com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(state.reason)
            }
            is SessionReadyState.Ready -> state
        }
        return@synchronized try {
            checkCommitGuardsLocked(ready.session, ready.nodeId)?.let { reason ->
                return@synchronized com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(reason)
            }
            if ((expectedRevision != null && latestContentRevision != expectedRevision) ||
                latestContentRevision != _renderedContentRevision.value ||
                latestContentRevision == 0L
            ) {
                return@synchronized com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
                    "The live preview is still updating",
                )
            }
            val payload = ready.session.compileSaveDelta(com.mattar.app.pdf.scene.SaveMode.INCREMENTAL)
            val stamp = baseRevisionStamp ?: BaseRevisionFileStamp.capture(ready.file)
            com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Compiled(
                sourceFile = ready.file,
                payload = payload,
                baseRevisionStamp = stamp,
            )
        } catch (err: Throwable) {
            com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(sanitizeCompileFailure(err))
        }
    }

    /**
     * Validates that the live native session is synced to `(expectedText, expectedFormatting,
     * expectedInlineStyleOps)`, free of collisions and unsupported characters, and compiles the
     * exact incremental PDF bytes for committing without re-running `commitTextEdit`.
     */
    fun prepareCompiledCommit(
        expectedText: String,
        expectedFormatting: com.mattar.app.features.viewer.editor.TextFormattingState,
        expectedInlineStyleOps: List<InlineStyleOp>,
        expectedCaretIndex: Int,
    ): com.mattar.app.features.viewer.viewport.LiveCommitAttempt {
        return when (
            val sync = syncDraftForCommit(
                expectedText = expectedText,
                expectedFormatting = expectedFormatting,
                expectedInlineStyleOps = expectedInlineStyleOps,
                expectedCaretIndex = expectedCaretIndex,
            )
        ) {
            is DraftSyncResult.Blocked -> com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(sync.reason)
            is DraftSyncResult.Synced -> compilePreparedCommit(expectedRevision = sync.targetRevision)
        }
    }

    /**
     * Synchronizes pending draft state, awaits asynchronous preview rendering of the synced
     * revision with a bounded timeout (aborting early on collisions, unsupported input, preview
     * errors, session close, or newer edits), and compiles the incremental PDF save.
     */
    suspend fun prepareCompiledCommitAwaitingPreview(
        expectedText: String,
        expectedFormatting: com.mattar.app.features.viewer.editor.TextFormattingState,
        expectedInlineStyleOps: List<InlineStyleOp>,
        expectedCaretIndex: Int,
        previewErrorFlow: StateFlow<String?>? = null,
        timeoutMs: Long = DEFAULT_PREVIEW_WAIT_TIMEOUT_MS,
        onRequestImmediatePreview: (() -> Unit)? = null,
    ): com.mattar.app.features.viewer.viewport.LiveCommitAttempt {
        val sync = withContext(dispatcher) {
            syncDraftForCommit(
                expectedText = expectedText,
                expectedFormatting = expectedFormatting,
                expectedInlineStyleOps = expectedInlineStyleOps,
                expectedCaretIndex = expectedCaretIndex,
            )
        }
        val targetRevision = when (sync) {
            is DraftSyncResult.Blocked -> return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(sync.reason)
            is DraftSyncResult.Synced -> sync.targetRevision
        }
        if (targetRevision == 0L) {
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
                "The live preview is still updating",
            )
        }
        if (renderedContentRevision.value != targetRevision) {
            onRequestImmediatePreview?.invoke()
        }

        val errFlow = previewErrorFlow ?: MutableStateFlow(null)
        val waitResult = withTimeoutOrNull(timeoutMs) {
            combine(
                renderedContentRevision,
                contentRevision,
                flowCollisionWarning,
                unsupportedInputWarning,
                isClosed,
            ) { rendered, currentContent, collision, unsupported, isSessionClosed ->
                PreviewWaitSnapshot(
                    renderedRevision = rendered,
                    contentRevision = currentContent,
                    collisionWarning = collision,
                    unsupportedWarning = unsupported,
                    closed = isSessionClosed,
                    previewError = null,
                )
            }.combine(errFlow) { snapshot, previewErr ->
                snapshot.copy(previewError = previewErr)
            }.first { state ->
                state.closed ||
                    state.unsupportedWarning != null ||
                    state.collisionWarning != null ||
                    state.previewError != null ||
                    state.contentRevision != targetRevision ||
                    state.renderedRevision == targetRevision
            }
        } ?: return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
            "The live preview is still updating",
        )

        if (waitResult.closed) {
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
                resolveUiText(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_SESSION_CLOSED,
                    ).message,
                ),
            )
        }
        waitResult.unsupportedWarning?.let { msg ->
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(msg)
        }
        waitResult.collisionWarning?.let { msg ->
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(msg)
        }
        waitResult.previewError?.let { msg ->
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(msg)
        }
        if (waitResult.contentRevision != targetRevision || waitResult.renderedRevision != targetRevision) {
            return com.mattar.app.features.viewer.viewport.LiveCommitAttempt.Blocked(
                "The live preview is still updating",
            )
        }

        return withContext(dispatcher) {
            compilePreparedCommit(expectedRevision = targetRevision)
        }
    }

    private data class PreviewWaitSnapshot(
        val renderedRevision: Long,
        val contentRevision: Long,
        val collisionWarning: String?,
        val unsupportedWarning: String?,
        val closed: Boolean,
        val previewError: String?,
    )

    private val lock = Any()
    private val displayListOutlineCache = DisplayListCodec.GlyphOutlineCache()

    init {
        if (initialNativeDisplayList != null) {
            // Ingest delta-synced vector Path outlines delivered by `promoteNode` immediately
            // so the very first `setSelection` frame draws pure skrifa Paths without falling back.
            runCatching {
                DisplayListCodec.decode(
                    initialNativeDisplayList,
                    displayListOutlineCache,
                )
            }
        }
    }

    @Volatile
    private var cachedDisplayListKey: LiveGlyphLayout? = null

    @Volatile
    private var cachedFallbackKey: LiveGlyphLayout? = null
    private var lastNativeText: String? = null
    private var lastNativeOps: List<InlineStyleOp> = emptyList()
    private var lastNativeAlignment: TextAlignment? = null

    @Volatile
    private var latestContentRevision: Long = 0L
    private val _contentRevision = MutableStateFlow(0L)

    /** Latest Rust mutation revision produced by non-selection text/style/alignment edits. */
    val contentRevision: StateFlow<Long> = _contentRevision.asStateFlow()

    private val _flowCollisionWarning = MutableStateFlow<String?>(null)

    /** Non-null when live downward growth overlaps stationary text or obstacles below. */
    val flowCollisionWarning: StateFlow<String?> = _flowCollisionWarning.asStateFlow()

    private val _unsupportedInputWarning = MutableStateFlow<String?>(null)

    /** Non-null when live input contains unsupported scripts or missing glyphs that cannot preview/save. */
    val unsupportedInputWarning: StateFlow<String?> = _unsupportedInputWarning.asStateFlow()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mattar-live-layout").apply { isDaemon = true }
    }

    /** Run [layoutText] on this dispatcher from UI code. */
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    @Volatile
    private var closed = false

    fun layoutText(
        liveText: String,
        caretIndex: Int = liveText.length,
        selectionRange: IntRange? = null,
        fontScale: Float = 1f,
        colorOverride: Int? = null,
        alignment: TextAlignment = block.alignment,
        bold: Boolean = block.resolvedBold,
        italic: Boolean = block.resolvedItalic,
        underline: Boolean = block.isUnderline,
        fontNameOverride: String? = null,
        strikethrough: Boolean = block.isStrikethrough,
        highlightColor: Int? = block.highlightColorArgb,
        letterSpacingPt: Float = block.charSpacingPt,
        lineSpacingScale: Float = block.defaultFormatting().lineSpacingScale,
        clearHighlight: Boolean = false,
        inlineStyleOps: List<InlineStyleOp> = emptyList(),
    ): LiveGlyphLayout = layout(
        liveText = liveText,
        fontScale = fontScale,
        colorOverride = colorOverride,
        alignment = alignment,
        bold = bold,
        italic = italic,
        underline = underline,
        caretIndex = caretIndex,
        selectionRange = selectionRange,
        fontNameOverride = fontNameOverride,
        strikethrough = strikethrough,
        highlightColor = highlightColor,
        letterSpacingPt = letterSpacingPt,
        lineSpacingScale = lineSpacingScale,
        clearHighlight = clearHighlight,
        inlineStyleOps = inlineStyleOps,
    )

    fun layout(
        liveText: String,
        fontScale: Float = 1f,
        colorOverride: Int? = null,
        alignment: TextAlignment = block.alignment,
        bold: Boolean = block.resolvedBold,
        italic: Boolean = block.resolvedItalic,
        underline: Boolean = block.isUnderline,
        caretIndex: Int = liveText.length,
        selectionRange: IntRange? = null,
        fontNameOverride: String? = null,
        strikethrough: Boolean = block.isStrikethrough,
        highlightColor: Int? = block.highlightColorArgb,
        letterSpacingPt: Float = block.charSpacingPt,
        lineSpacingScale: Float = block.defaultFormatting().lineSpacingScale,
        clearHighlight: Boolean = false,
        inlineStyleOps: List<InlineStyleOp> = emptyList(),
    ): LiveGlyphLayout = synchronized(lock) {
        val startNs = System.nanoTime()
        val result = layoutLocked(
            liveText = liveText,
            fontScale = fontScale,
            colorOverride = colorOverride,
            alignment = alignment,
            bold = bold,
            italic = italic,
            underline = underline,
            caretIndex = caretIndex,
            selectionRange = selectionRange,
            fontNameOverride = fontNameOverride,
            strikethrough = strikethrough,
            highlightColor = highlightColor,
            letterSpacingPt = letterSpacingPt,
            lineSpacingScale = lineSpacingScale,
            clearHighlight = clearHighlight,
            inlineStyleOps = inlineStyleOps,
        )
        val ms = (System.nanoTime() - startNs) / 1_000_000
        if (ms > SLOW_LAYOUT_MS) android.util.Log.d(EDIT_LOG_TAG, "live layout $ms ms (block=${block.id}, len=${liveText.length})")
        result
    }

    private fun layoutLocked(
        liveText: String,
        fontScale: Float,
        colorOverride: Int?,
        alignment: TextAlignment,
        bold: Boolean,
        italic: Boolean,
        underline: Boolean,
        caretIndex: Int,
        selectionRange: IntRange?,
        fontNameOverride: String?,
        strikethrough: Boolean,
        highlightColor: Int?,
        letterSpacingPt: Float,
        lineSpacingScale: Float,
        clearHighlight: Boolean,
        inlineStyleOps: List<InlineStyleOp>,
    ): LiveGlyphLayout {
        val precheckUnsupported = unsupportedScriptIn(liveText)
        if (precheckUnsupported != null) {
            _unsupportedInputWarning.value = resolveUiText(
                com.mattar.app.features.viewer.ViewerErrorMapper.map(
                    com.mattar.app.features.viewer.ViewerErrorCode.UNSUPPORTED_SCRIPT_INPUT,
                    precheckUnsupported,
                ).message,
            )
            return cachedDisplayListKey
                ?: cachedFallbackKey
                ?: emptyUnsupportedLayout(liveText, caretIndex)
        }

        val ns = nativeSession
        val nid = nativeNodeId
        if (!closed && ns != null && nid != null) {
            var nativeRejected = false
            val nativeLayout = runCatching {
                val safeCaretUtf16 = snapUtf16ToClusterBoundary(liveText, caretIndex)
                val rustCaretIndex = utf16ToScalarIndex(liveText, safeCaretUtf16)
                val safeSelStartUtf16 = selectionRange?.first?.let { snapUtf16ToClusterBoundary(liveText, it) }
                val safeSelEndUtf16 = selectionRange?.let { range ->
                    snapUtf16ToClusterBoundary(liveText, range.last, roundUp = range.first < range.last)
                }
                val validSel = safeSelStartUtf16 != null && safeSelEndUtf16 != null && safeSelStartUtf16 < safeSelEndUtf16
                val rustSelStart = if (validSel) utf16ToScalarIndex(liveText, safeSelStartUtf16!!) else null
                val rustSelEnd = if (validSel) utf16ToScalarIndex(liveText, safeSelEndUtf16!!) else null
                val previousNativeText = lastNativeText ?: block.text
                val alignmentChanged = (lastNativeAlignment ?: block.alignment) != alignment
                val textChanged = previousNativeText != liveText
                val rebasedNativeOps = if (textChanged) {
                    rebaseInlineStyleOps(previousNativeText, liveText, lastNativeOps)
                } else {
                    lastNativeOps
                }
                val opsChanged = inlineStyleOps != rebasedNativeOps
                val hasInlineOps = inlineStyleOps.isNotEmpty()
                val appliedOps = rebasedNativeOps
                val appliedIsPrefix = appliedOps.size <= inlineStyleOps.size &&
                    inlineStyleOps.subList(0, appliedOps.size) == appliedOps
                val needsBaselineReset = opsChanged && !appliedIsPrefix
                // `formatting` is a contextual toolbar readout; only text, alignment, or
                // `inlineStyleOps` changes mutate the native draft. Pure selection/caret
                // movements always take the `ns.setSelection` fast path.
                val isSelectionOnly = !textChanged && !alignmentChanged && !opsChanged
                val frame = if (isSelectionOnly) {
                    ns.setSelection(
                        pageIndex = block.pageIndex,
                        nodeId = nid,
                        caretIndex = rustCaretIndex,
                        selectionStart = rustSelStart,
                        selectionEnd = rustSelEnd,
                    )
                } else {
                    var updated = if (needsBaselineReset) {
                        ns.resetTextNode(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                        )
                    } else if (textChanged) {
                        ns.replaceText(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                            newText = liveText,
                            caretIndex = rustCaretIndex,
                            selectionStart = rustSelStart,
                            selectionEnd = rustSelEnd,
                        )
                    } else {
                        ns.setSelection(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                            caretIndex = rustCaretIndex,
                            selectionStart = rustSelStart,
                            selectionEnd = rustSelEnd,
                        )
                    }
                    if (needsBaselineReset && liveText != block.text) {
                        updated = ns.replaceText(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                            newText = liveText,
                            caretIndex = rustCaretIndex,
                            selectionStart = rustSelStart,
                            selectionEnd = rustSelEnd,
                        )
                    }
                    val needsAlignmentUpdate = if (needsBaselineReset) {
                        alignment != block.alignment
                    } else {
                        alignmentChanged
                    }
                    if (needsAlignmentUpdate) {
                        updated = ns.setTextAlignment(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                            alignment = alignment,
                        )
                    }
                    if (hasInlineOps && (opsChanged || needsBaselineReset)) {
                        // `rebasedNativeOps` already live on the Rust draft because `replaceText`
                        // shifts native runs alongside the text edit. Compare against the rebased
                        // list so normal keystrokes never replay previously applied ops, and apply
                        // only the newly appended suffix. When `appliedIsPrefix` is false (e.g. an
                        // undo removed ops), the node was reset to baseline above and all surviving
                        // ops are replayed chronologically from index 0.
                        val replayFrom = if (appliedIsPrefix) appliedOps.size else 0
                        var effectiveFontSizePt = if (appliedIsPrefix) {
                            effectiveInlineFontSizePt(appliedOps)
                        } else {
                            block.fontSize
                        }
                        for (index in replayFrom until inlineStyleOps.size) {
                            val op = inlineStyleOps[index]
                            val scalarRange = utf16StyleRangeToScalars(liveText, op.startChar, op.endChar) ?: continue
                            val leadingBasePt = op.fontSizePt ?: effectiveFontSizePt
                            updated = ns.applyInlineStyle(
                                block.pageIndex,
                                nid,
                                scalarRange.first,
                                scalarRange.last,
                                bold = op.bold,
                                italic = op.italic,
                                underline = op.underline,
                                strikethrough = op.strikethrough,
                                colorArgb = op.colorArgb,
                                fontFamily = op.fontName,
                                fontSizePt = op.fontSizePt,
                                highlightColorArgb = op.highlightColor,
                                clearHighlight = op.clearHighlight,
                                charSpacingPt = op.letterSpacingPt,
                                leadingPt = op.lineSpacingScale?.times(leadingBasePt),
                            )
                            op.fontSizePt?.let { effectiveFontSizePt = it }
                        }
                    }
                    if (needsBaselineReset) {
                        val contentDirtyMask = updated.dirtyMask
                        updated = ns.setSelection(
                            pageIndex = block.pageIndex,
                            nodeId = nid,
                            caretIndex = rustCaretIndex,
                            selectionStart = rustSelStart,
                            selectionEnd = rustSelEnd,
                        ).copy(dirtyMask = contentDirtyMask)
                    }
                    updated
                }
                lastNativeText = liveText
                lastNativeAlignment = alignment
                lastNativeOps = inlineStyleOps
                if (!isSelectionOnly) {
                    _flowCollisionWarning.value = ns.checkTextCollision(block.pageIndex, nid) ?: if ((frame.dirtyMask and com.mattar.app.pdf.scene.DirtyMask.COLLISION) != 0) {
                        resolveUiText(
                            com.mattar.app.features.viewer.ViewerErrorMapper.map(
                                com.mattar.app.features.viewer.ViewerErrorCode.LIVE_LAYOUT_COLLISION,
                            ).message,
                        )
                    } else {
                        null
                    }
                    latestContentRevision = frame.revision
                    _contentRevision.value = frame.revision
                }
                val buf = frame.displayList ?: return@runCatching null
                val fallbackBounds = RectF(block.x, block.y, block.x + block.width, block.y + block.height)
                val decoded = DisplayListCodec.toLiveGlyphLayout(
                    text = liveText,
                    buffer = buf,
                    outlineCache = displayListOutlineCache,
                    caretIndex = safeCaretUtf16,
                    fallbackBoundsPt = fallbackBounds,
                )
                if (decoded != null) {
                    cachedDisplayListKey = decoded
                    _unsupportedInputWarning.value = null
                }
                decoded
            }.onFailure { err ->
                nativeRejected = true
                _unsupportedInputWarning.value = resolveUiText(
                    err.message?.takeIf { it.isNotBlank() }?.let {
                        com.mattar.app.features.viewer.ViewerErrorMapper.sanitizeForDisplay(it)
                    } ?: com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.LIVE_EDIT_UNSUPPORTED_CHARACTER,
                    ).message,
                )
                runCatching {
                    android.util.Log.e(EDIT_LOG_TAG, "Native live layout failed for ${block.id}", err)
                }
            }.getOrNull()
            if (nativeLayout != null) return nativeLayout
            if (nativeRejected) {
                return cachedDisplayListKey ?: emptyUnsupportedLayout(liveText, caretIndex)
            }
        }
        _unsupportedInputWarning.value = null
        return assembleFromBlockGeometry(liveText, caretIndex, selectionRange).also {
            cachedFallbackKey = it
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Pure geometric fallback when native session is absent (e.g., host JVM unit tests)
    // ---------------------------------------------------------------------------------------------

    private class Slot(
        val left: Float,
        val baseline: Float,
        val right: Float,
        val size: Float,
        val angle: Float,
        val color: Int,
        val bounds: RectF,
        val line: Int,
    )

    private fun emptyUnsupportedLayout(
        text: String,
        caretIndex: Int,
    ): LiveGlyphLayout {
        val safeCaret = snapUtf16ToCodePointBoundary(text, caretIndex)
        val total = RectF(block.x, block.y, block.x + block.width, block.y + block.height)
        val size = block.fontSize.coerceAtLeast(6f)
        val caretGeom = CaretGeometry(safeCaret, block.x, block.y, size, 0)
        return LiveGlyphLayout(
            text = text,
            glyphs = emptyList(),
            caret = caretGeom,
            selectionRectsPt = emptyList(),
            totalBoundsPt = total,
            caretStops = listOf(caretGeom),
        )
    }

    private fun assembleFromBlockGeometry(
        text: String,
        caretIndex: Int,
        selectionRange: IntRange?,
    ): LiveGlyphLayout {
        val total = RectF(block.x, block.y, block.x + block.width, block.y + block.height)
        val color = block.colorArgb or (0xFF shl 24)
        val size = block.fontSize.coerceAtLeast(6f)
        val clusters = ArrayList<Pair<Int, Int>>(text.length)
        var cursor = 0
        while (cursor < text.length) {
            val start = cursor
            val afterBase = (start + Character.charCount(text.codePointAt(start))).coerceAtMost(text.length)
            val end = snapUtf16ToClusterBoundary(text, afterBase, roundUp = true).coerceAtLeast(afterBase)
            clusters += start to end
            cursor = end
        }
        val slots = ArrayList<Pair<Int, Slot>>(clusters.size)
        val step = if (clusters.isNotEmpty()) (block.width / clusters.size).coerceAtLeast(size * 0.25f) else size * 0.5f
        for ((k, cluster) in clusters.withIndex()) {
            val l = block.x + k * step
            val r = l + step
            val bounds = RectF(l, block.y, r, block.y + block.height)
            total.union(bounds)
            slots += cluster.first to Slot(l, block.baseline, r, size, block.rotationDegrees, color, bounds, 0)
        }

        val blockSerif = fontNameLooksSerif(block.fontName)
        val blockMono = block.fontName.lowercase().let { it.contains("mono") || it.contains("courier") || it.contains("consolas") }
        val glyphs = slots.map { (utf16Idx, s) ->
            LivePositionedGlyph(
                charIndex = utf16Idx,
                char = text[utf16Idx],
                xPt = s.left,
                baselinePt = s.baseline,
                advancePt = hypot((s.right - s.left).toDouble(), 0.0).toFloat(),
                fontSizePt = s.size,
                horizScale = 1f,
                rotationDegrees = s.angle,
                colorArgb = s.color,
                renderMode = 0,
                boundsPt = s.bounds,
                normalizedPath = null,
                isSerif = blockSerif,
                isMono = blockMono,
                isBold = block.resolvedBold,
                isItalic = block.resolvedItalic,
                pathInPageSpace = true,
            )
        }

        fun caretAtOffset(utf16Idx: Int): CaretGeometry {
            val matchIdx = slots.indexOfFirst { it.first == utf16Idx }
            val at = if (matchIdx >= 0) slots[matchIdx].second else null
            val before = if (utf16Idx >= text.length) {
                slots.lastOrNull()?.second
            } else {
                val nextIdx = slots.indexOfFirst { it.first > utf16Idx }
                if (nextIdx > 0) slots[nextIdx - 1].second else null
            }
            return when {
                at != null -> CaretGeometry(utf16Idx, at.left, at.baseline - at.size * 0.82f, at.size, at.line)
                before != null -> CaretGeometry(utf16Idx, before.right, before.baseline - before.size * 0.82f, before.size, before.line)
                else -> CaretGeometry(utf16Idx, block.x, block.y, size, 0)
            }
        }

        val safeCaret = snapUtf16ToCodePointBoundary(text, caretIndex)
        val selection = if (selectionRange != null && selectionRange.first < selectionRange.last) {
            coalesceGlyphSelectionRects(
                glyphs,
                snapUtf16ToCodePointBoundary(text, selectionRange.first),
                snapUtf16ToCodePointBoundary(text, selectionRange.last),
            )
        } else {
            emptyList()
        }

        val stops = buildList {
            for ((start, _) in clusters) add(caretAtOffset(start))
            add(caretAtOffset(text.length))
        }

        return LiveGlyphLayout(
            text = text,
            glyphs = glyphs,
            caret = caretAtOffset(safeCaret),
            selectionRectsPt = selection,
            totalBoundsPt = total,
            caretStops = stops,
        )
    }

    /** Effective font size after [ops] apply, used as the base for later leading calculations. */
    private fun effectiveInlineFontSizePt(ops: List<InlineStyleOp>): Float {
        var size = block.fontSize
        for (op in ops) {
            op.fontSizePt?.let { size = it }
        }
        return size
    }

    private fun fontNameLooksSerif(name: String): Boolean {
        val n = name.lowercase()
        return !n.contains("sans") && (n.contains("times") || n.contains("serif") || n.contains("georgia") || n.contains("cambria"))
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            _isClosed.value = true
            cachedDisplayListKey = null
            cachedFallbackKey = null
            displayListOutlineCache.clear()
        }
        if (ownsNativeSession) {
            runCatching { nativeSession?.close() }
        }
        executor.shutdown()
    }

    companion object {
        private const val SLOW_LAYOUT_MS = 16L
        const val DEFAULT_PREVIEW_WAIT_TIMEOUT_MS = 3_000L

        /**
         * Opens an isolated native Rust `mattar-core` live editing session for [block] and immediately
         * promotes the node so `buildLayerPreviewPdfs` hides only this node with `3 Tr` before the
         * first keystroke without leaking uncommitted edits or promotions into other blocks.
         */
        fun open(
            file: File?,
            block: PdfTextBlock,
            rustBackend: RustPdfEditingBackend?,
            resolveUiText: (com.mattar.app.model.UiText) -> String = { uiText ->
                if (uiText is com.mattar.app.model.UiText.DynamicString) uiText.value else uiText.toString()
            },
        ): LivePdfGlyphSession {
            if (file == null || !file.exists() || rustBackend == null) {
                return LivePdfGlyphSession(block = block, resolveUiText = resolveUiText)
            }
            val capturedStamp = BaseRevisionFileStamp.capture(file)
            var openedSession: NativePdfSession? = null
            val nativeBinding: Triple<NativePdfSession, String, ByteBuffer?>? = runCatching {
                val session = rustBackend.openIsolatedSession(file)
                openedSession = session
                val nodeId = rustBackend.resolveNodeId(session, block)
                if (nodeId != null) {
                    val initialFrame = runCatching { session.promoteNode(block.pageIndex, nodeId) }
                        .onFailure { err ->
                            runCatching { android.util.Log.e(EDIT_LOG_TAG, "promoteNode failed for ${block.id}", err) }
                        }
                        .getOrNull()
                    Triple(session, nodeId, initialFrame?.displayList)
                } else {
                    runCatching { session.close() }
                    openedSession = null
                    null
                }
            }.onFailure { err ->
                runCatching { android.util.Log.e(EDIT_LOG_TAG, "Failed to open live Rust session for ${block.id}", err) }
                runCatching { openedSession?.close() }
                openedSession = null
            }.getOrNull()

            return if (nativeBinding != null) {
                LivePdfGlyphSession(
                    block = block,
                    renderCopyPageIndex = 0,
                    nativeSession = nativeBinding.first,
                    nativeNodeId = nativeBinding.second,
                    ownsNativeSession = true,
                    initialNativeDisplayList = nativeBinding.third,
                    sourceFile = file,
                    baseRevisionStamp = capturedStamp,
                    resolveUiText = resolveUiText,
                )
            } else {
                LivePdfGlyphSession(
                    block = block,
                    sourceFile = file,
                    baseRevisionStamp = capturedStamp,
                    resolveUiText = resolveUiText,
                )
            }
        }
    }
}
