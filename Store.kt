package com.yeltra.browser

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

data class Entry(val title: String, val url: String, val time: Long = System.currentTimeMillis())

object Store {
    private lateinit var sp: SharedPreferences

    val blocked = AtomicLong(0)
    @Volatile private var allowed: Set<String> = emptySet()

    val engines = listOf(
        "DuckDuckGo" to "https://duckduckgo.com/?q=",
        "Google" to "https://www.google.com/search?q=",
        "Bing" to "https://www.bing.com/search?q="
    )

    fun init(c: Context) {
        if (::sp.isInitialized) return
        sp = c.applicationContext.getSharedPreferences("yeltra", Context.MODE_PRIVATE)
        blocked.set(sp.getLong("blocked", 0L))
        allowed = HashSet(sp.getStringSet("allowed", emptySet()) ?: emptySet())
    }

    fun saveBlocked() {
        sp.edit().putLong("blocked", blocked.get()).apply()
    }

    var adblock: Boolean
        get() = sp.getBoolean("adblock", true)
        set(v) { sp.edit().putBoolean("adblock", v).apply() }

    var blockPopups: Boolean
        get() = sp.getBoolean("popups", true)
        set(v) { sp.edit().putBoolean("popups", v).apply() }

    var blockThirdPartyCookies: Boolean
        get() = sp.getBoolean("tpcookies", true)
        set(v) { sp.edit().putBoolean("tpcookies", v).apply() }

    var engine: Int
        get() = sp.getInt("engine", 0).coerceIn(0, engines.size - 1)
        set(v) { sp.edit().putInt("engine", v).apply() }

    // ---- Per-site shield allow list ----
    fun isAllowed(host: String): Boolean {
        val h = host.removePrefix("www.")
        return allowed.contains(h)
    }

    fun setAllowed(host: String, on: Boolean) {
        val h = host.removePrefix("www.")
        val copy = HashSet(allowed)
        if (on) copy.add(h) else copy.remove(h)
        allowed = copy
        sp.edit().putStringSet("allowed", HashSet(copy)).apply()
    }

    // ---- Custom blocked domains ----
    fun customBlocked(): Set<String> = HashSet(sp.getStringSet("custom", emptySet()) ?: emptySet())

    fun addCustomBlocked(host: String) {
        val copy = HashSet(customBlocked())
        copy.add(host)
        sp.edit().putStringSet("custom", copy).apply()
    }

    // ---- Lists ----
    private fun read(key: String): MutableList<Entry> {
        val out = mutableListOf<Entry>()
        try {
            val a = JSONArray(sp.getString(key, "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Entry(o.optString("t"), o.optString("u"), o.optLong("d")))
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun write(key: String, list: List<Entry>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("d", it.time)) }
        sp.edit().putString(key, a.toString()).apply()
    }

    fun bookmarks(): List<Entry> = read("bm")

    fun isBookmarked(url: String): Boolean = read("bm").any { it.url == url }

    fun addBookmark(title: String, url: String) {
        val l = read("bm")
        if (l.none { it.url == url }) {
            l.add(0, Entry(title.ifBlank { url }, url))
            write("bm", l)
        }
    }

    fun removeBookmark(url: String) {
        write("bm", read("bm").filter { it.url != url })
    }

    fun history(): List<Entry> = read("hist")

    fun addHistory(title: String, url: String) {
        val l = read("hist")
        if (l.isNotEmpty() && l[0].url == url) {
            l[0] = Entry(title.ifBlank { url }, url)
        } else {
            l.add(0, Entry(title.ifBlank { url }, url))
        }
        write("hist", l.take(500))
    }

    fun removeHistory(url: String) {
        write("hist", read("hist").filter { it.url != url })
    }

    fun clearHistory() {
        sp.edit().remove("hist").apply()
    }

    // ---- Session restore ----
    fun saveSession(urls: List<String>, index: Int) {
        val a = JSONArray()
        urls.forEach { a.put(it) }
        sp.edit().putString("session", a.toString()).putInt("session_idx", index).apply()
    }

    fun loadSession(): Pair<List<String>, Int> {
        val out = mutableListOf<String>()
        try {
            val a = JSONArray(sp.getString("session", "[]"))
            for (i in 0 until a.length()) out.add(a.getString(i))
        } catch (e: Exception) {
        }
        return out to sp.getInt("session_idx", 0)
    }
}
