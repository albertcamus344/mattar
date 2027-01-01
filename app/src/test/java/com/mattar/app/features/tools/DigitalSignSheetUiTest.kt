package com.mattar.app.features.tools

import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.pdf.DigitalCertConfig
import com.mattar.app.pdf.PadesSigningAndBatchRedactionTest
import com.mattar.app.pdf.PdfSigningSupport
import com.mattar.app.pdf.SigningCertificateSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DigitalSignSheetUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun p12Mode_disablesCertifyWithoutCertificate() {
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                DigitalSignSheetContent(
                    docName = "Contract_2026.pdf",
                    onDismiss = {},
                    onCertifyDocument = {},
                )
            }
        }

        composeRule.onNodeWithText("Digital certificate").assertIsDisplayed()
        composeRule.onNodeWithText("Open interactive Fill and Sign").assertDoesNotExist()
        composeRule.onNodeWithText("No certificate selected").assertIsDisplayed()
        composeRule.onNodeWithText("Sign and certify PDF").assertIsNotEnabled()
    }

    @Test
    fun p12Mode_validatesPasswordInlineAndEnablesCertifyWhenUnlocked() {
        val testP12 = PadesSigningAndBatchRedactionTest.generateTestPkcs12(
            subjectCn = "Jane Doe",
            issuerCn = "DigiCert Test CA",
            password = "correct-password",
        )
        var capturedConfig: DigitalCertConfig? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                DigitalSignSheetContent(
                    docName = "Contract_2026.pdf",
                    onDismiss = {},
                    onCertifyDocument = { capturedConfig = it },
                    initialPkcs12Bytes = testP12,
                    initialPkcs12FileName = "jane_doe_2026.p12",
                )
            }
        }

        composeRule.onNodeWithText("jane_doe_2026.p12").assertIsDisplayed()
        composeRule.onNodeWithText("Sign and certify PDF").assertIsNotEnabled()

        // Wrong password shows inline error and keeps CTA disabled
        composeRule.onNodeWithText("Certificate password").performTextInput("wrong")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Incorrect certificate password or locked certificate file.").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Sign and certify PDF").assertIsNotEnabled()

        // Valid password unlocks issuer metadata and enables CTA
        composeRule.onNodeWithText("•••••").performTextClearance()
        composeRule.onNodeWithText("Certificate password").performTextInput("correct-password")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Issued by DigiCert Test CA", substring = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Sign and certify PDF").assertIsEnabled()
        composeRule.onNodeWithText("Sign and certify PDF").performClick()

        assertNotNull(capturedConfig)
        assertEquals("Jane Doe", capturedConfig?.signerName)
        assertTrue(capturedConfig?.certificateSource is SigningCertificateSource.Pkcs12)
        capturedConfig?.certificateSource?.clearSensitiveMaterial()
    }

    @Test
    fun localSelfSignedMode_displaysTrustNoticeAndSubmitsLocalSelfSignedSource() {
        var capturedConfig: DigitalCertConfig? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                DigitalSignSheetContent(
                    docName = "Contract_2026.pdf",
                    onDismiss = {},
                    onCertifyDocument = { capturedConfig = it },
                )
            }
        }

        // Switch to On-device signature
        composeRule.onNodeWithText("On-device signature").performClick()

        // Plain-language trust limitation notice must be visible
        composeRule.onNodeWithText("Device signature key").assertIsDisplayed()
        composeRule.onNodeWithText("unverified", substring = true).assertIsDisplayed()

        // Disabled until signer name is entered
        composeRule.onNodeWithText("Sign and certify PDF").assertIsNotEnabled()

        composeRule.onNodeWithText("Signer name").performTextInput("Alex Rivera")
        composeRule.onNodeWithText("Sign and certify PDF").assertIsEnabled()
        composeRule.onNodeWithText("Sign and certify PDF").performClick()

        assertNotNull(capturedConfig)
        assertEquals("Alex Rivera", capturedConfig?.signerName)
        assertTrue(capturedConfig?.certificateSource is SigningCertificateSource.LocalSelfSigned)
    }

    @Test
    fun p12Mode_failedSubmitRetainsCredentialsForRetryAndZeroesOnDispose() {
        val testP12 = PadesSigningAndBatchRedactionTest.generateTestPkcs12(
            subjectCn = "Jane Doe",
            issuerCn = "DigiCert Test CA",
            password = "correct-password",
        )
        val capturedConfigs = mutableListOf<DigitalCertConfig>()
        var showSheet by mutableStateOf(true)
        var isSubmitting by mutableStateOf(false)
        var errorMessage by mutableStateOf<String?>(null)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                if (showSheet) {
                    DigitalSignSheetContent(
                        docName = "Contract_2026.pdf",
                        onDismiss = { showSheet = false },
                        onCertifyDocumentWithCopy = { cfg, _ -> capturedConfigs.add(cfg) },
                        initialPkcs12Bytes = testP12,
                        initialPkcs12FileName = "jane_doe_2026.p12",
                        isSubmitting = isSubmitting,
                        errorMessage = errorMessage,
                        dismissOnSubmit = false,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Certificate password").performTextInput("correct-password")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Issued by DigiCert Test CA", substring = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // First signing attempt submits a defensive copy and simulates async failure
        composeRule.onNodeWithText("Sign and certify PDF").assertIsEnabled().performClick()
        assertEquals(1, capturedConfigs.size)
        val firstSource = capturedConfigs[0].certificateSource as SigningCertificateSource.Pkcs12
        firstSource.clearSensitiveMaterial()

        // Simulate submission in progress -> Close disabled
        isSubmitting = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close Digital certificate").assertIsNotEnabled()

        // Simulate failure -> sheet stays open with credentials intact for retry
        isSubmitting = false
        errorMessage = "Digital signing failed. Verify your certificate and try again."
        composeRule.waitForIdle()
        assertFalse(testP12.all { it == 0.toByte() })
        composeRule.onNodeWithText("Digital signing failed. Verify your certificate and try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Sign and certify PDF")
            .assertIsEnabled()
            .performClick()

        assertEquals(2, capturedConfigs.size)
        val secondSource = capturedConfigs[1].certificateSource as SigningCertificateSource.Pkcs12
        assertFalse(secondSource.bytes.all { it == 0.toByte() })
        secondSource.clearSensitiveMaterial()

        // Disposing the sheet zeroes the in-memory PKCS#12 bytes
        showSheet = false
        composeRule.waitForIdle()
        assertTrue(testP12.all { it == 0.toByte() })
    }

    @Test
    fun loadCertificateFromUri_rejectsDisallowedExternalUris() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedError = context.getString(R.string.tools_sign_cert_disallowed_uri)

        val privateFile = File(context.filesDir, "secret.p12").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val privateFileResult = loadCertificateFromUri(context, Uri.fromFile(privateFile))
            assertTrue(privateFileResult is CertificateUriLoadResult.Error)
            assertEquals(expectedError, (privateFileResult as CertificateUriLoadResult.Error).message)

            val ownProviderUri = Uri.parse("content://${context.packageName}.fileprovider/certs/secret.p12")
            val ownProviderResult = loadCertificateFromUri(context, ownProviderUri)
            assertTrue(ownProviderResult is CertificateUriLoadResult.Error)
            assertEquals(expectedError, (ownProviderResult as CertificateUriLoadResult.Error).message)
        } finally {
            privateFile.delete()
        }
    }

    @Test
    fun loadCertificateFromUri_failsFastOnOversizedOpenableColumnsSize() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://com.example.docs/certs/huge.p12")
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any>("huge.p12", PdfSigningSupport.MAX_PKCS12_BYTES.toLong() + 1L))
        }
        val shadowResolver = Shadows.shadowOf(context.contentResolver)
        val provider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true

            override fun query(
                u: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ) = cursor

            override fun getType(u: Uri): String? = null

            override fun insert(u: Uri, values: android.content.ContentValues?): Uri? = null

            override fun delete(u: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

            override fun update(
                u: Uri,
                values: android.content.ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int = 0
        }
        shadowResolver.registerInputStream(uri, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("com.example.docs", provider)

        val result = loadCertificateFromUri(context, uri)
        assertTrue(result is CertificateUriLoadResult.Error)
        assertEquals(
            context.getString(R.string.tools_sign_cert_too_large, 2),
            (result as CertificateUriLoadResult.Error).message,
        )
    }

    @Test
    fun loadCertificateFromUri_rejectsOversizedStreamAndLoadsValidStream() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowResolver = Shadows.shadowOf(context.contentResolver)

        val oversizedUri = Uri.parse("content://com.example.stream/certs/overflow.p12")
        shadowResolver.registerInputStream(oversizedUri, ByteArrayInputStream(ByteArray(128) { 0x2A }))
        val oversizedResult = loadCertificateFromUri(context, oversizedUri, maxBytes = 64)
        assertTrue(oversizedResult is CertificateUriLoadResult.Error)
        assertEquals(
            context.getString(R.string.tools_sign_cert_too_large, 1),
            (oversizedResult as CertificateUriLoadResult.Error).message,
        )

        val validPayload = byteArrayOf(10, 20, 30, 40)
        val validUri = Uri.parse("content://com.example.stream/certs/valid.p12")
        shadowResolver.registerInputStream(validUri, ByteArrayInputStream(validPayload))
        val validResult = loadCertificateFromUri(context, validUri, maxBytes = 64)
        assertTrue(validResult is CertificateUriLoadResult.Loaded)
        val loaded = validResult as CertificateUriLoadResult.Loaded
        assertEquals("valid.p12", loaded.displayName)
        assertArrayEquals(validPayload, loaded.bytes)
    }

    @Test
    fun p12Mode_displaysPlainLanguageErrorForOversizedCertificate() {
        val oversized = ByteArray(PdfSigningSupport.MAX_PKCS12_BYTES + 1) { 0x33 }
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                DigitalSignSheetContent(
                    docName = "Contract_2026.pdf",
                    onDismiss = {},
                    onCertifyDocument = {},
                    initialPkcs12Bytes = oversized,
                    initialPkcs12FileName = "huge.p12",
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("too large", substring = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Sign and certify PDF").assertIsNotEnabled()
    }
}
