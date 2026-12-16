package com.azsaidi.shasha.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Where intros and recaps are, for the "Skip intro" / "Skip recap" button.
 * Two sources: TheIntroDB (a free shared database, looked up by the film's or show's TMDB number),
 * and what this app learns from you: skip past the intro once in a series and later episodes offer it.
 */
object SkipTimes {
    enum class Kind { INTRO, RECAP }

    /** One part to skip, in milliseconds. [learned] ones are a guess, so they're offered a little early. */
    data class Part(val kind: Kind, val start: Long, val end: Long, val learned: Boolean = false)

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
        for ((name, kind) in listOf("recap" to Kind.RECAP, "intro" to Kind.INTRO)) {
            val arr = json.optJSONArray(name) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val start = if (o.isNull("start_ms")) 0L else o.optLong("start_ms")
                // "To the end" makes no sense for an intro or recap.
                if (o.isNull("end_ms")) continue
                val end = o.optLong("end_ms")
                if (end - start >= 5_000) out.add(Part(kind, start, end))
            }
        }
        return out.sortedBy { it.start }
    }

    /** The intro this app saw you skip in another episode of the series, if any. */
    fun learned(seriesKey: String): Part? {
        val saved = Store.skipLearned(seriesKey) ?: return null
        val (start, end) = saved.split(':').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return null
        return Part(Kind.INTRO, start, end, learned = true)
    }

    /**
     * You jumped forward from [from] to [to] in an episode: if it looks like skipping the intro
     * (near the start, 20 s to 4 min long), remember it for the rest of the series.
     */
    fun learn(seriesKey: String, from: Long, to: Long) {
        val length = to - from
        if (from > 12 * 60_000L || length < 20_000L || length > 4 * 60_000L) return
        Store.setSkipLearned(seriesKey, "$from:$to")
    }
}
