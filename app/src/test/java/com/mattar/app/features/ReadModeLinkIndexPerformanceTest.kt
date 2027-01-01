package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfLinkTarget
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReadModeLinkIndexPerformanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "working").deleteRecursively()
        File(app.filesDir, "snapshots").deleteRecursively()
    }

    private fun fakeNativeBackend(pageCount: Int): PdfNativeBackend = object : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument = object : PdfNativeDocument {
            override fun getPageCount(): Int = pageCount

            override fun readPageInfo(index: Int): PdfPageInfo =
                PdfPageInfo(index = index, widthPt = 595f, heightPt = 842f)

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) {
                bitmap.eraseColor(Color.WHITE)
            }

            override fun close() = Unit
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
            throw UnsupportedOperationException("Not used in test")
    }

    private fun buildMultiPageLinkPdf(
        name: String,
        pageCount: Int,
        includeExternalLinks: Boolean,
        includeInternalLinks: Boolean,
    ): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val pages = (0 until pageCount).map {
                PDPage(PDRectangle.A4).also { doc.addPage(it) }
            }
            if (includeExternalLinks) {
                val link = PDAnnotationLink().apply {
                    rectangle = PDRectangle(50f, 700f, 120f, 20f)
                    action = PDActionURI().apply { uri = "https://example.org/docs" }
                }
                pages[0].annotations.add(link)
            }
            if (includeInternalLinks && pageCount >= 2) {
                val targetPage = pages[pageCount - 1]
                val dest = PDPageXYZDestination().apply { page = targetPage }
                val link = PDAnnotationLink().apply {
                    rectangle = PDRectangle(50f, 650f, 120f, 20f)
                    action = PDActionGoTo().apply { destination = dest }
                }
                pages[1].annotations.add(link)
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun loadLinksForPage_70DistinctPagesAndConcurrentCalls_invokePdfBoxLoadAtMostOnce() = runBlocking {
        val pageCount = 70
        val pdfFile = buildMultiPageLinkPdf(
            name = "links_70_pages.pdf",
            pageCount = pageCount,
            includeExternalLinks = true,
            includeInternalLinks = true,
        )
        val vm = AppViewModel(app)
        val backend = fakeNativeBackend(pageCount)
        vm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(
                file = file,
                backend = backend,
                textBackend = null,
                preloadPages = preloadPages,
            )
        }

        val metadataLoadCount = AtomicInteger(0)
        vm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file ->
                metadataLoadCount.incrementAndGet()
                PdfBoxMemory.load(file)
            },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

        val doc = PdfDocument(
            id = "doc_links_70",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            sizeBytes = pdfFile.length(),
            pageCount = pageCount,
            addedAt = 1L,
            modifiedAt = 1L,
        )

        val loadFileCount = AtomicInteger(0)
        val previousHook = PdfBoxMemory.onLoadFile
        PdfBoxMemory.onLoadFile = { _, _ -> loadFileCount.incrementAndGet() }
        try {
            vm.openEditor(doc, mode = EditorMode.Read, initialPage = 0)
            vm.editor.first { !it.isLoading && it.session != null }
            assertEquals("Opening in Read mode must invoke EditorMetadataLoader.load 0 times", 0, metadataLoadCount.get())

            // Reset counter after open so we measure link-loading parses specifically.
            loadFileCount.set(0)

            // Fire 10 concurrent calls first to verify in-flight CompletableDeferred deduplication.
            val concurrentResults = (0 until 10).map { pageIdx ->
                async { vm.loadLinksForPage(pageIdx) }
            }.awaitAll()
            assertEquals(1, concurrentResults[0].size)
            assertTrue(concurrentResults[0][0].target is PdfLinkTarget.ExternalUri)
            assertEquals(1, concurrentResults[1].size)
            assertEquals(PdfLinkTarget.InternalPage(pageCount - 1), concurrentResults[1][0].target)

            // Now query all 70 distinct pages sequentially (previously exceeded 64-entry cache & thrashed).
            for (pageIdx in 0 until pageCount) {
                val links = vm.loadLinksForPage(pageIdx)
                when (pageIdx) {
                    0 -> assertEquals(1, links.size)
                    1 -> assertEquals(1, links.size)
                    else -> assertTrue(links.isEmpty())
                }
            }

            assertTrue(
                "70 distinct loadLinksForPage calls + concurrent calls must invoke PdfBoxMemory.load at most 1 time (was ${loadFileCount.get()})",
                loadFileCount.get() <= 1,
            )
            assertEquals(1, loadFileCount.get())
        } finally {
            PdfBoxMemory.onLoadFile = previousHook
            vm.closeEditor()
        }
    }

    @Test
    fun extractLinkAnnotations_zeroInternalLinksSkipsBuildingPageIndexMap() {
        val ops = PdfDocumentOperations(app)
        val pageIndexMapBuilds = AtomicInteger(0)
        ops.onLinkPageIndexMapBuilt = { pageIndexMapBuilds.incrementAndGet() }

        val noLinksPdf = buildMultiPageLinkPdf(
            name = "no_links.pdf",
            pageCount = 12,
            includeExternalLinks = false,
            includeInternalLinks = false,
        )
        val externalOnlyPdf = buildMultiPageLinkPdf(
            name = "external_only_links.pdf",
            pageCount = 12,
            includeExternalLinks = true,
            includeInternalLinks = false,
        )
        val internalLinkPdf = buildMultiPageLinkPdf(
            name = "internal_links.pdf",
            pageCount = 12,
            includeExternalLinks = true,
            includeInternalLinks = true,
        )

        val noLinks = ops.extractLinkAnnotations(noLinksPdf)
        assertTrue(noLinks.isEmpty())
        assertEquals("PDF with no links must skip building pageIndexMap", 0, pageIndexMapBuilds.get())

        val externalOnly = ops.extractLinkAnnotations(externalOnlyPdf)
        assertEquals(1, externalOnly.size)
        assertTrue(externalOnly[0].target is PdfLinkTarget.ExternalUri)
        assertEquals("PDF with only external URI links must skip building pageIndexMap", 0, pageIndexMapBuilds.get())

        val internalLinks = ops.extractLinkAnnotations(internalLinkPdf)
        assertEquals(2, internalLinks.size)
        assertEquals(1, pageIndexMapBuilds.get())
        assertTrue(internalLinks.any { it.target == PdfLinkTarget.InternalPage(11) })
    }
}
