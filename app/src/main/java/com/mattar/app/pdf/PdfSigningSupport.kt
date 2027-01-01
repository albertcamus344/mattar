package com.mattar.app.pdf

import com.mattar.app.model.formatCertificateExpiry
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.CMSTypedData
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date
import java.util.Locale

/**
 * Certificate source selected by the user for PAdES (`adbe.pkcs7.detached`) signing.
 */
sealed class SigningCertificateSource {
    /**
     * External PKCS#12 (`.p12` / `.pfx`) bundle kept in memory only for the duration of signing.
     */
    class Pkcs12(
        val bytes: ByteArray,
        val password: CharArray,
    ) : SigningCertificateSource() {
        fun clear() {
            bytes.fill(0)
            password.fill('\u0000')
        }
    }

    /**
     * Local self-signed RSA-2048 X.509v3 key generated on-device for tamper-evident signing.
     */
    data class LocalSelfSigned(
        val commonName: String,
    ) : SigningCertificateSource()

    fun clearSensitiveMaterial() {
        if (this is Pkcs12) {
            clear()
        }
    }
}

/**
 * Display metadata extracted from a validated X.509 signing certificate.
 */
data class CertificateInspection(
    val subjectCn: String,
    val issuerCn: String,
    val notAfterMillis: Long,
    val formattedExpiry: String,
    val isExpired: Boolean,
)

sealed class CertificateInspectionResult {
    data class Valid(val info: CertificateInspection) : CertificateInspectionResult()

    data class Invalid(val message: String, val isPasswordError: Boolean = false) : CertificateInspectionResult()
}

sealed class BoundedCertificateReadResult {
    class Success(val bytes: ByteArray) : BoundedCertificateReadResult()

    data object Empty : BoundedCertificateReadResult()

    data object TooLarge : BoundedCertificateReadResult()
}

internal class LoadedKeyMaterial(
    val privateKey: PrivateKey,
    val certificateChain: Array<Certificate>,
    val signingCertificate: X509Certificate,
    val subjectCommonName: String,
) {
    fun clear() {
        runCatching {
            if (!privateKey.isDestroyed) {
                privateKey.destroy()
            }
        }
    }
}

/**
 * Standards-compliant PKCS#12 inspection, self-signed X.509v3 certificate generation,
 * and detached CMS `SignedData` (`adbe.pkcs7.detached`) signing backed by BouncyCastle.
 */
object PdfSigningSupport {
    /**
     * Upper bound on accepted PKCS#12 (`.p12` / `.pfx`) certificate bundles to prevent OOM
     * when reading untrusted user-selected streams into memory.
     */
    const val MAX_PKCS12_BYTES: Int = 2 * 1024 * 1024

    private const val STREAM_CHUNK_BYTES: Int = 8 * 1024
    private const val CERTIFICATE_TOO_LARGE_MESSAGE: String =
        "This certificate file is too large. Choose a .p12 or .pfx file under 2 MB."

    /**
     * Dedicated BouncyCastle provider instance to avoid Android's stripped built-in `"BC"` provider.
     */
    internal val bcProvider: BouncyCastleProvider by lazy { BouncyCastleProvider() }

    private class ZeroingByteArrayOutputStream : ByteArrayOutputStream() {
        fun clear() {
            buf.fill(0)
            count = 0
        }
    }

    /**
     * Reads at most [maxBytes] + 1 bytes from [input] in fixed chunks, aborting early on overflow
     * and zeroing all partial/temporary buffers on failure, overflow, or completion.
     */
    fun readPkcs12StreamBounded(
        input: InputStream,
        maxBytes: Int = MAX_PKCS12_BYTES,
    ): BoundedCertificateReadResult {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val chunk = ByteArray(STREAM_CHUNK_BYTES)
        val out = ZeroingByteArrayOutputStream()
        var totalRead = 0
        return try {
            while (true) {
                val maxToRead = minOf(chunk.size, (maxBytes + 1) - totalRead)
                val read = input.read(chunk, 0, maxToRead)
                if (read == -1) break
                totalRead += read
                if (totalRead > maxBytes) {
                    out.clear()
                    return BoundedCertificateReadResult.TooLarge
                }
                out.write(chunk, 0, read)
            }
            if (totalRead == 0) {
                BoundedCertificateReadResult.Empty
            } else {
                BoundedCertificateReadResult.Success(out.toByteArray())
            }
        } catch (t: Throwable) {
            out.clear()
            throw t
        } finally {
            chunk.fill(0)
            out.clear()
        }
    }

    private fun extractCommonName(dn: X500Name, fallback: String): String {
        val cnRdn = dn.getRDNs(BCStyle.CN).firstOrNull()?.first?.value?.let { IETFUtils.valueToString(it) }
        if (!cnRdn.isNullOrBlank()) return cnRdn
        val orgRdn = dn.getRDNs(BCStyle.O).firstOrNull()?.first?.value?.let { IETFUtils.valueToString(it) }
        if (!orgRdn.isNullOrBlank()) return orgRdn
        return fallback
    }

    fun inspectPkcs12(bytes: ByteArray, password: CharArray): CertificateInspectionResult {
        if (bytes.isEmpty()) {
            return CertificateInspectionResult.Invalid("Certificate file is empty.")
        }
        if (bytes.size > MAX_PKCS12_BYTES) {
            return CertificateInspectionResult.Invalid(CERTIFICATE_TOO_LARGE_MESSAGE)
        }
        val pwCopy = password.copyOf()
        return try {
            val loaded = loadPkcs12KeyMaterial(bytes, pwCopy)
            try {
                val cert = loaded.signingCertificate
                val holder = JcaX509CertificateHolder(cert)
                val subjectCn = extractCommonName(holder.subject, cert.subjectX500Principal.name)
                val issuerCn = extractCommonName(holder.issuer, cert.issuerX500Principal.name)
                val notAfter = cert.notAfter
                val notAfterInstant = notAfter.toInstant()
                CertificateInspectionResult.Valid(
                    CertificateInspection(
                        subjectCn = subjectCn,
                        issuerCn = issuerCn,
                        notAfterMillis = notAfter.time,
                        formattedExpiry = formatCertificateExpiry(notAfterInstant),
                        isExpired = notAfterInstant.isBefore(Instant.now()),
                    ),
                )
            } finally {
                loaded.clear()
            }
        } catch (t: Throwable) {
            mapCertificateError(t)
        } finally {
            pwCopy.fill('\u0000')
        }
    }

    internal enum class CertificateErrorReason {
        MISSING_SIGNING_KEY,
        UNLOCK_KEY_FAILED,
        MISSING_CERTIFICATE,
        UNSUPPORTED_CERTIFICATE,
        FILE_TOO_LARGE,
    }

    internal class CertificateLoadException(
        val reason: CertificateErrorReason,
        message: String,
        cause: Throwable? = null,
    ) : IllegalArgumentException(message, cause)

    internal fun mapCertificateError(t: Throwable): CertificateInspectionResult.Invalid {
        val loadException = t as? CertificateLoadException ?: t.cause as? CertificateLoadException
        if (loadException != null) {
            return when (loadException.reason) {
                CertificateErrorReason.MISSING_SIGNING_KEY -> CertificateInspectionResult.Invalid(
                    message = "This certificate file does not include a signing key.",
                    isPasswordError = false,
                )
                CertificateErrorReason.UNLOCK_KEY_FAILED -> CertificateInspectionResult.Invalid(
                    message = "Incorrect certificate password or locked certificate file.",
                    isPasswordError = true,
                )
                CertificateErrorReason.MISSING_CERTIFICATE -> CertificateInspectionResult.Invalid(
                    message = "This certificate file is missing a signing certificate.",
                    isPasswordError = false,
                )
                CertificateErrorReason.UNSUPPORTED_CERTIFICATE -> CertificateInspectionResult.Invalid(
                    message = "This certificate file uses an unsupported format. Choose a .p12 or .pfx file.",
                    isPasswordError = false,
                )
                CertificateErrorReason.FILE_TOO_LARGE -> CertificateInspectionResult.Invalid(
                    message = CERTIFICATE_TOO_LARGE_MESSAGE,
                    isPasswordError = false,
                )
            }
        }
        val msg = t.message.orEmpty().lowercase(Locale.US)
        val causeMsg = t.cause?.message.orEmpty().lowercase(Locale.US)
        val combinedMsg = "$msg $causeMsg"
        val isPasswordErr = t is java.security.UnrecoverableKeyException ||
            t.cause is java.security.UnrecoverableKeyException ||
            combinedMsg.contains("mac") ||
            combinedMsg.contains("password") ||
            combinedMsg.contains("padding") ||
            combinedMsg.contains("keystore")
        return CertificateInspectionResult.Invalid(
            message = if (isPasswordErr) {
                "Incorrect certificate password or locked certificate file."
            } else {
                "Couldn't read this certificate file. Check that it is a valid .p12 or .pfx file and try again."
            },
            isPasswordError = isPasswordErr,
        )
    }

    internal fun loadPkcs12KeyMaterial(bytes: ByteArray, password: CharArray): LoadedKeyMaterial {
        if (bytes.size > MAX_PKCS12_BYTES) {
            throw CertificateLoadException(
                CertificateErrorReason.FILE_TOO_LARGE,
                CERTIFICATE_TOO_LARGE_MESSAGE,
            )
        }
        val keyStore = KeyStore.getInstance("PKCS12", bcProvider)
        ByteArrayInputStream(bytes).use { input ->
            keyStore.load(input, password)
        }
        val aliases = keyStore.aliases()
        var chosenAlias: String? = null
        while (aliases.hasMoreElements()) {
            val alias = aliases.nextElement()
            if (keyStore.isKeyEntry(alias)) {
                chosenAlias = alias
                break
            }
        }
        val alias = chosenAlias
            ?: throw CertificateLoadException(
                CertificateErrorReason.MISSING_SIGNING_KEY,
                "This certificate file does not include a signing key.",
            )
        val privateKey = keyStore.getKey(alias, password) as? PrivateKey
            ?: throw CertificateLoadException(
                CertificateErrorReason.UNLOCK_KEY_FAILED,
                "Incorrect certificate password or locked certificate file.",
            )
        val rawChain = keyStore.getCertificateChain(alias)
            ?: keyStore.getCertificate(alias)?.let { arrayOf(it) }
            ?: throw CertificateLoadException(
                CertificateErrorReason.MISSING_CERTIFICATE,
                "This certificate file is missing a signing certificate.",
            )
        val leafCert = rawChain.firstOrNull() as? X509Certificate
            ?: throw CertificateLoadException(
                CertificateErrorReason.UNSUPPORTED_CERTIFICATE,
                "This certificate file uses an unsupported format. Choose a .p12 or .pfx file.",
            )
        val holder = JcaX509CertificateHolder(leafCert)
        val subjectCn = extractCommonName(holder.subject, leafCert.subjectX500Principal.name)
        return LoadedKeyMaterial(
            privateKey = privateKey,
            certificateChain = rawChain,
            signingCertificate = leafCert,
            subjectCommonName = subjectCn,
        )
    }

    internal fun generateSelfSignedKeyMaterial(commonName: String): LoadedKeyMaterial {
        val safeCn = commonName.trim().ifBlank { "Mattar Local Signer" }
        val keyGen = KeyPairGenerator.getInstance("RSA", bcProvider)
        keyGen.initialize(2048, SecureRandom())
        val keyPair = keyGen.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 365L * 24L * 60L * 60L * 1000L)
        val serial = BigInteger(128, SecureRandom()).abs().max(BigInteger.ONE)
        val subject = X500Name("CN=${escapeRdnValue(safeCn)}, O=Mattar Local Self-Signed")

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public,
        )
        val contentSigner = JcaContentSignerBuilder("SHA256withRSA")
            .setProvider(bcProvider)
            .build(keyPair.private)
        val certHolder = certBuilder.build(contentSigner)
        val x509Cert = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(certHolder)

        return LoadedKeyMaterial(
            privateKey = keyPair.private,
            certificateChain = arrayOf(x509Cert),
            signingCertificate = x509Cert,
            subjectCommonName = safeCn,
        )
    }

    private fun escapeRdnValue(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch in charArrayOf(',', '+', '"', '\\', '<', '>', ';', '=')) {
                sb.append('\\')
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun signatureAlgorithmFor(privateKey: PrivateKey): String {
        return when (privateKey.algorithm.uppercase(Locale.US)) {
            "RSA" -> "SHA256withRSA"
            "EC", "ECDSA" -> "SHA256withECDSA"
            "DSA" -> "SHA256withDSA"
            "ED25519" -> "Ed25519"
            "ED448" -> "Ed448"
            else -> "SHA256withRSA"
        }
    }

    internal fun buildDetachedCmsSignature(
        content: InputStream,
        material: LoadedKeyMaterial,
    ): ByteArray {
        val certStore = JcaCertStore(material.certificateChain.toList())
        val gen = CMSSignedDataGenerator()
        val contentSigner = JcaContentSignerBuilder(signatureAlgorithmFor(material.privateKey))
            .setProvider(bcProvider)
            .build(material.privateKey)
        val digestCalculatorProvider = JcaDigestCalculatorProviderBuilder()
            .setProvider(bcProvider)
            .build()
        val signerInfoGenerator = JcaSignerInfoGeneratorBuilder(digestCalculatorProvider)
            .build(contentSigner, material.signingCertificate)

        gen.addSignerInfoGenerator(signerInfoGenerator)
        gen.addCertificates(certStore)

        val processable = StreamingCmsTypedData(content)
        val signedData = gen.generate(processable, false)
        return signedData.encoded
    }

    private class StreamingCmsTypedData(
        private val input: InputStream,
        private val contentType: ASN1ObjectIdentifier = CMSObjectIdentifiers.data,
    ) : CMSTypedData {
        override fun getContentType(): ASN1ObjectIdentifier = contentType

        override fun write(out: OutputStream) {
            val buffer = ByteArray(8192)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                out.write(buffer, 0, read)
            }
        }

        override fun getContent(): Any = input
    }
}
