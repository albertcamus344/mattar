package com.mattar.app.data

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SignatureStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testSignatureFileManagement() {
        val sigDir = tempFolder.newFolder("signatures")

        val f1 = File(sigDir, "sig_123.png").apply { writeText("mock png 1") }
        val f2 = File(sigDir, "sig_456_initials.png").apply { writeText("mock png 2") }
        val tmp = File(sigDir, ".tmp_sig_789.png").apply { writeText("temp write") }
        assertTrue(tmp.exists())

        val pngFiles = sigDir.listFiles { f ->
            f.isFile && f.extension.equals("png", ignoreCase = true) && !f.name.startsWith(".")
        } ?: emptyArray()

        assertEquals(2, pngFiles.size)
        val hasInitials = pngFiles.any { it.name.contains("initials", ignoreCase = true) }
        assertTrue(hasInitials)

        // Delete f1
        f1.delete()
        assertFalse(f1.exists())
        assertEquals(1, sigDir.listFiles { f -> f.isFile && !f.name.startsWith(".") }?.size ?: 0)
    }

    @Test
    fun saveSignature_returnsNullAndCleansTempFileWhenBitmapCompressionFails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SignatureStore(context)
        val sigDir = File(context.filesDir, "signatures").apply {
            deleteRecursively()
            mkdirs()
        }
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

        // Case 1: bitmap.compress returns false
        store.compressBitmap = { _, _ -> false }
        assertNull("Expected null when compress returns false", store.saveSignature(bitmap, isInitials = false))
        assertTrue("Expected no leftover files after false compress", sigDir.listFiles().orEmpty().isEmpty())

        // Case 2: bitmap.compress returns true but writes 0 bytes
        store.compressBitmap = { _, _ -> true }
        assertNull("Expected null when temp file is empty", store.saveSignature(bitmap, isInitials = true))
        assertTrue("Expected no leftover files after empty temp file", sigDir.listFiles().orEmpty().isEmpty())
    }
}
