package com.mattar.app.pipelines

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.data.SharedImageImportStaging
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.tools.ImagePdfToolboxSheetContent
import com.mattar.app.pdf.PdfBoxRuntime
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class FormatConverterImagePdfControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun createStagedJpeg(
        name: String,
        width: Int,
        height: Int,
    ): File {
        val ctx = RuntimeEnvironment.getApplication()
        val batchDir = File(SharedImageImportStaging.stagingRoot(ctx), "test_pdf_controls").apply { mkdirs() }
        val file = File(batchDir, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(40, 120, 200))
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        bmp.recycle()
        return file
    }

    @Test
    fun createPdfFromStagedImageAppliesRotationOrientationAndQuality() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        PdfBoxRuntime.ensureInitialized(ctx)
        val converter = FormatConverter(ctx)
        val landscapeImg = createStagedJpeg("landscape.jpg", width = 400, height = 200)
        val outsideFile = File(ctx.cacheDir, "unallowed_outside.jpg").apply {
            landscapeImg.copyTo(this, overwrite = true)
        }
        val rotatedPdf = File(ctx.cacheDir, "test_rotated_fit.pdf")
        val autoLandscapePdf = File(ctx.cacheDir, "test_auto_a4.pdf")
        val forcedPortraitPdf = File(ctx.cacheDir, "test_portrait_a4.pdf")
        val rejectedPdf = File(ctx.cacheDir, "test_rejected.pdf")

        try {
            // 1. Arbitrary file:// outside staging is rejected.
            val rejected = converter.createPdfFromImageUris(
                imageUris = listOf(Uri.fromFile(outsideFile)),
                outputFile = rejectedPdf,
            )
            assertTrue(rejected.isFailure)

            // 2. 90-degree rotation on 400x200 landscape image with FIT_IMAGE produces taller-than-wide page.
            val rotatedResult = converter.createPdfFromImageUris(
                imageUris = listOf(Uri.fromFile(landscapeImg)),
                outputFile = rotatedPdf,
                pageSize = null,
                marginPt = 0f,
                rotationsByIndex = listOf(90),
                quality = ImagePdfQuality.STANDARD,
            )
            assertTrue(rotatedResult.isSuccess)
            PDDocument.load(rotatedPdf).use { doc ->
                assertEquals(1, doc.numberOfPages)
                val box = doc.getPage(0).mediaBox
                assertTrue("Expected rotated page height (${box.height}) > width (${box.width})", box.height > box.width)
            }

            // 3. Auto orientation on A4 with landscape image produces landscape A4 page.
            val autoResult = converter.createPdfFromImageUris(
                imageUris = listOf(Uri.fromFile(landscapeImg)),
                outputFile = autoLandscapePdf,
                pageSize = PDRectangle.A4,
                orientation = ImagePdfOrientation.AUTO,
                quality = ImagePdfQuality.ORIGINAL,
            )
            assertTrue(autoResult.isSuccess)
            PDDocument.load(autoLandscapePdf).use { doc ->
                val box = doc.getPage(0).mediaBox
                assertTrue("Expected Auto landscape width > height", box.width > box.height)
            }

            // 4. Portrait orientation forces portrait A4 even for landscape image.
            val portraitResult = converter.createPdfFromImageUris(
                imageUris = listOf(Uri.fromFile(landscapeImg)),
                outputFile = forcedPortraitPdf,
                pageSize = PDRectangle.A4,
                orientation = ImagePdfOrientation.PORTRAIT,
                quality = ImagePdfQuality.COMPACT,
            )
            assertTrue(portraitResult.isSuccess)
            PDDocument.load(forcedPortraitPdf).use { doc ->
                val box = doc.getPage(0).mediaBox
                assertTrue("Expected forced Portrait height > width", box.height > box.width)
            }
        } finally {
            landscapeImg.parentFile?.deleteRecursively()
            outsideFile.delete()
            rotatedPdf.delete()
            autoLandscapePdf.delete()
            forcedPortraitPdf.delete()
            rejectedPdf.delete()
        }
    }

    @Test
    fun imagePdfSheetThreadsRotationOrientationQualityAndHidesOrientationForFitImage() {
        var capturedRotations: List<Int>? = null
        var capturedOrientation: ImagePdfOrientation? = null
        var capturedQuality: ImagePdfQuality? = null
        val sampleUri = Uri.parse("content://com.example.photos/item_1.jpg")

        composeRule.setContent {
            MattarTheme {
                ImagePdfToolboxSheetContent(
                    initialUris = listOf(sampleUri),
                    onDismiss = {},
                    onCreatePdfFromImagesConfigured = { _, _, _, _, rotations, orientation, quality ->
                        capturedRotations = rotations
                        capturedOrientation = orientation
                        capturedQuality = quality
                    },
                )
            }
        }

        // Page orientation visible by default (A4).
        composeRule.onNodeWithText("Page orientation").assertIsDisplayed()

        // Selecting Fit image hides Page orientation.
        composeRule.onNodeWithText("Fit image").performClick()
        composeRule.onNodeWithText("Page orientation").assertDoesNotExist()

        // Switch back to A4 and select Landscape + Compact + rotate once (90 degrees).
        composeRule.onNodeWithText("A4").performClick()
        composeRule.onNodeWithText("Landscape").performClick()
        composeRule.onNodeWithText("Compact").performClick()
        composeRule.onNodeWithContentDescription("Rotate image 1 90 degrees clockwise").performClick()
        composeRule.onNodeWithText("Create PDF (1 page)").performClick()

        assertEquals(listOf(90), capturedRotations)
        assertEquals(ImagePdfOrientation.LANDSCAPE, capturedOrientation)
        assertEquals(ImagePdfQuality.COMPACT, capturedQuality)
    }
}
