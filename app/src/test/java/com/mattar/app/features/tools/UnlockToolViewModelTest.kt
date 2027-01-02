package com.mattar.app.features.tools

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.ToolOperationOutcome
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfPasswordHelper
import kotlinx.coroutines.launch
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnlockToolViewModelTest {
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
    fun removePasswordFromDocumentAsync_unencryptedFileIsNonDestructive() {
        val vm = AppViewModel(app)
        val doc = vm.store.createTemplateDocument(name = "Plain.pdf", template = PageTemplate.BLANK)!!
        val beforeBytes = doc.file.readBytes()

        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<PdfDocument?>(null)
        vm.removePasswordFromDocumentAsync(
            doc = doc,
            onComplete = { updated ->
                resultRef.set(updated)
                completed.set(true)
            },
        )
        drainMainUntil { completed.get() }

        assertTrue("Expected completion callback for unencrypted document", completed.get())
        assertNull("Unencrypted document should not be rewritten", resultRef.get())
        assertNull("Password prompt must not appear for unencrypted document", vm.passwordPrompt.value)
        assertTrue(beforeBytes.contentEquals(doc.file.readBytes()))
    }

    @Test
    fun removePasswordFromDocumentAsync_encryptedFileDecryptsAndClearsCachedPassword() {
        val vm = AppViewModel(app)
        val plain = vm.store.createTemplateDocument(name = "Secret.pdf", template = PageTemplate.BLANK)!!
        val encTemp = File(app.cacheDir, "secret_enc_${System.nanoTime()}.pdf")
        try {
            assertTrue(
                PdfPasswordHelper.encryptFile(
                    plain.file,
                    encTemp,
                    EncryptionConfig(userPassword = "open-sesame"),
                ),
            )
            val encryptedDoc = vm.store.replaceFile(
                doc = plain,
                source = encTemp,
                knownPageCount = 1,
                isEncrypted = true,
            )!!
            assertTrue(encryptedDoc.isEncrypted)

            val doneLatch = CountDownLatch(1)
            val updatedRef = AtomicReference<PdfDocument?>(null)
            vm.removePasswordFromDocumentAsync(
                doc = encryptedDoc,
                onComplete = { updated ->
                    updatedRef.set(updated)
                    doneLatch.countDown()
                },
            )

            drainMainUntil { vm.passwordPrompt.value != null }
            assertNotNull("Expected password prompt for encrypted document", vm.passwordPrompt.value)

            vm.submitToolPassword("open-sesame")
            drainMainUntil { doneLatch.count == 0L }
            assertTrue("Expected unlock to complete", doneLatch.await(1, TimeUnit.SECONDS))

            val updated = updatedRef.get()
            assertNotNull("Expected decrypted document", updated)
            assertFalse("Document should no longer be marked encrypted", updated!!.isEncrypted)
            assertFalse("PDF file on disk should no longer be encrypted", PdfPasswordHelper.isPasswordProtected(updated.file))
            assertNull("Cached session password should be cleared", vm.getCachedPassword(updated.id))
        } finally {
            encTemp.delete()
        }
    }

    @Test
    fun removePasswordFromDocumentAsync_cancelledPromptInvokesOnCancelledAndKeepsEncryption() {
        val vm = AppViewModel(app)
        val plain = vm.store.createTemplateDocument(name = "LockedCancel.pdf", template = PageTemplate.BLANK)!!
        val encTemp = File(app.cacheDir, "locked_cancel_${System.nanoTime()}.pdf")
        try {
            assertTrue(
                PdfPasswordHelper.encryptFile(
                    plain.file,
                    encTemp,
                    EncryptionConfig(userPassword = "keep-locked"),
                ),
            )
            val encryptedDoc = vm.store.replaceFile(
                doc = plain,
                source = encTemp,
                knownPageCount = 1,
                isEncrypted = true,
            )!!

            val cancelled = AtomicBoolean(false)
            val completed = AtomicBoolean(false)
            vm.removePasswordFromDocumentAsync(
                doc = encryptedDoc,
                onCancelled = { cancelled.set(true) },
                onComplete = { completed.set(true) },
            )

            drainMainUntil { vm.passwordPrompt.value != null }
            assertNotNull(vm.passwordPrompt.value)

            vm.dismissToolPasswordPrompt()
            drainMainUntil { cancelled.get() }

            assertTrue("Expected onCancelled callback", cancelled.get())
            assertFalse("onComplete should not fire when onCancelled is provided", completed.get())
            assertTrue("PDF should remain encrypted after cancellation", PdfPasswordHelper.isPasswordProtected(encryptedDoc.file))
        } finally {
            encTemp.delete()
        }
    }

    @Test
    fun removePasswordFromDocumentAsync_unencryptedFileEmitsInfoOutcomeWithoutSnackbar() {
        val vm = AppViewModel(app)
        val doc = vm.store.createTemplateDocument(name = "AlreadyOpen.pdf", template = PageTemplate.BLANK)!!
        val outcomeRef = AtomicReference<ToolOperationOutcome<PdfDocument>?>(null)
        val snackbarCount = java.util.concurrent.atomic.AtomicInteger(0)
        val collectJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            vm.snackbarEvents.collect { snackbarCount.incrementAndGet() }
        }
        try {
            vm.removePasswordFromDocumentAsync(
                doc = doc,
                onOutcome = { outcomeRef.set(it) },
            )
            drainMainUntil { outcomeRef.get() != null }

            val outcome = outcomeRef.get()
            assertTrue("Expected Info outcome, got $outcome", outcome is ToolOperationOutcome.Info)
            val info = outcome as ToolOperationOutcome.Info
            assertTrue(info.message.contains(app.getString(R.string.vm_document_not_password_protected, doc.name)))
            assertTrue("Redundant snackbar should be suppressed when onOutcome is supplied", snackbarCount.get() == 0)
        } finally {
            collectJob.cancel()
        }
    }
}
