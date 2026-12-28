package com.mattar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SignatureStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testSignatureFileManagement() {
        val sigDir = tempFolder.newFolder("signatures")

        val f1 = File(sigDir, "sig_123.png").apply { writeText("mock png 1") }
        val f2 = File(sigDir, "sig_456_initials.png").apply { writeText("mock png 2") }
        val tmp = File(sigDir, ".tmp_sig_789.png").apply { writeText("temp write") }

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
}
