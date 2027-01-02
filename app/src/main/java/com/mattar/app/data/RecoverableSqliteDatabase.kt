package com.mattar.app.data

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Shared WAL-mode SQLite helper managing open/close lifecycle, corruption recovery,
 * sidecar cleanup (`-wal`, `-shm`, `-journal`), and cancellation-safe retry execution.
 */
internal class RecoverableSqliteDatabase(
    context: Context,
    private val dbName: String,
    private val schemaVersion: Int,
    private val onCreate: (SQLiteDatabase) -> Unit,
    private val onUpgrade: (SQLiteDatabase, Int, Int) -> Unit,
    private val onCorruptionReset: () -> Unit = {},
) {
    private val appContext: Context = context.applicationContext
    private val dbLock = Any()

    @Volatile
    private var helper: ManagedDbHelper? = null

    fun databaseFile(): File = appContext.getDatabasePath(dbName)

    fun <T> withDatabase(defaultValue: T, block: (SQLiteDatabase) -> T): T {
        return try {
            val db = openWritableDatabase()
            if (!db.isOpen) throw SQLiteException("Database was closed after corruption recovery")
            block(db)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SQLiteException) {
            retryWithFreshDatabase(defaultValue, block)
        } catch (_: IllegalStateException) {
            retryWithFreshDatabase(defaultValue, block)
        }
    }

    fun <T> withDatabaseOrThrow(block: (SQLiteDatabase) -> T): T {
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

    fun resetDatabase() {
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

    fun close() {
        synchronized(dbLock) {
            runCatching { helper?.close() }
            helper = null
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

    private fun <T> retryWithFreshDatabaseOrThrow(block: (SQLiteDatabase) -> T): T {
        resetDatabase()
        onCorruptionReset()
        val db = openWritableDatabase()
        if (!db.isOpen) throw SQLiteException("Database remained closed after corruption recovery")
        return block(db)
    }

    private fun openWritableDatabase(): SQLiteDatabase = synchronized(dbLock) {
        val current = helper ?: ManagedDbHelper(
            context = appContext,
            dbName = dbName,
            schemaVersion = schemaVersion,
            onCreateSchema = onCreate,
            onUpgradeSchema = onUpgrade,
        ).also {
            it.setWriteAheadLoggingEnabled(true)
            helper = it
        }
        current.writableDatabase
    }

    private class ManagedDbHelper(
        context: Context,
        dbName: String,
        schemaVersion: Int,
        private val onCreateSchema: (SQLiteDatabase) -> Unit,
        private val onUpgradeSchema: (SQLiteDatabase, Int, Int) -> Unit,
    ) : SQLiteOpenHelper(
            context,
            dbName,
            null,
            schemaVersion,
            DatabaseErrorHandler { dbObj ->
                runCatching { dbObj.close() }
                runCatching { context.deleteDatabase(dbName) }
            },
        ) {
        override fun onCreate(db: SQLiteDatabase) {
            onCreateSchema(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            onUpgradeSchema(db, oldVersion, newVersion)
        }
    }
}
