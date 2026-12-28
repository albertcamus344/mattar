package com.mattar.app.features

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.RestoreMode
import com.mattar.app.data.StorageBreakdown
import com.mattar.app.model.PageTemplate
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelStorageBreakdownTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        viewModelStore = ViewModelStore()
        File(app.filesDir, "documents").deleteRecursively()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    private fun createViewModel(): AppViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AppViewModel(app, Dispatchers.IO) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)[AppViewModel::class.java]
    }

    private suspend fun awaitStartup(vm: AppViewModel) {
        withTimeout(10_000L) {
            vm.libraryLoaded.first { it }
            while (vm.deferredMaintenanceJob == null) {
                delay(5L)
            }
            vm.deferredMaintenanceJob?.join()
        }
    }

    @Test
    fun startupRefreshAndThumbnailFlushDoNotTriggerStorageScan() = runBlocking(Dispatchers.IO) {
        val thumbDir = File(app.cacheDir, "thumbnails").apply { mkdirs() }
        File(thumbDir, "seed_thumb.png").writeBytes(ByteArray(4096) { 7 })

        val vm = createViewModel()
        awaitStartup(vm)

        // Startup deferred maintenance must not eagerly scan storage
        assertEquals(0L, vm.storageBreakdown.value.thumbnailsBytes)
        assertNull(vm.activeStorageBreakdownJob)

        val scanCount = AtomicInteger(0)
        vm.storageBreakdownProvider = {
            scanCount.incrementAndGet()
            vm.prefsStore.computeStorageBreakdown()
        }

        // Routine library refresh must not trigger computeStorageBreakdown()
        vm.refresh()
        vm.refresh()
        assertEquals(0, scanCount.get())
        assertNull(vm.activeStorageBreakdownJob)

        // Debounced thumbnail metadata flush must not trigger computeStorageBreakdown()
        val docId = vm.documents.value.firstOrNull()?.id ?: "doc-thumb-test"
        vm.pendingThumbnailPaths[docId] = File(thumbDir, "seed_thumb.png").absolutePath
        vm.scheduleThumbnailMetadataFlush()
        withTimeout(5_000L) {
            vm.thumbnailFlushJob?.join()
        }
        assertEquals(0, scanCount.get())
        assertNull(vm.activeStorageBreakdownJob)

        // Explicit on-demand refresh (as triggered by opening settings) computes storage
        vm.refreshStorageBreakdown()
        withTimeout(5_000L) {
            vm.activeStorageBreakdownJob?.join()
        }
        assertEquals(1, scanCount.get())
        assertTrue(vm.storageBreakdown.value.thumbnailsBytes >= 4096L)
    }

    @Test
    fun concurrentRefreshStorageBreakdownCallsCoalesceToSingleActiveScan() = runBlocking(Dispatchers.IO) {
        val vm = createViewModel()
        awaitStartup(vm)

        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val firstScanStarted = CountDownLatch(1)
        val allowFirstScanFinish = CountDownLatch(1)

        vm.storageBreakdownProvider = {
            val active = inFlight.incrementAndGet()
            maxConcurrent.accumulateAndGet(active, ::maxOf)
            try {
                val callNumber = totalCalls.incrementAndGet()
                if (callNumber == 1) {
                    firstScanStarted.countDown()
                    assertTrue(allowFirstScanFinish.await(5, TimeUnit.SECONDS))
                    StorageBreakdown(documentsBytes = 100L)
                } else {
                    StorageBreakdown(documentsBytes = 999L, tempCacheBytes = 42L)
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        vm.refreshStorageBreakdown()
        assertTrue(firstScanStarted.await(5, TimeUnit.SECONDS))

        // Overlapping requests while scan #1 is active should coalesce into one trailing rerun
        repeat(8) {
            vm.refreshStorageBreakdown()
        }
        allowFirstScanFinish.countDown()

        withTimeout(5_000L) {
            vm.activeStorageBreakdownJob?.join()
        }

        assertEquals(1, maxConcurrent.get())
        assertEquals(2, totalCalls.get())
        assertEquals(999L, vm.storageBreakdown.value.documentsBytes)
        assertEquals(42L, vm.storageBreakdown.value.tempCacheBytes)
    }

    @Test
    fun settingsStorageMutationsRefreshStorageBreakdown() = runBlocking(Dispatchers.IO) {
        val vm = createViewModel()
        awaitStartup(vm)

        val scanCount = AtomicInteger(0)
        vm.storageBreakdownProvider = {
            scanCount.incrementAndGet()
            vm.prefsStore.computeStorageBreakdown()
        }

        // 1. clearRenderCache() refreshes storageBreakdown immediately after clearing cache
        val workingDir = File(app.cacheDir, "working").apply { mkdirs() }
        File(workingDir, "render_temp.bin").writeBytes(ByteArray(4096) { 3 })
        vm.refreshStorageBreakdown()
        withTimeout(5_000L) {
            vm.activeStorageBreakdownJob?.join()
        }
        assertTrue(vm.storageBreakdown.value.tempCacheBytes >= 4096L)

        scanCount.set(0)
        vm.clearRenderCache()
        withTimeout(5_000L) {
            vm.storageBreakdown.first { it.tempCacheBytes == 0L }
            vm.activeStorageBreakdownJob?.join()
        }
        assertTrue("clearRenderCache should trigger storage refresh", scanCount.get() >= 1)
        assertEquals(0L, vm.storageBreakdown.value.tempCacheBytes)

        // 2. permanentlyDeleteDocument() removes the document and refreshes storageBreakdown
        val targetDoc = requireNotNull(
            vm.store.createTemplateDocument(name = "RemoveTarget.pdf", template = PageTemplate.BLANK),
        )
        vm.refresh()
        vm.refreshStorageBreakdown()
        withTimeout(5_000L) {
            vm.activeStorageBreakdownJob?.join()
        }
        val bytesBeforeDelete = vm.storageBreakdown.value.documentsBytes
        assertTrue(bytesBeforeDelete > 0L)

        scanCount.set(0)
        vm.permanentlyDeleteDocument(targetDoc)
        withTimeout(5_000L) {
            vm.storageBreakdown.first { it.documentsBytes < bytesBeforeDelete }
            vm.activeStorageBreakdownJob?.join()
        }
        assertTrue("permanentlyDeleteDocument should trigger storage refresh", scanCount.get() >= 1)
        assertTrue(vm.storageBreakdown.value.documentsBytes < bytesBeforeDelete)

        // 3. importWorkspaceBackupZip() refreshes storageBreakdown after restore completes
        val backupFile = tempFolder.newFile("workspace_backup.zip")
        val exportResult = vm.backupCoordinator.exportWorkspaceBackupZip(Uri.fromFile(backupFile))
        assertTrue(exportResult.isSuccess)

        val importScanLatch = CountDownLatch(1)
        vm.storageBreakdownProvider = {
            scanCount.incrementAndGet()
            val result = vm.prefsStore.computeStorageBreakdown()
            importScanLatch.countDown()
            result
        }
        scanCount.set(0)
        vm.importWorkspaceBackupZip(Uri.fromFile(backupFile), RestoreMode.MERGE)
        assertTrue(
            "importWorkspaceBackupZip should trigger storage refresh",
            importScanLatch.await(10, TimeUnit.SECONDS),
        )
        withTimeout(5_000L) {
            vm.busy.first { !it }
            vm.activeStorageBreakdownJob?.join()
        }
        assertTrue("importWorkspaceBackupZip should trigger storage refresh", scanCount.get() >= 1)
    }
}
