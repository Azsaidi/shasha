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

    /** From TheIntroDB: a film by its TMDB number. Empty when it doesn't know it. */
    suspend fun lookUp(tmdbId: String): List<Part> =
        tmdbId.toLongOrNull()?.let { ask("tmdb_id=$it") } ?: emptyList()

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
        .replace(Regex("[\\[(（][^\\])）]*[\\])）]"), " ")
        .replace(Regex("^\\s*\\|?\\s*[A-Za-z]{2,3}\\s*[|:-]\\s+"), " ")
        .replace(Regex("\\b(4K|UHD|FHD|HD|SD|HEVC|H\\.?265|MULTI|VOSTFR)\\b", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\b(19|20)\\d{2}\\s*$"), " ")
        .replace(Regex("[|_]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '-', ':', '.')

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
