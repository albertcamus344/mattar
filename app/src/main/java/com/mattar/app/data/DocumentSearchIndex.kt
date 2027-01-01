package com.mattar.app.data

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale

internal data class DocumentFingerprint(
    val docId: String,
    val lastModified: Long,
    val sizeBytes: Long,
) {
    companion object {
        fun from(docId: String, file: File): DocumentFingerprint = DocumentFingerprint(
            docId = docId,
            lastModified = file.lastModified(),
            sizeBytes = file.length(),
        )
    }
}

/**
 * Persistent SQLite full-text search index backed by Android's framework SQLite (FTS4 + text fallback).
 *
 * Stores extracted reading-order page text per document alongside a fingerprint
 * `(docId, lastModified, sizeBytes)` so unchanged PDFs are never reparsed across searches or
 * app restarts. Corrupt or unreadable database files are automatically deleted and recreated.
 */
internal class DocumentSearchIndex(
    context: Context,
    private val dbName: String = DEFAULT_DB_NAME,
    private val onIndexMutated: () -> Unit = {},
    private val onCorruptionReset: () -> Unit = {},
) {
    private val appContext: Context = context.applicationContext
    private val dbLock = Any()

    @Volatile
    private var helper: SearchIndexDbHelper? = null

    fun databaseFile(): File = appContext.getDatabasePath(dbName)

    fun getIndexedFingerprints(): Map<String, DocumentFingerprint> =
        withDatabase(defaultValue = emptyMap()) { db ->
            val result = HashMap<String, DocumentFingerprint>()
            db.rawQuery(
                "SELECT doc_id, last_modified, size_bytes FROM $TABLE_DOCUMENTS",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0)
                    result[docId] = DocumentFingerprint(
                        docId = docId,
                        lastModified = cursor.getLong(1),
                        sizeBytes = cursor.getLong(2),
                    )
                }
            }
            result
        }

    fun getIndexedDocumentIds(): Set<String> = getIndexedFingerprints().keys

    fun isDocumentIndexed(fingerprint: DocumentFingerprint): Boolean =
        withDatabase(defaultValue = false) { db ->
            db.rawQuery(
                "SELECT last_modified, size_bytes FROM $TABLE_DOCUMENTS WHERE doc_id = ?",
                arrayOf(fingerprint.docId),
            ).use { cursor ->
                cursor.moveToFirst() &&
                    cursor.getLong(0) == fingerprint.lastModified &&
                    cursor.getLong(1) == fingerprint.sizeBytes
            }
        }

    fun upsertDocument(
        fingerprint: DocumentFingerprint,
        pages: List<String>,
        notifyMutated: Boolean = true,
    ) {
        var committed = false
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                deleteDocumentLocked(db, fingerprint.docId)

                val docValues = ContentValues().apply {
                    put("doc_id", fingerprint.docId)
                    put("last_modified", fingerprint.lastModified)
                    put("size_bytes", fingerprint.sizeBytes)
                    put("page_count", pages.size)
                    put("indexed_at", System.currentTimeMillis())
                    put("status", STATUS_INDEXED)
                }
                db.insertWithOnConflict(
                    TABLE_DOCUMENTS,
                    null,
                    docValues,
                    SQLiteDatabase.CONFLICT_REPLACE,
                )

                val pageValues = ContentValues()
                val ftsValues = ContentValues()
                for (pageIndex in pages.indices) {
                    val text = pages[pageIndex]
                    pageValues.clear()
                    pageValues.put("doc_id", fingerprint.docId)
                    pageValues.put("page_index", pageIndex)
                    pageValues.put("page_text", text)
                    pageValues.put("page_text_lower", text.lowercase(Locale.ROOT))
                    val rowId = db.insertOrThrow(TABLE_PAGES, null, pageValues)

                    ftsValues.clear()
                    ftsValues.put("docid", rowId)
                    ftsValues.put("page_text", text)
                    db.insertOrThrow(TABLE_PAGES_FTS, null, ftsValues)
                }

                db.setTransactionSuccessful()
                committed = true
            } finally {
                db.endTransaction()
            }
        }
        if (committed && notifyMutated) {
            onIndexMutated()
        }
    }

    fun markDocumentFailed(fingerprint: DocumentFingerprint) {
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                deleteDocumentLocked(db, fingerprint.docId)

                val docValues = ContentValues().apply {
                    put("doc_id", fingerprint.docId)
                    put("last_modified", fingerprint.lastModified)
                    put("size_bytes", fingerprint.sizeBytes)
                    put("page_count", 0)
                    put("indexed_at", System.currentTimeMillis())
                    put("status", STATUS_FAILED)
                }
                db.insertWithOnConflict(
                    TABLE_DOCUMENTS,
                    null,
                    docValues,
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun deleteDocument(docId: String) {
        var committed = false
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                deleteDocumentLocked(db, docId)
                db.setTransactionSuccessful()
                committed = true
            } finally {
                db.endTransaction()
            }
        }
        if (committed) {
            onIndexMutated()
        }
    }

    fun deleteDocuments(docIds: Collection<String>) {
        if (docIds.isEmpty()) return
        var committed = false
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                for (chunk in docIds.distinct().chunked(SQLITE_BIND_CHUNK_SIZE)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    val args = chunk.toTypedArray()
                    db.execSQL(
                        "DELETE FROM $TABLE_PAGES_FTS WHERE docid IN (SELECT id FROM $TABLE_PAGES WHERE doc_id IN ($placeholders))",
                        args,
                    )
                    db.delete(TABLE_PAGES, "doc_id IN ($placeholders)", args)
                    db.delete(TABLE_DOCUMENTS, "doc_id IN ($placeholders)", args)
                }
                db.setTransactionSuccessful()
                committed = true
            } finally {
                db.endTransaction()
            }
        }
        if (committed) {
            onIndexMutated()
        }
    }

    fun retainOnly(validDocIds: Set<String>) {
        val indexedIds = getIndexedDocumentIds()
        val staleIds = indexedIds.filterNot { it in validDocIds }
        if (staleIds.isNotEmpty()) {
            deleteDocuments(staleIds)
        }
    }

    fun search(
        query: String,
        orderedActiveDocs: List<PdfDocument>,
        maxHits: Int = DEFAULT_MAX_HITS,
        allowSubstringFallback: Boolean = true,
        checkCancelled: () -> Unit = {},
    ): List<DeepSearchHit> {
        val trimmed = query.trim()
        if (trimmed.length < 2 || orderedActiveDocs.isEmpty() || maxHits <= 0) {
            return emptyList()
        }
        checkCancelled()

        val docById = HashMap<String, PdfDocument>(orderedActiveDocs.size)
        orderedActiveDocs.forEach { doc ->
            docById[doc.id] = doc
        }

        val ftsQuery = buildFtsPrefixQuery(trimmed)
        if (ftsQuery != null) {
            val ftsHits = queryViaFts(
                ftsQuery = ftsQuery,
                trimmedQuery = trimmed,
                orderedActiveDocs = orderedActiveDocs,
                docById = docById,
                maxHits = maxHits,
                checkCancelled = checkCancelled,
            )
            if (ftsHits.isNotEmpty() || !allowSubstringFallback) {
                return ftsHits
            }
        }

        checkCancelled()
        return queryViaTextFallback(
            trimmedQuery = trimmed,
            orderedActiveDocs = orderedActiveDocs,
            docById = docById,
            maxHits = maxHits,
            checkCancelled = checkCancelled,
        )
    }

    fun close() {
        synchronized(dbLock) {
            runCatching { helper?.close() }
            helper = null
        }
    }

    private data class SearchCandidate(
        val rowId: Long,
        val docId: String,
        val docRank: Int,
        val pageIndex: Int,
    )

    private fun queryViaFts(
        ftsQuery: String,
        trimmedQuery: String,
        orderedActiveDocs: List<PdfDocument>,
        docById: Map<String, PdfDocument>,
        maxHits: Int,
        checkCancelled: () -> Unit,
    ): List<DeepSearchHit> = withDatabaseOrThrow { db ->
        val docRankById = HashMap<String, Int>(orderedActiveDocs.size)
        orderedActiveDocs.forEachIndexed { index, doc ->
            docRankById[doc.id] = index
        }
        val candidates = ArrayList<SearchCandidate>()
        checkCancelled()
        db.rawQuery(
            """
            SELECT p.id, p.doc_id, p.page_index
            FROM $TABLE_PAGES_FTS f
            JOIN $TABLE_PAGES p ON p.id = f.docid
            WHERE $TABLE_PAGES_FTS MATCH ?
            """.trimIndent(),
            arrayOf(ftsQuery),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                checkCancelled()
                val docId = cursor.getString(1)
                val docRank = docRankById[docId] ?: continue
                candidates.add(
                    SearchCandidate(
                        rowId = cursor.getLong(0),
                        docId = docId,
                        docRank = docRank,
                        pageIndex = cursor.getInt(2),
                    ),
                )
            }
        }

        if (candidates.isEmpty()) return@withDatabaseOrThrow emptyList()

        candidates.sortWith(compareBy<SearchCandidate> { it.docRank }.thenBy { it.pageIndex })

        val isMultiToken = ftsQuery.contains(' ')
        val batchMultiplier = if (isMultiToken) FTS_MULTI_TOKEN_BATCH_MULTIPLIER else FTS_SINGLE_TOKEN_BATCH_MULTIPLIER
        hydrateCandidates(
            db = db,
            candidates = candidates,
            docById = docById,
            trimmedQuery = trimmedQuery,
            maxHits = maxHits,
            batchMultiplier = batchMultiplier,
            checkCancelled = checkCancelled,
        )
    }

    private fun queryViaTextFallback(
        trimmedQuery: String,
        orderedActiveDocs: List<PdfDocument>,
        docById: Map<String, PdfDocument>,
        maxHits: Int,
        checkCancelled: () -> Unit,
    ): List<DeepSearchHit> = withDatabaseOrThrow { db ->
        val docRankById = HashMap<String, Int>(orderedActiveDocs.size)
        orderedActiveDocs.forEachIndexed { index, doc ->
            docRankById[doc.id] = index
        }
        val escapedLower = trimmedQuery
            .lowercase(Locale.ROOT)
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        val likePattern = "%$escapedLower%"

        val candidates = ArrayList<SearchCandidate>()
        for (chunk in orderedActiveDocs.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            checkCancelled()
            val placeholders = chunk.joinToString(",") { "?" }
            val args = Array(chunk.size + 1) { i ->
                if (i < chunk.size) chunk[i].id else likePattern
            }
            db.rawQuery(
                """
                SELECT id, doc_id, page_index
                FROM $TABLE_PAGES
                WHERE doc_id IN ($placeholders)
                  AND page_text_lower LIKE ? ESCAPE '\'
                """.trimIndent(),
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    checkCancelled()
                    val docId = cursor.getString(1)
                    val docRank = docRankById[docId] ?: continue
                    candidates.add(
                        SearchCandidate(
                            rowId = cursor.getLong(0),
                            docId = docId,
                            docRank = docRank,
                            pageIndex = cursor.getInt(2),
                        ),
                    )
                }
            }
        }

        if (candidates.isEmpty()) return@withDatabaseOrThrow emptyList()

        candidates.sortWith(compareBy<SearchCandidate> { it.docRank }.thenBy { it.pageIndex })

        hydrateCandidates(
            db = db,
            candidates = candidates,
            docById = docById,
            trimmedQuery = trimmedQuery,
            maxHits = maxHits,
            batchMultiplier = FALLBACK_BATCH_MULTIPLIER,
            checkCancelled = checkCancelled,
        )
    }

    private fun hydrateCandidates(
        db: SQLiteDatabase,
        candidates: List<SearchCandidate>,
        docById: Map<String, PdfDocument>,
        trimmedQuery: String,
        maxHits: Int,
        batchMultiplier: Int,
        checkCancelled: () -> Unit,
    ): List<DeepSearchHit> {
        val hits = ArrayList<DeepSearchHit>(maxHits.coerceAtMost(64))
        var cursorIdx = 0
        while (cursorIdx < candidates.size && hits.size < maxHits) {
            checkCancelled()
            val remaining = maxHits - hits.size
            val batchSize = (remaining * batchMultiplier)
                .coerceAtLeast(remaining)
                .coerceAtMost(FTS_MAX_BATCH_LIMIT)
                .coerceAtMost(SQLITE_BIND_CHUNK_SIZE)
            val endIdx = (cursorIdx + batchSize).coerceAtMost(candidates.size)
            val batch = candidates.subList(cursorIdx, endIdx)
            cursorIdx = endIdx

            val placeholders = batch.joinToString(",") { "?" }
            val args = Array(batch.size) { i -> batch[i].rowId.toString() }
            val textByRowId = HashMap<Long, String>(batch.size)
            db.rawQuery(
                "SELECT id, page_text FROM $TABLE_PAGES WHERE id IN ($placeholders)",
                args,
            ).use { textCursor ->
                while (textCursor.moveToNext()) {
                    textByRowId[textCursor.getLong(0)] = textCursor.getString(1)
                }
            }

            for (candidate in batch) {
                checkCancelled()
                val pageText = textByRowId[candidate.rowId] ?: continue
                val doc = docById[candidate.docId] ?: continue
                val hit = buildHitOrNull(doc, candidate.pageIndex, pageText, trimmedQuery) ?: continue
                hits.add(hit)
                if (hits.size >= maxHits) break
            }
        }
        return hits
    }

    private fun deleteDocumentLocked(db: SQLiteDatabase, docId: String) {
        val args = arrayOf(docId)
        db.execSQL(
            "DELETE FROM $TABLE_PAGES_FTS WHERE docid IN (SELECT id FROM $TABLE_PAGES WHERE doc_id = ?)",
            args,
        )
        db.delete(TABLE_PAGES, "doc_id = ?", args)
        db.delete(TABLE_DOCUMENTS, "doc_id = ?", args)
    }

    private fun <T> withDatabaseOrThrow(block: (SQLiteDatabase) -> T): T {
        return try {
            val db = openWritableDatabase()
            if (!db.isOpen) throw SQLiteException("Database was closed after corruption recovery")
            block(db)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SQLiteException) {
            retryWithFreshDatabaseOrThrow(block)
        } catch (_: IllegalStateException) {
            retryWithFreshDatabaseOrThrow(block)
        }
    }

    private fun <T> retryWithFreshDatabaseOrThrow(block: (SQLiteDatabase) -> T): T {
        resetDatabase()
        onCorruptionReset()
        val db = openWritableDatabase()
        if (!db.isOpen) throw SQLiteException("Database remained closed after corruption recovery")
        return block(db)
    }

    private fun <T> withDatabase(defaultValue: T, block: (SQLiteDatabase) -> T): T {
        return try {
            val db = openWritableDatabase()
            if (!db.isOpen) throw SQLiteException("Database was closed after corruption recovery")
            block(db)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SQLiteException) {
            retryWithFreshDatabase(defaultValue, block)
        } catch (_: IllegalStateException) {
            defaultValue
        }
    }

    private fun <T> retryWithFreshDatabase(defaultValue: T, block: (SQLiteDatabase) -> T): T {
        resetDatabase()
        return try {
            val db = openWritableDatabase()
            if (!db.isOpen) return defaultValue
            block(db)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SQLiteException) {
            defaultValue
        } catch (_: IllegalStateException) {
            defaultValue
        }
    }

    private fun openWritableDatabase(): SQLiteDatabase = synchronized(dbLock) {
        val current = helper ?: SearchIndexDbHelper(appContext, dbName).also {
            it.setWriteAheadLoggingEnabled(true)
            helper = it
        }
        current.writableDatabase
    }

    private fun resetDatabase() {
        synchronized(dbLock) {
            runCatching { helper?.close() }
            helper = null
            runCatching { appContext.deleteDatabase(dbName) }
            val dbFile = databaseFile()
            runCatching { if (dbFile.exists()) dbFile.delete() }
            runCatching { File("${dbFile.absolutePath}-wal").delete() }
            runCatching { File("${dbFile.absolutePath}-shm").delete() }
            runCatching { File("${dbFile.absolutePath}-journal").delete() }
        }
    }

    private class SearchIndexDbHelper(
        context: Context,
        dbName: String,
    ) : SQLiteOpenHelper(
            context,
            dbName,
            null,
            SCHEMA_VERSION,
            DatabaseErrorHandler { dbObj ->
                runCatching { dbObj.close() }
                runCatching { context.deleteDatabase(dbName) }
            },
        ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_DOCUMENTS (
                    doc_id TEXT PRIMARY KEY,
                    last_modified INTEGER NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    page_count INTEGER NOT NULL,
                    indexed_at INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT '$STATUS_INDEXED'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_PAGES (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    doc_id TEXT NOT NULL,
                    page_index INTEGER NOT NULL,
                    page_text TEXT NOT NULL,
                    page_text_lower TEXT NOT NULL DEFAULT '',
                    UNIQUE(doc_id, page_index)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_indexed_pages_doc_id ON $TABLE_PAGES(doc_id)",
            )
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_PAGES_FTS USING fts4(page_text, tokenize=unicode61)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_PAGES_FTS")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_PAGES")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_DOCUMENTS")
            onCreate(db)
        }
    }

    companion object {
        const val DEFAULT_DB_NAME = "mattar_search_index.db"
        const val DEFAULT_MAX_HITS = 30
        const val STATUS_INDEXED = "indexed"
        const val STATUS_FAILED = "failed"
        private const val SCHEMA_VERSION = 2
        internal const val SQLITE_BIND_CHUNK_SIZE = 450
        private const val FTS_SINGLE_TOKEN_BATCH_MULTIPLIER = 2
        private const val FTS_MULTI_TOKEN_BATCH_MULTIPLIER = 4
        private const val FALLBACK_BATCH_MULTIPLIER = 1
        private const val FTS_MAX_BATCH_LIMIT = 200

        private const val TABLE_DOCUMENTS = "indexed_documents"
        private const val TABLE_PAGES = "indexed_pages"
        private const val TABLE_PAGES_FTS = "indexed_pages_fts"

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")

        internal fun buildFtsPrefixQuery(trimmedQuery: String): String? {
            if (trimmedQuery.length < 2) return null
            val tokens = TOKEN_REGEX.findAll(trimmedQuery)
                .map { it.value.lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .toList()
            if (tokens.isEmpty() || tokens.none { it.length >= 2 }) return null
            return tokens.joinToString(" ") { "$it*" }
        }

        internal fun buildHitOrNull(
            doc: PdfDocument,
            pageIndex: Int,
            pageText: String,
            trimmedQuery: String,
        ): DeepSearchHit? {
            val matchIndex = pageText.indexOf(trimmedQuery, ignoreCase = true)
            if (matchIndex < 0) return null

            val start = (matchIndex - 36).coerceAtLeast(0)
            val end = (matchIndex + trimmedQuery.length + 54).coerceAtMost(pageText.length)
            val text = pageText.substring(start, end).replace(WHITESPACE_REGEX, " ").trim()
            val snippet = buildString {
                if (start > 0) append("…")
                append(text)
                if (end < pageText.length) append("…")
            }
            return DeepSearchHit(
                document = doc,
                pageIndex = pageIndex,
                snippet = snippet,
                matchType = "${pageIndex + 1}",
            )
        }
    }
}
