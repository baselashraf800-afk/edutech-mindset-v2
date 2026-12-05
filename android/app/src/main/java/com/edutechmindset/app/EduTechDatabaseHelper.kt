package com.edutechmindset.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class SavedFileRecord(
    val id: Long,
    val title: String,
    val path: String,
    val category: String,
    val mimeType: String,
    val sizeBytes: Long,
    val createdAt: Long
)

data class BookProgressRecord(
    val path: String,
    val title: String,
    val currentPage: Int,
    val totalPages: Int,
    val updatedAt: Long,
    val bookmarks: Set<Int> = emptySet()
)

data class PageNoteRecord(
    val bookPath: String,
    val pageIndex: Int,
    val noteText: String,
    val updatedAt: Long
)

class EduTechDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, "edutech_v310_local.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS saved_files (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                path TEXT UNIQUE NOT NULL,
                category TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                size_bytes INTEGER DEFAULT 0,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS book_progress (
                path TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                current_page INTEGER DEFAULT 0,
                total_pages INTEGER DEFAULT 1,
                bookmarks TEXT DEFAULT '',
                updated_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS book_notes (
                book_path TEXT NOT NULL,
                page_index INTEGER NOT NULL,
                note_text TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (book_path, page_index)
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS kv_store (
                k TEXT PRIMARY KEY,
                v TEXT,
                updated_at INTEGER NOT NULL
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS book_notes (
                    book_path TEXT NOT NULL,
                    page_index INTEGER NOT NULL,
                    note_text TEXT NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (book_path, page_index)
                )"""
            )
        }
    }

    fun recordSavedFile(title: String, path: String, category: String, mimeType: String, sizeBytes: Long) {
        val cv = ContentValues().apply {
            put("title", title)
            put("path", path)
            put("category", category)
            put("mime_type", mimeType)
            put("size_bytes", sizeBytes)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("saved_files", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listSavedFiles(category: String? = null): List<SavedFileRecord> {
        val list = mutableListOf<SavedFileRecord>()
        val sql = if (category.isNullOrBlank() || category == "ALL") {
            "SELECT id, title, path, category, mime_type, size_bytes, created_at FROM saved_files ORDER BY created_at DESC LIMIT 200"
        } else {
            "SELECT id, title, path, category, mime_type, size_bytes, created_at FROM saved_files WHERE category = ? ORDER BY created_at DESC LIMIT 200"
        }
        val args = if (category.isNullOrBlank() || category == "ALL") null else arrayOf(category)
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SavedFileRecord(
                        id = c.getLong(0),
                        title = c.getString(1),
                        path = c.getString(2),
                        category = c.getString(3),
                        mimeType = c.getString(4),
                        sizeBytes = c.getLong(5),
                        createdAt = c.getLong(6)
                    )
                )
            }
        }
        return list
    }

    fun deleteSavedFileRecord(path: String) {
        writableDatabase.delete("saved_files", "path = ?", arrayOf(path))
    }

    private fun parseBookmarks(raw: String?): Set<Int> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    }

    fun saveBookProgress(path: String, title: String, currentPage: Int, totalPages: Int) {
        val existingBookmarks = getBookmarks(path)
        val cv = ContentValues().apply {
            put("path", path)
            put("title", title)
            put("current_page", currentPage)
            put("total_pages", if (totalPages > 0) totalPages else 1)
            put("bookmarks", existingBookmarks.sorted().joinToString(","))
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("book_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getBookmarks(path: String): Set<Int> {
        readableDatabase.rawQuery(
            "SELECT bookmarks FROM book_progress WHERE path = ?",
            arrayOf(path)
        ).use { c ->
            if (c.moveToFirst()) return parseBookmarks(c.getString(0))
        }
        return emptySet()
    }

    fun toggleBookmark(path: String, title: String, page: Int, totalPages: Int): Boolean {
        val set = getBookmarks(path).toMutableSet()
        val added = if (set.contains(page)) {
            set.remove(page)
            false
        } else {
            set.add(page)
            true
        }
        val cv = ContentValues().apply {
            put("path", path)
            put("title", title)
            put("current_page", page)
            put("total_pages", if (totalPages > 0) totalPages else 1)
            put("bookmarks", set.sorted().joinToString(","))
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("book_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return added
    }

    fun savePageNote(bookPath: String, pageIndex: Int, noteText: String) {
        val trimmed = noteText.trim()
        if (trimmed.isEmpty()) {
            writableDatabase.delete("book_notes", "book_path = ? AND page_index = ?", arrayOf(bookPath, pageIndex.toString()))
            return
        }
        val cv = ContentValues().apply {
            put("book_path", bookPath)
            put("page_index", pageIndex)
            put("note_text", trimmed)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("book_notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPageNote(bookPath: String, pageIndex: Int): String {
        readableDatabase.rawQuery(
            "SELECT note_text FROM book_notes WHERE book_path = ? AND page_index = ?",
            arrayOf(bookPath, pageIndex.toString())
        ).use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: ""
        }
        return ""
    }

    fun listBookNotes(bookPath: String): List<PageNoteRecord> {
        val list = mutableListOf<PageNoteRecord>()
        readableDatabase.rawQuery(
            "SELECT book_path, page_index, note_text, updated_at FROM book_notes WHERE book_path = ? ORDER BY page_index ASC",
            arrayOf(bookPath)
        ).use { c ->
            while (c.moveToNext()) {
                list.add(PageNoteRecord(c.getString(0), c.getInt(1), c.getString(2), c.getLong(3)))
            }
        }
        return list
    }

    fun getBookProgress(path: String): BookProgressRecord? {
        readableDatabase.rawQuery(
            "SELECT path, title, current_page, total_pages, updated_at, bookmarks FROM book_progress WHERE path = ?",
            arrayOf(path)
        ).use { c ->
            if (c.moveToFirst()) {
                return BookProgressRecord(
                    c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getLong(4),
                    parseBookmarks(c.getString(5))
                )
            }
        }
        return null
    }

    fun getAllBookProgress(): Map<String, BookProgressRecord> {
        val map = mutableMapOf<String, BookProgressRecord>()
        readableDatabase.rawQuery(
            "SELECT path, title, current_page, total_pages, updated_at, bookmarks FROM book_progress ORDER BY updated_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val rec = BookProgressRecord(
                    c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getLong(4),
                    parseBookmarks(c.getString(5))
                )
                map[rec.path] = rec
            }
        }
        return map
    }
}
