package com.mattar.app.features

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AppViewModelFlattenTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun createAnnotatedPdf(name: String): File {
        PDFBoxResourceLoader.init(context)
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(file)
        }
        val ops = PdfDocumentOperations(context)
        ops.addHighlights(
            file,
            listOf(
                PdfHighlightAnnotation(
                    id = "hl-flat-1",
                    pageIndex = 0,
                    x = 72f,
                    y = 100f,
                    width = 120f,
                    height = 14f,
                    color = 0xFFFFEB3B.toInt(),
                ),
            ),
        )
        return file
    }

    @Test
    fun flattenedCopyNamePrefixesOriginalWithoutDuplicating() {
        assertEquals("Flattened - Q3_Contract_Review.pdf", flattenedCopyName("Q3_Contract_Review.pdf"))
        assertEquals("Flattened - Q3_Contract_Review.pdf", flattenedCopyName("Flattened - Q3_Contract_Review.pdf"))
    }

    @Test
    fun libraryFlattenMessagesReportCopyModeAndCounts() {
        val multi = PdfDocumentOperations.FlattenResult(
            success = true,
            flattenedAcroFormFields = 2,
            flattenedAnnotations = 5,
            preservedAnnotations = 1,
        )
        assertEquals(
            "Saved Flattened - Report.pdf · 7 items made permanent",
            formatLibraryFlattenMessage("Flattened - Report.pdf", multi, savedAsCopy = true).asString(context),
        )
        assertEquals(
            "Updated Report.pdf · 7 items made permanent",
            formatLibraryFlattenMessage("Report.pdf", multi, savedAsCopy = false).asString(context),
        )

        val single = PdfDocumentOperations.FlattenResult(success = true, flattenedAnnotations = 1)
        assertEquals(
            "Saved Flattened - Report.pdf · 1 item made permanent",
            formatLibraryFlattenMessage("Flattened - Report.pdf", single, savedAsCopy = true).asString(context),
        )

        val none = PdfDocumentOperations.FlattenResult(success = true)
        assertEquals(
            "Saved Flattened - Report.pdf · No interactive markups found",
            formatLibraryFlattenMessage("Flattened - Report.pdf", none, savedAsCopy = true).asString(context),
        )
    }

    @Test
    fun viewerFlattenMessagesReportCounts() {
        assertEquals(
            "Changes made permanent · 3 items made permanent",
            formatViewerFlattenMessage(
                PdfDocumentOperations.FlattenResult(success = true, flattenedAcroFormFields = 1, flattenedAnnotations = 2),
            ).asString(context),
        )
        assertEquals(
            "Changes made permanent · 1 item made permanent",
            formatViewerFlattenMessage(
                PdfDocumentOperations.FlattenResult(success = true, flattenedAnnotations = 1),
            ).asString(context),
        )
        assertEquals(
            "No interactive markups found to make permanent",
            formatViewerFlattenMessage(
                PdfDocumentOperations.FlattenResult(success = true),
            ).asString(context),
        )
    }

    @Test
    fun flattenCurrentDocumentAsCopy_createsNewLibraryDocAndLeavesActiveDocEditable() = runBlocking {
        val app = context as Application
        val pdfFile = createAnnotatedPdf("Contract_Review.pdf")
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { file ->
            PdfDocumentSession.createForTesting(listOf(PdfPageInfo(0, 612f, 792f)), file = file)
        }
        val imported = (vm.store.importFromUriDetailed(android.net.Uri.fromFile(pdfFile)) as? com.mattar.app.data.PdfImportResult.Success)?.document
        assertNotNull(imported)
        val doc = imported!!

        vm.openEditor(doc)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc.id && it.session != null && !it.isLoading }
        }

        vm.flattenCurrentDocumentAsCopy()
        val copyDoc = withTimeout(10_000L) {
            vm.documents.first { docs -> docs.any { it.name == "Flattened - ${doc.name}" } }
                .first { it.name == "Flattened - ${doc.name}" }
        }
        assertEquals("Flattened - ${doc.name}", copyDoc.name)
        assertTrue("Flattened copy file must exist", copyDoc.file.isFile)
        assertEquals("Active editor should stay on original document", doc.id, vm.editor.value.doc?.id)

        // Original working PDF should still have its interactive highlight annotation
        val ops = PdfDocumentOperations(context)
        val activeFile = vm.editor.value.workingFile ?: doc.file
        val originalMarkups = PDDocument.load(activeFile).use { ops.extractTextMarkupAnnotations(it) }
        assertTrue("Original document must remain editable with annotations intact", originalMarkups.isNotEmpty())

        // Flattened copy should have 0 interactive markup annotations
        val flattenedMarkups = PDDocument.load(copyDoc.file).use { ops.extractTextMarkupAnnotations(it) }
        assertEquals("Flattened copy should bake interactive markups", 0, flattenedMarkups.size)

        vm.closeEditor()
    }

    @Test
    fun shareFlattenedFile_writesFlattenedCopyToSharedCacheWithoutMutatingActiveFile() = runBlocking {
        val app = context as Application
        val pdfFile = createAnnotatedPdf("Invoice_Share.pdf")
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { file ->
            PdfDocumentSession.createForTesting(listOf(PdfPageInfo(0, 612f, 792f)), file = file)
        }
        val imported = (vm.store.importFromUriDetailed(android.net.Uri.fromFile(pdfFile)) as? com.mattar.app.data.PdfImportResult.Success)?.document
        assertNotNull(imported)
        val doc = imported!!

        vm.openEditor(doc)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc.id && it.session != null && !it.isLoading }
        }

        val sharedFile = vm.shareFlattenedFile()
        assertNotNull("Expected shareFlattenedFile to produce a file", sharedFile)
        assertTrue("Shared flattened file must exist", sharedFile!!.isFile)
        assertTrue(
            "Shared flattened file should live in cacheDir/shared",
            sharedFile.parentFile?.name == "shared",
        )
        assertTrue(
            "Shared flattened filename should include Flattened segment, got ${sharedFile.name}",
            sharedFile.name.contains("Flattened"),
        )

        val ops = PdfDocumentOperations(context)
        val activeFile = vm.editor.value.workingFile ?: doc.file
        val activeMarkups = PDDocument.load(activeFile).use { ops.extractTextMarkupAnnotations(it) }
        assertTrue("Active file must remain editable", activeMarkups.isNotEmpty())

        val sharedMarkups = PDDocument.load(sharedFile).use { ops.extractTextMarkupAnnotations(it) }
        assertEquals("Shared flattened file should have no interactive markups", 0, sharedMarkups.size)

        vm.closeEditor()
    }
}
