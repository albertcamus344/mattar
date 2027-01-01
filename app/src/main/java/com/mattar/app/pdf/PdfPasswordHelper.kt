package com.mattar.app.pdf

import android.util.Log
import com.mattar.app.data.AtomicMoveFallback
import com.mattar.app.data.replaceFileAtomically
import com.mattar.app.model.EncryptionConfig
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

sealed class PdfInspectionResult {
    data class Unencrypted(val pageCount: Int) : PdfInspectionResult()

    data object Encrypted : PdfInspectionResult()

    data object Invalid : PdfInspectionResult()
}

sealed class PdfDecryptResult {
    data class Success(
        val pageCount: Int,
        val encryptionConfig: EncryptionConfig,
    ) : PdfDecryptResult()

    data object WrongPassword : PdfDecryptResult()

    data class Error(val message: String) : PdfDecryptResult()
}

/**
 * On-device PDF password inspection, decryption, and encryption helper using PDFBox.
 *
 * Security invariants:
 * - Never logs or persists raw user passwords to disk.
 * - Never exposes raw PDFBox exception class names in user-facing error messages.
 * - Writes output files atomically via temp file + move.
 */
object PdfPasswordHelper {
    private const val TAG = "PdfPasswordHelper"
    private const val MAX_CACHE_ENTRIES = 512

    private data class ProtectionCacheKey(
        val canonicalPath: String,
        val lengthBytes: Long,
        val lastModifiedMs: Long,
    )

    private val secureRandom = SecureRandom()
    private val cacheLock = Any()
    private val protectionCache = object : LinkedHashMap<ProtectionCacheKey, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ProtectionCacheKey, Boolean>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val fallbackLoadCounter = AtomicLong(0L)

    private fun canonicalPathKey(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    private fun buildCacheKey(file: File): ProtectionCacheKey = ProtectionCacheKey(
        canonicalPath = canonicalPathKey(file),
        lengthBytes = file.length(),
        lastModifiedMs = file.lastModified(),
    )

    internal fun invalidateCache(file: File) {
        val path = canonicalPathKey(file)
        synchronized(cacheLock) {
            val iter = protectionCache.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().key.canonicalPath == path) {
                    iter.remove()
                }
            }
        }
    }

    internal fun refreshCache(file: File, isProtected: Boolean) {
        val path = canonicalPathKey(file)
        val length = file.length()
        val lastModified = file.lastModified()
        synchronized(cacheLock) {
            val iter = protectionCache.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().key.canonicalPath == path) {
                    iter.remove()
                }
            }
            if (file.exists() && length > 0L) {
                protectionCache[ProtectionCacheKey(path, length, lastModified)] = isProtected
            }
        }
    }

    internal fun clearCacheForTests() {
        synchronized(cacheLock) {
            protectionCache.clear()
        }
    }

    internal fun resetFallbackLoadCountForTests() {
        fallbackLoadCounter.set(0L)
    }

    internal fun fallbackLoadCountForTests(): Long = fallbackLoadCounter.get()

    private fun generateDistinctOwnerPassword(userPassword: String): String {
        val bytes = ByteArray(32)
        while (true) {
            secureRandom.nextBytes(bytes)
            val candidate = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            if (candidate != userPassword) {
                return candidate
            }
        }
    }

    fun inspectPdf(file: File): PdfInspectionResult {
        if (!file.exists() || file.length() == 0L) return PdfInspectionResult.Invalid
        PdfBoxRuntime.ensureInitialized()
        return try {
            PDDocument.load(file, MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES)).use { doc ->
                val count = doc.numberOfPages
                if (count > 0) PdfInspectionResult.Unencrypted(count) else PdfInspectionResult.Invalid
            }
        } catch (_: InvalidPasswordException) {
            PdfInspectionResult.Encrypted
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to inspect PDF", e) }
            PdfInspectionResult.Invalid
        }
    }

    fun isPasswordProtected(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        val cacheKey = buildCacheKey(file)
        synchronized(cacheLock) {
            protectionCache[cacheKey]?.let { return it }
        }
        val protected = when (PdfTrailerProbe.probe(file)) {
            PdfTrailerProbeResult.UNENCRYPTED -> false
            PdfTrailerProbeResult.FALLBACK -> isPasswordProtectedViaPdfBox(file)
        }
        val postKey = buildCacheKey(file)
        if (postKey == cacheKey) {
            synchronized(cacheLock) {
                protectionCache[cacheKey] = protected
            }
        }
        return protected
    }

    private fun isPasswordProtectedViaPdfBox(file: File): Boolean {
        fallbackLoadCounter.incrementAndGet()
        PdfBoxRuntime.ensureInitialized()
        return try {
            PDDocument.load(file, MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES)).use {
                false
            }
        } catch (_: InvalidPasswordException) {
            true
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to probe password protection via PDFBox", e) }
            false
        }
    }

    fun verifyPassword(file: File, password: String): PdfDecryptResult {
        if (!file.exists() || file.length() == 0L) {
            return PdfDecryptResult.Error("This document is unavailable.")
        }
        PdfBoxRuntime.ensureInitialized()
        return try {
            PDDocument.load(
                file,
                password,
                MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES),
            ).use { doc ->
                PdfDecryptResult.Success(
                    pageCount = doc.numberOfPages.coerceAtLeast(1),
                    encryptionConfig = extractEncryptionConfig(doc, password),
                )
            }
        } catch (_: InvalidPasswordException) {
            PdfDecryptResult.WrongPassword
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to verify PDF password", e) }
            PdfDecryptResult.Error("Couldn't unlock this document. Check the password.")
        }
    }

    fun decryptToFile(
        source: File,
        destination: File,
        password: String,
    ): PdfDecryptResult {
        if (!source.exists() || source.length() == 0L) {
            return PdfDecryptResult.Error("This document is unavailable.")
        }
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, ".tmp_dec_${UUID.randomUUID()}.pdf")
        PdfBoxRuntime.ensureInitialized()
        return try {
            val result = PDDocument.load(
                source,
                password,
                MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES),
            ).use { doc ->
                val pageCount = doc.numberOfPages.coerceAtLeast(1)
                val config = extractEncryptionConfig(doc, password)
                doc.isAllSecurityToBeRemoved = true
                doc.save(temp)
                PdfDecryptResult.Success(pageCount = pageCount, encryptionConfig = config)
            }
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
            refreshCache(destination, isProtected = false)
            result
        } catch (_: InvalidPasswordException) {
            PdfDecryptResult.WrongPassword
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to decrypt PDF to file", e) }
            PdfDecryptResult.Error("Couldn't unlock this document. Check the password.")
        } finally {
            if (temp.exists()) {
                runCatching { temp.delete() }
            }
        }
    }

    fun encryptFile(
        source: File,
        destination: File,
        config: EncryptionConfig,
        sourcePassword: String? = null,
        preferAES256: Boolean = true,
    ): Boolean {
        if (!source.exists() || source.length() == 0L) return false
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, ".tmp_enc_${UUID.randomUUID()}.pdf")
        return try {
            val doc = if (sourcePassword != null) {
                PDDocument.load(
                    source,
                    sourcePassword,
                    MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES),
                )
            } else {
                PDDocument.load(
                    source,
                    MemoryUsageSetting.setupMixed(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES),
                )
            }
            doc.use { pdDoc ->
                val ap = AccessPermission().apply {
                    setCanPrint(config.canPrint)
                    setCanPrintFaithful(config.canPrint)
                    setCanExtractContent(config.canExtractContent)
                    setCanModify(config.canModify)
                    setCanModifyAnnotations(config.canModify)
                    setCanFillInForm(config.canModify)
                    setCanAssembleDocument(config.canModify)
                }
                val effectiveOwnerPassword = if (config.ownerPassword.isBlank() || config.ownerPassword == config.userPassword) {
                    generateDistinctOwnerPassword(config.userPassword)
                } else {
                    config.ownerPassword
                }
                val policy = StandardProtectionPolicy(
                    effectiveOwnerPassword,
                    config.userPassword,
                    ap,
                )
                if (preferAES256) {
                    runCatching {
                        policy.encryptionKeyLength = 256
                        policy.setPreferAES(true)
                        pdDoc.protect(policy)
                    }.onFailure {
                        policy.encryptionKeyLength = 128
                        policy.setPreferAES(true)
                        pdDoc.protect(policy)
                    }
                } else {
                    policy.encryptionKeyLength = 128
                    policy.setPreferAES(true)
                    pdDoc.protect(policy)
                }
                pdDoc.save(temp)
            }
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
            if (config.userPassword.isNotEmpty()) {
                refreshCache(destination, isProtected = true)
            } else {
                invalidateCache(destination)
            }
            true
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to encrypt PDF file", e) }
            false
        } finally {
            if (temp.exists()) {
                runCatching { temp.delete() }
            }
        }
    }

    /**
     * Runs [block] against a decrypted copy of [source] when [password] is provided or [source]
     * is encrypted, attempting best-effort deletion of the temporary decrypted file in `finally`.
     */
    inline fun <T> withDecryptedTempFile(
        source: File,
        password: String?,
        tempDir: File,
        block: (File) -> T,
    ): T {
        val needsDecrypt = !password.isNullOrEmpty() || isPasswordProtected(source)
        if (!needsDecrypt) {
            return block(source)
        }
        tempDir.mkdirs()
        val tempFile = File(tempDir, ".tmp_unlocked_${UUID.randomUUID()}.pdf")
        try {
            when (val res = decryptToFile(source, tempFile, password.orEmpty())) {
                is PdfDecryptResult.Success -> return block(tempFile)
                is PdfDecryptResult.WrongPassword -> throw IllegalStateException("Incorrect password for this document.")
                is PdfDecryptResult.Error -> throw IllegalStateException(res.message)
            }
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    internal fun extractEncryptionConfig(doc: PDDocument, password: String): EncryptionConfig {
        val perms = runCatching {
            val enc = doc.encryption
            if (enc != null) AccessPermission(enc.permissions) else doc.currentAccessPermission
        }.getOrNull()
        return EncryptionConfig(
            userPassword = password,
            ownerPassword = "",
            canPrint = perms?.canPrint() ?: true,
            canExtractContent = perms?.canExtractContent() ?: true,
            canModify = perms?.canModify() ?: false,
        )
    }
}
