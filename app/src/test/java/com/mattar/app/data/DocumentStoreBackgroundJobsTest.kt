package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PageTemplate
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DocumentStoreBackgroundJobsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        File(context.filesDir, "documents").deleteRecursively()
        File(context.filesDir, "trash").deleteRecursively()
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()
    }

    @Test
    fun replaceFile_doesNotBlockOnBackgroundThumbnailRender() {
        val store = DocumentStore(context, textBackend = null)
        val doc = store.createTemplateDocument(name = "ThumbAsync", template = PageTemplate.BLANK)
        assertNotNull(doc)
        val targetDoc = requireNotNull(doc)

        val thumbStarted = CountDownLatch(1)
        val releaseThumb = CountDownLatch(1)
        store.onBeforeBackgroundThumbnailRender = { docId ->
            if (docId == targetDoc.id) {
                thumbStarted.countDown()
                releaseThumb.await(5, TimeUnit.SECONDS)
            }
        }
        try {
            val replacementCopy = File(context.cacheDir, "replace_source_${System.nanoTime()}.pdf")
            targetDoc.file.copyTo(replacementCopy, overwrite = true)

            // replaceFile must return immediately even while background thumbnail render is blocked
            val replaced = store.replaceFile(targetDoc, replacementCopy)
            assertNotNull(replaced)
            assertTrue(
                "Background thumbnail job should start asynchronously",
                thumbStarted.await(3, TimeUnit.SECONDS),
            )
            replacementCopy.delete()
        } finally {
            releaseThumb.countDown()
            store.onBeforeBackgroundThumbnailRender = null
        }
    }

    @Test
    fun scheduleBackgroundIndex_cancelsPriorInFlightJobForSameDocId() = runBlocking {
        val store = DocumentStore(context, textBackend = null)
        val doc = store.createTemplateDocument(name = "IndexCoalesce", template = PageTemplate.BLANK)
        assertNotNull(doc)
        val targetDoc = requireNotNull(doc)

        val firstStarted = CompletableDeferred<Unit>()
        val firstHold = CompletableDeferred<Unit>()
        var invocation = 0
        store.onBeforeBackgroundIndex = { docId ->
            if (docId == targetDoc.id) {
                invocation++
                if (invocation == 1) {
                    firstStarted.complete(Unit)
                    firstHold.await()
                }
            }
        }
        try {
            store.scheduleBackgroundIndex(targetDoc)
            val firstJob = store.activeIndexingJobForTest(targetDoc.id)
            assertNotNull(firstJob)
            withTimeout(3_000L) { firstStarted.await() }

            // Scheduling a second index for the same docId must cancel the superseded first job
            store.scheduleBackgroundIndex(targetDoc)
            val secondJob = store.activeIndexingJobForTest(targetDoc.id)
            assertTrue("Prior in-flight indexing job should be cancelled", firstJob?.isCancelled == true)
            assertTrue("Replacement indexing job should differ from cancelled job", secondJob !== firstJob)
            withTimeout(3_000L) { secondJob?.join() }
        } finally {
            firstHold.complete(Unit)
            store.onBeforeBackgroundIndex = null
        }
        Unit
    }
}
