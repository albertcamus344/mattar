package com.mattar.app.data

import android.content.Context
import android.net.Uri
import com.mattar.app.model.PdfDocument
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class RestoreMode {
    MERGE,
    REPLACE,
}

data class WorkspaceBackupSummary(
    val documentCount: Int,
    val activeCount: Int,
    val folderCount: Int,
    val signatureCount: Int,
    val exportedAt: Long,
)

data class WorkspaceRestoreSummary(
    val restoredDocuments: Int,
    val skippedDuplicates: Int,
    val restoredFolders: Int,
    val restoredSignatures: Int,
    val preferencesRestored: Boolean,
    val archiveVersion: Int,
)

/**
 * Coordinates versioned workspace archive (.zip) export and restore across documents,
 * custom folders, user preferences, and saved signatures.
 *
 * All I/O methods are blocking and must be called from [kotlinx.coroutines.Dispatchers.IO].
 */
class WorkspaceBackupCoordinator(
    private val context: Context,
    private val documentStore: DocumentStore,
    private val prefsStore: UserPreferencesStore,
    private val signatureStore: SignatureStore,
    private val maxZipEntryCount: Int = BoundedZipExtractor.DEFAULT_MAX_ENTRY_COUNT,
    private val maxZipEntryBytes: Long = BoundedZipExtractor.DEFAULT_MAX_ENTRY_BYTES,
    private val maxZipTotalBytes: Long = BoundedZipExtractor.DEFAULT_MAX_TOTAL_BYTES,
) {
    fun exportWorkspaceBackupZip(targetUri: Uri): Result<WorkspaceBackupSummary> = runCatching {
        val outStream = context.contentResolver.openOutputStream(targetUri)
            ?: throw IllegalStateException("Cannot open backup destination")
        outStream.use { rawOut ->
            exportWorkspaceBackupZip(rawOut).getOrThrow()
        }
    }

    fun exportWorkspaceBackupZip(outStream: OutputStream): Result<WorkspaceBackupSummary> = runCatching {
        val now = System.currentTimeMillis()
        val allDocs = documentStore.allDocumentsForBackup()
        val folders = prefsStore.folders.value
        val sigDir = signatureStore.signaturesDirectory()
        val sigFiles = sigDir.listFiles { f ->
            f.isFile && f.extension.equals("png", ignoreCase = true) && !f.name.startsWith(".")
        }?.sortedBy { it.name } ?: emptyList()

        val exportedDocs = mutableListOf<Pair<PdfDocument, String>>()
        val usedEntryNames = mutableSetOf<String>()
        for (doc in allDocs) {
            if (!doc.file.exists()) continue
            var entryFileName = SafeFilePaths.sanitizeFileSegment(doc.file.name, fallback = "${SafeFilePaths.sanitizeDocumentId(doc.id)}.pdf")
            if (!usedEntryNames.add(entryFileName)) {
                val safeId = SafeFilePaths.sanitizeDocumentId(doc.id)
                entryFileName = "${safeId}_${documentStore.sanitizeBackupFileName(doc.name)}"
                if (!usedEntryNames.add(entryFileName)) {
                    entryFileName = "${UUID.randomUUID()}_${documentStore.sanitizeBackupFileName(doc.name)}"
                    usedEntryNames.add(entryFileName)
                }
            }
            exportedDocs.add(doc to entryFileName)
        }

        val activeCount = exportedDocs.size

        ZipOutputStream(outStream).use { zip ->
            // 1. manifest.json
            val manifest = JSONObject().apply {
                put("schemaVersion", SCHEMA_VERSION)
                put("app", "Mattar")
                put("exportedAt", now)
                put("documentCount", exportedDocs.size)
                put("activeDocumentCount", activeCount)
                put("folderCount", folders.size)
                put("signatureCount", sigFiles.size)
            }
            writeZipTextEntry(zip, ENTRY_MANIFEST, manifest.toString(2))

            // 2. documents.json (full metadata & portable archiveFileName)
            val docsJson = JSONArray()
            for ((doc, entryFileName) in exportedDocs) {
                docsJson.put(
                    JSONObject().apply {
                        put("id", doc.id)
                        put("name", doc.name)
                        put("archiveFileName", entryFileName)
                        put("sizeBytes", doc.file.length())
                        put("pageCount", doc.pageCount)
                        put("addedAt", doc.addedAt)
                        put("modifiedAt", doc.modifiedAt)
                        put("lastOpenedAt", doc.lastOpenedAt ?: 0L)
                        put("isFavorite", doc.isFavorite)
                        put("isSigned", doc.isSigned)
                        put("thumbnailPath", "")
                        put("folderName", doc.folderName ?: "")
                        put("categoryTag", doc.categoryTag)
                        put("isEncrypted", doc.isEncrypted)
                        put("sourceUri", doc.sourceUri ?: "")
                        put("sourceWritable", doc.sourceWritable)
                        put("sourceDisplayLabel", doc.sourceDisplayLabel ?: "")
                        put("sourceContentSha256", doc.sourceContentSha256 ?: "")
                        put("hasLocalEdits", doc.hasLocalEdits)
                        put("lastReadPage", doc.lastReadPage)
                        put("lastReadScrollOffset", doc.lastReadScrollOffset)
                        put(
                            "bookmarks",
                            JSONArray().apply {
                                doc.bookmarks.forEach { bm ->
                                    put(
                                        JSONObject().apply {
                                            put("id", bm.id)
                                            put("pageIndex", bm.pageIndex)
                                            put("title", bm.title)
                                            put("createdAt", bm.createdAt)
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
            writeZipTextEntry(zip, ENTRY_DOCUMENTS_JSON, docsJson.toString(2))

            // 3. documents/<fileName>
            for ((doc, entryFileName) in exportedDocs) {
                zip.putNextEntry(ZipEntry("$DIR_DOCUMENTS/$entryFileName"))
                doc.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            // 4. preferences.json
            writeZipTextEntry(zip, ENTRY_PREFERENCES_JSON, prefsStore.exportPreferencesJson())

            // 5. signatures/<fileName>
            for (sigFile in sigFiles) {
                zip.putNextEntry(ZipEntry("$DIR_SIGNATURES/${sigFile.name}"))
                sigFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }

        prefsStore.recordLastBackup(
            timestampMs = now,
            pdfCount = exportedDocs.size,
            folderCount = folders.size,
            signatureCount = sigFiles.size,
        )

        WorkspaceBackupSummary(
            documentCount = exportedDocs.size,
            activeCount = activeCount,
            folderCount = folders.size,
            signatureCount = sigFiles.size,
            exportedAt = now,
        )
    }

    fun restoreWorkspaceBackupZip(
        sourceUri: Uri,
        mode: RestoreMode,
    ): Result<WorkspaceRestoreSummary> = runCatching {
        val inStream = context.contentResolver.openInputStream(sourceUri)
            ?: throw IllegalStateException("Cannot open backup archive")
        inStream.use { rawIn ->
            restoreWorkspaceBackupZip(rawIn, mode).getOrThrow()
        }
    }

    fun restoreWorkspaceBackupZip(
        inStream: InputStream,
        mode: RestoreMode,
    ): Result<WorkspaceRestoreSummary> = runCatching {
        val stagingDir = File(context.cacheDir, "backup_restore_staging_${UUID.randomUUID()}")
        val rollbackDir = File(context.cacheDir, "backup_restore_rollback_${UUID.randomUUID()}")
        try {
            if (!stagingDir.mkdirs()) {
                throw IllegalStateException("Failed to create restore staging directory")
            }

            // 1. Extract and validate all zip entries against path traversal into stagingDir
            val extractedCount = extractZipSafely(inStream, stagingDir)
            if (extractedCount == 0) {
                throw IllegalArgumentException("Backup archive is empty or not a valid zip file")
            }

            // 2. Detect archive schema version and validate metadata before mutating live data
            val manifestFile = File(stagingDir, ENTRY_MANIFEST)
            require(manifestFile.isFile) { "Missing workspace backup manifest" }
            val manifest = JSONObject(manifestFile.readText())
            val archiveVersion = manifest.getInt("schemaVersion")
            require(archiveVersion == SCHEMA_VERSION) { "Unsupported backup archive version: $archiveVersion" }

            val stagedDocsJsonFile = File(stagingDir, ENTRY_DOCUMENTS_JSON)
            val stagedPrefsJsonFile = File(stagingDir, ENTRY_PREFERENCES_JSON)
            val stagedSigsDir = File(stagingDir, DIR_SIGNATURES)

            // Validate preferences JSON upfront if present
            val prefsRawJson = if (stagedPrefsJsonFile.exists()) {
                val raw = stagedPrefsJsonFile.readText()
                JSONObject(raw) // validate JSON structure
                raw
            } else {
                null
            }

            // Resolve staged documents
            val stagedDocuments = resolveStagedDocuments(stagingDir, stagedDocsJsonFile)

            // Resolve staged signatures and reject malformed or oversized PNGs before restore
            val stagedSignatures = if (stagedSigsDir.isDirectory) {
                stagedSigsDir.listFiles { f ->
                    f.isFile &&
                        f.extension.equals("png", ignoreCase = true) &&
                        !f.name.startsWith(".") &&
                        BoundedBitmapDecoder.isValidBoundedPng(f)
                }?.sortedBy { it.name } ?: emptyList()
            } else {
                emptyList()
            }

            if (stagedDocuments.isEmpty() && prefsRawJson == null && stagedSignatures.isEmpty()) {
                throw IllegalArgumentException("Backup archive contains no restorable workspace data")
            }

            // 3. Apply staged data according to RestoreMode
            when (mode) {
                RestoreMode.MERGE -> applyMergeRestore(
                    stagedDocuments = stagedDocuments,
                    prefsRawJson = prefsRawJson,
                    stagedSignatures = stagedSignatures,
                    archiveVersion = archiveVersion,
                )
                RestoreMode.REPLACE -> applyReplaceRestoreWithRollback(
                    stagedDocuments = stagedDocuments,
                    prefsRawJson = prefsRawJson,
                    stagedSignatures = stagedSignatures,
                    archiveVersion = archiveVersion,
                    rollbackDir = rollbackDir,
                )
            }
        } finally {
            runCatching { stagingDir.deleteRecursively() }
            runCatching { rollbackDir.deleteRecursively() }
        }
    }

    private fun extractZipSafely(inStream: InputStream, stagingDir: File): Int {
        val canonicalStaging = stagingDir.canonicalFile
        val canonicalPrefix = canonicalStaging.path + File.separator
        var extractedFiles = 0
        var totalEntries = 0
        var totalBytesExtracted = 0L

        ZipInputStream(inStream).use { zip ->
            var entry: ZipEntry? = zip.nextEntry
            while (entry != null) {
                totalEntries++
                if (totalEntries > maxZipEntryCount) {
                    throw SecurityException("Backup archive exceeds maximum allowed entry count ($maxZipEntryCount)")
                }
                val rawName = entry.name
                validateZipEntryName(rawName)
                val destFile = File(canonicalStaging, rawName).canonicalFile
                if (!destFile.path.startsWith(canonicalPrefix)) {
                    throw SecurityException("Archive entry escapes staging directory: $rawName")
                }
                if (entry.isDirectory) {
                    destFile.mkdirs()
                } else {
                    destFile.parentFile?.mkdirs()
                    val remainingTotalBytes = (maxZipTotalBytes - totalBytesExtracted).coerceAtLeast(0L)
                    FileOutputStream(destFile).use { out ->
                        totalBytesExtracted += BoundedZipExtractor.copyEntryBounded(
                            zip = zip,
                            out = out,
                            maxEntryBytes = maxZipEntryBytes,
                            remainingTotalBytes = remainingTotalBytes,
                        )
                    }
                    extractedFiles++
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return extractedFiles
    }

    private fun validateZipEntryName(name: String) {
        if (name.isBlank()) {
            throw SecurityException("Archive contains an empty entry name")
        }
        if (name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
            throw SecurityException("Invalid archive entry path: $name")
        }
        val segments = name.split('/')
        if (segments.any { it == ".." }) {
            throw SecurityException("Path traversal detected in archive entry: $name")
        }
    }

    private data class StagedDocument(
        val metadata: PdfDocument,
        val stagedFile: File,
        val preferredFileName: String,
    )

    private fun resolveStagedDocuments(
        stagingDir: File,
        docsJsonFile: File,
    ): List<StagedDocument> {
        require(docsJsonFile.isFile) { "Missing workspace document index" }
        val docsSubDir = File(stagingDir, DIR_DOCUMENTS)
        val array = JSONArray(docsJsonFile.readText())
        val results = mutableListOf<StagedDocument>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val id = SafeFilePaths.sanitizeDocumentId(obj.optString("id"))
            val name = SafeFilePaths.sanitizeDocumentName(
                raw = obj.optString("name"),
                fallback = "Document.pdf",
            )
            val archiveFileName = obj.getString("archiveFileName").trim()
            require(archiveFileName.isNotBlank()) { "Missing archive file name" }
            if (archiveFileName == "." ||
                archiveFileName == ".." ||
                archiveFileName.contains('\u0000') ||
                archiveFileName.contains('/') ||
                archiveFileName.contains('\\')
            ) {
                throw SecurityException("Unsafe archiveFileName in backup metadata: $archiveFileName")
            }

            val stagedPdf = SafeFilePaths.resolveConfinedFile(docsSubDir, archiveFileName)
            require(stagedPdf.isFile) { "Missing backup document: $archiveFileName" }

            if (obj.optBoolean("isTrashed", false)) continue
            val bookmarksArr = obj.optJSONArray("bookmarks")
            val bookmarks = if (bookmarksArr != null && bookmarksArr.length() > 0) {
                buildList {
                    for (bi in 0 until bookmarksArr.length()) {
                        val bm = bookmarksArr.optJSONObject(bi) ?: continue
                        val pageIdx = bm.optInt("pageIndex", -1)
                        if (pageIdx < 0) continue
                        add(
                            com.mattar.app.model.PdfBookmark(
                                id = bm.optString("id").ifBlank { UUID.randomUUID().toString() },
                                pageIndex = pageIdx,
                                title = bm.optString("title").ifBlank { "Page ${pageIdx + 1}" },
                                createdAt = bm.optLong("createdAt", System.currentTimeMillis()),
                            ),
                        )
                    }
                }
            } else {
                emptyList()
            }
            val parsedDoc = PdfDocument(
                id = id,
                name = name,
                filePath = stagedPdf.absolutePath,
                sizeBytes = stagedPdf.length(),
                pageCount = obj.optInt("pageCount", 1).coerceAtLeast(1),
                addedAt = obj.optLong("addedAt", System.currentTimeMillis()),
                modifiedAt = obj.optLong("modifiedAt", System.currentTimeMillis()),
                lastOpenedAt = obj.optLong("lastOpenedAt", 0L).takeIf { it > 0L },
                isFavorite = obj.optBoolean("isFavorite", false),
                isSigned = obj.optBoolean("isSigned", false),
                thumbnailPath = null,
                folderName = obj.optString("folderName").takeIf { it.isNotBlank() },
                categoryTag = obj.optString("categoryTag", "PDFs").ifBlank { "PDFs" },
                isEncrypted = obj.optBoolean("isEncrypted", false),
                sourceUri = obj.optString("sourceUri").takeIf { it.isNotBlank() },
                sourceWritable = obj.optBoolean("sourceWritable", false),
                sourceDisplayLabel = obj.optString("sourceDisplayLabel").takeIf { it.isNotBlank() },
                sourceContentSha256 = obj.optString("sourceContentSha256").takeIf { it.isNotBlank() },
                hasLocalEdits = obj.optBoolean("hasLocalEdits", false),
                lastReadPage = obj.optInt("lastReadPage", 0).coerceAtLeast(0),
                lastReadScrollOffset = obj.optInt("lastReadScrollOffset", 0).coerceAtLeast(0),
                bookmarks = bookmarks,
            )
            results.add(
                StagedDocument(
                    metadata = parsedDoc,
                    stagedFile = stagedPdf,
                    preferredFileName = archiveFileName,
                ),
            )
        }
        return results
    }

    private fun applyMergeRestore(
        stagedDocuments: List<StagedDocument>,
        prefsRawJson: String?,
        stagedSignatures: List<File>,
        archiveVersion: Int,
    ): WorkspaceRestoreSummary {
        val docsDir = documentStore.documentsDirectory()
        val existingDocs = documentStore.allDocumentsForBackup()
        val existingIds = existingDocs.map { it.id }.toMutableSet()
        val mergedDocs = existingDocs.toMutableList()

        var restoredDocs = 0
        var skippedDuplicates = 0

        for (staged in stagedDocuments) {
            if (staged.metadata.id in existingIds) {
                skippedDuplicates++
                continue
            }
            val destFile = resolveUniqueDestFile(
                dir = docsDir,
                preferredName = staged.preferredFileName,
                fallbackId = staged.metadata.id,
                fallbackName = staged.metadata.name,
            )
            SafeFilePaths.assertConfined(docsDir, destFile)
            copyAtomically(staged.stagedFile, destFile)
            val restoredDoc = staged.metadata.copy(
                filePath = destFile.absolutePath,
                sizeBytes = destFile.length(),
                thumbnailPath = null,
            )
            mergedDocs.add(restoredDoc)
            existingIds.add(restoredDoc.id)
            restoredDocs++
        }

        documentStore.replaceAllDocumentsMetadata(mergedDocs)

        val restoredFolders = if (prefsRawJson != null) {
            prefsStore.restorePreferencesJson(prefsRawJson, replaceExisting = false)
        } else {
            0
        }

        val sigDir = signatureStore.signaturesDirectory()
        var restoredSigs = 0
        for (stagedSig in stagedSignatures) {
            if (!BoundedBitmapDecoder.isValidBoundedPng(stagedSig)) continue
            val destSig = SafeFilePaths.resolveConfinedFile(sigDir, SafeFilePaths.sanitizeFileSegment(stagedSig.name, "signature.png"))
            if (!destSig.exists()) {
                copyAtomically(stagedSig, destSig)
                restoredSigs++
            }
        }
        signatureStore.refresh()

        return WorkspaceRestoreSummary(
            restoredDocuments = restoredDocs,
            skippedDuplicates = skippedDuplicates,
            restoredFolders = restoredFolders,
            restoredSignatures = restoredSigs,
            preferencesRestored = prefsRawJson != null,
            archiveVersion = archiveVersion,
        )
    }

    private fun applyReplaceRestoreWithRollback(
        stagedDocuments: List<StagedDocument>,
        prefsRawJson: String?,
        stagedSignatures: List<File>,
        archiveVersion: Int,
        rollbackDir: File,
    ): WorkspaceRestoreSummary {
        val docsDir = documentStore.documentsDirectory()
        val metaFile = documentStore.metadataStorageFile()
        val metaBackupFile = documentStore.metadataBackupStorageFile()
        val sigDir = signatureStore.signaturesDirectory()

        // Snapshot live workspace before any mutation
        rollbackDir.mkdirs()
        val rollbackDocsDir = File(rollbackDir, "documents").apply { mkdirs() }
        val rollbackSigsDir = File(rollbackDir, "signatures").apply { mkdirs() }
        val rollbackMetaFile = File(rollbackDir, "documents.json")
        val rollbackMetaBakFile = File(rollbackDir, "documents.json.bak")
        val prefsSnapshot = prefsStore.captureSnapshot()

        copyDirectoryContents(docsDir, rollbackDocsDir)
        copyDirectoryContents(sigDir, rollbackSigsDir)
        if (metaFile.exists()) metaFile.copyTo(rollbackMetaFile, overwrite = true)
        if (metaBackupFile.exists()) metaBackupFile.copyTo(rollbackMetaBakFile, overwrite = true)

        try {
            // Replace documents
            docsDir.listFiles()?.forEach { child ->
                if (!child.deleteRecursively()) {
                    throw IllegalStateException("Failed to clear existing document: ${child.name}")
                }
            }
            val restoredDocs = mutableListOf<PdfDocument>()
            for (staged in stagedDocuments) {
                val destFile = resolveUniqueDestFile(
                    dir = docsDir,
                    preferredName = staged.preferredFileName,
                    fallbackId = staged.metadata.id,
                    fallbackName = staged.metadata.name,
                )
                SafeFilePaths.assertConfined(docsDir, destFile)
                copyAtomically(staged.stagedFile, destFile)
                restoredDocs.add(
                    staged.metadata.copy(
                        filePath = destFile.absolutePath,
                        sizeBytes = destFile.length(),
                        thumbnailPath = null,
                    ),
                )
            }
            documentStore.replaceAllDocumentsMetadata(restoredDocs)

            // Replace signatures
            sigDir.listFiles()?.forEach { child ->
                if (!child.deleteRecursively()) {
                    throw IllegalStateException("Failed to clear existing signature: ${child.name}")
                }
            }
            var restoredSigs = 0
            for (stagedSig in stagedSignatures) {
                if (!BoundedBitmapDecoder.isValidBoundedPng(stagedSig)) continue
                val destSig = SafeFilePaths.resolveConfinedFile(sigDir, SafeFilePaths.sanitizeFileSegment(stagedSig.name, "signature.png"))
                copyAtomically(stagedSig, destSig)
                restoredSigs++
            }
            signatureStore.refresh()

            // Replace preferences & custom folders
            val restoredFolders = if (prefsRawJson != null) {
                prefsStore.restorePreferencesJson(prefsRawJson, replaceExisting = true)
            } else {
                0
            }

            // Clear stale thumbnails for replaced documents
            runCatching { File(context.cacheDir, "thumbnails").deleteRecursively() }

            return WorkspaceRestoreSummary(
                restoredDocuments = restoredDocs.size,
                skippedDuplicates = 0,
                restoredFolders = restoredFolders,
                restoredSignatures = restoredSigs,
                preferencesRestored = prefsRawJson != null,
                archiveVersion = archiveVersion,
            )
        } catch (err: Throwable) {
            // Atomic rollback on failure
            runCatching {
                docsDir.listFiles()?.forEach { it.deleteRecursively() }
                copyDirectoryContents(rollbackDocsDir, docsDir)

                if (rollbackMetaFile.exists()) {
                    rollbackMetaFile.copyTo(metaFile, overwrite = true)
                } else if (metaFile.exists()) {
                    metaFile.delete()
                }

                if (rollbackMetaBakFile.exists()) {
                    rollbackMetaBakFile.copyTo(metaBackupFile, overwrite = true)
                } else if (metaBackupFile.exists()) {
                    metaBackupFile.delete()
                }

                sigDir.listFiles()?.forEach { it.deleteRecursively() }
                copyDirectoryContents(rollbackSigsDir, sigDir)

                prefsStore.restoreSnapshot(prefsSnapshot)
                documentStore.reloadFromDisk()
                signatureStore.refresh()
            }
            throw err
        }
    }

    private fun resolveUniqueDestFile(
        dir: File,
        preferredName: String,
        fallbackId: String,
        fallbackName: String,
    ): File {
        val safePreferred = SafeFilePaths.sanitizeFileSegment(
            raw = File(preferredName).name,
            fallback = documentStore.sanitizeBackupFileName(fallbackName),
        )
        val candidate = SafeFilePaths.resolveConfinedFile(dir, safePreferred)
        if (!candidate.exists()) return candidate

        val safeFallbackId = SafeFilePaths.sanitizeDocumentId(fallbackId)
        val safeFallbackName = documentStore.sanitizeBackupFileName(fallbackName)
        val fallbackCandidate = SafeFilePaths.resolveConfinedFile(dir, "${safeFallbackId}_$safeFallbackName")
        if (!fallbackCandidate.exists()) return fallbackCandidate

        return SafeFilePaths.resolveConfinedFile(dir, "${safeFallbackId}_${UUID.randomUUID()}_$safeFallbackName")
    }

    private fun copyAtomically(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, ".tmp_restore_${UUID.randomUUID()}")
        try {
            source.copyTo(temp, overwrite = true)
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun copyDirectoryContents(sourceDir: File, targetDir: File) {
        targetDir.mkdirs()
        sourceDir.listFiles()?.forEach { child ->
            val dest = File(targetDir, child.name)
            if (child.isDirectory) {
                copyDirectoryContents(child, dest)
            } else {
                child.copyTo(dest, overwrite = true)
            }
        }
    }

    private fun writeZipTextEntry(zip: ZipOutputStream, entryName: String, text: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    companion object {
        const val SCHEMA_VERSION = 2
        const val ENTRY_MANIFEST = "manifest.json"
        const val ENTRY_DOCUMENTS_JSON = "documents.json"
        const val ENTRY_PREFERENCES_JSON = "preferences.json"
        const val DIR_DOCUMENTS = "documents"
        const val DIR_SIGNATURES = "signatures"
    }
}
