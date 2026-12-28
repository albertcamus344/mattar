package com.mattar.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoundedBitmapDecoderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun isWithinRawBounds_allowsNormalDimensionsAndRejectsOversizedOrOverflowing() {
        assertTrue(BoundedBitmapDecoder.isWithinRawBounds(1024, 512))
        assertTrue(BoundedBitmapDecoder.isWithinRawBounds(4000, 3000))
        assertTrue(BoundedBitmapDecoder.isWithinRawBounds(8192, 4882)) // 39.99M px <= 40M px

        // Dimension exceeds 8192
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(8193, 100))
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(100, 8193))
        // Pixel count exceeds 40,000,000 even though both sides <= 8192
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(7000, 7000)) // 49M px > 40M px
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(8192, 8192)) // 67.1M px > 40M px
        // Integer overflow safety
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(65_536, 65_536))
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(Int.MAX_VALUE, 2))
        // Non-positive
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(0, 100))
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(100, 0))
        assertFalse(BoundedBitmapDecoder.isWithinRawBounds(-50, 100))
    }

    @Test
    fun calculateInSampleSize_downsamplesByPowerOfTwo() {
        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(512, 256, 1024))
        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(1024, 512, 1024))
        assertEquals(2, BoundedBitmapDecoder.calculateInSampleSize(2048, 1024, 1024))
        assertEquals(4, BoundedBitmapDecoder.calculateInSampleSize(4096, 2048, 1024))

        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(1200, 800, 2400))
        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(4000, 3000, 2400))
        assertEquals(2, BoundedBitmapDecoder.calculateInSampleSize(4800, 3600, 2400))
        assertEquals(4, BoundedBitmapDecoder.calculateInSampleSize(9600, 7200, 2400))

        // Invalid inputs fall back safely to 1
        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(0, 0, 1024))
        assertEquals(1, BoundedBitmapDecoder.calculateInSampleSize(1000, 1000, 0))
    }

    @Test
    fun pngHeaderValidation_acceptsValidBoundedPngAndRejectsMalformedOrOversizedPng() {
        val validPng = writeSyntheticPngHeader("valid.png", width = 640, height = 240)
        assertEquals(640 to 240, BoundedBitmapDecoder.readPngDimensions(validPng))
        assertTrue(BoundedBitmapDecoder.isValidBoundedPng(validPng))

        val oversizedSidePng = writeSyntheticPngHeader("oversized_side.png", width = 10_000, height = 100)
        assertEquals(10_000 to 100, BoundedBitmapDecoder.readPngDimensions(oversizedSidePng))
        assertFalse(BoundedBitmapDecoder.isValidBoundedPng(oversizedSidePng))

        val oversizedPixelsPng = writeSyntheticPngHeader("oversized_pixels.png", width = 7000, height = 7000)
        assertEquals(7000 to 7000, BoundedBitmapDecoder.readPngDimensions(oversizedPixelsPng))
        assertFalse(BoundedBitmapDecoder.isValidBoundedPng(oversizedPixelsPng))

        val zeroDimPng = writeSyntheticPngHeader("zero_dim.png", width = 0, height = 100)
        assertNull(BoundedBitmapDecoder.readPngDimensions(zeroDimPng))
        assertFalse(BoundedBitmapDecoder.isValidBoundedPng(zeroDimPng))

        val notAPng = tempFolder.newFile("fake.png").apply { writeText("not a png header at all") }
        assertNull(BoundedBitmapDecoder.readPngDimensions(notAPng))
        assertFalse(BoundedBitmapDecoder.isValidBoundedPng(notAPng))

        val truncatedPng = tempFolder.newFile("truncated.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        assertNull(BoundedBitmapDecoder.readPngDimensions(truncatedPng))
        assertFalse(BoundedBitmapDecoder.isValidBoundedPng(truncatedPng))
    }

    private fun writeSyntheticPngHeader(name: String, width: Int, height: Int): File {
        val file = tempFolder.newFile(name)
        val buffer = ByteBuffer.allocate(33)
        // 8-byte PNG signature
        buffer.put(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR chunk length = 13
        buffer.putInt(13)
        // IHDR chunk type
        buffer.put("IHDR".toByteArray(Charsets.US_ASCII))
        // Width, Height, bit depth, color type, compression, filter, interlace, dummy CRC
        buffer.putInt(width)
        buffer.putInt(height)
        buffer.put(8)
        buffer.put(6)
        buffer.put(0)
        buffer.put(0)
        buffer.put(0)
        buffer.putInt(0)
        file.writeBytes(buffer.array())
        return file
    }

    @Test
    fun isUprightExifOrientation_matchesNormalAndUndefinedOnly() {
        assertTrue(BoundedBitmapDecoder.isUprightExifOrientation(ExifInterface.ORIENTATION_NORMAL))
        assertTrue(BoundedBitmapDecoder.isUprightExifOrientation(ExifInterface.ORIENTATION_UNDEFINED))

        val nonUpright = listOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )
        for (orientation in nonUpright) {
            assertFalse("Orientation $orientation must not be upright", BoundedBitmapDecoder.isUprightExifOrientation(orientation))
        }
    }

    @Test
    fun applyExifOrientation_handlesAllEightOrientationsAndFallbackRotation() {
        // 4x2 asymmetric bitmap with distinct corner colors:
        // (0,0)=RED, (3,0)=GREEN, (0,1)=BLUE, (3,1)=YELLOW
        fun makeCornerBitmap(): Bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(0, 0, Color.RED)
            setPixel(3, 0, Color.GREEN)
            setPixel(0, 1, Color.BLUE)
            setPixel(3, 1, Color.YELLOW)
        }

        // 1. NORMAL -> identity, same instance
        val normalSrc = makeCornerBitmap()
        val normalOut = BoundedBitmapDecoder.applyExifOrientation(normalSrc, ExifInterface.ORIENTATION_NORMAL)
        assertSame(normalSrc, normalOut)
        assertFalse(normalSrc.isRecycled)
        normalSrc.recycle()

        // 2. ROTATE_90 -> 2x4, RED moves to top-right (1,0)
        val r90Out = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals(2, r90Out.width)
        assertEquals(4, r90Out.height)
        r90Out.recycle()

        // 3. ROTATE_180 -> 4x2
        val r180Out = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_ROTATE_180)
        assertEquals(4, r180Out.width)
        assertEquals(2, r180Out.height)
        r180Out.recycle()

        // 4. ROTATE_270 -> 2x4
        val r270Out = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_ROTATE_270)
        assertEquals(2, r270Out.width)
        assertEquals(4, r270Out.height)
        r270Out.recycle()

        // 5. FLIP_HORIZONTAL -> 4x2
        val fhOut = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
        assertEquals(4, fhOut.width)
        assertEquals(2, fhOut.height)
        fhOut.recycle()

        // 6. FLIP_VERTICAL -> 4x2
        val fvOut = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_FLIP_VERTICAL)
        assertEquals(4, fvOut.width)
        assertEquals(2, fvOut.height)
        fvOut.recycle()

        // 7. TRANSPOSE -> 2x4
        val transposeOut = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_TRANSPOSE)
        assertEquals(2, transposeOut.width)
        assertEquals(4, transposeOut.height)
        transposeOut.recycle()

        // 8. TRANSVERSE -> 2x4
        val transverseOut = BoundedBitmapDecoder.applyExifOrientation(makeCornerBitmap(), ExifInterface.ORIENTATION_TRANSVERSE)
        assertEquals(2, transverseOut.width)
        assertEquals(4, transverseOut.height)
        transverseOut.recycle()

        // Fallback rotation applies when EXIF is UNDEFINED, ignored when NORMAL
        val mUndefined = Matrix()
        assertTrue(
            BoundedBitmapDecoder.applyExifOrientationToMatrix(
                matrix = mUndefined,
                orientation = ExifInterface.ORIENTATION_UNDEFINED,
                fallbackRotationDegrees = 90,
            ),
        )
        assertFalse(mUndefined.isIdentity)

        val mNormal = Matrix()
        assertFalse(
            BoundedBitmapDecoder.applyExifOrientationToMatrix(
                matrix = mNormal,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                fallbackRotationDegrees = 90,
            ),
        )
        assertTrue(mNormal.isIdentity)

        val mZeroFallback = Matrix()
        assertFalse(
            BoundedBitmapDecoder.applyExifOrientationToMatrix(
                matrix = mZeroFallback,
                orientation = ExifInterface.ORIENTATION_UNDEFINED,
                fallbackRotationDegrees = 360,
            ),
        )
    }

    @Test
    fun applyExifOrientation_respectsRecycleSourceParameter() {
        val srcAutoRecycle = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val rotatedAuto = BoundedBitmapDecoder.applyExifOrientation(
            bitmap = srcAutoRecycle,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
            recycleSource = true,
        )
        assertNotSame(srcAutoRecycle, rotatedAuto)
        assertTrue("recycleSource = true must recycle source bitmap", srcAutoRecycle.isRecycled)
        assertFalse(rotatedAuto.isRecycled)
        rotatedAuto.recycle()

        val srcKeep = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val rotatedKeep = BoundedBitmapDecoder.applyExifOrientation(
            bitmap = srcKeep,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
            recycleSource = false,
        )
        assertNotSame(srcKeep, rotatedKeep)
        assertFalse("recycleSource = false must leave source bitmap unrecycled", srcKeep.isRecycled)
        assertFalse(rotatedKeep.isRecycled)
        srcKeep.recycle()
        rotatedKeep.recycle()
    }

    @Test
    fun readExifOrientation_readsFromFileBytesAndStreamAndDecodeRespectsEnforceRawBounds() {
        val jpegFile = tempFolder.newFile("exif_test.jpg")
        val bmp = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        try {
            FileOutputStream(jpegFile).use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out))
            }
        } finally {
            bmp.recycle()
        }
        ExifInterface(jpegFile.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_TRANSPOSE.toString())
            saveAttributes()
        }
        val bytes = jpegFile.readBytes()

        assertEquals(ExifInterface.ORIENTATION_TRANSPOSE, BoundedBitmapDecoder.readExifOrientation(jpegFile))
        assertEquals(ExifInterface.ORIENTATION_TRANSPOSE, BoundedBitmapDecoder.readExifOrientation(bytes))
        assertEquals(
            ExifInterface.ORIENTATION_TRANSPOSE,
            BoundedBitmapDecoder.readExifOrientation(ByteArrayInputStream(bytes)),
        )

        // Strict raw bounds rejects 40x20 when maxRawDimension = 30
        assertNull(
            BoundedBitmapDecoder.decodeFile(
                file = jpegFile,
                maxLongEdge = 20,
                maxRawDimension = 30,
                enforceRawBounds = true,
            ),
        )

        // Opt-out raw bounds decodes and downscales to maxLongEdge = 20
        val decodedFile = BoundedBitmapDecoder.decodeFile(
            file = jpegFile,
            maxLongEdge = 20,
            maxRawDimension = 30,
            enforceRawBounds = false,
        )
        assertNotNull(decodedFile)
        assertEquals(20, decodedFile!!.width)
        assertEquals(10, decodedFile.height)
        decodedFile.recycle()

        val decodedStream = BoundedBitmapDecoder.decodeStream(
            openStream = { ByteArrayInputStream(bytes) },
            maxLongEdge = 20,
            maxRawDimension = 30,
            enforceRawBounds = false,
        )
        assertNotNull(decodedStream)
        assertEquals(20, decodedStream!!.width)
        assertEquals(10, decodedStream.height)
        decodedStream.recycle()
    }
}
