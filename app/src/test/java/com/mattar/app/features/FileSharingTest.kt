package com.mattar.app.features

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FileSharingTest {
    private lateinit var activity: Activity
    private lateinit var documentsDir: File

    @Before
    fun setUp() {
        val cacheField = FileProvider::class.java.getDeclaredField("sCache")
        cacheField.isAccessible = true
        (cacheField.get(null) as MutableMap<*, *>).clear()

        activity = Robolectric.buildActivity(Activity::class.java).create().get()
        documentsDir = File(activity.filesDir, "documents").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun createDocumentFile(name: String): File {
        return File(documentsDir, name).apply {
            writeText("sample-pdf-content")
        }
    }

    private fun extractTargetIntent(chooserIntent: Intent): Intent? =
        IntentCompat.getParcelableExtra(chooserIntent, Intent.EXTRA_INTENT, Intent::class.java)

    private fun extractSingleStreamUri(intent: Intent): Uri? =
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)

    private fun extractMultipleStreamUris(intent: Intent): ArrayList<Uri>? =
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)

    @Test
    fun shareFile_launchesChooserWithDefaultPdfMimeTypeAndReadGrant() {
        val file = createDocumentFile("report.pdf")

        val shared = shareFile(activity, file, "Share report.pdf")
        assertTrue(shared)

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals("Share report.pdf", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))

        val targetIntent = extractTargetIntent(chooserIntent)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
        assertEquals("application/pdf", targetIntent.type)
        assertTrue((targetIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        val uri = extractSingleStreamUri(targetIntent)
        assertNotNull(uri)
        assertEquals("${activity.packageName}.fileprovider", uri!!.authority)
        assertTrue(uri.toString().endsWith("/report.pdf"))
    }

    @Test
    fun shareFile_usesCustomMimeTypeWhenProvided() {
        val file = createDocumentFile("page1.png")

        shareFile(activity, file, "Share Image", mimeType = "image/png")

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals("Share Image", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))

        val targetIntent = extractTargetIntent(chooserIntent)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
        assertEquals("image/png", targetIntent.type)
        assertTrue((targetIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun shareFile_outsideFileProviderPaths_returnsFalseWithoutLaunchingChooser() {
        val unsharedFile = File(activity.filesDir, "outside_provider.pdf").apply {
            writeText("not-in-documents-dir")
        }

        val shared = shareFile(activity, unsharedFile, "Share outside_provider.pdf")

        assertFalse(shared)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun shareMultiplePdfs_attachesClipDataUrisForMultipleDocuments() {
        val f1 = createDocumentFile("doc_a.pdf")
        val f2 = createDocumentFile("doc_b.pdf")
        val docs = listOf(
            com.mattar.app.model.PdfDocument(
                id = "a",
                name = "doc_a.pdf",
                filePath = f1.absolutePath,
                sizeBytes = f1.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            ),
            com.mattar.app.model.PdfDocument(
                id = "b",
                name = "doc_b.pdf",
                filePath = f2.absolutePath,
                sizeBytes = f2.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            ),
        )

        shareMultiplePdfs(activity, docs)

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals("Share 2 PDFs", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))

        val targetIntent = extractTargetIntent(chooserIntent)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, targetIntent!!.action)
        assertEquals("application/pdf", targetIntent.type)
        assertTrue((targetIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        val clipData = targetIntent.clipData
        assertNotNull("Expected ClipData to be attached for URI permission grants", clipData)
        assertEquals(2, clipData!!.itemCount)
        assertTrue(clipData.getItemAt(0).uri.toString().endsWith("/doc_a.pdf"))
        assertTrue(clipData.getItemAt(1).uri.toString().endsWith("/doc_b.pdf"))
    }

    @Test
    fun shareMultiplePdfs_singleDocumentUsesLocalizedSingleTitle() {
        val f1 = createDocumentFile("quarterly_report.pdf")
        val doc = com.mattar.app.model.PdfDocument(
            id = "single",
            name = "quarterly_report.pdf",
            filePath = f1.absolutePath,
            sizeBytes = f1.length(),
            pageCount = 1,
            addedAt = 1000L,
            modifiedAt = 1000L,
        )

        shareMultiplePdfs(activity, listOf(doc))

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals("Share quarterly_report.pdf", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))

        val targetIntent = extractTargetIntent(chooserIntent)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
    }

    @Test
    fun shareMultiplePdfs_pluralTitleHandlesSingleExistingFile() {
        val f1 = createDocumentFile("existing.pdf")
        val missing = File(documentsDir, "missing.pdf")
        val docs = listOf(
            com.mattar.app.model.PdfDocument(
                id = "a",
                name = "existing.pdf",
                filePath = f1.absolutePath,
                sizeBytes = f1.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            ),
            com.mattar.app.model.PdfDocument(
                id = "b",
                name = "missing.pdf",
                filePath = missing.absolutePath,
                sizeBytes = 0L,
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            ),
        )

        shareMultiplePdfs(activity, docs)

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals("Share 1 PDF", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))
    }

    @Test
    fun exportTextFileAndShare_propagatesCancellationException() = runBlocking {
        val cancellingContext = object : ContextWrapper(activity) {
            override fun getCacheDir(): File {
                throw CancellationException("cancelled during text export")
            }
        }

        try {
            exportTextFileAndShare(
                context = cancellingContext,
                baseName = "notes.pdf",
                extension = "txt",
                mimeType = "text/plain",
                content = "Sample annotation",
                chooserTitle = "Share notes",
            )
            fail("Expected CancellationException to propagate")
        } catch (expected: CancellationException) {
            assertEquals("cancelled during text export", expected.message)
        }
    }

    @Test
    fun shareFile_returnsFalseWhenActivityStartFails() {
        val file = createDocumentFile("report.pdf")
        val failingContext = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent?) {
                throw android.content.ActivityNotFoundException("No share target")
            }
        }

        val shared = shareFile(
            context = failingContext,
            file = file,
            chooserTitle = "Share report.pdf",
        )

        assertFalse(shared)
    }
}
