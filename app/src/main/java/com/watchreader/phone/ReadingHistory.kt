package com.watchreader.phone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

internal object ReadingHistory {
    // Reads follow all already queued writes. Never wait for a disk commit on a page turn.
    private val queue = Executors.newSingleThreadExecutor()
    private val dispatcher = queue.asCoroutineDispatcher()
    private var db: Ledger? = null
    private fun ledger(context: Context) = db ?: Ledger(context.applicationContext).also { db = it }

    fun meter(context: Context) = ReadingMeter(
        SystemClock::elapsedRealtime, System::currentTimeMillis, ZoneId::systemDefault,
    ) { row ->
        val app = context.applicationContext
        queue.execute {
            try {
                ledger(app).append(row)
            } catch (e: android.database.SQLException) {
                Log.w("ReadingHistory", "无法保存阅读记录", e)
            }
        }
    }

    suspend fun load(context: Context) = withContext(dispatcher) {
        ledger(context).rows()
    }

    private class Ledger(context: Context) : SQLiteOpenHelper(context, "reading.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE reading (
                day INTEGER NOT NULL, book TEXT NOT NULL, millis INTEGER NOT NULL,
                chars INTEGER NOT NULL, pages INTEGER NOT NULL, PRIMARY KEY(day,book))""")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        fun append(row: ReadingSlice) {
            val day = row.day.toEpochDay()
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.execSQL("INSERT OR IGNORE INTO reading VALUES(?,?,0,0,0)", arrayOf<Any>(day, row.book))
                db.execSQL("UPDATE reading SET millis=millis+?,chars=chars+?,pages=pages+? WHERE day=? AND book=?",
                    arrayOf<Any>(row.millis, row.characters, row.pages, day, row.book))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        fun rows() = readableDatabase.rawQuery("SELECT day,book,millis,chars,pages FROM reading", null).use { c ->
            buildList {
                while (c.moveToNext()) add(ReadingSlice(LocalDate.ofEpochDay(c.getLong(0)),
                    c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4)))
            }
        }
    }
}
