package com.pagesnap.scanner.core.storage

import android.content.Context

/**
 * Lightweight, crash-safe offline store for per-page Bookmarks and Page Notes.
 * Uses SharedPreferences keyed by pageId so zero Room schema migrations are required.
 */
object BookMetadataStore {
    private const val PREFS_NAME = "pagesnap_book_metadata"
    private const val KEY_BOOKMARK_PREFIX = "bm_"
    private const val KEY_NOTE_PREFIX = "note_"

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
}
