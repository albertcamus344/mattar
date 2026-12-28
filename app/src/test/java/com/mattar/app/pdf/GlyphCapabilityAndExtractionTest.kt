package com.mattar.app.pdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.DefaultContentEditingCoordinator
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.snapUtf16ToClusterBoundary
import com.mattar.app.model.unsupportedScriptIn
import com.mattar.app.model.utf16StyleRangeToScalars
import com.mattar.app.model.utf16ToScalarIndex
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GlyphCapabilityAndExtractionTest {
    @Test
    fun textCapabilityRejectsUnrepresentableInputAndAllowsCombiningLatinText() {
        assertEquals("Supplementary Unicode", unsupportedScriptIn("A😀B"))
        assertEquals("Unsupported character", unsupportedScriptIn("bad\uFFFDtext"))
        assertEquals("Armenian", unsupportedScriptIn("Ա"))
        assertNull(unsupportedScriptIn("cafe\u0301 ΑΒΓ Привет"))
    }

    @Test
    fun caretAndSelectionBoundariesPreserveScalarAndClusterIndices() {
        val supplementary = "A😀B"
        assertEquals(1, utf16ToScalarIndex(supplementary, 2))
        assertEquals(2, utf16ToScalarIndex(supplementary, 3))

        val combining = "cafe\u0301!"
        assertEquals(3, snapUtf16ToClusterBoundary(combining, 4))
        assertEquals(5, snapUtf16ToClusterBoundary(combining, 4, roundUp = true))
        assertEquals(3..5, utf16StyleRangeToScalars(combining, 4, 5))
    }

    @Test
    fun unsupportedEditsDoNotReachTheCommitCallback() = runTest {
        val messages = mutableListOf<String>()
        val block = PdfTextBlock("p0", 0, "Hello", 0f, 0f, 100f, 20f, 12f, "Helvetica", 1)
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { _, _, _, _, _ -> error("Unsupported commit reached the writer") },
            onEditBlocked = { messages.add(it) },
        )

        assertFalse(coordinator.commitInPlaceText(block, "Hi 😀", TextFormattingState()))
        assertTrue(messages.all { it.contains("Supplementary Unicode") })
        assertEquals(1, messages.size)
    }

    @Test
    fun deepSearchUsesNativePageCountAndText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.filesDir, "documents").apply { mkdirs() }
        val file = File(directory, "known.pdf").apply { writeText("fixture bytes") }
        val entry = JSONObject()
            .put("id", "known")
            .put("name", "Known.pdf")
            .put("filePath", file.absolutePath)
            .put("sizeBytes", file.length())
            .put("pageCount", 1)
        File(context.filesDir, "documents.json").writeText(JSONArray().put(entry).toString())

        val session = Proxy.newProxyInstance(
            NativePdfSession::class.java.classLoader,
            arrayOf(NativePdfSession::class.java),
        ) { _, method, args ->
            when (method.name) {
                "pageCount" -> 2
                "extractPageText" -> listOf("Introduction", "Chapter contains Needle here")[args!![0] as Int]
                "close" -> null
                else -> error("Unexpected native call ${method.name}")
            }
        } as NativePdfSession
        val backend = RustPdfEditingBackend(NativePdfSessionFactory { session })
        val hit = kotlinx.coroutines.runBlocking {
            DocumentStore(context, backend).searchDocumentsDeepSuspend("needle")
        }.single()
        assertEquals(1, hit.pageIndex)
        assertEquals("Chapter contains Needle here", hit.snippet)
    }
}
