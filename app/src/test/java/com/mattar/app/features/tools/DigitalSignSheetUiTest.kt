package com.mattar.app.features.tools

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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.pdf.DigitalCertConfig
import com.mattar.app.pdf.PadesSigningAndBatchRedactionTest
import com.mattar.app.pdf.SigningCertificateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
                    onOpenInteractiveSign = {},
                )
            }
        }

        composeRule.onNodeWithText("Sign").assertIsDisplayed()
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
                    onOpenInteractiveSign = {},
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
                    onOpenInteractiveSign = {},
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
                        onOpenInteractiveSign = {},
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
        composeRule.onNodeWithContentDescription("Close Sign").assertIsNotEnabled()

        // Simulate failure -> sheet stays open with credentials intact for retry
        isSubmitting = false
        errorMessage = "Digital signing failed. Verify your certificate and try again."
        composeRule.waitForIdle()
        assertFalse(testP12.all { it == 0.toByte() })
        composeRule.onNodeWithText("Digital signing failed. Verify your certificate and try again.")
            .performScrollTo()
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
}
