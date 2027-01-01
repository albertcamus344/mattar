package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import com.mattar.app.features.create.scanner.NativeScannerBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FusedScannerPipelineTest {
    private fun buildPortraitIdentityGrid(): LitertUvdocDewarper.PredictedGrid {
        val gw = LitertUvdocDewarper.GRID_W
        val gh = LitertUvdocDewarper.GRID_H
        val coords = FloatArray(gw * gh * 2)
        for (j in 0 until gh) {
            val ny = 2f * (j.toFloat() / (gh - 1)) - 1f
            for (i in 0 until gw) {
                val nx = 2f * (i.toFloat() / (gw - 1)) - 1f
                val off = (j * gw + i) * 2
                coords[off] = nx
                coords[off + 1] = ny
            }
        }
        return LitertUvdocDewarper.PredictedGrid(gridW = gw, gridH = gh, coords = coords)
    }

    private fun buildCurvedPortraitGrid(): LitertUvdocDewarper.PredictedGrid {
        val gw = LitertUvdocDewarper.GRID_W
        val gh = LitertUvdocDewarper.GRID_H
        val coords = FloatArray(gw * gh * 2)
        for (j in 0 until gh) {
            val v = j.toFloat() / (gh - 1)
            for (i in 0 until gw) {
                val u = i.toFloat() / (gw - 1)
                val centered = 2f * u - 1f
                val srcV = (v + 0.08f * (1f - centered * centered)).coerceIn(0f, 1f)
                val off = (j * gw + i) * 2
                coords[off] = centered
                coords[off + 1] = 2f * srcV - 1f
            }
        }
        return LitertUvdocDewarper.PredictedGrid(gridW = gw, gridH = gh, coords = coords)
    }

    private fun buildTestPageBitmap(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (y in (h / 3)..(h * 2 / 3) && y % 20 < 3) 25 else 242
                pixels[y * w + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    @Test
    fun rotatePortraitGridToLandscapePreservesIdentityAndMapsDisplacements() {
        val identity = buildPortraitIdentityGrid()
        val landIdentity = LitertUvdocDewarper.rotatePortraitGridToLandscape(
            portraitCoords = identity.coords,
            portraitW = identity.gridW,
            portraitH = identity.gridH,
        )
        assertEquals(LitertUvdocDewarper.GRID_H, landIdentity.gridW)
        assertEquals(LitertUvdocDewarper.GRID_W, landIdentity.gridH)
        assertEquals(45 * 31 * 2, landIdentity.coords.size)

        for (lj in 0 until landIdentity.gridH) {
            val expectedY = 2f * (lj.toFloat() / (landIdentity.gridH - 1)) - 1f
            for (li in 0 until landIdentity.gridW) {
                val expectedX = 2f * (li.toFloat() / (landIdentity.gridW - 1)) - 1f
                val off = (lj * landIdentity.gridW + li) * 2
                assertEquals(expectedX, landIdentity.coords[off], 1e-5f)
                assertEquals(expectedY, landIdentity.coords[off + 1], 1e-5f)
            }
        }

        // Shift center of portrait grid by (dxP = -0.15, dyP = +0.20):
        // Under inverse 90° CCW (x_L = y_P, y_L = -x_P), landscape center must sample (+0.20, +0.15).
        val shifted = identity.coords.copyOf()
        val centerPi = LitertUvdocDewarper.GRID_W / 2 // 15
        val centerPj = LitertUvdocDewarper.GRID_H / 2 // 22
        val pOff = (centerPj * LitertUvdocDewarper.GRID_W + centerPi) * 2
        shifted[pOff] = -0.15f
        shifted[pOff + 1] = 0.20f

        val landShifted = LitertUvdocDewarper.rotatePortraitGridToLandscape(shifted)
        val centerLi = landShifted.gridW / 2 // 22
        val centerLj = landShifted.gridH / 2 // 15
        val lOff = (centerLj * landShifted.gridW + centerLi) * 2
        assertEquals(0.20f, landShifted.coords[lOff], 1e-5f)
        assertEquals(0.15f, landShifted.coords[lOff + 1], 1e-5f)
    }

    @Test
    fun packFloatArrayLeEncodesExactLittleEndianIeee754Bytes() {
        val floats = floatArrayOf(-1.0f, 0.0f, 0.5f, 1.0f, -0.375f)
        val bytes = NativeScannerBridge.packFloatArrayLe(floats)
        assertEquals(floats.size * 4, bytes.size)
        val decoded = FloatArray(floats.size)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(decoded)
        for (i in floats.indices) {
            assertEquals(floats[i], decoded[i], 0f)
        }
    }

    @Test
    fun downsampledPerspectiveCropCapsLongEdgeAcrossOrientationsAndRotations() {
        val portrait = buildTestPageBitmap(1600, 2200)
        val landscape = buildTestPageBitmap(2200, 1400)

        for (rot in listOf(0, 90, 180, 270)) {
            val cropP = NativeScannerBridge.createDownsampledPerspectiveCrop(
                rawBitmap = portrait,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = rot,
                maxLongEdge = LitertUvdocDewarper.INPUT_H,
            )
            assertTrue("Portrait crop long edge exceeded 720 for rot=$rot", maxOf(cropP.width, cropP.height) <= 720)
            if (rot % 180 == 0) {
                assertTrue("Expected portrait aspect for rot=$rot", cropP.height > cropP.width)
            } else {
                assertTrue("Expected landscape aspect after 90/270 rot=$rot", cropP.width > cropP.height)
            }
            cropP.recycle()

            val cropL = NativeScannerBridge.createDownsampledPerspectiveCrop(
                rawBitmap = landscape,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = rot,
                maxLongEdge = LitertUvdocDewarper.INPUT_H,
            )
            assertTrue("Landscape crop long edge exceeded 720 for rot=$rot", maxOf(cropL.width, cropL.height) <= 720)
            if (rot % 180 == 0) {
                assertTrue("Expected landscape aspect for rot=$rot", cropL.width > cropL.height)
            } else {
                assertTrue("Expected portrait aspect after 90/270 rot=$rot", cropL.height > cropL.width)
            }
            cropL.recycle()
        }

        portrait.recycle()
        landscape.recycle()
    }

    @Test
    fun processPageExecutesSingleUniffiCallAndSkipsProviderOnCacheHit() {
        val raw = buildTestPageBitmap(240, 320)
        val curvedGrid = buildCurvedPortraitGrid()
        val identityGrid = buildPortraitIdentityGrid()

        // 1. Cache miss: provider runs once on a downsampled preview, UniFFI runs ONCE
        var providerInvocations = 0
        var previewMaxEdge = 0
        NativeScannerBridge.nativeProcessPageCallCountForTest = 0
        val missOutcome = NativeScannerBridge.processPage(
            rawBitmap = raw,
            quad = DocumentQuad.FULL_FRAME,
            rotationDeg = 0,
            filter = ScanFilterPreset.ORIGINAL,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = true,
            flattenStrength = 0.78f,
            removeFingers = false,
            maxOutputLongEdge = 2048,
            cachedNeuralGrid = null,
            neuralGridProvider = { preview ->
                providerInvocations += 1
                previewMaxEdge = maxOf(preview.width, preview.height)
                curvedGrid
            },
        )
        assertEquals(
            "Expected exactly 1 UniFFI scannerProcessPage call per page",
            1,
            NativeScannerBridge.nativeProcessPageCallCountForTest,
        )
        assertEquals(1, providerInvocations)
        assertTrue("Preview long edge should be <= 720, got $previewMaxEdge", previewMaxEdge <= 720)
        assertEquals(raw.width, missOutcome.bitmap.width)
        assertEquals(raw.height, missOutcome.bitmap.height)
        assertEquals("Curved neural grid should apply dewarping", DewarpStatus.APPLIED, missOutcome.dewarpStatus)

        // 2. Cache hit: provider MUST NOT be invoked, UniFFI runs ONCE, full-frame flat grid preserves exact dims
        var cacheHitProviderCalls = 0
        NativeScannerBridge.nativeProcessPageCallCountForTest = 0
        val hitOutcome = NativeScannerBridge.processPage(
            rawBitmap = raw,
            quad = DocumentQuad.FULL_FRAME,
            rotationDeg = 0,
            filter = ScanFilterPreset.ORIGINAL,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = true,
            flattenStrength = 0.78f,
            removeFingers = false,
            maxOutputLongEdge = 2048,
            cachedNeuralGrid = identityGrid,
            neuralGridProvider = {
                cacheHitProviderCalls += 1
                curvedGrid
            },
        )
        assertEquals(0, cacheHitProviderCalls)
        assertEquals(1, NativeScannerBridge.nativeProcessPageCallCountForTest)
        assertEquals("Identity neural grid should trigger flat-page bypass", DewarpStatus.ALREADY_FLAT, hitOutcome.dewarpStatus)
        assertEquals(raw.width, hitOutcome.bitmap.width)
        assertEquals(raw.height, hitOutcome.bitmap.height)

        // 3. Landscape 90-degree rotation with landscape 45x31 grid in single UniFFI call
        val landRaw = buildTestPageBitmap(320, 220)
        val landGrid = LitertUvdocDewarper.rotatePortraitGridToLandscape(curvedGrid.coords)
        NativeScannerBridge.nativeProcessPageCallCountForTest = 0
        val landOutcome = NativeScannerBridge.processPage(
            rawBitmap = landRaw,
            quad = DocumentQuad.FULL_FRAME,
            rotationDeg = 0,
            filter = ScanFilterPreset.ORIGINAL,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = true,
            flattenStrength = 0.78f,
            removeFingers = false,
            maxOutputLongEdge = 2048,
            cachedNeuralGrid = landGrid,
            neuralGridProvider = null,
        )
        assertEquals(1, NativeScannerBridge.nativeProcessPageCallCountForTest)
        assertEquals(landRaw.width, landOutcome.bitmap.width)
        assertEquals(landRaw.height, landOutcome.bitmap.height)
        assertEquals(DewarpStatus.APPLIED, landOutcome.dewarpStatus)

        raw.recycle()
        landRaw.recycle()
    }

    @Test
    fun litertUvdocDewarperCloseIsSafeAndDisablesFurtherInference() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dewarper = LitertUvdocDewarper(context)
        dewarper.close()
        // Calling close() twice must be idempotent
        dewarper.close()
        val bmp = buildTestPageBitmap(200, 280)
        assertNull("Closed dewarper must return null", dewarper.predictGrid(bmp))
        bmp.recycle()
    }

    @Test
    fun litertUvdocDewarperLazilyAllocatesBitmapPixelsAndReleasesOnClose() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dewarper = LitertUvdocDewarper(context)
        val bitmapPixelsField = LitertUvdocDewarper::class.java.getDeclaredField("bitmapPixels").apply {
            isAccessible = true
        }
        assertNull(
            "bitmapPixels must be null until interpreter initialization",
            bitmapPixelsField.get(dewarper),
        )

        // Simulate allocated pixel buffer and verify close() releases it
        bitmapPixelsField.set(dewarper, IntArray(LitertUvdocDewarper.INPUT_W * LitertUvdocDewarper.INPUT_H))
        assertTrue(
            "Expected simulated bitmapPixels buffer to be present before close()",
            bitmapPixelsField.get(dewarper) != null,
        )

        dewarper.close()
        assertNull(
            "bitmapPixels must be cleared to null in close()",
            bitmapPixelsField.get(dewarper),
        )
    }
}
