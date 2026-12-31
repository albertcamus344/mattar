package com.mattar.app.data

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal data class ReadingPosition(
    val pageIndex: Int,
    val scrollOffset: Int,
)

/**
 * Dedicated WAL-mode SQLite store for per-document reading positions (`lastReadPage`,
 * `lastReadScrollOffset`), fronted by an in-memory [ConcurrentHashMap] cache.
 *
 * Separating high-frequency scroll position updates from `documents.json` eliminates full-catalog
 * JSON rewrites and `metadataLock` contention during scrolling.
 */
internal class ReadingPositionStore(
    context: Context,
    private val dbName: String = DEFAULT_DB_NAME,
) {
    private val appContext: Context = context.applicationContext
    private val dbLock = Any()
    private val cache = ConcurrentHashMap<String, ReadingPosition>()

    @Volatile
    private var cacheLoaded: Boolean = false

    @Volatile
    private var helper: ReadingPositionDbHelper? = null

    fun databaseFile(): File = appContext.getDatabasePath(dbName)

    fun get(docId: String): ReadingPosition? {
        ensureCacheLoaded()
        return cache[docId]
    }

    fun getAll(): Map<String, ReadingPosition> {
        ensureCacheLoaded()
        return HashMap(cache)
    }

    /**
     * Upserts the reading position for [docId]. Returns `true` if the stored position changed,
     * or `false` if the cached position already matched.
     */
    fun upsert(docId: String, pageIndex: Int, scrollOffset: Int): Boolean {
        ensureCacheLoaded()
        val normalized = ReadingPosition(
            pageIndex = pageIndex.coerceAtLeast(0),
            scrollOffset = scrollOffset.coerceAtLeast(0),
        )
        if (cache[docId] == normalized) return false
        cache[docId] = normalized
        withDatabase(defaultValue = Unit) { db ->
            val values = ContentValues().apply {
                put("doc_id", docId)
                put("last_read_page", normalized.pageIndex)
                put("last_read_scroll_offset", normalized.scrollOffset)
                put("updated_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict(
                TABLE_READING_POSITIONS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        return true
    }

    fun upsertAll(positions: Map<String, ReadingPosition>) {
        if (positions.isEmpty()) return
        ensureCacheLoaded()
        val normalizedMap = LinkedHashMap<String, ReadingPosition>(positions.size)
        for ((docId, pos) in positions) {
            val normalized = ReadingPosition(
                pageIndex = pos.pageIndex.coerceAtLeast(0),
                scrollOffset = pos.scrollOffset.coerceAtLeast(0),
            )
            cache[docId] = normalized
            normalizedMap[docId] = normalized
        }
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                val now = System.currentTimeMillis()
                val values = ContentValues()
                for ((docId, pos) in normalizedMap) {
                    values.clear()
                    values.put("doc_id", docId)
                    values.put("last_read_page", pos.pageIndex)
                    values.put("last_read_scroll_offset", pos.scrollOffset)
                    values.put("updated_at", now)
                    db.insertWithOnConflict(
                        TABLE_READING_POSITIONS,
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun delete(docId: String) {
        cache.remove(docId)
        withDatabase(defaultValue = Unit) { db ->
            db.delete(TABLE_READING_POSITIONS, "doc_id = ?", arrayOf(docId))
        }
    }

    fun deleteAll(docIds: Collection<String>) {
        if (docIds.isEmpty()) return
        val distinctIds = docIds.distinct()
        distinctIds.forEach { cache.remove(it) }
        withDatabase(defaultValue = Unit) { db ->
            db.beginTransactionNonExclusive()
            try {
                for (chunk in distinctIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    db.delete(TABLE_READING_POSITIONS, "doc_id IN ($placeholders)", chunk.toTypedArray())
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun retainOnly(validDocIds: Set<String>) {
        ensureCacheLoaded()
        val staleIds = cache.keys.filterNot { it in validDocIds }
        if (staleIds.isNotEmpty()) {
            deleteAll(staleIds)
        }
    }

    fun close() {
        synchronized(dbLock) {
            runCatching { helper?.close() }
            helper = null
            cacheLoaded = false
            cache.clear()
        }
    }

    private fun ensureCacheLoaded() {
        if (cacheLoaded) return
        synchronized(dbLock) {
            if (cacheLoaded) return
            val loaded = withDatabase(defaultValue = emptyMap<String, ReadingPosition>()) { db ->
                val result = HashMap<String, ReadingPosition>()
                db.rawQuery(
                    "SELECT doc_id, last_read_page, last_read_scroll_offset FROM $TABLE_READING_POSITIONS",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(0)
                        result[docId] = ReadingPosition(
                            pageIndex = cursor.getInt(1).coerceAtLeast(0),
                            scrollOffset = cursor.getInt(2).coerceAtLeast(0),
                        )
                    }
                }
                result
            }
            cache.putAll(loaded)
            cacheLoaded = true
        }
    }

    private fun <T> withDatabase(defaultValue: T, block: (SQLiteDatabase) -> T): T {
        return try {
            val db = openWritableDatabase()
            if (!db.isOpen) throw SQLiteException("Database was closed after corruption recovery")
            block(db)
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
        } catch (_: SQLiteException) {
            defaultValue
        } catch (_: IllegalStateException) {
            defaultValue
        }
    }

    private fun openWritableDatabase(): SQLiteDatabase = synchronized(dbLock) {
        val current = helper ?: ReadingPositionDbHelper(appContext, dbName).also {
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

    private class ReadingPositionDbHelper(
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
                CREATE TABLE IF NOT EXISTS $TABLE_READING_POSITIONS (
                    doc_id TEXT PRIMARY KEY,
                    last_read_page INTEGER NOT NULL,
                    last_read_scroll_offset INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_READING_POSITIONS")
            onCreate(db)
        }
    }

    companion object {
        const val DEFAULT_DB_NAME = "mattar_reading_positions.db"
        private const val SCHEMA_VERSION = 1
        private const val SQLITE_BIND_CHUNK_SIZE = 450
        private const val TABLE_READING_POSITIONS = "reading_positions"
    }
}
