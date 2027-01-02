package com.mattar.app.features.tools

import android.net.Uri
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolboxSheetHostStateTest {
    private fun sampleDoc(id: String): PdfDocument = PdfDocument(
        id = id,
        name = "$id.pdf",
        filePath = "/tmp/$id.pdf",
        sizeBytes = 1024L,
        pageCount = 2,
        addedAt = 1000L,
        modifiedAt = 2000L,
    )

    @Test
    fun initialState_defaultsToNull_andRespectsExplicitInitialSheet() {
        val defaultState = ToolboxSheetHostState()
        assertNull(defaultState.activeSheet)

        val doc = sampleDoc("doc-init")
        val initial = ActiveToolboxSheet.Convert(doc)
        val seededState = ToolboxSheetHostState(initialSheet = initial)
        assertEquals(initial, seededState.activeSheet)
    }

    @Test
    fun openAndDismiss_allSheetTypes() {
        val state = ToolboxSheetHostState()
        val docA = sampleDoc("a")
        val docB = sampleDoc("b")
        val mergeDocs = listOf(docA, docB)

        state.openMerge(mergeDocs)
        assertEquals(ActiveToolboxSheet.Merge(mergeDocs), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openSplit(docA)
        assertEquals(ActiveToolboxSheet.Split(docA, startWithPagePicker = false), state.activeSheet)
        state.openSplit(docB, startWithPagePicker = true)
        assertEquals(ActiveToolboxSheet.Split(docB, startWithPagePicker = true), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openCompress(docA)
        assertEquals(ActiveToolboxSheet.Compress(docA), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openOcr(docA)
        assertEquals(ActiveToolboxSheet.Ocr(docA), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openConvert(docA)
        assertEquals(ActiveToolboxSheet.Convert(docA), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openProtect(docA)
        assertEquals(ActiveToolboxSheet.Protect(docA), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openSign(docA)
        assertEquals(ActiveToolboxSheet.Sign(docA), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)

        state.openImagePdf()
        assertEquals(ActiveToolboxSheet.ImagePdf(emptyList()), state.activeSheet)
        val initialUris = listOf(Uri.parse("content://media/photo/1"), Uri.parse("content://media/photo/2"))
        state.openImagePdf(initialUris)
        assertEquals(ActiveToolboxSheet.ImagePdf(initialUris), state.activeSheet)
        state.dismiss()
        assertNull(state.activeSheet)
    }

    @Test
    fun open_replacesCurrentlyActiveSheet_keepingSingleActiveSheet() {
        val state = ToolboxSheetHostState()
        val doc1 = sampleDoc("one")
        val doc2 = sampleDoc("two")

        state.openMerge(listOf(doc1, doc2))
        assertEquals(ActiveToolboxSheet.Merge(listOf(doc1, doc2)), state.activeSheet)

        state.openCompress(doc1)
        assertEquals(ActiveToolboxSheet.Compress(doc1), state.activeSheet)

        state.openOcr(doc2)
        assertEquals(ActiveToolboxSheet.Ocr(doc2), state.activeSheet)

        state.openConvert(doc1)
        assertEquals(ActiveToolboxSheet.Convert(doc1), state.activeSheet)

        state.openProtect(doc2)
        assertEquals(ActiveToolboxSheet.Protect(doc2), state.activeSheet)

        state.openSign(doc1)
        assertEquals(ActiveToolboxSheet.Sign(doc1), state.activeSheet)

        state.dismiss()
        assertNull(state.activeSheet)
    }

    @Test
    fun dismiss_whenAlreadyNull_remainsNull() {
        val state = ToolboxSheetHostState()
        state.dismiss()
        assertNull(state.activeSheet)
    }

    @Test
    fun serializeAndRestore_roundTripsAllSheetTypesIncludingImagePdfUris() {
        val docA = sampleDoc("doc-a")
        val docB = sampleDoc("doc-b")
        val docs = listOf(docA, docB)
        val uris = listOf(
            Uri.parse("content://media/external/images/media/42"),
            Uri.parse("content://media/external/images/media/99"),
        )
        val sheets = listOf(
            ActiveToolboxSheet.Merge(docs),
            ActiveToolboxSheet.Split(docA, startWithPagePicker = true),
            ActiveToolboxSheet.Compress(docA),
            ActiveToolboxSheet.Ocr(docA),
            ActiveToolboxSheet.Convert(docA),
            ActiveToolboxSheet.Protect(docA),
            ActiveToolboxSheet.Sign(docA),
            ActiveToolboxSheet.ImagePdf(uris),
            ActiveToolboxSheet.Crop(docA),
            ActiveToolboxSheet.Redact(docB),
            ActiveToolboxSheet.Watermark(docA),
        )

        for (sheet in sheets) {
            val serialized = serializeActiveToolboxSheet(sheet)
            val restored = restoreActiveToolboxSheet(serialized, docs)
            assertEquals("Round-trip failed for $sheet", sheet, restored)
        }
        assertNull(serializeActiveToolboxSheet(null))
        assertNull(restoreActiveToolboxSheet(null, docs))
    }

    @Test
    fun toolOperationController_tracksSubmissionProgressCompletionAndTwoPhaseCancellation() {
        val controller = ToolOperationController()
        var cancelledJob = false
        val job = kotlinx.coroutines.Job().apply {
            invokeOnCompletion { cancelledJob = isCancelled }
        }

        controller.start(initialProgress = 0.1f) { job }
        assertEquals(true, controller.isSubmitting)
        assertEquals(false, controller.isCancelling)
        assertEquals(0.1f, controller.progress)
        assertNull(controller.errorMessage)
        assertNull(controller.infoMessage)

        controller.updateProgress(0.6f)
        assertEquals(0.6f, controller.progress)

        // Phase 1: cancel() cancels the job and enters isCancelling while keeping isSubmitting true.
        controller.cancel()
        assertEquals(true, cancelledJob)
        assertEquals(true, controller.isSubmitting)
        assertEquals(true, controller.isCancelling)

        // Phase 2: onCancelled() fires after the worker coroutine exits and resets busy flags.
        controller.onCancelled()
        assertEquals(false, controller.isSubmitting)
        assertEquals(false, controller.isCancelling)
        assertNull(controller.progress)
        assertNull(controller.activeJob)

        var successValue: String? = null
        controller.start { kotlinx.coroutines.Job() }
        controller.completeOutcome(com.mattar.app.features.ToolOperationOutcome.Success("ok")) {
            successValue = it
        }
        assertEquals("ok", successValue)
        assertEquals(false, controller.isSubmitting)
        assertEquals(false, controller.isCancelling)
        assertNull(controller.errorMessage)
        assertNull(controller.infoMessage)

        controller.start { kotlinx.coroutines.Job() }
        controller.completeOutcome<String>(com.mattar.app.features.ToolOperationOutcome.Info("already done")) {
            successValue = it
        }
        assertEquals(false, controller.isSubmitting)
        assertEquals("already done", controller.infoMessage)
        assertNull(controller.errorMessage)

        controller.start { kotlinx.coroutines.Job() }
        controller.completeOutcome<String>(com.mattar.app.features.ToolOperationOutcome.Failed("failed")) {
            successValue = it
        }
        assertEquals(false, controller.isSubmitting)
        assertEquals("failed", controller.errorMessage)
        assertNull(controller.infoMessage)

        controller.start { kotlinx.coroutines.Job() }
        controller.completeOutcome<String>(com.mattar.app.features.ToolOperationOutcome.Cancelled) {
            successValue = it
        }
        assertEquals(false, controller.isSubmitting)
        assertEquals(false, controller.isCancelling)
        assertNull(controller.errorMessage)
        assertNull(controller.infoMessage)
    }
}
