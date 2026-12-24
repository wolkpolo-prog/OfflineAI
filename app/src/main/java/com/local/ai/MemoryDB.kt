package com.local.ai
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class MemoryDB(context: Context) : SQLiteOpenHelper(context, "ai_memory.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE facts (id INTEGER PRIMARY KEY AUTOINCREMENT, fact TEXT, timestamp LONG)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS facts"); onCreate(db)
    }
    fun saveFact(fact: String) {
        val values = ContentValues().apply { put("fact", fact.trim()); put("timestamp", System.currentTimeMillis()) }
        writableDatabase.insert("facts", null, values)
    }
    fun getAllFacts(): String {
        val cursor = readableDatabase.rawQuery("SELECT fact FROM facts ORDER BY id DESC LIMIT 30", null)
        val list = mutableListOf<String>()
        while (cursor.moveToNext()) { list.add("- " + cursor.getString(0)) }
        cursor.close()
        return if (list.isEmpty()) "Пока нет сохранённых фактов." else list.joinToString("\n")
    }
}
