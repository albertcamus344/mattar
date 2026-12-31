package com.mattar.app.features

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.pdf.PdfDocumentOperations
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppViewModelFlattenTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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
}
