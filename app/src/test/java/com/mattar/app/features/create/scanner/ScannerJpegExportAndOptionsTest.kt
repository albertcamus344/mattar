package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.data.ScannedPagePayload
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.create.ScanExportOptionsDialog
import com.mattar.app.model.UserProfilePreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ScannerJpegExportAndOptionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun userProfilePreferencesPersistsScanExportFormatAndDefaultsToPdf() {
        val defaultProfile = UserProfilePreferences()
        assertEquals(ScanExportFormat.PDF, defaultProfile.resolveScanExportOptions().format)

        val updated = defaultProfile.withScanExportDefaults(
            ScanExportOptions(
                quality = ScanPdfQuality.HIGH,
                format = ScanExportFormat.JPEG,
            ),
        )
        assertEquals(ScanExportFormat.JPEG, updated.resolveScanExportOptions().format)
        assertEquals(ScanPdfQuality.HIGH, updated.resolveScanExportOptions().quality)
    }

    @Test
    fun scanExportOptionsDialogHidesPdfOnlyOptionsWhenJpegSelected() {
        var confirmed: ScanExportOptions? = null
        composeRule.setContent {
            MattarTheme {
                ScanExportOptionsDialog(
                    options = ScanExportOptions(format = ScanExportFormat.PDF),
                    onDismiss = {},
                    onConfirm = { confirmed = it },
                )
            }
        }

        composeRule.onNodeWithText("Export settings").assertIsDisplayed()
        composeRule.onNodeWithText("Page size").assertIsDisplayed()
        composeRule.onNodeWithText("Searchable PDF").assertIsDisplayed()

        composeRule.onNodeWithText("JPEG Images").performClick()
        composeRule.onNodeWithText("Page size").assertDoesNotExist()
        composeRule.onNodeWithText("Searchable PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Quality").assertIsDisplayed()

        composeRule.onNodeWithText("Apply").performClick()
        assertEquals(ScanExportFormat.JPEG, confirmed?.format)
    }

    @Test
    fun jpegExporterStreamsPagesRespectsOwnershipAndPreflightsStorage() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val outDir = File(ctx.cacheDir, "test_jpeg_export_${System.nanoTime()}").apply { mkdirs() }
        val ownedBmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val sharedBmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        val progressUpdates = mutableListOf<ScanExportProgress>()

        try {
            assertEquals("Receipt.jpg", ScannerJpegExporter.buildFileName("Receipt.pdf", 0, 1))
            assertEquals("Receipt_page_2.jpg", ScannerJpegExporter.buildFileName("Receipt.pdf", 1, 3))

            val source = object : ScannedPageSource {
                override val pageCount: Int = 2

                override fun renderPage(index: Int): ScannedPagePayload = if (index == 0) {
                    ScannedPagePayload(bitmap = ownedBmp, recycleAfterEmbed = true)
                } else {
                    ScannedPagePayload(bitmap = sharedBmp, recycleAfterEmbed = false)
                }

                override fun close() = Unit
            }

            val result = ScannerJpegExporter.exportPagesToTempJpegFiles(
                targetDir = outDir,
                source = source,
                baseName = "Invoice.pdf",
                quality = ScanPdfQuality.STANDARD,
                onProgress = { progressUpdates.add(it) },
            )
            assertTrue(result.isSuccess)
            val files = result.getOrThrow()
            assertEquals(2, files.size)
            assertEquals("Invoice_page_1.jpg", files[0].name)
            assertEquals("Invoice_page_2.jpg", files[1].name)
            assertTrue(files.all { it.exists() && it.length() > 0L })
            assertTrue("Owned bitmap must be recycled", ownedBmp.isRecycled)
            assertFalse("Non-owned bitmap must not be recycled", sharedBmp.isRecycled)
            assertTrue(progressUpdates.isNotEmpty())

            // Insufficient storage preflight fails cleanly.
            val lowStorageResult = ScannerJpegExporter.exportPagesToTempJpegFiles(
                targetDir = outDir,
                source = source,
                baseName = "Invoice.pdf",
                usableBytesOverride = 128L,
            )
            assertTrue(lowStorageResult.exceptionOrNull() is ScannerJpegExporter.InsufficientStorageException)
        } finally {
            if (!ownedBmp.isRecycled) ownedBmp.recycle()
            if (!sharedBmp.isRecycled) sharedBmp.recycle()
            outDir.deleteRecursively()
        }
    }
}
