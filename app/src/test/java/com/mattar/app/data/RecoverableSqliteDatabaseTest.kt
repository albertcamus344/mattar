package com.mattar.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class RecoverableSqliteDatabaseTest {
    private lateinit var context: Context
    private val dbName = "test_recoverable_sqlite.db"
    private var database: RecoverableSqliteDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        database?.close()
        database = null
        context.deleteDatabase(dbName)
    }

    private fun createDatabase(onCorruptionReset: () -> Unit = {}): RecoverableSqliteDatabase =
        RecoverableSqliteDatabase(
            context = context,
            dbName = dbName,
            schemaVersion = 1,
            onCreate = { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS items (id TEXT PRIMARY KEY, value TEXT NOT NULL)")
            },
            onUpgrade = { db, _, _ ->
                db.execSQL("DROP TABLE IF EXISTS items")
                db.execSQL("CREATE TABLE IF NOT EXISTS items (id TEXT PRIMARY KEY, value TEXT NOT NULL)")
            },
            onCorruptionReset = onCorruptionReset,
        ).also { database = it }

    @Test
    fun resetDatabase_deletesMainAndSidecarFiles() {
        val db = createDatabase()
        val inserted = db.withDatabase(defaultValue = false) { sqlite ->
            val values = ContentValues().apply {
                put("id", "k1")
                put("value", "v1")
            }
            sqlite.insertWithOnConflict("items", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L
        }
        assertTrue(inserted)

        val mainFile = db.databaseFile()
        val walFile = File("${mainFile.absolutePath}-wal").apply { writeText("wal") }
        val shmFile = File("${mainFile.absolutePath}-shm").apply { writeText("shm") }
        val journalFile = File("${mainFile.absolutePath}-journal").apply { writeText("journal") }

        assertTrue(mainFile.exists())
        assertTrue(walFile.exists())
        assertTrue(shmFile.exists())
        assertTrue(journalFile.exists())

        db.resetDatabase()

        assertFalse(mainFile.exists())
        assertFalse(walFile.exists())
        assertFalse(shmFile.exists())
        assertFalse(journalFile.exists())
    }

    @Test
    fun corruptDatabaseFile_recoversInWithDatabaseAndNotifiesInWithDatabaseOrThrow() {
        val resetCallbacks = AtomicInteger(0)
        val db = createDatabase(onCorruptionReset = { resetCallbacks.incrementAndGet() })

        // Seed initial database, close it, and overwrite with corrupt bytes.
        db.withDatabaseOrThrow { sqlite ->
            sqlite.execSQL("INSERT INTO items (id, value) VALUES ('k1', 'v1')")
        }
        db.close()

        val dbFile = db.databaseFile()
        dbFile.writeBytes(ByteArray(4096) { 0x5A })

        // withDatabaseOrThrow recovers from corruption, recreates schema, and invokes onCorruptionReset.
        val countAfterThrowRecovery = db.withDatabaseOrThrow { sqlite ->
            sqlite.rawQuery("SELECT COUNT(*) FROM items", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else -1
            }
        }
        assertEquals(0, countAfterThrowRecovery)
        assertEquals(1, resetCallbacks.get())

        // Corrupt again and verify withDatabase also recovers transparently.
        db.close()
        dbFile.writeBytes(ByteArray(4096) { 0x3C })

        val persistedAfterRecovery = db.withDatabase(defaultValue = false) { sqlite ->
            val values = ContentValues().apply {
                put("id", "k2")
                put("value", "v2")
            }
            sqlite.insertWithOnConflict("items", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L
        }
        assertTrue(persistedAfterRecovery)
    }

    @Test
    fun cancellationException_propagatesWithoutRecoveryOrDefaultFallback() {
        val resetCallbacks = AtomicInteger(0)
        val db = createDatabase(onCorruptionReset = { resetCallbacks.incrementAndGet() })

        try {
            db.withDatabase(defaultValue = "fallback") {
                throw CancellationException("cancelled in withDatabase")
            }
            fail("Expected CancellationException to propagate from withDatabase")
        } catch (ce: CancellationException) {
            assertEquals("cancelled in withDatabase", ce.message)
        }

        try {
            db.withDatabaseOrThrow {
                throw CancellationException("cancelled in withDatabaseOrThrow")
            }
            fail("Expected CancellationException to propagate from withDatabaseOrThrow")
        } catch (ce: CancellationException) {
            assertEquals("cancelled in withDatabaseOrThrow", ce.message)
        }

        assertEquals(0, resetCallbacks.get())
    }
}
