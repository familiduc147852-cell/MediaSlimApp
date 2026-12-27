package com.mediaslim.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * Tiny SQLite ledger remembering every file already compressed or skipped.
 * Next scan skips any file whose path + size + lastModified match.
 */
class HistoryDb(context: Context) : SQLiteOpenHelper(context, "mediaslim_history.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS processed (
                path TEXT PRIMARY KEY,
                size INTEGER NOT NULL,
                last_modified INTEGER NOT NULL,
                saved_bytes INTEGER NOT NULL,
                status TEXT NOT NULL,
                processed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun isProcessed(file: File): Boolean {
        readableDatabase.rawQuery(
            "SELECT size, last_modified FROM processed WHERE path = ?",
            arrayOf(file.absolutePath)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return false
            val savedSize = cursor.getLong(0)
            val savedModified = cursor.getLong(1)
            return savedSize == file.length() && savedModified == file.lastModified()
        }
    }

    fun markProcessed(file: File, savedBytes: Long, status: String) {
        val values = ContentValues().apply {
            put("path", file.absolutePath)
            put("size", file.length())
            put("last_modified", file.lastModified())
            put("saved_bytes", savedBytes)
            put("status", status)
            put("processed_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "processed",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun stats(): Pair<Int, Long> {
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(saved_bytes), 0) FROM processed WHERE status = 'COMPRESSED'",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return 0 to 0L
            return cursor.getInt(0) to cursor.getLong(1)
        }
    }

    fun totalRemembered(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM processed", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun clearAll() {
        writableDatabase.delete("processed", null, null)
    }
}
