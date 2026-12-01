package com.mod.igbrowser

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

data class BookmarkItem(val title: String, val url: String)
data class HistoryItem(val title: String, val url: String, val timestamp: Long)

class BrowserTab(
    val id: Int,
    val mutableContext: MutableContextWrapper,
    val webView: WebView,
    var title: String = "New Tab",
    var url: String = "",
    var showingHome: Boolean = true,
    var desktopMode: Boolean = false,
    var isIncognito: Boolean = false,
    var savedState: Bundle? = null,
    var isSuspended: Boolean = false,
    var lastActiveAt: Long = System.currentTimeMillis()
)

object BrowserSessionStore {
    const val PREFS_NAME = "ig_curvy_browser_prefs"
    const val KEY_THEME_INDEX = "theme_index"
    const val KEY_BOOKMARKS = "bookmarks_json"
    const val KEY_ORIENTATION = "orientation_mode"
    const val KEY_HISTORY = "history_json"
    const val KEY_HISTORY_ENABLED = "history_enabled"
    const val KEY_COOKIES_ENABLED = "cookies_enabled"
    const val KEY_SAVED_TABS = "saved_tabs_json"
    const val MAX_HISTORY_ITEMS = 100

    val tabs = mutableListOf<BrowserTab>()
    var activeTabIndex = 0
    var nextTabId = 1
    var isIncognitoMode = false
    var forceDarkWeb = false

    val bookmarks = mutableListOf<BookmarkItem>()
    val history = mutableListOf<HistoryItem>()
    private var loadedFromPrefs = false

    fun ensureLoaded(context: Context) {
        if (loadedFromPrefs) return
        loadedFromPrefs = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadBookmarks(prefs)
        loadHistory(prefs)
    }

    fun saveTabsSnapshot(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = JSONArray()
            tabs.filter { !it.isIncognito }.forEach { t ->
                arr.put(JSONObject().apply {
                    put("title", t.title)
                    put("url", t.url)
                    put("home", t.showingHome)
                    put("desktop", t.desktopMode)
                })
            }
            prefs.edit().putString(KEY_SAVED_TABS, arr.toString()).apply()
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
    }

    fun getRestorableTabSpecs(context: Context): List<Triple<String, String, Boolean>> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SAVED_TABS, null) ?: return emptyList()
        val result = mutableListOf<Triple<String, String, Boolean>>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val url = obj.optString("url", "")
                val title = obj.optString("title", "New Tab")
                val home = obj.optBoolean("home", true)
                result.add(Triple(title, url, home))
            }
        } catch (_: Throwable) {
        }
        return result
    }

    fun saveBookmarks(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray()
        bookmarks.forEach { b ->
            arr.put(JSONObject().apply {
                put("title", b.title)
                put("url", b.url)
            })
        }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    fun saveHistory(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray()
        history.forEach { h ->
            arr.put(JSONObject().apply {
                put("title", h.title)
                put("url", h.url)
                put("ts", h.timestamp)
            })
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun loadBookmarks(prefs: android.content.SharedPreferences) {
        bookmarks.clear()
        val raw = prefs.getString(KEY_BOOKMARKS, null)
        if (raw == null) {
            bookmarks.addAll(
                listOf(
                    BookmarkItem("Google", "https://www.google.com"),
                    BookmarkItem("YouTube", "https://m.youtube.com"),
                    BookmarkItem("GitHub", "https://github.com")
                )
            )
            return
        }
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                bookmarks.add(BookmarkItem(obj.getString("title"), obj.getString("url")))
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadHistory(prefs: android.content.SharedPreferences) {
        history.clear()
        val raw = prefs.getString(KEY_HISTORY, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                history.add(
                    HistoryItem(
                        obj.getString("title"),
                        obj.getString("url"),
                        obj.optLong("ts", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Throwable) {
        }
    }
}
