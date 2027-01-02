package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScannedPageEncoding
import com.mattar.app.data.ScannedPagePayload
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.data.StoragePreflightChecker
import com.mattar.app.model.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppViewModelScanExportCancellationTest {
    private lateinit var app: Application
    private lateinit var vm: AppViewModel

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        vm = AppViewModel(app)
    }

    @Test
    fun cancelScannedDocumentExport_abortsInFlightExportSuppressesErrorAndCleansUp() = runBlocking {
        val startedPage1 = CountDownLatch(1)
        val allowPage1Finish = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val resultDoc = AtomicReference<PdfDocument?>(null)
        val renderedPages = AtomicInteger(0)
        val sourceClosed = AtomicBoolean(false)
        val notifications = Collections.synchronizedList(mutableListOf<String>())

        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.snackbarEvents.collect { event ->
                if (event.message.isNotBlank()) {
                    notifications.add(event.message)
                }
            }
        }

        val source = object : ScannedPageSource {
            override val pageCount: Int = 5

            override fun renderPage(index: Int): ScannedPagePayload {
                renderedPages.incrementAndGet()
                if (index == 1) {
                    startedPage1.countDown()
                    allowPage1Finish.await(5, TimeUnit.SECONDS)
                }
                return ScannedPagePayload(
                    bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888),
                    encoding = ScannedPageEncoding.COLOR_JPEG,
                    recycleAfterEmbed = true,
                )
            }

            override fun close() {
                sourceClosed.set(true)
            }
        }

        try {
            vm.createScannedDocument(
                source = source,
                title = "Cancelled Scan.pdf",
                exportOptions = ScanExportOptions(embedOcrText = false),
                suppressFailureNotification = false,
                onComplete = { doc ->
                    resultDoc.set(doc)
                    completed.countDown()
                },
            )

            assertTrue("Export should reach page 1", startedPage1.await(5, TimeUnit.SECONDS))
            vm.cancelScannedDocumentExport()
            allowPage1Finish.countDown()

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (completed.count > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(25)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("onComplete should be invoked once after cancellation", 0L, completed.count)
            assertNull("Cancelled export must complete with null document", resultDoc.get())
            assertFalse("Busy flag must reset after cancellation", vm.busy.first())
            assertTrue("Page source must be closed on cancellation", sourceClosed.get())
            assertTrue(
                "Cancellation must stop before rendering all pages (rendered=${renderedPages.get()})",
                renderedPages.get() <= 2,
            )
            assertTrue(
                "User cancellation must suppress failure notifications (got=$notifications)",
                notifications.isEmpty(),
            )
            assertTrue(
                "Cancelled export must not persist a document",
                vm.store.listDocuments().none { it.name.contains("Cancelled Scan") },
            )
            val docsDir = File(app.filesDir, "documents")
            val residualTempFiles = docsDir.listFiles().orEmpty().filter { it.name.startsWith(".tmp_scan_") }
            val residualScratchDirs = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith(".tmp_scan_scratch_") }
            assertTrue("No .tmp_scan_* files should remain", residualTempFiles.isEmpty())
            assertTrue("No .tmp_scan_scratch_* dirs should remain", residualScratchDirs.isEmpty())
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun cancelScannedDocumentExport_whilePendingNotificationPermission_closesSourceAndSkipsPendingExecution() = runBlocking {
        val sourceClosed = AtomicBoolean(false)
        val finishedResult = AtomicReference<Boolean?>(null)
        val renderedPages = AtomicInteger(0)

        val source = object : ScannedPageSource {
            override val pageCount: Int = 2

            override fun renderPage(index: Int): ScannedPagePayload {
                renderedPages.incrementAndGet()
                return ScannedPagePayload(
                    bitmap = Bitmap.createBitmap(100, 140, Bitmap.Config.ARGB_8888),
                    encoding = ScannedPageEncoding.COLOR_JPEG,
                    recycleAfterEmbed = true,
                )
            }

            override fun close() {
                sourceClosed.set(true)
            }
        }

        vm.stagePendingScanExportAction(
            source = source,
            title = "Pending Permission Scan.pdf",
            exportOptions = ScanExportOptions(embedOcrText = false),
            onFinished = { saved -> finishedResult.set(saved) },
        )

        vm.cancelScannedDocumentExport()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Pending source must be closed immediately on cancel", sourceClosed.get())
        assertEquals("Pending export callback must receive false", false, finishedResult.get())

        // Resuming the notification callback after cancellation must be a no-op
        vm.executePendingNotificationAction()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("No pages should be rendered after pending export was cancelled", 0, renderedPages.get())
    }

    @Test
    fun createScannedDocument_lowStorageFailure_routesToOnFailureMessageWhenSuppressedAndNotifiesOtherwise() = runBlocking {
        vm.store.storagePreflightChecker = StoragePreflightChecker(availableBytesProvider = { 0L })

        val notifications = Collections.synchronizedList(mutableListOf<String>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.snackbarEvents.collect { event ->
                if (event.message.isNotBlank()) {
                    notifications.add(event.message)
                }
            }
        }

        fun makeSource(): ScannedPageSource = object : ScannedPageSource {
            override val pageCount: Int = 1

            override fun renderPage(index: Int): ScannedPagePayload = ScannedPagePayload(
                bitmap = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888),
                encoding = ScannedPageEncoding.COLOR_JPEG,
                recycleAfterEmbed = true,
            )

            override fun close() = Unit
        }

        try {
            // 1. suppressFailureNotification = true -> suppresses global snackbar and invokes onFailureMessage
            val forwardedError = AtomicReference<String?>(null)
            val completed1 = CountDownLatch(1)
            vm.createScannedDocument(
                source = makeSource(),
                title = "Low Storage Scanner.pdf",
                exportOptions = ScanExportOptions(embedOcrText = false),
                suppressFailureNotification = true,
                onFailureMessage = { msg -> forwardedError.set(msg) },
                onComplete = { completed1.countDown() },
            )
            val deadline1 = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (completed1.count > 0 && System.nanoTime() < deadline1) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(20)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("First low-storage export should complete", 0L, completed1.count)
            assertTrue(
                "Expected storage error to be forwarded via onFailureMessage",
                !forwardedError.get().isNullOrBlank(),
            )
            assertTrue(
                "Global snackbar must be suppressed when suppressFailureNotification=true (got=$notifications)",
                notifications.isEmpty(),
            )

            // 2. suppressFailureNotification = false -> posts storage error to global snackbar
            val completed2 = CountDownLatch(1)
            vm.createScannedDocument(
                source = makeSource(),
                title = "Low Storage Global.pdf",
                exportOptions = ScanExportOptions(embedOcrText = false),
                suppressFailureNotification = false,
                onComplete = { completed2.countDown() },
            )
            val deadline2 = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (completed2.count > 0 && System.nanoTime() < deadline2) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(20)
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("Second low-storage export should complete", 0L, completed2.count)
            assertTrue(
                "Global snackbar should receive storage error when suppressFailureNotification=false",
                notifications.isNotEmpty(),
            )
        } finally {
            collectJob.cancel()
        }
    }
}
