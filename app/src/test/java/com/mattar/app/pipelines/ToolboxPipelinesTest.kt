package com.mattar.app.pipelines

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PageTemplate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolboxPipelinesTest {
    @Test
    fun makeCopy_createsIndependentPdfAndPreservesOriginal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = com.mattar.app.data.DocumentStore(context)
        val original = requireNotNull(
            store.createTemplateDocument(name = "Notes.pdf", template = PageTemplate.BLANK, pageCount = 3),
        )
        val contents = original.file.readBytes()
        val copy = requireNotNull(store.duplicateDocument(original))

        assertNotEquals(original.id, copy.id)
        assertNotEquals(original.filePath, copy.filePath)
        assertEquals("Copy of Notes.pdf", copy.name)
        assertEquals(original.pageCount, copy.pageCount)
        assertArrayEquals(contents, copy.file.readBytes())
        store.deleteDocument(copy)
        assertArrayEquals(contents, original.file.readBytes())
    }

    @Test
    fun testBetaReleaseMergeScannerTrashDeepSearchAndPreferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = com.mattar.app.data.DocumentStore(context)
        val prefs = com.mattar.app.data.UserPreferencesStore(context)

        // 1. Prepare a sample PDF and two one-page documents.
        val sampleDoc = store.ensureSampleDocument() ?: store.listDocuments().first()
        val cover = store.createTemplateDocument(name = "Cover.pdf", template = PageTemplate.BLANK)!!
        val notes = store.createTemplateDocument(name = "Notes.pdf", template = PageTemplate.BLANK)!!

        // 2. Test Merge PDF with 3 documents and custom title
        val mergedDoc = store.mergeDocuments(
            listOf(sampleDoc, cover, notes),
            "Beta Combined Portfolio.pdf",
        )
        assertTrue("Merged document must not be null", mergedDoc != null)
        assertEquals("Beta Combined Portfolio.pdf", mergedDoc!!.name)
        assertEquals(
            "Merged page count must equal sum of input pages",
            sampleDoc.pageCount + cover.pageCount + notes.pageCount,
            mergedDoc.pageCount,
        )

        // 3. Test Camera Scan filter & crop processing + exportScannedPages
        val rawScan1 = com.mattar.app.features.create.generateSyntheticScanBitmap(1)
        val rawScan2 = com.mattar.app.features.create.generateSyntheticScanBitmap(2)
        val processed1 = com.mattar.app.features.create.scanner.NativeScannerBridge.processPage(
            rawBitmap = rawScan1,
            quad = com.mattar.app.features.create.scanner.DocumentQuad.FULL_FRAME,
            rotationDeg = 90,
            filter = com.mattar.app.features.create.ScanFilterPreset.ENHANCED_COLOR,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = false,
            flattenStrength = 0f,
            removeFingers = false,
            maxOutputLongEdge = 1600,
        ).bitmap
        val processed2 = com.mattar.app.features.create.scanner.NativeScannerBridge.processPage(
            rawBitmap = rawScan2,
            quad = com.mattar.app.features.create.scanner.DocumentQuad.FULL_FRAME,
            rotationDeg = 0,
            filter = com.mattar.app.features.create.ScanFilterPreset.BW_DOCUMENT,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = false,
            flattenStrength = 0f,
            removeFingers = false,
            maxOutputLongEdge = 1600,
        ).bitmap
        val scanPages = listOf(
            processed1 to com.mattar.app.data.ScannedPageEncoding.COLOR_JPEG,
            processed2 to com.mattar.app.data.ScannedPageEncoding.MONOCHROME_CCITT,
        )
        val scanSource = object : com.mattar.app.data.ScannedPageSource {
            override val pageCount: Int = scanPages.size

            override fun renderPage(index: Int): com.mattar.app.data.ScannedPagePayload? {
                val (bitmap, encoding) = scanPages.getOrNull(index) ?: return null
                return com.mattar.app.data.ScannedPagePayload(
                    bitmap = bitmap,
                    encoding = encoding,
                    recycleAfterEmbed = true,
                )
            }
        }
        val scannedPdf = runBlocking {
            store.exportScannedPages(
                scanSource,
                "Scanned Receipt Batch.pdf",
                com.mattar.app.data.ScanExportOptions(),
            )?.document
        }
        assertTrue("Scanned PDF should be created", scannedPdf != null && scannedPdf.pageCount == 2)
        assertEquals("Scans", scannedPdf!!.categoryTag)

        // 4. Create a text PDF via blank document + embedded PDF text fixture
        val textPdf = store.createTemplateDocument(
            name = "Architecture Notes.pdf",
            template = PageTemplate.BLANK,
            pageCount = 1,
        )
        assertTrue("Blank PDF should be created", textPdf != null && textPdf.pageCount >= 1)
        val targetFile = java.io.File(textPdf!!.filePath)
        val stagedFile = java.io.File(context.cacheDir, "architecture_notes_staged.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(targetFile).use { doc ->
            val page = doc.getPage(0)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(
                doc,
                page,
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode.APPEND,
                true,
            ).use { cs ->
                cs.beginText()
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 692f)
                cs.showText("Confidential Architecture Notes")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("UniqueKeywordAlphaBravo99 for deep search verification.")
                cs.endText()
            }
            doc.save(stagedFile)
        }
        assertTrue("Staged PDF should replace target atomically", store.replaceFile(textPdf, stagedFile) != null)
        stagedFile.delete()

        // 5. Test Deep PDF Content Search across library
        val deepHits = kotlinx.coroutines.runBlocking { store.searchDocumentsDeepSuspend("UniqueKeywordAlphaBravo99") }
        assertTrue("Deep search must find keyword inside PDF stream", deepHits.isNotEmpty())
        assertEquals(textPdf.id, deepHits.first().document.id)

        // 6. Test Folders, Rename, Soft-Trash, Restore, and Preferences
        prefs.addFolder("Legal")
        assertTrue("Custom folder should be saved", "Legal" in prefs.folders.value)
        val moved = store.setDocumentFolder(textPdf.id, "Legal")
        assertEquals("Legal", moved?.folderName)

        val renamed = store.renameDocument(textPdf.id, "Renamed Notes.pdf")
        assertEquals("Renamed Notes.pdf", renamed?.name)

        store.deleteDocument(textPdf.id)
        assertTrue("Deleted doc should not be in active list", store.listDocuments().none { it.id == textPdf.id })
    }

    @Test
    fun testFormatConverterCsvNeutralizesSpreadsheetFormulaPrefixes() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val pdfFile = java.io.File(context.cacheDir, "formula_injection_source.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val page = com.tom_roush.pdfbox.pdmodel.PDPage()
            doc.addPage(page)
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(50f, 750f)
                cs.showText("=1+1")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("+SUM(1,2)")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("-2+3")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("@SUM(1,1)")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("=HYPERLINK(\"https://example.invalid\",\"Click\")")
                cs.newLineAtOffset(0f, -20f)
                cs.showText("Normal Text 123")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        val csvOut = java.io.File(context.cacheDir, "exports/formula_injection_out.csv").apply {
            parentFile?.mkdirs()
        }
        val converter = FormatConverter(context)
        val result = converter.exportToCsv(pdfFile, csvOut)
        assertTrue("CSV export must succeed: ${result.exceptionOrNull()}", result.isSuccess)

        val csvContent = csvOut.readText()
        assertTrue("=1+1 must be neutralized", csvContent.contains("'=1+1"))
        assertTrue("+SUM(1,2) must be neutralized", csvContent.contains("'+SUM(1,2)"))
        assertTrue("-2+3 must be neutralized", csvContent.contains("'-2+3"))
        assertTrue("@SUM(1,1) must be neutralized", csvContent.contains("'@SUM(1,1)"))
        assertTrue("=HYPERLINK must be neutralized", csvContent.contains("\"'=HYPERLINK(\"\"https://example.invalid\"\",\"\"Click\"\")\""))
        assertTrue("Normal text must remain unchanged", csvContent.contains("Normal Text 123") && !csvContent.contains("'Normal Text 123"))

        // Direct unit checks on escapeCsvField
        assertEquals("'=1+1", converter.escapeCsvField("=1+1"))
        assertEquals("\"'+SUM(1,2)\"", converter.escapeCsvField("+SUM(1,2)"))
        assertEquals("'-2+3", converter.escapeCsvField("-2+3"))
        assertEquals("\"'@SUM(1,1)\"", converter.escapeCsvField("@SUM(1,1)"))
        assertEquals("'=1+1", converter.escapeCsvField("\t=1+1"))
        assertEquals("'=1+1", converter.escapeCsvField("\r=1+1"))
        assertEquals("SafeValue", converter.escapeCsvField("SafeValue"))
        assertEquals("42.5", converter.escapeCsvField("42.5"))
    }
}
