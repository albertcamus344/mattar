package com.mattar.app.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateException

class PdfSigningSupportErrorMappingTest {
    @Test
    fun mapCertificateError_mapsPasswordErrorsToPlainLanguage() {
        val macResult = PdfSigningSupport.mapCertificateError(
            IOException("keystore password was incorrect: PKCS#12 mac verify error"),
        )
        assertTrue(macResult.isPasswordError)
        assertEquals("Incorrect certificate password or locked certificate file.", macResult.message)
        assertNoTechnicalJargon(macResult.message)

        val unrecoverableResult = PdfSigningSupport.mapCertificateError(
            UnrecoverableKeyException("Cannot recover key from PKCS#12"),
        )
        assertTrue(unrecoverableResult.isPasswordError)
        assertEquals("Incorrect certificate password or locked certificate file.", unrecoverableResult.message)
        assertNoTechnicalJargon(unrecoverableResult.message)
    }

    @Test
    fun mapCertificateError_mapsStructuredCertificateLoadExceptions() {
        val missingKey = PdfSigningSupport.mapCertificateError(
            PdfSigningSupport.CertificateLoadException(
                PdfSigningSupport.CertificateErrorReason.MISSING_SIGNING_KEY,
                "raw PKCS#12 error",
            ),
        )
        assertFalse(missingKey.isPasswordError)
        assertEquals("This certificate file does not include a signing key.", missingKey.message)
        assertNoTechnicalJargon(missingKey.message)

        val unlockFailed = PdfSigningSupport.mapCertificateError(
            PdfSigningSupport.CertificateLoadException(
                PdfSigningSupport.CertificateErrorReason.UNLOCK_KEY_FAILED,
                "raw key unlock error",
            ),
        )
        assertTrue(unlockFailed.isPasswordError)
        assertEquals("Incorrect certificate password or locked certificate file.", unlockFailed.message)
        assertNoTechnicalJargon(unlockFailed.message)

        val missingCert = PdfSigningSupport.mapCertificateError(
            PdfSigningSupport.CertificateLoadException(
                PdfSigningSupport.CertificateErrorReason.MISSING_CERTIFICATE,
                "raw missing X.509 cert",
            ),
        )
        assertFalse(missingCert.isPasswordError)
        assertEquals("This certificate file is missing a signing certificate.", missingCert.message)
        assertNoTechnicalJargon(missingCert.message)

        val unsupported = PdfSigningSupport.mapCertificateError(
            PdfSigningSupport.CertificateLoadException(
                PdfSigningSupport.CertificateErrorReason.UNSUPPORTED_CERTIFICATE,
                "raw X.509 unsupported",
            ),
        )
        assertFalse(unsupported.isPasswordError)
        assertEquals(
            "This certificate file uses an unsupported format. Choose a .p12 or .pfx file.",
            unsupported.message,
        )
        assertNoTechnicalJargon(unsupported.message)
    }

    @Test
    fun mapCertificateError_mapsGenericAndMalformedExceptionsWithoutLeakingRawMessage() {
        val rawSecret = "java.security.cert.CertificateException: X.509 ASN.1 tag 0x17 unexpected"
        val certExResult = PdfSigningSupport.mapCertificateError(CertificateException(rawSecret))
        assertFalse(certExResult.isPasswordError)
        assertEquals(
            "Couldn't read this certificate file. Check that it is a valid .p12 or .pfx file and try again.",
            certExResult.message,
        )
        assertNoTechnicalJargon(certExResult.message)
        assertFalse(certExResult.message.contains("ASN.1"))

        val genericResult = PdfSigningSupport.mapCertificateError(
            KeyStoreException("internal PKCS#12 provider failure"),
        )
        assertFalse(genericResult.isPasswordError)
        assertEquals(
            "Couldn't read this certificate file. Check that it is a valid .p12 or .pfx file and try again.",
            genericResult.message,
        )
        assertNoTechnicalJargon(genericResult.message)
    }

    @Test
    fun inspectPkcs12_withEmptyOrCorruptedBytesReturnsPlainLanguageError() {
        val emptyResult = PdfSigningSupport.inspectPkcs12(
            bytes = ByteArray(0),
            password = "secret".toCharArray(),
        )
        assertTrue(emptyResult is CertificateInspectionResult.Invalid)
        val emptyMsg = (emptyResult as CertificateInspectionResult.Invalid).message
        assertEquals("Certificate file is empty.", emptyMsg)
        assertNoTechnicalJargon(emptyMsg)

        val corruptedResult = PdfSigningSupport.inspectPkcs12(
            bytes = "not-a-valid-certificate".toByteArray(),
            password = "secret".toCharArray(),
        )
        assertTrue(corruptedResult is CertificateInspectionResult.Invalid)
        val corruptedMsg = (corruptedResult as CertificateInspectionResult.Invalid).message
        assertTrue(corruptedMsg.isNotBlank())
        assertNoTechnicalJargon(corruptedMsg)
    }

    @Test
    fun inspectPkcs12_rejectsOversizedByteArrayWithPlainLanguageError() {
        val oversized = ByteArray(PdfSigningSupport.MAX_PKCS12_BYTES + 1) { 0x42 }
        val result = PdfSigningSupport.inspectPkcs12(
            bytes = oversized,
            password = "secret".toCharArray(),
        )
        assertTrue(result is CertificateInspectionResult.Invalid)
        val invalid = result as CertificateInspectionResult.Invalid
        assertFalse(invalid.isPasswordError)
        assertTrue(invalid.message.contains("too large", ignoreCase = true))
        assertNoTechnicalJargon(invalid.message)
    }

    @Test
    fun loadPkcs12KeyMaterial_rejectsOversizedByteArray() {
        val oversized = ByteArray(PdfSigningSupport.MAX_PKCS12_BYTES + 1) { 0x11 }
        try {
            PdfSigningSupport.loadPkcs12KeyMaterial(oversized, "secret".toCharArray())
            fail("Expected CertificateLoadException for oversized PKCS#12 bytes")
        } catch (ex: PdfSigningSupport.CertificateLoadException) {
            assertEquals(PdfSigningSupport.CertificateErrorReason.FILE_TOO_LARGE, ex.reason)
            assertNoTechnicalJargon(ex.message.orEmpty())
        }
    }

    @Test
    fun readPkcs12StreamBounded_readsValidAndEmptyAndAbortsEarlyOnOverflow() {
        assertEquals(
            BoundedCertificateReadResult.Empty,
            PdfSigningSupport.readPkcs12StreamBounded(ByteArrayInputStream(ByteArray(0)), maxBytes = 64),
        )

        val exactPayload = ByteArray(64) { (it + 1).toByte() }
        val validResult = PdfSigningSupport.readPkcs12StreamBounded(
            ByteArrayInputStream(exactPayload),
            maxBytes = 64,
        )
        assertTrue(validResult is BoundedCertificateReadResult.Success)
        assertArrayEquals(exactPayload, (validResult as BoundedCertificateReadResult.Success).bytes)

        var totalBytesPulled = 0
        val infiniteStream = object : InputStream() {
            override fun read(): Int {
                totalBytesPulled++
                return 0x5A
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = minOf(len, 16)
                for (i in 0 until n) b[off + i] = 0x5A
                totalBytesPulled += n
                return n
            }
        }
        val overflowResult = PdfSigningSupport.readPkcs12StreamBounded(infiniteStream, maxBytes = 64)
        assertEquals(BoundedCertificateReadResult.TooLarge, overflowResult)
        assertEquals("Bounded reader must abort immediately at maxBytes + 1", 65, totalBytesPulled)
    }

    private fun assertNoTechnicalJargon(message: String) {
        assertFalse("Unexpected PKCS#12 jargon in: $message", message.contains("PKCS#12", ignoreCase = true))
        assertFalse("Unexpected X.509 jargon in: $message", message.contains("X.509", ignoreCase = true))
        assertFalse("Unexpected exception class name in: $message", message.contains("Exception"))
    }
}
