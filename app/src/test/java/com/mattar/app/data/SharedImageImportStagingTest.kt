package com.mattar.app.data

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedImageImportStagingTest {
    @Test
    fun classifyIncomingUrisSeparatesImagesAndPdfsAndRejectsActionViewImages() {
        val ctx = RuntimeEnvironment.getApplication()
        val imgUri = Uri.parse("content://com.example.photos/photo.jpg")
        val pdfUri = Uri.parse("content://com.example.docs/report.pdf")
        val txtUri = Uri.parse("content://com.example.docs/notes.txt")

        val sendIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply { type = "image/*" }
        val sendResult = SharedImageImportStaging.classifyIncomingUris(
            context = ctx,
            intent = sendIntent,
            uris = listOf(imgUri, pdfUri, txtUri),
        )
        assertEquals(listOf(imgUri), sendResult.imageUris)
        assertEquals(listOf(pdfUri), sendResult.pdfUris)
        assertEquals(1, sendResult.unsupportedCount)

        val viewIntent = Intent(Intent.ACTION_VIEW).apply { type = "image/jpeg" }
        val viewResult = SharedImageImportStaging.classifyIncomingUris(
            context = ctx,
            intent = viewIntent,
            uris = listOf(imgUri),
        )
        assertTrue(viewResult.imageUris.isEmpty())
        assertTrue(viewResult.pdfUris.isEmpty())
        assertEquals(1, viewResult.unsupportedCount)
    }

    @Test
    fun allowlistAcceptsOnlyConfinedStagedFilesWithoutWeakeningImportUriValidator() {
        val ctx = RuntimeEnvironment.getApplication()
        val batchDir = File(SharedImageImportStaging.stagingRoot(ctx), "batch_test_1").apply { mkdirs() }
        val stagedFile = File(batchDir, "img_0.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val outsideFile = File(ctx.cacheDir, "outside.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        try {
            val stagedUri = Uri.fromFile(stagedFile)
            val outsideUri = Uri.fromFile(outsideFile)

            assertTrue(SharedImageImportStaging.isAllowedStagedImageUri(ctx, stagedUri))
            assertFalse(SharedImageImportStaging.isAllowedStagedImageUri(ctx, outsideUri))
            // ImportUriValidator must still reject file:// URIs.
            assertFalse(ImportUriValidator.isAllowedExternalUri(ctx, stagedUri))
            assertFalse(ImportUriValidator.isAllowedExternalUri(ctx, outsideUri))
        } finally {
            batchDir.deleteRecursively()
            outsideFile.delete()
        }
    }

    @Test
    fun cleanupAndStaleSweepRemoveExpiredStagingDirsOnly() {
        val ctx = RuntimeEnvironment.getApplication()
        val root = SharedImageImportStaging.stagingRoot(ctx).apply { mkdirs() }
        val staleDir = File(root, "stale_batch").apply {
            mkdirs()
            File(this, "img_0.jpg").writeBytes(byteArrayOf(1))
            setLastModified(System.currentTimeMillis() - 48L * 60L * 60L * 1000L)
        }
        val freshDir = File(root, "fresh_batch").apply {
            mkdirs()
            File(this, "img_0.jpg").writeBytes(byteArrayOf(2))
            setLastModified(System.currentTimeMillis())
        }
        val manualDir = File(root, "manual_batch").apply {
            mkdirs()
            File(this, "img_0.jpg").writeBytes(byteArrayOf(3))
        }

        try {
            SharedImageImportStaging.cleanupBatchDir(ctx, manualDir.absolutePath)
            assertFalse(manualDir.exists())

            SharedImageImportStaging.sweepStaleStagingDirs(ctx, activeBatchIds = setOf(freshDir.name))
            assertFalse(staleDir.exists())
            assertTrue(freshDir.exists())
        } finally {
            freshDir.deleteRecursively()
            staleDir.deleteRecursively()
            manualDir.deleteRecursively()
        }
    }
}
