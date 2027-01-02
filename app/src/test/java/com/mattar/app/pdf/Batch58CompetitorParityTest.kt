package com.mattar.app.pdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.viewer.CommentEntry
import com.mattar.app.features.viewer.PageHitTarget
import com.mattar.app.features.viewer.PendingFormMarkDraft
import com.mattar.app.features.viewer.collectPageHitStack
import com.mattar.app.features.viewer.commentEntryMatchesQuery
import com.mattar.app.features.viewer.formatAnnotationsExport
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.TextAlignment
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Batch58CompetitorParityTest {
    private lateinit var context: Context
    private lateinit var ops: PdfDocumentOperations

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        ops = PdfDocumentOperations(context)
    }

    private fun createBlankPdf(rotation: Int = 0): File {
        val file = File.createTempFile("batch58_test_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            page.rotation = rotation
            doc.addPage(page)
            doc.save(file)
        }
        return file
    }

    private fun extractPageText(file: File, zeroBasedPage: Int = 0): String =
        PDDocument.load(file).use { doc ->
            PDFTextStripper().apply {
                startPage = zeroBasedPage + 1
                endPage = zeroBasedPage + 1
            }.getText(doc).trim()
        }

    // ---------------------------------------------------------------------------------------------
    // Task 1: Full PDF FreeText Annotation Tool & Styling
    // ---------------------------------------------------------------------------------------------

    @Test
    fun freeText_addExtractUpdateDelete_roundTripsAllStylingAndRotation() {
        val file = createBlankPdf(rotation = 90)
        val initial = PdfFreeTextAnnotation(
            id = "ft-1",
            pageIndex = 0,
            x = 72f,
            y = 100f,
            width = 180f,
            height = 64f,
            contents = "Quarterly review\nLine two",
            textColor = 0xFF1D4ED8.toInt(),
            fontSize = 16f,
            fontFamily = "Times",
            alignment = TextAlignment.Center,
            fillColor = 0xFFFFF8E1.toInt(),
            borderColor = 0xFFDC2626.toInt(),
            borderWidth = 2f,
            opacity = 0.75f,
        )

        assertTrue(ops.addFreeTextAnnotation(file, initial))

        // Verify page content stream was NOT mutated (FreeText stays a true /FreeText annotation until Flatten)
        assertEquals("", extractPageText(file))

        val extracted = ops.extractFreeTextAnnotations(file)
        assertEquals(1, extracted.size)
        val loaded = extracted.first()
        assertEquals("ft-1", loaded.id)
        assertEquals("Quarterly review\nLine two", loaded.contents)
        assertEquals(0xFF1D4ED8.toInt(), loaded.textColor)
        assertEquals(16f, loaded.fontSize, 0.25f)
        assertEquals("Times", loaded.fontFamily)
        assertEquals(TextAlignment.Center, loaded.alignment)
        assertEquals(0xFFFFF8E1.toInt(), loaded.fillColor)
        assertEquals(0xFFDC2626.toInt(), loaded.borderColor)
        assertEquals(2f, loaded.borderWidth, 0.25f)
        assertEquals(0.75f, loaded.opacity, 0.05f)
        assertEquals(72f, loaded.x, 1.5f)
        assertEquals(100f, loaded.y, 1.5f)
        assertEquals(180f, loaded.width, 1.5f)
        assertEquals(64f, loaded.height, 1.5f)

        // Update styling & contents
        val updated = loaded.copy(
            contents = "Updated callout",
            fontFamily = "Courier",
            alignment = TextAlignment.Right,
            fillColor = null,
            borderColor = null,
            opacity = 0.9f,
        )
        assertTrue(ops.updateFreeTextAnnotation(file, updated))
        val afterUpdate = ops.extractFreeTextAnnotations(file).single()
        assertEquals("Updated callout", afterUpdate.contents)
        assertEquals("Courier", afterUpdate.fontFamily)
        assertEquals(TextAlignment.Right, afterUpdate.alignment)
        assertNull(afterUpdate.fillColor)
        assertNull(afterUpdate.borderColor)
        assertEquals(0.9f, afterUpdate.opacity, 0.05f)

        // Delete
        assertTrue(ops.deleteFreeTextAnnotation(file, 0, "ft-1"))
        assertTrue(ops.extractFreeTextAnnotations(file).isEmpty())
    }

    @Test
    fun freeText_flattenBakesAppearanceAndSynthesizesMissingAp() {
        val file = createBlankPdf()
        assertTrue(
            ops.addFreeTextAnnotation(
                file,
                PdfFreeTextAnnotation(
                    id = "ft-with-ap",
                    pageIndex = 0,
                    x = 50f,
                    y = 80f,
                    width = 200f,
                    height = 48f,
                    contents = "Mattar FreeText",
                ),
            ),
        )

        // Inject a synthetic third-party /FreeText annotation without an /AP dictionary
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(0)
            val thirdParty = PDAnnotationMarkup()
            thirdParty.cosObject.setName(COSName.SUBTYPE, "FreeText")
            thirdParty.rectangle = PDRectangle(50f, 500f, 220f, 40f)
            thirdParty.contents = "ThirdParty Callout"
            thirdParty.cosObject.setString(COSName.DA, "0 0 0 rg /Helv 14 Tf")
            page.annotations.add(thirdParty)
            doc.save(file)
        }

        val flattenResult = ops.flattenDocumentDetailed(file)
        assertTrue(flattenResult.success)
        assertTrue(ops.extractFreeTextAnnotations(file).isEmpty())

        val bakedText = extractPageText(file)
        assertTrue("Expected Mattar FreeText in flattened text, got: $bakedText", bakedText.contains("Mattar FreeText"))
        assertTrue("Expected ThirdParty Callout in flattened text, got: $bakedText", bakedText.contains("ThirdParty Callout"))
    }

    @Test
    fun freeText_hitTestingAndCommentsExport() {
        val ft = PdfFreeTextAnnotation(
            id = "ft-hit",
            pageIndex = 0,
            x = 100f,
            y = 120f,
            width = 160f,
            height = 50f,
            contents = "Budget approved",
        )
        val hits = collectPageHitStack(
            ptX = 140f,
            ptY = 140f,
            minHitSizePt = 12f,
            mode = EditorMode.Annotate,
            editTool = EditTool.Select,
            annotateTool = AnnotateTool.Select,
            hasNewTextDraft = false,
            freeTexts = listOf(ft),
        )
        assertTrue(hits.any { it is PageHitTarget.FreeText && it.freeText.id == "ft-hit" })

        val entry = CommentEntry.FreeText(ft)
        assertTrue(commentEntryMatchesQuery(entry, "budget"))
        assertFalse(commentEntryMatchesQuery(entry, "unrelated"))

        val exported = formatAnnotationsExport(
            resources = context.resources,
            documentName = "Report.pdf",
            freeTexts = listOf(ft),
        )
        val expectedLabel = context.getString(com.mattar.app.R.string.viewer_comments_export_label_freetext)
        assertTrue(exported.contains(expectedLabel))
        assertTrue(exported.contains("Budget approved"))
    }

    // ---------------------------------------------------------------------------------------------
    // Task 2: Movable Fill & Sign Form Marks in Interactive Draft & Tracked Sign Overlay
    // ---------------------------------------------------------------------------------------------

    @Test
    fun pendingFormMarkDraft_clampedToPage_respectsBoundsAndSizeRange() {
        val pageW = 595f
        val pageH = 842f
        val markTypes = listOf("check", "cross", "dot", "circle", "line", "date")
        for (markType in markTypes) {
            val oversized = PendingFormMarkDraft(
                pageIndex = 0,
                markType = markType,
                text = if (markType == "date") "2027-01-01" else "",
                xPt = 900f,
                yPt = -50f,
                sizePt = 90f,
            ).clampedToPage(pageW, pageH)
            assertEquals(48f, oversized.sizePt, 0.01f)
            val bounds = oversized.boundsPt()
            assertTrue("Left ${bounds.left} < 0 for $markType", bounds.left >= 0f)
            assertTrue("Top ${bounds.top} < 0 for $markType", bounds.top >= 0f)
            assertTrue("Right ${bounds.right} > $pageW for $markType", bounds.right <= pageW)
            assertTrue("Bottom ${bounds.bottom} > $pageH for $markType", bounds.bottom <= pageH)

            val tiny = PendingFormMarkDraft(
                pageIndex = 0,
                markType = markType,
                text = if (markType == "date") "2027-01-01" else "",
                xPt = -20f,
                yPt = 1000f,
                sizePt = 2f,
            ).clampedToPage(pageW, pageH)
            assertEquals(8f, tiny.sizePt, 0.01f)
        }
    }

    @Test
    fun trackedFormMark_addExtractUpdateDelete_preservesOtherMarksAndContent() {
        val file = createBlankPdf()
        val added1 = ops.addTrackedFormMark(
            file = file,
            pageIndex = 0,
            markType = "check",
            text = "",
            x = 80f,
            y = 120f,
            fontSize = 18f,
            color = 0xFF1A1A1E.toInt(),
        )
        assertNotNull(added1)
        val id1 = added1!!.id

        val added2 = ops.addTrackedFormMark(
            file = file,
            pageIndex = 0,
            markType = "date",
            text = "2027-01-01",
            x = 220f,
            y = 300f,
            fontSize = 14f,
            color = 0xFF1D4ED8.toInt(),
        )
        assertNotNull(added2)
        val id2 = added2!!.id

        val extracted = ops.extractTrackedFormMarks(file)
        assertEquals(2, extracted.size)
        val first = extracted.first { it.id == id1 }
        val second = extracted.first { it.id == id2 }
        assertEquals("check", first.markType)
        assertEquals(80f, first.x, 0.5f)
        assertEquals(120f, first.y, 0.5f)
        assertEquals(18f, first.fontSize, 0.5f)
        assertEquals("date", second.markType)
        assertEquals("2027-01-01", second.text)

        // Move and resize the first mark without affecting the newer second mark
        val (newW, newH) = PdfDocumentOperations.computeFormMarkBoundsPt("check", "", 28f)
        assertTrue(
            ops.updateTrackedFormMark(
                file,
                first.copy(x = 150f, y = 210f, width = newW, height = newH, fontSize = 28f),
            ),
        )
        val afterUpdate = ops.extractTrackedFormMarks(file)
        assertEquals(2, afterUpdate.size)
        val firstUpdated = afterUpdate.first { it.id == id1 }
        assertEquals(150f, firstUpdated.x, 0.5f)
        assertEquals(210f, firstUpdated.y, 0.5f)
        assertEquals(28f, firstUpdated.fontSize, 0.5f)
        val secondStillIntact = afterUpdate.first { it.id == id2 }
        assertEquals(220f, secondStillIntact.x, 0.5f)
        assertEquals(300f, secondStillIntact.y, 0.5f)

        // Selectively delete the first mark; the newer second mark must remain intact
        assertTrue(ops.deleteTrackedFormMark(file, 0, id1))
        val afterDelete = ops.extractTrackedFormMarks(file)
        assertEquals(1, afterDelete.size)
        assertEquals(id2, afterDelete.single().id)
    }

    // ---------------------------------------------------------------------------------------------
    // Task 3: Contextual Style Popover for Placed Annotations & Shape Fill
    // ---------------------------------------------------------------------------------------------

    @Test
    fun shapeAnnotation_fillColorAndOpacity_roundTripsAndUpdates() {
        val file = createBlankPdf()
        val shape = PdfShapeAnnotation(
            id = "shape-fill-1",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 60f,
            y = 90f,
            width = 180f,
            height = 100f,
            strokeColor = 0xFFDC2626.toInt(),
            fillColor = 0xFF1D4ED8.toInt(),
            strokeWidth = 3f,
            opacity = 0.45f,
        )
        assertTrue(ops.addShapeAnnotation(file, shape))

        val loaded = ops.extractShapeAnnotations(file).single()
        assertEquals("shape-fill-1", loaded.id)
        assertEquals(0xFFDC2626.toInt(), loaded.strokeColor)
        assertEquals(0xFF1D4ED8.toInt(), loaded.fillColor)
        assertEquals(3f, loaded.strokeWidth, 0.2f)
        assertEquals(0.45f, loaded.opacity, 0.05f)

        val updated = loaded.copy(fillColor = null, opacity = 0.85f, strokeWidth = 5f)
        assertTrue(ops.updateShapeAnnotation(file, updated))
        val reloaded = ops.extractShapeAnnotations(file).single()
        assertNull(reloaded.fillColor)
        assertEquals(0.85f, reloaded.opacity, 0.05f)
        assertEquals(5f, reloaded.strokeWidth, 0.2f)
    }

    @Test
    fun stampAnnotation_customColorAndOpacity_roundTripsAndPreservesLegacyDefaults() {
        val file = createBlankPdf()
        val styledStamp = PdfStampAnnotation(
            id = "stamp-styled",
            pageIndex = 0,
            stampType = StampType.APPROVED,
            x = 80f,
            y = 100f,
            width = 160f,
            height = 48f,
            colorArgb = 0xFF7C3AED.toInt(),
            opacity = 0.6f,
        )
        val defaultStamp = PdfStampAnnotation(
            id = "stamp-default",
            pageIndex = 0,
            stampType = StampType.CONFIDENTIAL,
            x = 80f,
            y = 200f,
            width = 160f,
            height = 48f,
            colorArgb = null,
            opacity = 1f,
        )
        assertTrue(ops.addStampAnnotation(file, styledStamp))
        assertTrue(ops.addStampAnnotation(file, defaultStamp))

        val loaded = ops.extractStampAnnotations(file)
        assertEquals(2, loaded.size)
        val s1 = loaded.first { it.id == "stamp-styled" }
        assertEquals(0xFF7C3AED.toInt(), s1.colorArgb)
        assertEquals(0.6f, s1.opacity, 0.05f)

        val s2 = loaded.first { it.id == "stamp-default" }
        assertNull(s2.colorArgb)
        assertEquals(1f, s2.opacity, 0.05f)
    }
}
