package com.mattar.app.features.tools

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class CropToolPreviewSessionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var pdfOps: PdfDocumentOperations

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PdfBoxRuntime.registerContext(app)
        pdfOps = PdfDocumentOperations(app)
    }

    private fun createMultiPagePdf(
        name: String,
        pageCount: Int,
        pageWidth: Float = 612f,
        pageHeight: Float = 792f,
        rotations: List<Int>? = null,
        password: String? = null,
    ): File {
        val file = File.createTempFile(name, ".pdf")
        file.deleteOnExit()
        PDDocument().use { doc ->
            repeat(pageCount) { index ->
                val page = PDPage(PDRectangle(pageWidth, pageHeight))
                rotations?.getOrNull(index)?.let { page.rotation = it }
                doc.addPage(page)
            }
            if (!password.isNullOrEmpty()) {
                val policy = StandardProtectionPolicy("owner-$password", password, AccessPermission())
                policy.encryptionKeyLength = 128
                doc.protect(policy)
            }
            doc.save(file)
        }
        return file
    }

    private fun pdfDocModel(file: File, pageCount: Int): PdfDocument = PdfDocument(
        id = "doc-${file.name}",
        name = file.name,
        filePath = file.absolutePath,
        sizeBytes = file.length(),
        pageCount = pageCount,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    private class CountingFakeDocument(
        private val pages: List<PdfPageInfo>,
        private val onRender: ((Int, Int) -> Unit)? = null,
    ) : PdfNativeDocument {
        val renderCalls = AtomicInteger(0)
        val closed = AtomicBoolean(false)

        override fun getPageCount(): Int = pages.size

        override fun readPageInfo(index: Int): PdfPageInfo = pages[index]

        override fun renderPageBitmap(
            index: Int,
            bitmap: Bitmap,
            renderWidth: Int,
            renderHeight: Int,
            renderAnnot: Boolean,
            backgroundColor: Int,
        ) {
            val callNumber = renderCalls.incrementAndGet()
            onRender?.invoke(index, callNumber)
        }

        override fun close() {
            closed.set(true)
        }
    }

    private class RecordingBackend(
        private val docFactory: (File, String?) -> PdfNativeDocument,
    ) : PdfNativeBackend {
        val openCalls = AtomicInteger(0)
        val lastPassword = AtomicReference<String?>(null)

        override fun openDocument(file: File): PdfNativeDocument = openDocument(file, null)

        override fun openDocument(file: File, password: String?): PdfNativeDocument {
            openCalls.incrementAndGet()
            lastPassword.set(password)
            return docFactory(file, password)
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
            error("Not used in crop preview tests")
    }

    @Test
    fun cropDialog_steppingAcross10Pages_opensPdfOnceAndReusesCache() {
        val pdfFile = createMultiPagePdf("crop_ten_pages", pageCount = 10)
        val doc = pdfDocModel(pdfFile, pageCount = 10)
        val diskLoads = AtomicInteger(0)
        val previousHook = PdfBoxMemory.onLoadFile
        PdfBoxMemory.onLoadFile = { loadedFile, _ ->
            if (loadedFile.canonicalPath == pdfFile.canonicalPath) {
                diskLoads.incrementAndGet()
            }
        }

        var showDialog by mutableStateOf(true)
        try {
            composeRule.setContent {
                MattarTheme(darkTheme = true) {
                    if (showDialog) {
                        CropToolFullScreenDialog(
                            doc = doc,
                            onDismiss = { showDialog = false },
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithContentDescription("Page 1 preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("Initial open should load PDF once", 1, diskLoads.get())

            // Step through pages 2..10
            for (pageNumber in 2..10) {
                composeRule.onNodeWithContentDescription("Next page").performClick()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithContentDescription("Page $pageNumber preview")
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            assertEquals("Stepping through 10 pages must open PDF only once", 1, diskLoads.get())

            // Step back to page 9 (already cached in LRU)
            composeRule.onNodeWithContentDescription("Previous page").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithContentDescription("Page 9 preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("Revisiting cached page must not reload PDF", 1, diskLoads.get())

            // Dismissing dialog disposes cleanly without crashes
            showDialog = false
            composeRule.waitForIdle()
        } finally {
            PdfBoxMemory.onLoadFile = previousHook
        }
    }

    @Test
    fun cropDialog_withBorrowedActiveSession_zeroFileOpensAndLeavesSessionOpen() {
        val pdfFile = createMultiPagePdf("crop_borrowed_session", pageCount = 3)
        val doc = pdfDocModel(pdfFile, pageCount = 3)
        val pages = listOf(
            PdfPageInfo(0, 612f, 792f),
            PdfPageInfo(1, 595f, 842f),
            PdfPageInfo(2, 792f, 612f),
        )
        val fakeDoc = CountingFakeDocument(pages)
        val backend = RecordingBackend { _, _ -> fakeDoc }
        val borrowedSession = PdfDocumentSession(
            file = pdfFile,
            backend = backend,
            textBackend = null,
        )

        val diskLoads = AtomicInteger(0)
        val previousHook = PdfBoxMemory.onLoadFile
        PdfBoxMemory.onLoadFile = { _, _ -> diskLoads.incrementAndGet() }

        var showDialog by mutableStateOf(true)
        try {
            assertEquals(1, backend.openCalls.get())
            composeRule.setContent {
                MattarTheme(darkTheme = true) {
                    if (showDialog) {
                        CropToolFullScreenDialog(
                            doc = doc,
                            activeSession = borrowedSession,
                            onDismiss = { showDialog = false },
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithContentDescription("Page 1 preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("Borrowed session should not open PDF via PDFBox", 0, diskLoads.get())
            assertEquals("Borrowed session should not be reopened", 1, backend.openCalls.get())
            assertEquals(1, fakeDoc.renderCalls.get())

            // Step to page 2
            composeRule.onNodeWithContentDescription("Next page").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithContentDescription("Page 2 preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(2, fakeDoc.renderCalls.get())

            // Step back to page 1 -> served from LRU cache, no additional render call
            composeRule.onNodeWithContentDescription("Previous page").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithContentDescription("Page 1 preview").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("Revisiting page 1 must hit LRU cache without re-rendering", 2, fakeDoc.renderCalls.get())

            // Dismiss dialog -> borrowed session must stay open and bitmaps must remain unrecycled
            val cachedPage0 = renderCropPreviewFromSession(borrowedSession, 0)
            assertNotNull(cachedPage0)

            showDialog = false
            composeRule.waitForIdle()

            assertFalse("Borrowed editor session must NOT be closed on dialog dismiss", borrowedSession.isSessionClosed)
            assertFalse("Borrowed native document must NOT be closed on dialog dismiss", fakeDoc.closed.get())
            assertFalse("Session-owned bitmap must NOT be manually recycled", cachedPage0!!.bitmap.isRecycled)
            assertEquals(0, diskLoads.get())
        } finally {
            PdfBoxMemory.onLoadFile = previousHook
            borrowedSession.close()
        }
    }

    @Test
    fun renderCropPreviewFromSession_reusesCachedBitmapAndClosesCleanly() {
        val pdfFile = createMultiPagePdf("crop_lru_unit", pageCount = 3)
        val pages = listOf(
            PdfPageInfo(0, 612f, 792f),
            PdfPageInfo(1, 400f, 600f),
            PdfPageInfo(2, 842f, 595f),
        )
        val fakeDoc = CountingFakeDocument(pages)
        val backend = RecordingBackend { _, _ -> fakeDoc }
        val session = PdfDocumentSession(
            file = pdfFile,
            backend = backend,
            textBackend = null,
        )

        val first0 = renderCropPreviewFromSession(session, 0)
        val page1 = renderCropPreviewFromSession(session, 1)
        val second0 = renderCropPreviewFromSession(session, 0)

        assertNotNull(first0)
        assertNotNull(page1)
        assertNotNull(second0)
        assertSame("Repeated page visit should return cached bitmap instance", first0!!.bitmap, second0!!.bitmap)
        assertEquals(2, fakeDoc.renderCalls.get())
        assertEquals(612f, first0.widthPt, 0.01f)
        assertEquals(792f, first0.heightPt, 0.01f)
        assertEquals(400f, page1!!.widthPt, 0.01f)
        assertEquals(600f, page1.heightPt, 0.01f)

        session.close()
        assertTrue(session.isSessionClosed)
        assertTrue(fakeDoc.closed.get())
        assertEquals(0, session.cachedEntriesCount)
        assertFalse("Closing session must rely on GC rather than calling bitmap.recycle()", first0.bitmap.isRecycled)
    }

    @Test
    fun pdfDocumentSession_forwardsPasswordAndOpensEncryptedPdfViaFallback() {
        val encryptedFile = createMultiPagePdf("crop_encrypted", pageCount = 2, password = "secret-password")

        // 1. Verify password forwarding through PdfNativeBackend
        val fakeDoc = CountingFakeDocument(listOf(PdfPageInfo(0, 612f, 792f)))
        val recordingBackend = RecordingBackend { _, _ -> fakeDoc }
        PdfDocumentSession(
            file = encryptedFile,
            backend = recordingBackend,
            textBackend = null,
            password = "secret-password",
        ).use { session ->
            assertEquals("secret-password", recordingBackend.lastPassword.get())
            assertEquals(1, session.pageCount)
        }

        // 2. Verify real encrypted PDF opens once via openWithFallback and renders all pages
        val diskLoads = AtomicInteger(0)
        val previousHook = PdfBoxMemory.onLoadFile
        PdfBoxMemory.onLoadFile = { loadedFile, _ ->
            if (loadedFile.canonicalPath == encryptedFile.canonicalPath) {
                diskLoads.incrementAndGet()
            }
        }
        try {
            PdfDocumentSession.openWithFallback(
                context = app,
                file = encryptedFile,
                password = "secret-password",
            ).use { session ->
                assertEquals(2, session.pageCount)
                val p0 = renderCropPreviewFromSession(session, 0)
                val p1 = renderCropPreviewFromSession(session, 1)
                val p0Cached = renderCropPreviewFromSession(session, 0)
                assertNotNull(p0)
                assertNotNull(p1)
                assertSame(p0!!.bitmap, p0Cached!!.bitmap)
                assertFalse(p0.bitmap.isRecycled)
                assertFalse(p1!!.bitmap.isRecycled)
            }
            assertEquals("Encrypted PDF should be decrypted and opened only once", 1, diskLoads.get())

            // 3. Wrong password fails cleanly instead of silently returning corrupt pages
            try {
                PdfDocumentSession.openWithFallback(
                    context = app,
                    file = encryptedFile,
                    password = "wrong-password",
                ).close()
                fail("Expected opening encrypted PDF with wrong password to throw")
            } catch (_: Throwable) {
                // Expected
            }
        } finally {
            PdfBoxMemory.onLoadFile = previousHook
        }
    }

    @Test
    fun pdfBoxFallbackSession_preservesRotatedPageDimensionsMatchingAdvancedEngine() {
        val rotatedFile = createMultiPagePdf(
            name = "crop_rotated",
            pageCount = 4,
            pageWidth = 400f,
            pageHeight = 700f,
            rotations = listOf(0, 90, 180, 270),
        )

        PdfDocumentSession.openWithFallback(
            context = app,
            file = rotatedFile,
            password = null,
        ).use { session ->
            assertEquals(4, session.pageCount)
            for (pageIndex in 0 until 4) {
                val sessionPreview = renderCropPreviewFromSession(session, pageIndex)
                val directPreview = pdfOps.renderPagePreview(rotatedFile, pageIndex, CROP_PREVIEW_SCALE)
                assertNotNull("Session preview missing for page $pageIndex", sessionPreview)
                assertNotNull("Direct preview missing for page $pageIndex", directPreview)
                assertEquals(
                    "widthPt mismatch on page $pageIndex",
                    directPreview!!.widthPt,
                    sessionPreview!!.widthPt,
                    0.01f,
                )
                assertEquals(
                    "heightPt mismatch on page $pageIndex",
                    directPreview.heightPt,
                    sessionPreview.heightPt,
                    0.01f,
                )
                directPreview.bitmap.recycle()
            }
        }
    }

    @Test
    fun cropDialog_retryAfterTransientRenderFailure_recoversCleanly() {
        val pdfFile = createMultiPagePdf("crop_retry", pageCount = 1)
        val doc = pdfDocModel(pdfFile, pageCount = 1)
        val fakeDoc = CountingFakeDocument(
            pages = listOf(PdfPageInfo(0, 612f, 792f)),
            onRender = { _, callNumber ->
                if (callNumber == 1) {
                    throw IllegalStateException("Transient render failure")
                }
            },
        )
        val session = PdfDocumentSession(
            file = pdfFile,
            backend = RecordingBackend { _, _ -> fakeDoc },
            textBackend = null,
        )

        try {
            composeRule.setContent {
                MattarTheme(darkTheme = true) {
                    CropToolFullScreenDialog(
                        doc = doc,
                        activeSession = session,
                        onDismiss = {},
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag("crop_preview_error").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag("crop_page_stage").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("crop_page_stage").assertIsDisplayed()
            assertEquals(2, fakeDoc.renderCalls.get())
        } finally {
            session.close()
        }
    }
}
