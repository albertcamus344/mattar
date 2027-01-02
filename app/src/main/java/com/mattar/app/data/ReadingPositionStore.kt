package com.mattar.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
    dbName: String = DEFAULT_DB_NAME,
) {
    // Lock ordering invariant: cacheLock always wraps RecoverableSqliteDatabase calls.
    private val cacheLock = Any()
    private val cache = ConcurrentHashMap<String, ReadingPosition>()

    @Volatile
    private var cacheLoaded: Boolean = false

    private val database = RecoverableSqliteDatabase(
        context = context,
        dbName = dbName,
        schemaVersion = SCHEMA_VERSION,
        onCreate = ::createSchema,
        onUpgrade = ::upgradeSchema,
    )

    fun databaseFile(): File = database.databaseFile()

    fun get(docId: String): ReadingPosition? {
        ensureCacheLoaded()
        return cache[docId]
    }

    fun getAll(): Map<String, ReadingPosition> {
        ensureCacheLoaded()
        return HashMap(cache)
    }

    /**
     * Upserts the reading position for [docId]. Returns `true` if the stored position changed
     * and was persisted to SQLite, or `false` if the cached position already matched or
     * SQLite persistence failed.
     */
    fun upsert(docId: String, pageIndex: Int, scrollOffset: Int): Boolean {
        ensureCacheLoaded()
        val normalized = ReadingPosition(
            pageIndex = pageIndex.coerceAtLeast(0),
            scrollOffset = scrollOffset.coerceAtLeast(0),
        )
        if (cache[docId] == normalized) return false
        val persisted = withDatabase(defaultValue = false) { db ->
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
            ) != -1L
        }
        if (!persisted) return false
        cache[docId] = normalized
        return true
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
        synchronized(cacheLock) {
            database.close()
            cacheLoaded = false
            cache.clear()
        }
    }

    private fun ensureCacheLoaded() {
        if (cacheLoaded) return
        synchronized(cacheLock) {
            if (cacheLoaded) return
            val loaded = database.withDatabase(defaultValue = emptyMap<String, ReadingPosition>()) { db ->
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

    private fun <T> withDatabase(defaultValue: T, block: (SQLiteDatabase) -> T): T =
        database.withDatabase(defaultValue, block)

    private fun createSchema(db: SQLiteDatabase) {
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

    private fun upgradeSchema(db: SQLiteDatabase, @Suppress("UNUSED_PARAMETER") oldVersion: Int, @Suppress("UNUSED_PARAMETER") newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_READING_POSITIONS")
        createSchema(db)
    }

    companion object {
        const val DEFAULT_DB_NAME = "mattar_reading_positions.db"
        private const val SCHEMA_VERSION = 1
        private const val SQLITE_BIND_CHUNK_SIZE = 450
        private const val TABLE_READING_POSITIONS = "reading_positions"
    }
}
