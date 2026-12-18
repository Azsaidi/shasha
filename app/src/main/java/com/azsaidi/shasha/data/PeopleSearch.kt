package com.azsaidi.shasha.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** A person found by a search, and what of theirs is in the library. */
data class PersonWorks(val name: String, val items: List<StreamItem>)

/**
 * Search by actor or director. Providers' lists have no cast, so the person's films and series come from
 * Wikidata (free, no key) and are matched to the library by title (English or Arabic) and year.
 *
 * Wikidata's search API, not its query service: that took 30+ seconds or failed.
 */
object PeopleSearch {
    private const val API = "https://www.wikidata.org/w/api.php?format=json&"
    private const val MAX_WORKS = 200

    /** Library titles by matching key. */
    private class Index(val sign: String, val byKey: Map<String, List<StreamItem>>)

    // Building the indexes takes seconds on a TV: started when search opens, while the person is looked up,
    // and kept even if that search is replaced meanwhile.
    private val indexing = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var films: Deferred<Index> = CompletableDeferred(Index("", emptyMap()))
    private var shows: Deferred<Index> = CompletableDeferred(Index("", emptyMap()))

    /** Starts indexing the library's titles (when not started for these lists yet). */
    @Synchronized
    fun warm(movies: List<StreamItem>, series: List<StreamItem>) {
        if (sign(movies) != films.sign) films = indexing.async { index(movies) }.also { it.sign = sign(movies) }
        if (sign(series) != shows.sign) shows = indexing.async { index(series) }.also { it.sign = sign(series) }
    }

    /** Which list an index (being) built is for. */
    private val signs = java.util.WeakHashMap<Deferred<Index>, String>()
    private var Deferred<Index>.sign: String
        get() = signs[this] ?: ""
        set(value) { signs[this] = value }

    /** Whether [find] would look [query] up (so the screen can show it's looking). */
    fun looksUp(query: String): Boolean {
        val q = query.trim()
        return q.length >= 4 && q.any { it.isLetter() }
    }

    /** The person [query] names and what of theirs the library has; null when it names nobody (or nothing matched). */
    suspend fun find(query: String, movies: List<StreamItem>, series: List<StreamItem>): PersonWorks? {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (!looksUp(q)) return null
        val works = lookUp(q) ?: return null
        warm(movies, series)
        val (filmsJob, showsJob) = synchronized(this) { films to shows }
        val films = filmsJob.await()
        val shows = showsJob.await()
        return withContext(Dispatchers.Default) {
            val out = LinkedHashSet<StreamItem>()
            for (w in works.works) {
                val list = if (w.isSeries) listOf(shows, films) else listOf(films, shows)
                for (idx in list) {
                    val hit = w.keys.firstNotNullOfOrNull { k -> idx.byKey[k]?.filter { yearFits(w, it) }?.takeIf { it.isNotEmpty() } }
                    if (hit != null) {
                        out += hit
                        break
                    }
                }
            }
            if (out.isEmpty()) null else PersonWorks(works.name, out.toList())
        }
    }

    private class Work(val keys: List<String>, val year: Int?, val isSeries: Boolean)
    private class Credits(val name: String, val works: List<Work>)

    /** Looked-up queries; credits null when the query names nobody. */
    private class Looked(val credits: Credits?)

    private val lookups = ConcurrentHashMap<String, Looked>()

    /** Wikidata: the person, then everything they acted in or directed. Null on no person or no network. */
    private suspend fun lookUp(q: String): Credits? {
        val cacheKey = q.lowercase()
        lookups[cacheKey]?.let { return it.credits }
        val arabic = q.any { it in '\u0600'..'\u06FF' }
        val lang = if (arabic) "ar" else "en"
        val result = runCatching {
            withContext(Dispatchers.IO) {
                val hits = JSONObject(
                    get(API + "action=wbsearchentities&type=item&limit=7&language=$lang&uselang=$lang&search=" + enc(q))
                        ?: error("offline"),
                ).optJSONArray("search") ?: return@withContext null
                // Films, series, episodes and songs share names with people: not those ("actor and film
                // producer" is a person, "1994 film directed by…" is not).
                val personWords = Regex(
                    "actor|actress|director|filmmaker|producer|comedian|singer|presenter|writer|rapper|ممثل|مخرج|مغني|كاتب",
                    RegexOption.IGNORE_CASE,
                )
                val work = Regex(
                    "film|series|episode|season|album|song|single|novel|book|video game|band|فيلم|مسلسل|حلقة|ألبوم|أغنية|رواية|كتاب",
                    RegexOption.IGNORE_CASE,
                )
                val people = (0 until hits.length()).map { hits.getJSONObject(it) }
                    .filter { val about = it.optString("description"); personWords.containsMatchIn(about) || !work.containsMatchIn(about) }
                    .take(2)
                if (people.isEmpty()) return@withContext null
                // The first of them with any credits.
                val credits = coroutineScope {
                    people.map { p -> async { p to workIds(p.getString("id")) } }.awaitAll()
                }.firstOrNull { it.second.isNotEmpty() } ?: return@withContext null
                val (person, ids) = credits
                val works = coroutineScope {
                    ids.take(MAX_WORKS).chunked(50).map { async { details(it) } }.awaitAll().flatten()
                }
                Credits(person.optString("label").ifBlank { q }, works)
            }
        }
        // No network: try again next time.
        result.exceptionOrNull()?.let { android.util.Log.w("PeopleSearch", "\"$q\" failed: $it") }
        if (result.isFailure) return null
        return result.getOrNull().also { lookups[cacheKey] = Looked(it) }
    }

    /** What [person] acted in (cast or voice) or directed, most relevant first. */
    private fun workIds(person: String): List<String> {
        val text = get(
            API + "action=query&list=search&srlimit=$MAX_WORKS&srprop=&srsearch=" +
                enc("haswbstatement:P161=$person|P57=$person|P725=$person"),
        ) ?: return emptyList()
        val list = JSONObject(text).optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until list.length()).map { list.getJSONObject(it).getString("title") }.filter { it.startsWith("Q") }
    }

    /** Titles (English and Arabic) and year of up to 50 works. Many English titles are now only "mul" (all languages). */
    private fun details(ids: List<String>): List<Work> {
        val text = get(API + "action=wbgetentities&props=labels|descriptions&languages=en|mul|ar&ids=" + enc(ids.joinToString("|")))
            ?: return emptyList()
        val entities = JSONObject(text).optJSONObject("entities") ?: return emptyList()
        return ids.mapNotNull { id ->
            val e = entities.optJSONObject(id) ?: return@mapNotNull null
            val labels = e.optJSONObject("labels")
            val titles = listOfNotNull(
                labels?.optJSONObject("en")?.optString("value"),
                labels?.optJSONObject("mul")?.optString("value"),
                labels?.optJSONObject("ar")?.optString("value"),
            ).filter { it.isNotBlank() }
            if (titles.isEmpty()) return@mapNotNull null
            val about = e.optJSONObject("descriptions")?.optJSONObject("en")?.optString("value").orEmpty()
            val year = Regex("\\b(18|19|20)\\d{2}\\b").find(about)?.value?.toIntOrNull()
            val series = Regex("series|show|sitcom|soap|telenovela|miniseries", RegexOption.IGNORE_CASE).containsMatchIn(about)
            Work(titles.map(::key).filter { it.isNotEmpty() }.distinct(), year, series)
        }
    }

    private fun yearFits(w: Work, item: StreamItem): Boolean {
        val a = w.year
        val b = item.year
        // Very short titles ("Up", "It") only with a matching year.
        if (a == null || b == null) return w.keys.any { it.length > 3 }
        // A series' year is when it began; the provider may give a later season's.
        return if (w.isSeries) b >= a - 1 else abs(a - b) <= 1
    }

    private fun index(list: List<StreamItem>): Index {
        val map = HashMap<String, MutableList<StreamItem>>(list.size * 2)
        for (item in list) for (k in keysOf(item.name)) map.getOrPut(k) { ArrayList(1) }.add(item)
        return Index(sign(list), map)
    }

    private fun sign(list: List<StreamItem>) =
        "${list.size}|${list.firstOrNull()?.id}|${list.lastOrNull()?.id}|${list.getOrNull(list.size / 2)?.id}"

    /**
     * "Dance of the Wild (2026) رقصة البرية", "025-The Green Mile ( 1999 )", "Toy Story 4 - حكاية لعبة 4 ( 2019 ) مدبلج":
     * the whole name, each part between dashes, and each language's part on its own.
     */
    private fun keysOf(name: String): Set<String> {
        val clean = SkipTimes.cleanName(name)
            .replace(NUMBER_PREFIX, "")
            .replace(DUB_SUFFIX, "")
        val out = LinkedHashSet<String>()
        key(clean).takeIf { it.isNotEmpty() }?.let(out::add)
        clean.split(PART_SPLIT).takeIf { it.size > 1 }?.forEach { part ->
            key(part).takeIf { it.length > 1 }?.let(out::add)
        }
        val latin = clean.filter { it.code < 0x0600 || it.code > 0x06FF }
        val arabic = clean.filter { it in '\u0600'..'\u06FF' || it == ' ' }
        if (arabic.any { it != ' ' } && latin.any { it.isLetter() }) {
            key(latin).takeIf { it.isNotEmpty() }?.let(out::add)
            key(arabic).takeIf { it.isNotEmpty() }?.let(out::add)
        }
        return out
    }

    private val NUMBER_PREFIX = Regex("^\\s*\\d{1,4}\\s*[-.)]\\s*")
    private val DUB_SUFFIX = Regex("\\s*(مدبلج|مترجم|dubbed|subbed)\\s*$", RegexOption.IGNORE_CASE)
    private val PART_SPLIT = Regex("\\s[-–|]\\s")

    /**
     * Lowercase words with single spaces: no accents or marks (so أ, إ, آ are ا), ة as ه, ى as ي, & as "and",
     * no leading "the". By hand, not with regular expressions: it runs for every title in the library.
     */
    private fun key(title: String): String {
        // Taking accents apart is slow: only when there are any (accented Latin, Arabic marks or hamza forms).
        val marked = title.any { it.code in 0xC0..0x5FF || it.code in 0x0622..0x0625 || it.code in 0x064B..0x065F || it.code == 0x0670 }
        val text = if (marked) Normalizer.normalize(title, Normalizer.Form.NFD) else title
        val out = StringBuilder(text.length)
        var gap = false
        fun word(c: Char) {
            if (gap && out.isNotEmpty()) out.append(' ')
            gap = false
            out.append(c)
        }
        for (ch in text) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            when {
                ch == 'ة' -> word('ه')
                ch == 'ى' -> word('ي')
                ch == '&' -> { gap = true; word('a'); out.append("nd"); gap = true }
                ch.isLetterOrDigit() -> word(ch.lowercaseChar())
                else -> gap = true
            }
        }
        return if (out.startsWith("the ")) out.substring(4) else out.toString()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "Shasha/1.1 (IPTV player app)")
        }
        return try {
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().readText() else null
        } finally {
            conn.disconnect()
        }
    }
}
