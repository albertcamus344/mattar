package com.mattar.app.data

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Shared filename sanitization and canonical path containment helpers (CWE-22 defense).
 */
object SafeFilePaths {
    private const val DEFAULT_MAX_SEGMENT_LENGTH = 80
    private const val MAX_ID_LENGTH = 128
    private val DISALLOWED_FILE_CHARS = Regex("[^A-Za-z0-9._ -]")
    private val DISALLOWED_DISPLAY_NAME_CHARS = Regex("[^A-Za-z0-9._ ()-]")
    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,${MAX_ID_LENGTH - 1}}$")

    /**
     * Sanitizes an untrusted filename segment by removing null bytes, path separators,
     * traversal sequences (`..`), leading dots, and disallowed characters.
     */
    fun sanitizeFileSegment(
        raw: String,
        fallback: String = "Document",
        maxLength: Int = DEFAULT_MAX_SEGMENT_LENGTH,
    ): String {
        val stripped = raw
            .replace("\u0000", "")
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .replace(DISALLOWED_FILE_CHARS, "_")
            .trim()
            .trimStart('.')
            .trim()
        val bounded = stripped.take(maxLength.coerceAtLeast(1)).trim().trimStart('.')
        return if (bounded.isBlank() || bounded == "." || bounded == "..") {
            fallback
        } else {
            bounded
        }
    }

    /**
     * Sanitizes an untrusted document display name while preserving readable punctuation
     * and ensuring a `.pdf` suffix with zero path separators or traversal segments.
     */
    fun sanitizeDocumentName(
        raw: String,
        fallback: String = "Document.pdf",
        maxLength: Int = 120,
    ): String {
        val withoutNulls = raw.replace("\u0000", "")
        val hasPdfSuffix = withoutNulls.trim().endsWith(".pdf", ignoreCase = true)
        val rawBase = if (hasPdfSuffix) {
            withoutNulls.trim().dropLast(4)
        } else {
            withoutNulls.trim()
        }
        val cleanedBase = rawBase
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .replace(DISALLOWED_DISPLAY_NAME_CHARS, "_")
            .trim()
            .trimStart('.')
            .trim()
            .take((maxLength - 4).coerceAtLeast(1))
            .trim()
            .trimStart('.')
        if (cleanedBase.isBlank() || cleanedBase == "." || cleanedBase == "..") {
            return fallback
        }
        return "$cleanedBase.pdf"
    }

    /**
     * Validates an untrusted document ID; returns a fresh UUID if the input contains
     * traversal segments, path separators, null bytes, or disallowed characters.
     */
    fun sanitizeDocumentId(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() ||
            trimmed.contains('\u0000') ||
            trimmed.contains('/') ||
            trimmed.contains('\\') ||
            trimmed.contains("..") ||
            trimmed == "." ||
            !SAFE_ID_REGEX.matches(trimmed)
        ) {
            return UUID.randomUUID().toString()
        }
        return trimmed
    }

    /**
     * Resolves [fileName] directly beneath [baseDir] and verifies canonical path containment.
     *
     * Throws [SecurityException] if [fileName] contains separators, traversal segments,
     * null bytes, or resolves outside [baseDir].
     */
    fun resolveConfinedFile(baseDir: File, fileName: String): File {
        if (fileName.isBlank() ||
            fileName == "." ||
            fileName == ".." ||
            fileName.contains('\u0000') ||
            fileName.contains('/') ||
            fileName.contains('\\')
        ) {
            throw SecurityException("Unsafe filename rejected: $fileName")
        }
        val candidate = File(baseDir, fileName)
        return assertConfined(baseDir, candidate)
    }

    /**
     * Verifies that [candidate] resolves strictly inside [baseDir] using canonical paths
     * with a trailing [File.separator] check to prevent sibling-prefix escapes.
     */
    fun assertConfined(baseDir: File, candidate: File): File {
        val canonicalBase = try {
            baseDir.canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Cannot resolve canonical base directory", e)
        }
        val canonicalCandidate = try {
            candidate.canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Cannot resolve canonical target path", e)
        }
        val basePrefix = canonicalBase.path.let { path ->
            if (path.endsWith(File.separator)) path else path + File.separator
        }
        if (!canonicalCandidate.path.startsWith(basePrefix)) {
            throw SecurityException("Path escapes target directory: ${candidate.path}")
        }
        return canonicalCandidate
    }

    /**
     * Returns true iff [candidate] resolves strictly inside at least one directory in [allowedDirs].
     */
    fun isWithinAnyDirectory(candidate: File, allowedDirs: List<File>): Boolean {
        val canonicalCandidate = try {
            candidate.canonicalFile
        } catch (e: java.io.IOException) {
            runCatching { android.util.Log.w("SafeFilePaths", "Failed to canonicalize candidate path", e) }
            return false
        } catch (e: SecurityException) {
            runCatching { android.util.Log.w("SafeFilePaths", "SecurityException canonicalizing candidate path", e) }
            return false
        }
        return allowedDirs.any { dir ->
            val canonicalBase = try {
                dir.canonicalFile
            } catch (e: java.io.IOException) {
                runCatching { android.util.Log.w("SafeFilePaths", "Failed to canonicalize allowed directory", e) }
                return@any false
            } catch (e: SecurityException) {
                runCatching { android.util.Log.w("SafeFilePaths", "SecurityException canonicalizing allowed directory", e) }
                return@any false
            }
            val basePrefix = canonicalBase.path.let { path ->
                if (path.endsWith(File.separator)) path else path + File.separator
            }
            canonicalCandidate.path.startsWith(basePrefix)
        }
    }
}
