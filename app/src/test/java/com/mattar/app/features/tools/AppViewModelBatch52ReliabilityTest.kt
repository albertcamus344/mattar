package com.mattar.app.features.tools

import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.ToolOperationOutcome
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PageTemplate
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfPasswordHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelBatch52ReliabilityTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PdfBoxRuntime.ensureInitialized(app)
    }

    private fun drainMainUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun pdfDocumentOperations_extractPages_cooperativelyCancelsAndDeletesPartialOutput() {
        val vm = AppViewModel(app)
        val doc = vm.store.createTemplateDocument(name = "CancelExtract.pdf", template = PageTemplate.BLANK)!!
        val pdfOps = PdfDocumentOperations(app)
        val dest = File(app.cacheDir, "cancelled_extract_${System.nanoTime()}.pdf")
        try {
            var checks = 0
            var threwCancel = false
            try {
                pdfOps.extractPages(
                    file = doc.file,
                    pageIndices = listOf(0),
                    destination = dest,
                    ensureActive = {
                        checks++
                        throw CancellationException("user cancelled")
                    },
                )
            } catch (_: CancellationException) {
                threwCancel = true
            }
            assertTrue("Expected CancellationException to propagate", threwCancel)
            assertTrue("Expected ensureActive to be called", checks > 0)
            assertFalse("Partial destination file must be cleaned up on cancellation", dest.exists())
        } finally {
            dest.delete()
        }
    }

    @Test
    fun savedStateHandle_persistsAndRestoresPendingSystemSavesWithLaunchDedup() {
        val handle = SavedStateHandle()
        val vm1 = AppViewModel(app, savedStateHandle = handle)
        val doc = vm1.store.createTemplateDocument(name = "SaveRestore.pdf", template = PageTemplate.BLANK)!!

        vm1.requestSystemSave(listOf(doc))
        val firstSave = vm1.activeSystemSave.value
        assertNotNull("Expected active system save request", firstSave)
        assertFalse(firstSave!!.launchDispatched)
        assertEquals(listOf(doc.id), firstSave.docIds)

        vm1.markActiveSystemSaveDispatched()
        assertTrue(vm1.activeSystemSave.value!!.launchDispatched)

        // Simulate Activity/ViewModel recreation sharing the same SavedStateHandle.
        val vm2 = AppViewModel(app, savedStateHandle = handle)
        val restored = vm2.activeSystemSave.value
        assertNotNull("Expected system save request to survive SavedStateHandle recreation", restored)
        assertEquals(firstSave.docIds, restored!!.docIds)
        assertEquals(firstSave.suggestedFileName, restored.suggestedFileName)
        assertTrue("launchDispatched flag should survive recreation", restored.launchDispatched)

        vm2.onSystemSavePdfResult(
            targetUri = null,
            defaultMode = com.mattar.app.model.EditorMode.Edit,
            onOpenDocument = { _, _ -> },
        )
        assertNull("Cancelling active save should clear queue", vm2.activeSystemSave.value)
    }

    @Test
    fun savedStateHandle_restoresPendingNotificationActionForCompressAndScanFallback() {
        val handle = SavedStateHandle()
        val vm1 = AppViewModel(app, savedStateHandle = handle)
        val doc = vm1.store.createTemplateDocument(name = "NotifRestore.pdf", template = PageTemplate.BLANK)!!

        vm1.stagePendingCompressAction(doc)

        // Recreate ViewModel with same SavedStateHandle; pending compress action should still be staged.
        val vm2 = AppViewModel(app, savedStateHandle = handle)
        assertEquals(AppViewModel.NOTIF_ACTION_COMPRESS, handle.get<String>(AppViewModel.KEY_PENDING_NOTIF_ACTION_KIND))
        vm2.executePendingNotificationAction()
        assertNull("Action should be cleared after execution", handle.get<String>(AppViewModel.KEY_PENDING_NOTIF_ACTION_KIND))

        // Simulate a staged scan notification action surviving SavedStateHandle recreation
        // while in-memory scanned pages were lost across process death.
        val scanHandle = SavedStateHandle(
            mapOf(AppViewModel.KEY_PENDING_NOTIF_ACTION_KIND to AppViewModel.NOTIF_ACTION_SCAN),
        )
        val vm4 = AppViewModel(app, savedStateHandle = scanHandle)
        val lastSnackbar = AtomicReference<String?>(null)
        val collectJob = CoroutineScope(Dispatchers.Unconfined).launch {
            vm4.snackbarEvents.collect { event ->
                lastSnackbar.set(event.message)
            }
        }
        try {
            vm4.executePendingNotificationAction()
            drainMainUntil { lastSnackbar.get() != null }
            assertEquals(app.getString(R.string.vm_scan_retry_after_restart), lastSnackbar.get())
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun cancelledToolOperation_clearsOwnedPasswordPromptAndInvokesOnCancelledAfterExit() {
        val vm = AppViewModel(app)
        val plain = vm.store.createTemplateDocument(name = "CancelPrompt.pdf", template = PageTemplate.BLANK)!!
        val encTemp = File(app.cacheDir, "cancel_prompt_${System.nanoTime()}.pdf")
        try {
            assertTrue(
                PdfPasswordHelper.encryptFile(
                    plain.file,
                    encTemp,
                    EncryptionConfig(userPassword = "pw-123"),
                ),
            )
            val encryptedDoc = vm.store.replaceFile(
                doc = plain,
                source = encTemp,
                knownPageCount = 1,
                isEncrypted = true,
            )!!

            val cancelledCount = AtomicInteger(0)
            val job = vm.removePasswordFromDocumentAsync(
                doc = encryptedDoc,
                onCancelled = { cancelledCount.incrementAndGet() },
                onOutcome = {},
            )

            drainMainUntil { vm.passwordPrompt.value != null }
            assertNotNull("Expected password prompt while waiting for unlock", vm.passwordPrompt.value)
            assertFalse("Sheet-scoped tool op must not raise global busy overlay", vm.busy.value)

            job.cancel()
            drainMainUntil { cancelledCount.get() > 0 && vm.passwordPrompt.value == null }

            assertEquals("onCancelled should fire once after worker exits", 1, cancelledCount.get())
            assertNull("Cancelling owner tool job must clear its password prompt", vm.passwordPrompt.value)
        } finally {
            encTemp.delete()
        }
    }

    @Test
    fun perDocumentActiveGuard_rejectsOverlappingToolOperationOnSameDocument() {
        val vm = AppViewModel(app)
        val plain = vm.store.createTemplateDocument(name = "GuardDoc.pdf", template = PageTemplate.BLANK)!!
        val encTemp = File(app.cacheDir, "guard_doc_${System.nanoTime()}.pdf")
        try {
            assertTrue(
                PdfPasswordHelper.encryptFile(
                    plain.file,
                    encTemp,
                    EncryptionConfig(userPassword = "pw-guard"),
                ),
            )
            val encryptedDoc = vm.store.replaceFile(
                doc = plain,
                source = encTemp,
                knownPageCount = 1,
                isEncrypted = true,
            )!!

            val firstCancelled = AtomicBoolean(false)
            val firstJob = vm.removePasswordFromDocumentAsync(
                doc = encryptedDoc,
                onCancelled = { firstCancelled.set(true) },
                onOutcome = {},
            )
            drainMainUntil { vm.passwordPrompt.value != null }

            val secondOutcome = AtomicReference<ToolOperationOutcome<*>?>(null)
            vm.removePasswordFromDocumentAsync(
                doc = encryptedDoc,
                onOutcome = { secondOutcome.set(it) },
            )
            drainMainUntil { secondOutcome.get() != null }

            val rejected = secondOutcome.get()
            assertTrue("Overlapping tool op on same doc should fail cleanly, got $rejected", rejected is ToolOperationOutcome.Failed)
            assertEquals(
                app.getString(R.string.vm_tool_operation_in_progress),
                (rejected as ToolOperationOutcome.Failed).message,
            )

            firstJob.cancel()
            drainMainUntil { firstCancelled.get() }
        } finally {
            encTemp.delete()
        }
    }
}
