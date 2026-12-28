package com.mattar.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PageObjectModelTest {
    @Test
    fun testPdfRectGeometry() {
        val r1 = PdfRect(10f, 20f, 110f, 120f)
        assertEquals(100f, r1.width, 0.001f)
        assertEquals(100f, r1.height, 0.001f)
        assertEquals(60f, r1.centerX, 0.001f)
        assertEquals(70f, r1.centerY, 0.001f)

        assertTrue(r1.contains(50f, 50f))
        assertTrue(r1.contains(10f, 20f))
        assertFalse(r1.contains(5f, 50f))
        assertFalse(r1.contains(50f, 150f))

        val r2 = PdfRect(50f, 60f, 150f, 160f)
        assertTrue(r1.intersects(r2))

        val intersection = r1.intersect(r2)
        assertEquals(50f, intersection.left, 0.001f)
        assertEquals(60f, intersection.top, 0.001f)
        assertEquals(110f, intersection.right, 0.001f)
        assertEquals(120f, intersection.bottom, 0.001f)

        val union = r1.union(r2)
        assertEquals(10f, union.left, 0.001f)
        assertEquals(20f, union.top, 0.001f)
        assertEquals(150f, union.right, 0.001f)
        assertEquals(160f, union.bottom, 0.001f)

        val shifted = r1.offset(15f, -10f)
        assertEquals(25f, shifted.left, 0.001f)
        assertEquals(10f, shifted.top, 0.001f)
    }

    @Test
    fun testPdfMatrixTransforms() {
        val identity = PdfMatrix.IDENTITY
        val (x0, y0) = identity.transformPoint(10f, 25f)
        assertEquals(10f, x0, 0.001f)
        assertEquals(25f, y0, 0.001f)

        val scale = PdfMatrix.scale(2f, 3f)
        val (x2, y2) = scale.transformPoint(10f, 20f)
        assertEquals(20f, x2, 0.001f)
        assertEquals(60f, y2, 0.001f)

        val inv = scale.inverse()
        val (ix, iy) = inv.transformPoint(20f, 60f)
        assertEquals(10f, ix, 0.001f)
        assertEquals(20f, iy, 0.001f)
    }

    @Test
    fun testHierarchicalAstTypographyAndBounds() {
        val line = PdfTextLine(
            lineIndex = 0,
            text = "AB",
            bounds = android.graphics.RectF(50f, 100f, 70f, 120f),
            baselinePt = 115f,
            fontSizePt = 16f,
        )

        val block = PdfTextBlock(
            id = "tb1",
            pageIndex = 0,
            text = "AB",
            x = 50f,
            y = 100f,
            width = 20f,
            height = 20f,
            fontSize = 16f,
            fontName = "ABCDEF+Calibri-Bold",
            lineCount = 1,
            lines = listOf(line),
            charSpacingPt = 0.5f,
            wordSpacingPt = 1.0f,
            horizScale = 1.05f,
            leadingPt = 19.2f,
            alignment = TextAlignment.Left,
        )

        assertEquals("Calibri", block.baseFontFamily)
        assertEquals(0.5f, block.charSpacingPt, 0.001f)
        assertEquals(1.0f, block.wordSpacingPt, 0.001f)
        assertEquals(1.05f, block.horizScale, 0.001f)
        assertEquals(19.2f, block.leadingPt, 0.001f)
        assertEquals(50f, block.bounds.left, 0.001f)
        assertEquals(70f, block.bounds.right, 0.001f)
        assertEquals(1, block.lines.size)
    }

    @Test
    fun testCaretHitTesting() {
        val line = PdfTextLine(
            lineIndex = 0,
            text = "Hi",
            bounds = android.graphics.RectF(100f, 50f, 120f, 70f),
            baselinePt = 65f,
            fontSizePt = 14f,
        )
        val block = PdfTextBlock(
            id = "tb2",
            pageIndex = 0,
            text = "Hi",
            x = 100f,
            y = 50f,
            width = 20f,
            height = 20f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
            lines = listOf(line),
        )

        // Tapping before start snaps to 0
        assertEquals(0, block.hitTestCharacterIndex(90f, 55f))
        // Tapping left half of 'H' snaps to 0
        assertEquals(0, block.hitTestCharacterIndex(102f, 55f))
        // Tapping near midpoint snaps to 1
        assertEquals(1, block.hitTestCharacterIndex(110f, 55f))
        // Tapping near end snaps to 2 (end of line)
        assertEquals(2, block.hitTestCharacterIndex(119f, 55f))
        // Tapping past end snaps to 2
        assertEquals(2, block.hitTestCharacterIndex(130f, 55f))
    }
}
