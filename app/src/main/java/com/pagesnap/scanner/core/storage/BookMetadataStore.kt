package com.pagesnap.scanner.core.storage

import android.content.Context

/**
 * Lightweight, crash-safe offline store for per-page Bookmarks, Page Notes,
 * and Document Categories (Books, IDs, Notes, Docs).
 * Uses SharedPreferences so zero Room schema migrations are required.
 */
object BookMetadataStore {
    private const val PREFS_NAME = "pagesnap_book_metadata"
    private const val KEY_BOOKMARK_PREFIX = "bm_"
    private const val KEY_NOTE_PREFIX = "note_"
    private const val KEY_CATEGORY_PREFIX = "cat_"

    val DEFAULT_CATEGORIES = listOf("Books", "IDs", "Notes", "Docs")

    fun isBookmarked(context: Context, pageId: String): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean("$KEY_BOOKMARK_PREFIX$pageId", false)
    }

    fun setBookmarked(context: Context, pageId: String, bookmarked: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (bookmarked) {
            prefs.edit().putBoolean("$KEY_BOOKMARK_PREFIX$pageId", true).apply()
        } else {
            prefs.edit().remove("$KEY_BOOKMARK_PREFIX$pageId").apply()
        }
    }

    fun getNote(context: Context, pageId: String): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_NOTE_PREFIX$pageId", "")
            .orEmpty()
    }

    fun setNote(context: Context, pageId: String, note: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val trimmed = note.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove("$KEY_NOTE_PREFIX$pageId").apply()
        } else {
            prefs.edit().putString("$KEY_NOTE_PREFIX$pageId", trimmed).apply()
        }
    }

    fun getCategory(context: Context, documentId: String): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_CATEGORY_PREFIX$documentId", "Docs")
            .orEmpty()
            .ifBlank { "Docs" }
    }

    fun setCategory(context: Context, documentId: String, category: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_CATEGORY_PREFIX$documentId", category.trim().ifBlank { "Docs" })
            .apply()
    }
}
