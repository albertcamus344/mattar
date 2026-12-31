package com.mattar.app

import android.graphics.Bitmap
import android.graphics.RectF
import com.mattar.app.features.viewer.computeSignatureFieldPlacementRect
import com.mattar.app.features.viewer.orderedAcroFormFields
import com.mattar.app.features.viewer.resolveRadioToggleValue
import com.mattar.app.features.viewer.shouldAutoZoomForFormField
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.TileKey
import com.mattar.app.pdf.TiledPageBitmapCache
import com.mattar.app.pdf.TiledPageLayout
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AcroFormsAndTiledRenderingTest {
    @Test
    fun orderedAcroFormFields_sortsByPageThenYThenX_andExcludesReadOnlyButtonsAndSignatures() {
        val fields = listOf(
            AcroFormFieldInfo("sig", "Signature", "Sig", "", pageIndex = 0, x = 10f, y = 10f, fieldKind = AcroFormFieldKind.SIGNATURE),
            AcroFormFieldInfo("btn", "Submit", "PushButton", "", pageIndex = 0, x = 10f, y = 20f, fieldKind = AcroFormFieldKind.BUTTON),
            AcroFormFieldInfo("ro", "Locked", "Text", "x", isReadOnly = true, pageIndex = 0, x = 10f, y = 30f),
            AcroFormFieldInfo("p1_top", "Page1", "Text", "", pageIndex = 1, x = 50f, y = 100f),
            AcroFormFieldInfo("p0_right", "Right", "Text", "", pageIndex = 0, x = 200f, y = 100f),
            AcroFormFieldInfo("p0_left", "Left", "Text", "", pageIndex = 0, x = 40f, y = 100f),
            AcroFormFieldInfo("p0_bottom", "Bottom", "CheckBox", "Off", pageIndex = 0, x = 40f, y = 300f),
        )

        val ordered = orderedAcroFormFields(fields)
        assertEquals(
            listOf("p0_left", "p0_right", "p0_bottom", "p1_top"),
            ordered.map { it.fullyQualifiedName },
        )
    }

    @Test
    fun resolveRadioToggleValue_respectsExportOptionAndOffToggle() {
        val unselected = AcroFormFieldInfo(
            fullyQualifiedName = "group.optA",
            partialName = "Option A",
            fieldType = "RadioButton",
            value = "Off",
            options = listOf("ChoiceA"),
            fieldKind = AcroFormFieldKind.RADIO,
        )
        assertEquals("ChoiceA", resolveRadioToggleValue(unselected))

        val selected = unselected.copy(value = "ChoiceA")
        assertEquals("Off", resolveRadioToggleValue(selected))
    }

    @Test
    fun shouldAutoZoomForFormField_triggersOnlyForSmallFieldsBelowThreshold() {
        assertTrue(shouldAutoZoomForFormField(fieldHeightDp = 16f, currentZoom = 1.0f))
        assertTrue(shouldAutoZoomForFormField(fieldHeightDp = 18f, currentZoom = 1.5f))
        assertFalse(shouldAutoZoomForFormField(fieldHeightDp = 18f, currentZoom = 2.5f))
        assertFalse(shouldAutoZoomForFormField(fieldHeightDp = 32f, currentZoom = 1.0f))
    }

    @Test
    fun tiledPageLayout_quantizeZoomBucket_andComputeVisibleTileSpecs_upTo8x() {
        assertEquals(1, TiledPageLayout.quantizeZoomBucket(1.0f))
        assertEquals(2, TiledPageLayout.quantizeZoomBucket(2.0f))
        assertEquals(4, TiledPageLayout.quantizeZoomBucket(4.2f))
        assertEquals(8, TiledPageLayout.quantizeZoomBucket(8.0f))

        // Below 1.5x threshold -> no tiles requested
        val lowZoom = TiledPageLayout.computeVisibleTileSpecs(
            pageIndex = 0,
            docVersion = 1,
            zoom = 1.25f,
            basePageWidthPx = 1000,
            basePageHeightPx = 1400,
            visibleNormRect = RectF(0f, 0f, 1f, 1f),
        )
        assertTrue(lowZoom.isEmpty())

        // At 8x zoom -> bounded subset of tiles covering visible viewport, capped at MAX_VISIBLE_TILES_PER_PAGE
        val highZoom = TiledPageLayout.computeVisibleTileSpecs(
            pageIndex = 0,
            docVersion = 3,
            zoom = 8.0f,
            basePageWidthPx = 1000,
            basePageHeightPx = 1400,
            visibleNormRect = RectF(0.25f, 0.25f, 0.50f, 0.50f),
        )
        assertTrue(highZoom.isNotEmpty())
        assertTrue(highZoom.size <= TiledPageLayout.MAX_VISIBLE_TILES_PER_PAGE)
        highZoom.forEach { spec ->
            assertEquals(0, spec.key.pageIndex)
            assertEquals(3, spec.key.docVersion)
            assertTrue(spec.widthPx in 1..TiledPageLayout.TILE_SIZE_PX)
            assertTrue(spec.heightPx in 1..TiledPageLayout.TILE_SIZE_PX)
            assertTrue(spec.normLeft >= 0f && spec.normRight <= 1.0001f)
            assertTrue(spec.normTop >= 0f && spec.normBottom <= 1.0001f)
        }
    }

    @Test
    fun tiledPageBitmapCache_enforcesByteBudgetAndVersionEviction() {
        // Each 64x64 ARGB_8888 bitmap is ~16,384 bytes
        val oneTileBytes = 64L * 64L * 4L
        val cache = TiledPageBitmapCache(maxBytes = oneTileBytes * 2L)

        val k1 = TileKey(pageIndex = 0, docVersion = 1, zoomBucket = 2, col = 0, row = 0)
        val k2 = TileKey(pageIndex = 0, docVersion = 1, zoomBucket = 2, col = 1, row = 0)
        val k3 = TileKey(pageIndex = 0, docVersion = 1, zoomBucket = 2, col = 0, row = 1)
        val kV2 = TileKey(pageIndex = 0, docVersion = 2, zoomBucket = 2, col = 0, row = 0)

        cache.put(k1, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        cache.put(k2, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        assertEquals(2, cache.size())

        // Adding k3 should evict LRU (k1)
        cache.put(k3, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        assertNull(cache.get(k1))
        assertNotNull(cache.get(k2))
        assertNotNull(cache.get(k3))
        assertTrue(cache.totalBytes() <= oneTileBytes * 2L)

        // Evicting version mismatch drops v1 entries while keeping v2
        cache.put(kV2, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        cache.evictVersionMismatch(activeDocVersion = 2)
        assertNull(cache.get(k2))
        assertNull(cache.get(k3))
        assertNotNull(cache.get(kV2))
    }

    @Test
    fun signatureField_isDetected_rectFitsAspectRatio_andFillAcroFormFieldRejectsSignature() {
        val sigField = AcroFormFieldInfo(
            fullyQualifiedName = "ApplicantSig",
            partialName = "Applicant Signature",
            fieldType = "PDSignatureField",
            value = "",
            pageIndex = 0,
            x = 100f,
            y = 500f,
            width = 200f,
            height = 60f,
            fieldKind = AcroFormFieldKind.SIGNATURE,
        )
        assertTrue(sigField.isSignature)

        // Wide signature bitmap (400x100, aspect 4:1) fits inside 200x60 field preserving aspect ratio
        val fitted = computeSignatureFieldPlacementRect(sigField, bitmapWidth = 400, bitmapHeight = 100)
        assertTrue(fitted.left >= sigField.x)
        assertTrue(fitted.top >= sigField.y)
        assertTrue(fitted.right <= sigField.x + sigField.width + 0.01f)
        assertTrue(fitted.bottom <= sigField.y + sigField.height + 0.01f)
        assertEquals(4f, fitted.width() / fitted.height(), 0.05f)

        // Degenerate zero-size signature field falls back to sensible non-empty bounds
        val degenerate = sigField.copy(width = 0f, height = 0f)
        val fallback = computeSignatureFieldPlacementRect(degenerate, bitmapWidth = 300, bitmapHeight = 100)
        assertTrue(fallback.width() >= 100f)
        assertTrue(fallback.height() >= 32f)
        assertTrue(fallback.left >= 0f && fallback.top >= 0f)

        // PdfDocumentOperations.fillAcroFormField must refuse to write text values into PDSignatureField
        val tempPdf = File.createTempFile("sig_field_test_", ".pdf")
        try {
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                val form = PDAcroForm(doc)
                doc.documentCatalog.acroForm = form
                val pdSig = PDSignatureField(form).apply {
                    partialName = "ApplicantSig"
                }
                pdSig.widgets.first().apply {
                    rectangle = PDRectangle(100f, 100f, 200f, 60f)
                    this.page = page
                    page.annotations.add(this)
                }
                form.fields.add(pdSig)
                doc.save(tempPdf)
            }
            val pdfOps = PdfDocumentOperations(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            assertFalse(pdfOps.fillAcroFormField(tempPdf, "ApplicantSig", "Typed Name"))
        } finally {
            tempPdf.delete()
        }
    }
}
