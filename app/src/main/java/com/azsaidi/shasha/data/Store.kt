package com.azsaidi.shasha.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Small persistent store on top of SharedPreferences. */
object Store {
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("shasha", Context.MODE_PRIVATE)
    }

    /** Tells [listener] (on the main thread) about every saved change. */
    fun listen(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(listener)

    // For syncing: something missing or unreadable mustn't look like the person deleted it.
    val hasAccounts: Boolean get() = prefs.contains("accounts")
    fun hasFavorites(accountId: String): Boolean = prefs.contains("fav:$accountId")
    fun hasHidden(accountId: String): Boolean = prefs.contains("hidden:$accountId")
    fun hasHistory(accountId: String): Boolean = prefs.contains("history:$accountId")

    fun accounts(): List<Account> = readableAccounts() ?: emptyList()

    /** The playlists, or null when there's nothing saved or it can't be read. */
    fun readableAccounts(): List<Account>? = runCatching {
        val arr = JSONArray(prefs.getString("accounts", null) ?: return null)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Account(
                id = o.getString("id"),
                name = o.optString("name"),
                server = o.getString("server"),
                username = o.getString("username"),
                password = o.getString("password"),
            )
        }
    }.getOrNull()

    private fun saveAccounts(list: List<Account>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("name", a.name)
                    .put("server", a.server)
                    .put("username", a.username)
                    .put("password", a.password)
            )
        }
        prefs.edit().putString("accounts", arr.toString()).apply()
    }

    /** Adds an account, or replaces the one with the same id in its place. */
    fun addAccount(account: Account) {
        val list = accounts()
        saveAccounts(if (list.any { it.id == account.id }) list.map { if (it.id == account.id) account else it } else list + account)
    }

    fun removeAccount(id: String) {
        saveAccounts(accounts().filter { it.id != id })
        prefs.edit().remove("fav:$id").remove("history:$id").remove("hidden:$id").apply()
        CatalogCache.clear(id)
        if (lastAccountId == id) lastAccountId = null
    }

    var lastAccountId: String?
        get() = prefs.getString("last_account", null)
        set(value) = prefs.edit().putString("last_account", value).apply()

    /** "auto", "ts" or "m3u8". */
    var liveFormat: String
        get() = prefs.getString("live_format", null) ?: "auto"
        set(value) = prefs.edit().putString("live_format", value).apply()

    var hideAdult: Boolean
        get() = prefs.getBoolean("hide_adult", false)
        set(value) = prefs.edit().putBoolean("hide_adult", value).apply()

    /** Re-download the lists in the background when older than this many days (0 = never). */
    var autoRefreshDays: Int
        get() = prefs.getInt("auto_refresh_days", 7)
        set(value) = prefs.edit().putInt("auto_refresh_days", value).apply()

    /** Home row order (names of [HomeRow]), comma separated; null = the default order. */
    var homeRows: String?
        get() = prefs.getString("home_rows", null)
        set(value) = prefs.edit().putString("home_rows", value).apply()

    /** Rows not shown on Home (names of [HomeRow]), comma separated. */
    var homeHidden: String
        get() = prefs.getString("home_hidden", null).orEmpty()
        set(value) = prefs.edit().putString("home_hidden", value).apply()

    /** How favourites are sorted ([FavouriteSort] name). */
    var favouriteSort: String?
        get() = prefs.getString("favourite_sort", null)
        set(value) = prefs.edit().putString("favourite_sort", value).apply()

    /** Go to picture-in-picture when leaving the app during playback. */
    const val ROTATION_LANDSCAPE = "landscape"
    const val ROTATION_PORTRAIT = "portrait"
    const val ROTATION_AUTO = "auto"

    /** How the player turns on phones: landscape, portrait or with the phone. */
    var playerRotation: String
        get() = prefs.getString("player_rotation", null) ?: ROTATION_LANDSCAPE
        set(value) = prefs.edit().putString("player_rotation", value).apply()

    var autoPip: Boolean
        get() = prefs.getBoolean("auto_pip", true)
        set(value) = prefs.edit().putBoolean("auto_pip", value).apply()

    /** Start a film's or series' trailer by itself, without sound, when its page opens. */
    var autoTrailers: Boolean
        get() = prefs.getBoolean("auto_trailers", true)
        set(value) = prefs.edit().putBoolean("auto_trailers", value).apply()

    /** A series' number for TheIntroDB ("tvdb_id=…"), "" when TVmaze doesn't know it, null when not asked yet. */
    fun showId(name: String): String? = prefs.getString("show:${name.lowercase()}", null)
    fun setShowId(name: String, value: String) = prefs.edit().putString("show:${name.lowercase()}", value).apply()

    /** Show names and descriptions in the app's language when they're written in the other one. */
    var autoTranslate: Boolean
        get() = prefs.getBoolean("auto_translate", true)
        set(value) = prefs.edit().putBoolean("auto_translate", value).apply()

    /** With translating on: also film, series and channel names (off: only descriptions, genres…). */
    var translateTitles: Boolean
        get() = prefs.getBoolean("translate_titles", true)
        set(value) = prefs.edit().putBoolean("translate_titles", value).apply()

    /** Skip intros and recaps without asking (off: a button offers it). */
    var autoSkip: Boolean
        get() = prefs.getBoolean("auto_skip", false)
        set(value) = prefs.edit().putBoolean("auto_skip", value).apply()

    /** Look for a new version when the app opens (at most every few hours). */
    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean("auto_check_updates", true)
        set(value) = prefs.edit().putBoolean("auto_check_updates", value).apply()

    /** Download new versions by itself and install them when you leave the app. */
    var autoInstallUpdates: Boolean
        get() = prefs.getBoolean("auto_install_updates", true)
        set(value) = prefs.edit().putBoolean("auto_install_updates", value).apply()

    /** On 1-connection plans: still try to download while something plays. */
    var downloadWhileWatching: Boolean
        get() = prefs.getBoolean("download_while_watching", true)
        set(value) = prefs.edit().putBoolean("download_while_watching", value).apply()

    /**
     * "Clearer sound" level for a series, film or channel: 0 normal, 1 clearer, 2 much clearer.
     * Kept per title because only some (badly mastered) ones need it.
     */
    /** Clearer sound for a series / film / channel (null = off). Older 1/2 levels become the presets. */
    fun clarity(key: String): com.azsaidi.shasha.player.ClaritySettings? {
        val saved = prefs.getString("claritySettings:$key", null)
        if (saved == "off") return null
        if (saved != null) return com.azsaidi.shasha.player.ClaritySettings.fromJson(saved)
        return when (prefs.getInt("clarity:$key", 0)) {
            1 -> com.azsaidi.shasha.player.ClaritySettings.CLEARER
            2 -> com.azsaidi.shasha.player.ClaritySettings.MUCH_CLEARER
            else -> null
        }
    }

    /** Every title with its own sound choice (null = off). */
    fun allClarity(): Map<String, com.azsaidi.shasha.player.ClaritySettings?> =
        prefs.all.keys.filter { it.startsWith("claritySettings:") }.sorted().associate { k -> k.removePrefix("claritySettings:").let { it to clarity(it) } }

    fun setClarity(key: String, settings: com.azsaidi.shasha.player.ClaritySettings?) =
        prefs.edit().putString("claritySettings:$key", settings?.toJson() ?: "off").apply()

    private fun titles(key: String): List<StreamItem> = runCatching {
        val arr = JSONArray(prefs.getString(key, null) ?: "[]")
        (0 until arr.length()).map { StreamItem.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun saveTitles(key: String, items: List<StreamItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun favorites(accountId: String): List<StreamItem> = titles("fav:$accountId")
    fun saveFavorites(accountId: String, items: List<StreamItem>) = saveTitles("fav:$accountId", items)

    /** Films, series and channels kept off Home. */
    fun hidden(accountId: String): List<StreamItem> = titles("hidden:$accountId")
    fun saveHidden(accountId: String, items: List<StreamItem>) = saveTitles("hidden:$accountId", items)

    fun searches(): List<String> = runCatching {
        val arr = JSONArray(prefs.getString("searches", null) ?: "[]")
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    fun saveSearches(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString("searches", arr.toString()).apply()
    }

    fun history(accountId: String): List<WatchEntry> = runCatching {
        val arr = JSONArray(prefs.getString("history:$accountId", null) ?: "[]")
        (0 until arr.length()).mapNotNull { WatchEntry.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveHistory(accountId: String, entries: List<WatchEntry>) {
        val arr = JSONArray()
        entries.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("history:$accountId", arr.toString()).apply()
    }
}
