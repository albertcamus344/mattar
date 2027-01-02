package com.mattar.app.pdf

import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.scene.DirtyMask
import com.mattar.app.pdf.scene.FakeNativePdfSession
import com.mattar.app.pdf.scene.SceneMutationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LivePdfGlyphSessionCollisionTest {
    @Test
    fun selectionOnlyRelayout_preservesExistingCollisionWarningUntilCleared() {
        var obstructed: String? = null
        var rev = 1L
        val fakeSession = FakeNativePdfSession(
            onPromoteNode = { pageIndex, _ -> SceneMutationResult(++rev, pageIndex, 0, null, false, false) },
            onSetSelection = { pageIndex, _, _, _, _ -> SceneMutationResult(++rev, pageIndex, 0, null, false, false) },
            onReplaceText = { pageIndex, _, newText, _, _, _, _ ->
                val collides = newText.contains('\n')
                obstructed = if (collides) "Downward expansion overlaps stationary content below" else null
                val mask = if (collides) DirtyMask.COLLISION else 0
                SceneMutationResult(++rev, pageIndex, mask, null, true, false)
            },
            onApplyInlineStyle = { pageIndex, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ ->
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            },
            onCheckTextCollision = { _, _ -> obstructed },
        )

        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val liveSession = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            liveSession.layoutText("Hello\nObstructed")
            assertEquals(
                "Downward expansion overlaps stationary content below",
                liveSession.flowCollisionWarning.value,
            )

            // Re-running layout with unchanged text/style hits setSelection (DirtyMask.SELECTION only)
            // and must not wipe the active collision warning.
            liveSession.layoutText("Hello\nObstructed", caretIndex = 5)
            assertEquals(
                "Downward expansion overlaps stationary content below",
                liveSession.flowCollisionWarning.value,
            )

            // Shortening the draft cleanly clears the collision warning.
            liveSession.layoutText("Hello")
            assertNull(liveSession.flowCollisionWarning.value)
        } finally {
            liveSession.close()
        }
    }
}
