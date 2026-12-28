package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PageTemplate
import com.mattar.app.pdf.PdfBoxMemory
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PageTemplateStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun createTemplateDocument_generatesValidPdfForEveryTemplate() {
        val store = DocumentStore(context)
        PageTemplate.entries.forEach { template ->
            val created = store.createTemplateDocument(
                name = "${template.label}.pdf",
                template = template,
                pageCount = 1,
            )
            assertNotNull("Expected document for template ${template.key}", created)
            val file = created!!.file
            assertTrue("Expected file to exist for ${template.key}", file.exists() && file.length() > 0L)
            val info = PdfBoxMemory.withDocument(file, 0 to false) { doc ->
                val page = doc.getPage(0)
                doc.numberOfPages to page.hasContents()
            }
            assertEquals("Expected 1 page for ${template.key}", 1, info.first)
            if (template != PageTemplate.BLANK) {
                assertTrue("Expected vector pattern content stream for ${template.key}", info.second)
            }
        }
    }
}
