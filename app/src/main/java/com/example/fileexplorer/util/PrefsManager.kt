package com.example.fileexplorer.util

import android.content.Context
import android.content.SharedPreferences

object PrefsManager {

    private const val PREFS_NAME = "file_explorer_prefs"
    private const val KEY_FAVORITES = "favorites"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    // ---- 收藏夹 ----

    fun getFavorites(): List<String> {
        val raw = prefs.getString(KEY_FAVORITES, "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\n").filter { it.isNotBlank() }
    }

    fun addFavorite(path: String) {
        val list = getFavorites().toMutableList()
        if (!list.contains(path)) {
            list.add(0, path)
            prefs.edit().putString(KEY_FAVORITES, list.joinToString("\n")).apply()
        }
    }

    fun removeFavorite(path: String) {
        val list = getFavorites().toMutableList()
        list.remove(path)
        prefs.edit().putString(KEY_FAVORITES, list.joinToString("\n")).apply()
    }

    fun isFavorite(path: String): Boolean = getFavorites().contains(path)

    // ---- 回收站 ----

    private const val KEY_RECYCLE_BIN = "recycle_bin"

    fun getRecycleRecords(): List<String> {
        val raw = prefs.getString(KEY_RECYCLE_BIN, "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\n").filter { it.isNotBlank() }
    }

    fun saveRecycleRecords(records: List<String>) {
        prefs.edit().putString(KEY_RECYCLE_BIN, records.joinToString("\n")).apply()
    }

    // ---- 标签页状态记忆 ----

    private const val KEY_LAST_TAB = "last_tab"
    private const val KEY_TAB_PATH_PREFIX = "tab_path_"

    fun saveLastTab(index: Int) {
        prefs.edit().putInt(KEY_LAST_TAB, index).apply()
    }

    fun getLastTab(): Int = prefs.getInt(KEY_LAST_TAB, 0)

    fun saveTabPath(tabIndex: Int, path: String) {
        prefs.edit().putString(KEY_TAB_PATH_PREFIX + tabIndex, path).apply()
    }

    fun getTabPath(tabIndex: Int): String? =
        prefs.getString(KEY_TAB_PATH_PREFIX + tabIndex, null)

    // ---- 文件默认打开应用 ----

    private const val KEY_DEFAULT_OPEN_PREFIX = "default_open_"

    fun saveDefaultOpenApp(ext: String, packageName: String, className: String) {
        prefs.edit()
            .putString(KEY_DEFAULT_OPEN_PREFIX + ext.lowercase(), "$packageName/$className")
            .apply()
    }

    /** 返回 (packageName, className)，未设置时返回 null */
    fun getDefaultOpenApp(ext: String): Pair<String, String>? {
        val raw = prefs.getString(KEY_DEFAULT_OPEN_PREFIX + ext.lowercase(), null) ?: return null
        val parts = raw.split("/", limit = 2)
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
        return parts[0] to parts[1]
    }

    fun clearDefaultOpenApp(ext: String) {
        prefs.edit().remove(KEY_DEFAULT_OPEN_PREFIX + ext.lowercase()).apply()
    }
}
