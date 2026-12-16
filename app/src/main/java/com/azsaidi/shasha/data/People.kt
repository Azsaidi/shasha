package com.azsaidi.shasha.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** One person on a film or series page: an actor (with the character) or the director. */
data class Person(val name: String, val role: String?, val image: String?)

/**
 * Photos and character names for the cast, from free databases (no key needed):
 * films from Wikidata (found by their TMDB number), series from TVmaze.
 */
object People {
    private val cache = ConcurrentHashMap<String, List<Person>>()

    /** A film: the provider's director and cast (in its order), with photos and characters where Wikidata has them. */
    suspend fun film(tmdbId: String?, cast: String?, director: String?, directorRole: String): List<Person> {
        val key = "film|$tmdbId|$cast|$director"
        cache[key]?.let { return it }
        val found = tmdbId?.let { wikidata(it) }
        val known = found ?: Found(emptyList(), emptyList())
        val directors = names(director)
        val actors = names(cast)
        val out = mutableListOf<Person>()
        directors.forEach { d -> out += Person(d, directorRole, known.directors.firstOrNull { same(it.name, d) }?.image) }
        if (directors.isEmpty()) out += known.directors.map { it.copy(role = directorRole) }
        if (actors.isEmpty()) out += known.cast
        else actors.forEach { a ->
            val match = known.cast.firstOrNull { same(it.name, a) }
            out += Person(a, match?.role, match?.image)
        }
        val result = unique(out)
        if (found != null || tmdbId == null) cache[key] = result
        return result
    }

    /** A series: its cast from TVmaze, found by name. */
    suspend fun series(name: String): List<Person> {
        val clean = SkipTimes.cleanName(name)
        if (clean.length < 2) return emptyList()
        val key = "series|" + clean.lowercase()
        cache[key]?.let { return it }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val text = get("https://api.tvmaze.com/singlesearch/shows?embed=cast&q=" + URLEncoder.encode(clean, "UTF-8"))
                    ?: return@runCatching null
                val cast = JSONObject(text).optJSONObject("_embedded")?.optJSONArray("cast") ?: JSONArray()
                (0 until minOf(cast.length(), 20)).mapNotNull { i ->
                    val c = cast.getJSONObject(i)
                    val person = c.optJSONObject("person") ?: return@mapNotNull null
                    val n = person.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    Person(
                        n,
                        c.optJSONObject("character")?.optString("name")?.takeIf { it.isNotBlank() },
                        person.optJSONObject("image")?.optString("medium")?.takeIf { it.isNotBlank() },
                    )
                }
            }.getOrNull()
        } ?: return emptyList()
        return unique(result).also { cache[key] = it }
    }

    private data class Found(val cast: List<Person>, val directors: List<Person>)

    private suspend fun wikidata(tmdbId: String): Found? = withContext(Dispatchers.IO) {
        if (tmdbId.toLongOrNull() == null) return@withContext null
        // English names, to match the provider's list (they're translated on screen when titles are).
        val query = """
            SELECT ?p ?pLabel ?roleLabel ?img ?kind WHERE {
              ?f wdt:P4947 "$tmdbId".
              { ?f p:P161 ?st. ?st ps:P161 ?p. OPTIONAL { ?st pq:P453 ?role. } BIND("cast" AS ?kind) }
              UNION { ?f wdt:P57 ?p. BIND("director" AS ?kind) }
              OPTIONAL { ?p wdt:P18 ?img. }
              SERVICE wikibase:label { bd:serviceParam wikibase:language "en". }
            } LIMIT 80
        """.trimIndent()
        runCatching {
            val text = get(
                "https://query.wikidata.org/sparql?query=" + URLEncoder.encode(query, "UTF-8"),
                "application/sparql-results+json",
            ) ?: return@runCatching null
            val rows = JSONObject(text).getJSONObject("results").getJSONArray("bindings")
            fun JSONObject.v(k: String): String? = optJSONObject(k)?.optString("value")?.takeIf { it.isNotBlank() }
            val cast = mutableListOf<Person>()
            val directors = mutableListOf<Person>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val n = row.v("pLabel")?.takeUnless { isEntityId(it) } ?: continue
                // A smaller picture than the original upload.
                val image = row.v("img")?.replace("http://", "https://")?.let { "$it?width=240" }
                val role = row.v("roleLabel")?.takeUnless { isEntityId(it) }
                if (row.v("kind") == "director") directors += Person(n, null, image) else cast += Person(n, role, image)
            }
            Found(cast, directors)
        }.getOrNull()
    }

    private fun get(url: String, accept: String? = null): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", "Shasha/1.1 (IPTV player app)")
            accept?.let { setRequestProperty("Accept", it) }
        }
        return try {
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().readText() else null
        } finally {
            conn.disconnect()
        }
    }

    /** "Q12345": Wikidata had no name for it. */
    private fun isEntityId(s: String) = Regex("^Q[0-9]+$").matches(s)

    private fun names(list: String?): List<String> =
        (list ?: "").split(',', '،').map { it.trim() }.filter { it.isNotEmpty() }

    private fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).filter { it.isLetter() }.lowercase()

    private fun same(a: String, b: String) = fold(a) == fold(b)

    /** Once per person and role; a person listed twice keeps the entry with a photo. */
    private fun unique(list: List<Person>): List<Person> {
        val out = mutableListOf<Person>()
        for (p in list) {
            val i = out.indexOfFirst { same(it.name, p.name) && it.role == p.role }
            if (i >= 0) {
                if (out[i].image == null && p.image != null) out[i] = p
                continue
            }
            val j = out.indexOfFirst { same(it.name, p.name) && it.role == null }
            if (j >= 0 && p.role != null) {
                out[j] = Person(p.name, p.role, p.image ?: out[j].image)
                continue
            }
            out += p
        }
        return out
    }
}
