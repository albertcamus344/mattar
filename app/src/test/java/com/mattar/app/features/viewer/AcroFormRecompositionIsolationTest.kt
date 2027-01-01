package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AcroFormRecompositionIsolationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun createTwoPageSession(): PdfDocumentSession {
        val nativeDoc = object : PdfNativeDocument {
            override fun getPageCount(): Int = 2

            override fun readPageInfo(index: Int): PdfPageInfo =
                PdfPageInfo(index = index, widthPt = 612f, heightPt = 792f)

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun close() = Unit
        }
        return PdfDocumentSession(
            file = File("acroform_recomposition_test.pdf"),
            backend = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument = nativeDoc

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = nativeDoc
            },
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )
    }

    private fun textField(name: String, pageIndex: Int, y: Float): AcroFormFieldInfo = AcroFormFieldInfo(
        fullyQualifiedName = name,
        partialName = name,
        fieldType = "Tx",
        fieldKind = AcroFormFieldKind.TEXT,
        value = "",
        pageIndex = pageIndex,
        x = 60f,
        y = y,
        width = 200f,
        height = 28f,
    )

    @Composable
    private fun TrackedSiblingPage(
        onCompose: () -> Unit,
        renderConfig: PdfPageRenderConfig,
        content: PdfPageContentData,
        selection: PdfPageSelectionState,
        editing: PdfPageEditingBindings,
        callbacks: PdfPageCallbacks,
    ) {
        SideEffect { onCompose() }
        PdfPageItem(
            renderConfig = renderConfig,
            content = content,
            selection = selection,
            editing = editing,
            callbacks = callbacks,
        )
    }

    @Composable
    private fun TrackedInactiveOverlay(
        onCompose: () -> Unit,
        field: AcroFormFieldInfo,
        hostScope: PageOverlayHostScope,
        draftTextProvider: () -> String,
        onDraftTextChange: (String) -> Unit,
    ) {
        SideEffect { onCompose() }
        InPlaceAcroFormFieldOverlay(
            field = field,
            hostScope = hostScope,
            pageColorTheme = PdfPageColorTheme.DAY,
            isActive = false,
            draftTextProvider = draftTextProvider,
            onDraftTextChange = onDraftTextChange,
            onActivateField = {},
            onCommitValue = { _, _ -> },
            onAdvanceNext = {},
            onDismissActive = {},
        )
    }

    @Test
    fun acroFormSteadyStateTyping_zeroRecompositionsOnViewerHostSiblingPageAndInactiveOverlays() {
        val session = createTwoPageSession()
        val activeField = textField("first_name", pageIndex = 0, y = 100f)
        val inactiveSamePageField = textField("last_name", pageIndex = 0, y = 150f)
        val siblingPageField = textField("notes", pageIndex = 1, y = 100f)
        val allFields = listOf(activeField, inactiveSamePageField, siblingPageField)
        val uiState = ViewerUiState(openOrganizerOnStart = false).apply {
            activeFormFieldName = activeField.fullyQualifiedName
            activeFormDraftText = ""
        }

        val viewerHostRecompositions = AtomicInteger(0)
        val siblingPageRecompositions = AtomicInteger(0)
        val inactiveOverlayRecompositions = AtomicInteger(0)
        var latestHasDirty = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    SideEffect { viewerHostRecompositions.incrementAndGet() }
                    latestHasDirty = rememberHasDirtyFormDraft(uiState = uiState, formFields = allFields)
                    val draftProvider = remember(uiState) { { uiState.activeFormDraftText } }
                    val onDraftChange = remember(uiState) { { text: String -> uiState.activeFormDraftText = text } }
                    val callbacks = remember(onDraftChange) {
                        PdfPageCallbacks(onFormFieldDraftChange = onDraftChange)
                    }
                    val page0HostScope = remember {
                        PageOverlayHostScopeImpl(
                            pageIndex = 0,
                            pageWidthDp = 400.dp,
                            pageHeightDp = 518.dp,
                            scaleFactor = 400f / 612f,
                            zoom = 1f,
                            density = Density(density = 1f),
                            geometry = PageGeometry(
                                pageIndex = 0,
                                widthPt = 612f,
                                heightPt = 792f,
                            ),
                        )
                    }
                    val page1HostScope = remember {
                        PageOverlayHostScopeImpl(
                            pageIndex = 1,
                            pageWidthDp = 400.dp,
                            pageHeightDp = 518.dp,
                            scaleFactor = 400f / 612f,
                            zoom = 1f,
                            density = Density(density = 1f),
                            geometry = PageGeometry(
                                pageIndex = 1,
                                widthPt = 612f,
                                heightPt = 792f,
                            ),
                        )
                    }
                    val page0Content = remember { PdfPageContentData(formFields = listOf(activeField)) }
                    val page1Content = remember { PdfPageContentData(formFields = listOf(siblingPageField)) }

                    Column {
                        // Active page with active field
                        Box(Modifier.size(400.dp, 518.dp)) {
                            PdfPageItem(
                                renderConfig = PdfPageRenderConfig(
                                    session = session,
                                    pageIndex = 0,
                                    widthDp = 400.dp,
                                    version = 1,
                                    mode = EditorMode.Read,
                                ),
                                content = page0Content,
                                selection = PdfPageSelectionState(
                                    activeFormFieldName = activeField.fullyQualifiedName,
                                    activeFormDraftTextProvider = draftProvider,
                                ),
                                editing = PdfPageEditingBindings(hostScope = page0HostScope),
                                callbacks = callbacks,
                            )
                            TrackedInactiveOverlay(
                                onCompose = { inactiveOverlayRecompositions.incrementAndGet() },
                                field = inactiveSamePageField,
                                hostScope = page0HostScope,
                                draftTextProvider = draftProvider,
                                onDraftTextChange = onDraftChange,
                            )
                        }
                        // Sibling page (activeFormFieldName scoped to null)
                        Box(Modifier.size(400.dp, 518.dp)) {
                            TrackedSiblingPage(
                                onCompose = { siblingPageRecompositions.incrementAndGet() },
                                renderConfig = PdfPageRenderConfig(
                                    session = session,
                                    pageIndex = 1,
                                    widthDp = 400.dp,
                                    version = 1,
                                    mode = EditorMode.Read,
                                ),
                                content = page1Content,
                                selection = PdfPageSelectionState(
                                    activeFormFieldName = null,
                                    activeFormDraftTextProvider = draftProvider,
                                ),
                                editing = PdfPageEditingBindings(hostScope = page1HostScope),
                                callbacks = callbacks,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // First keystroke flips hasDirty from false -> true (allowed single transition).
        composeRule.runOnIdle {
            uiState.activeFormDraftText = "A"
        }
        composeRule.waitForIdle()
        assertTrue("First keystroke must flip dirty state to true", latestHasDirty)

        val baselineViewerHost = viewerHostRecompositions.get()
        val baselineSiblingPage = siblingPageRecompositions.get()
        val baselineInactiveOverlay = inactiveOverlayRecompositions.get()

        // 10 consecutive steady-state keystrokes must trigger 0 recompositions on viewer host,
        // sibling PdfPageItem, and inactive InPlaceAcroFormFieldOverlay.
        var typed = "A"
        repeat(10) { idx ->
            typed += ('b' + idx)
            val nextText = typed
            composeRule.runOnIdle {
                uiState.activeFormDraftText = nextText
            }
            composeRule.waitForIdle()
        }

        assertEquals(
            "ViewerScreen dirty-state host must have 0 steady-state recompositions across 10 keystrokes",
            baselineViewerHost,
            viewerHostRecompositions.get(),
        )
        assertEquals(
            "Sibling PdfPageItem must have 0 steady-state recompositions across 10 keystrokes",
            baselineSiblingPage,
            siblingPageRecompositions.get(),
        )
        assertEquals(
            "Inactive InPlaceAcroFormFieldOverlay must have 0 steady-state recompositions across 10 keystrokes",
            baselineInactiveOverlay,
            inactiveOverlayRecompositions.get(),
        )
        composeRule.onNodeWithTag("acroform_inline_input_first_name")
            .assertTextContains(typed)

        session.close()
    }
}
