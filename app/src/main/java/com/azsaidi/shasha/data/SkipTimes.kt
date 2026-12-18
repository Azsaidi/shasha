package com.azsaidi.shasha.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Where intros, recaps and end credits are, for the "Skip intro" / "Skip recap" button and the
 * "next episode" card (shown as the credits start).
 * From TheIntroDB, a free shared database; for series it doesn't know, the player listens for the
 * series' theme (see ThemeMatch).
 */
object SkipTimes {
    enum class Kind { INTRO, RECAP, CREDITS }

    /** One part to skip, in milliseconds. */
    data class Part(val kind: Kind, val start: Long, val end: Long)

    private val looked = HashMap<String, List<Part>>()

    /**
     * A film by its TMDB number: from TheIntroDB, then what it lacks (often the credits) from
     * PublicMetaDB, then SkipDB. Empty when none knows it.
     */
    suspend fun lookUp(tmdbId: String): List<Part> {
        val id = tmdbId.toLongOrNull() ?: return emptyList()
        var parts = ask("tmdb_id=$id")
        fun complete() = parts.any { it.kind == Kind.INTRO } && parts.any { it.kind == Kind.CREDITS }
        fun add(more: List<Part>) {
            parts = (parts + more.filter { m -> parts.none { it.kind == m.kind } }).sortedBy { it.start }
        }
        if (!complete()) add(publicMetaDb("tmdb_id=$id&media_type=movie"))
        if (!complete()) imdbId(id)?.let { add(skipDb(it)) }
        return parts
    }

    /** SkipDB (free, open, no key): by IMDb number. Its "outro" is the end credits. */
    private suspend fun skipDb(imdb: String): List<Part> {
        val key = "skipdb:$imdb"
        synchronized(looked) { looked[key] }?.let { return it }
        val parts = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("https://api.skipdb.tv/api/segments?imdb_id=$imdb").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "Shasha/1.1 (IPTV player app)")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching emptyList()
                    val segments = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONObject("segments")
                        ?: return@runCatching emptyList()
                    val out = mutableListOf<Part>()
                    for ((name, kind) in listOf("recap" to Kind.RECAP, "intro" to Kind.INTRO, "outro" to Kind.CREDITS)) {
                        val o = segments.optJSONObject(name) ?: continue
                        if (o.isNull("start_ms")) continue
                        val start = o.optLong("start_ms")
                        val end = if (o.isNull("end_ms")) {
                            if (kind == Kind.CREDITS) Long.MAX_VALUE else continue
                        } else {
                            o.optLong("end_ms")
                        }
                        if (end - start >= 5_000) out.add(Part(kind, start, end))
                    }
                    out.sortedBy { it.start }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return emptyList()
        synchronized(looked) { looked[key] = parts }
        return parts
    }

    /** A film's IMDb number from its TMDB number, through Wikidata (remembered once found). */
    private suspend fun imdbId(tmdbId: Long): String? {
        val saved = "tmdb-imdb:$tmdbId"
        Store.showId(saved)?.let { return it.ifEmpty { null } }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                val query = "SELECT ?i WHERE { ?f wdt:P4947 \"$tmdbId\"; wdt:P345 ?i } LIMIT 1"
                val conn = (URL("https://query.wikidata.org/sparql?query=" + URLEncoder.encode(query, "UTF-8")).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    setRequestProperty("Accept", "application/sparql-results+json")
                    setRequestProperty("User-Agent", "Shasha/1.1 (IPTV player app)")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching null
                    val rows = JSONObject(conn.inputStream.bufferedReader().readText())
                        .getJSONObject("results").getJSONArray("bindings")
                    val v = rows.optJSONObject(0)?.optJSONObject("i")?.optString("value").orEmpty()
                    if (v.matches(Regex("tt\\d{7,9}"))) v else ""
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return null // No network: ask again next time.
        // Only once found: a new film may get its number later.
        if (found.isNotEmpty()) Store.setShowId(saved, found)
        return found.ifEmpty { null }
    }

    /** PublicMetaDB, through Shasha's relay (it holds the key). Remembered like TheIntroDB. */
    private suspend fun publicMetaDb(query: String): List<Part> {
        val key = "pmdb:$query"
        synchronized(looked) { looked[key] }?.let { return it }
        val parts = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("${CloudConfig.URL}/functions/v1/skips?$query").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    setRequestProperty("apikey", CloudConfig.KEY)
                }
                try {
                    if (conn.responseCode != 200) return@runCatching emptyList()
                    val items = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("items")
                        ?: return@runCatching emptyList()
                    val out = mutableListOf<Part>()
                    // Several people may have sent times: the first that has each part.
                    for ((name, kind) in listOf("recap" to Kind.RECAP, "intro" to Kind.INTRO, "credits" to Kind.CREDITS)) {
                        for (i in 0 until items.length()) {
                            val o = items.optJSONObject(i) ?: continue
                            if (o.isNull("${name}_start_ms")) continue
                            val start = o.optLong("${name}_start_ms")
                            val end = if (o.isNull("${name}_end_ms")) {
                                if (kind == Kind.CREDITS) Long.MAX_VALUE else continue
                            } else {
                                o.optLong("${name}_end_ms")
                            }
                            if (end - start >= 5_000) {
                                out.add(Part(kind, start, end))
                                break
                            }
                        }
                    }
                    out.sortedBy { it.start }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return emptyList()
        synchronized(looked) { looked[key] = parts }
        return parts
    }

    /**
     * From TheIntroDB: one episode of a series, found by the series' name. The provider gives no
     * number for a series, so TVmaze (a free show database) turns the name into TheTVDB's number,
     * which TheIntroDB goes by.
     */
    suspend fun lookUpEpisode(seriesName: String, season: Int, episode: Int): List<Part> {
        val show = showId(seriesName) ?: return emptyList()
        return ask("$show&season=$season&episode=$episode")
    }

    /** "tvdb_id=…" or "imdb_id=…" for a series name, or null. Remembered, also when there's none. */
    private suspend fun showId(seriesName: String): String? {
        val name = cleanName(seriesName)
        if (name.length < 2) return null
        Store.showId(name)?.let { return it.ifEmpty { null } }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("https://api.tvmaze.com/singlesearch/shows?q=" + URLEncoder.encode(name, "UTF-8")).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                }
                try {
                    when (conn.responseCode) {
                        200 -> {
                            val ext = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONObject("externals")
                            val tvdb = ext?.optLong("thetvdb", 0L) ?: 0L
                            val imdb = ext?.optString("imdb").orEmpty()
                            when {
                                tvdb > 0 -> "tvdb_id=$tvdb"
                                imdb.matches(Regex("tt\\d{7,8}")) -> "imdb_id=$imdb"
                                else -> ""
                            }
                        }
                        404 -> ""
                        else -> null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return null // No network: ask again next time.
        Store.setShowId(name, found)
        return found.ifEmpty { null }
    }

    /** The name as TVmaze would know it: without "EN - ", "[4K]", "(2008)" and the like. */
    fun cleanName(name: String): String = name
        .replace(BRACKETS, " ")
        .replace(LANG_PREFIX, " ")
        .replace(QUALITY, " ")
        .replace(TRAILING_YEAR, " ")
        .replace(BARS, " ")
        .replace(SPACES, " ")
        .trim(' ', '-', ':', '.')

    // Compiled once: names are cleaned by the thousand (search by actor goes through the whole library).
    private val BRACKETS = Regex("[\\[(（][^\\])）]*[\\])）]")
    private val LANG_PREFIX = Regex("^\\s*\\|?\\s*[A-Za-z]{2,3}\\s*[|:-]\\s+")
    private val QUALITY = Regex("\\b(4K|UHD|FHD|HD|SD|HEVC|H\\.?265|MULTI|VOSTFR)\\b", RegexOption.IGNORE_CASE)
    private val TRAILING_YEAR = Regex("\\b(19|20)\\d{2}\\s*$")
    private val BARS = Regex("[|_]+")
    private val SPACES = Regex("\\s+")

    private suspend fun ask(query: String): List<Part> {
        synchronized(looked) { looked[query] }?.let { return it }
        val parts = withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://api.theintrodb.org/v4/media?$query"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                }
                try {
                    if (conn.responseCode != 200) return@runCatching emptyList()
                    parse(JSONObject(conn.inputStream.bufferedReader().readText()))
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return emptyList() // No network: ask again next time.
        synchronized(looked) { looked[query] = parts }
        return parts
    }

    private fun parse(json: JSONObject): List<Part> {
        val out = mutableListOf<Part>()
        for ((name, kind) in listOf("recap" to Kind.RECAP, "intro" to Kind.INTRO, "credits" to Kind.CREDITS)) {
            val arr = json.optJSONArray(name) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val start = if (o.isNull("start_ms")) 0L else o.optLong("start_ms")
                // "To the end": only the credits (an intro or recap can't run to the end).
                val end = when {
                    !o.isNull("end_ms") -> o.optLong("end_ms")
                    kind == Kind.CREDITS -> Long.MAX_VALUE
                    else -> continue
                }
                if (end - start >= 5_000) out.add(Part(kind, start, end))
            }
        }
        return out.sortedBy { it.start }
    }
}
