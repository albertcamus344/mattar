package com.mattar.app.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PageTemplate
import com.mattar.app.pipelines.FormatConverter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SafeFilePathsAndTraversalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun createSimplePdf(file: File): File {
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("Hello traversal test")
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun sanitizeHelpersStripTraversalNullsAndSeparators() {
        val sanitizedCanary = SafeFilePaths.sanitizeDocumentName("../../canary.pdf")
        assertTrue(sanitizedCanary.endsWith(".pdf"))
        assertFalse(sanitizedCanary.contains(".."))
        assertFalse(sanitizedCanary.contains("/"))

        val sanitizedPasswd = SafeFilePaths.sanitizeDocumentName("/etc/passwd")
        assertTrue(sanitizedPasswd.endsWith(".pdf"))
        assertFalse(sanitizedPasswd.contains("/"))

        val sanitizedEvil = SafeFilePaths.sanitizeDocumentName("..\\..\\evil\u0000.pdf")
        assertTrue(sanitizedEvil.endsWith(".pdf"))
        assertFalse(sanitizedEvil.contains(".."))
        assertFalse(sanitizedEvil.contains("\\"))
        assertFalse(sanitizedEvil.contains("\u0000"))

        assertEquals("Document.pdf", SafeFilePaths.sanitizeDocumentName("   "))

        assertEquals("doc_123", SafeFilePaths.sanitizeDocumentId("doc_123"))
        val escapedId = SafeFilePaths.sanitizeDocumentId("../escape")
        assertFalse(escapedId.contains(".."))
        assertFalse(escapedId.contains("/"))
        val slashId = SafeFilePaths.sanitizeDocumentId("foo/bar")
        assertFalse(slashId.contains("/"))
        val nullId = SafeFilePaths.sanitizeDocumentId("a\u0000b")
        assertFalse(nullId.contains("\u0000"))
    }

    @Test
    fun resolveConfinedFileBlocksEscapeAndSiblingPrefixConfusion() {
        val base = File(tempFolder.root, "cache").apply { mkdirs() }
        val sibling = File(tempFolder.root, "cache_other").apply { mkdirs() }

        val rejected = runCatching {
            SafeFilePaths.resolveConfinedFile(base, "../../canary_traversal_marker.pdf")
        }.exceptionOrNull()
        assertTrue("resolveConfinedFile must throw SecurityException on traversal", rejected is SecurityException)

        val safeName = SafeFilePaths.sanitizeDocumentName("../../canary_traversal_marker.pdf")
        val confined = SafeFilePaths.resolveConfinedFile(base, safeName)
        assertTrue(
            "Resolved file must stay inside base dir",
            confined.canonicalPath.startsWith(base.canonicalPath + File.separator),
        )
        assertFalse("Resolved name must not contain '..'", confined.name.contains(".."))

        assertFalse(
            "Sibling prefix directory must not satisfy confinement check",
            SafeFilePaths.isWithinAnyDirectory(File(sibling, "leak.pdf"), listOf(base)),
        )
    }

    @Test
    fun documentStoreSanitizesRenameAndMetadataNames() {
        val store = DocumentStore(app, textBackend = null)
        val created = requireNotNull(
            store.createTemplateDocument(
                name = "../../canary_traversal_marker.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
            ),
        )
        assertFalse(created.name.contains(".."))
        assertFalse(created.name.contains("/"))

        val renamed = requireNotNull(store.renameDocument(created.id, "../../other_escape.pdf"))
        assertFalse(renamed.name.contains(".."))
        assertFalse(renamed.name.contains("/"))
        assertTrue(renamed.name.endsWith("other_escape.pdf"))

        // Tamper documents.json directly and verify reload sanitizes name
        val metaFile = File(app.filesDir, "documents.json")
        metaFile.writeText(metaFile.readText().replace(renamed.name, "../../tampered_meta.pdf"))
        val reloaded = DocumentStore(app, textBackend = null).listDocuments().first { it.id == created.id }
        assertFalse(reloaded.name.contains(".."))
        assertFalse(reloaded.name.contains("/"))
        assertTrue(reloaded.name.endsWith("tampered_meta.pdf"))
    }

    @Test
    fun formatConverterRejectsOutOfScopeAndTraversalOutputPaths() = runBlocking {
        val pdfFile = createSimplePdf(File(app.cacheDir, "fc_source.pdf"))
        val converter = FormatConverter(app)

        val outsideTxt = tempFolder.newFile("outside.txt")
        assertTrue(
            "exportToPlainText must reject output outside cacheDir/filesDir",
            converter.exportToPlainText(pdfFile, outsideTxt).isFailure,
        )

        val outsideDocx = tempFolder.newFile("outside.docx")
        assertTrue(
            "exportToDocx must reject output outside cacheDir/filesDir",
            converter.exportToDocx(pdfFile, outsideDocx).isFailure,
        )

        val outsideCsv = tempFolder.newFile("outside.csv")
        assertTrue(
            "exportToCsv must reject output outside cacheDir/filesDir",
            converter.exportToCsv(pdfFile, outsideCsv).isFailure,
        )

        val traversalFile = File(app.cacheDir, "exports/../../escaped.csv")
        assertTrue(
            "exportToCsv must reject '..' traversal segments",
            converter.exportToCsv(pdfFile, traversalFile).isFailure,
        )
    }
}
