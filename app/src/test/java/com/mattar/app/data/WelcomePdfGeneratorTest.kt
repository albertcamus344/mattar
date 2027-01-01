package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.tools.ToolsCatalog
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WelcomePdfGeneratorTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun write_preservesRustBridgePrefixAndAlignsViewerControlsCopy() {
        val tempDir = Files.createTempDirectory("welcome_pdf_generator_test").toFile()
        val outFile = File(tempDir, WelcomePdfGenerator.FILE_NAME)
        val scratchDir = File(tempDir, "scratch").apply { mkdirs() }
        try {
            val pageCount = WelcomePdfGenerator.write(context, outFile, scratchDir)
            assertEquals(WelcomePdfGenerator.PAGE_COUNT, pageCount)
            assertTrue("Generated Welcome.pdf should exist", outFile.exists() && outFile.length() > 0L)

            PDDocument.load(outFile).use { doc ->
                assertEquals(WelcomePdfGenerator.PAGE_COUNT, doc.numberOfPages)
                val page1Text = PDFTextStripper().apply {
                    startPage = 1
                    endPage = 1
                }.getText(doc)
                val normalizedPage1 = page1Text.replace(Regex("\\s+"), " ")

                assertTrue(
                    "Line 1 prefix expected by RustPdfBridgeTest must be preserved",
                    normalizedPage1.contains("Open a PDF from your device, scan paper pages, or create a new document."),
                )
                assertTrue(
                    "Line 2 must describe the bottom-right split button for Edit, Annotate, or Sign and Pages from title/menu",
                    normalizedPage1.contains("bottom-right split button") &&
                        normalizedPage1.contains("Edit, Annotate, or Sign") &&
                        normalizedPage1.contains("title or menu for Pages"),
                )
                assertFalse(
                    "Stale bottom mode-switcher copy should be removed",
                    normalizedPage1.contains("Switch modes at the bottom"),
                )
                assertTrue(
                    "Edit walkthrough must clearly distinguish Select vs Add text",
                    normalizedPage1.contains("keep Select active") &&
                        normalizedPage1.contains("Add text"),
                )

                val allPagesText = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
                listOf(
                    "DPI presets",
                    "ML Kit",
                    "Bates numbering",
                    "PKCS#12",
                    "strips internet permissions",
                ).forEach { jargon ->
                    assertFalse(
                        "Welcome.pdf must not expose internal jargon \"$jargon\"",
                        allPagesText.contains(jargon, ignoreCase = true),
                    )
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun toolsCatalogAndRustBridgeMessages_usePlainLanguage() {
        val digitalSign = ToolsCatalog.find("digital_sign")
        val digitalSignSubtitle = digitalSign?.let { context.getString(it.subtitleRes) }
        assertEquals("Certify with a certificate file or device key", digitalSignSubtitle)
        assertFalse(digitalSignSubtitle.orEmpty().contains("PKCS#12", ignoreCase = true))

        assertFalse(RustPdfEditingBackend.TEXT_BLOCK_UNAVAILABLE_MESSAGE.contains("page stream", ignoreCase = true))
        assertFalse(RustPdfEditingBackend.TEXT_BLOCK_UNAVAILABLE_MESSAGE.contains("Text node", ignoreCase = true))
        assertFalse(RustPdfEditingBackend.RESIZE_OVERLAP_MESSAGE.contains("adjacent line", ignoreCase = true))
        assertFalse(RustPdfEditingBackend.VERTICAL_SPACE_COLLISION_MESSAGE.contains("—"))
    }
}
