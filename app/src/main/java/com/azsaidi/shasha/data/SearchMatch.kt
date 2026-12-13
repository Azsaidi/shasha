package com.azsaidi.shasha.data

import java.text.Normalizer

/**
 * Forgiving name search: case, accents, punctuation and Arabic letter variants don't matter,
 * the words can come in any order, "spiderman" finds "Spider-Man", and small typos or a
 * half-typed word still match (those come after the exact matches).
 */
class SearchQuery(raw: String) {
    private val text = normaliseForSearch(raw)
    private val words = text.split(' ').filter { it.isNotEmpty() }

    val isEmpty: Boolean get() = words.isEmpty()

    /** How well [name] matches: lower is better, null means it doesn't. */
    fun score(name: String): Int? {
        if (words.isEmpty()) return 0
        val n = normaliseForSearch(name)
        if (n.startsWith(text)) return 0
        if (n.contains(text)) return 1
        val squashed = n.replace(" ", "")
        var nameWords: List<String>? = null
        var fuzzy = false
        for (w in words) {
            if (n.contains(w) || squashed.contains(w)) continue
            val list = nameWords ?: n.split(' ').filter { it.isNotEmpty() }.also { nameWords = it }
            if (list.none { closeWord(w, it) }) return null
            fuzzy = true
        }
        return if (fuzzy) 3 else 2
    }

    fun matches(name: String): Boolean = score(name) != null
}

/** The items whose names match [query], best matches first (the original order otherwise). */
fun <T> List<T>.searchBy(query: String, name: (T) -> String): List<T> {
    val q = SearchQuery(query)
    if (q.isEmpty) return this
    return mapNotNull { item -> q.score(name(item))?.let { item to it } }
        .sortedBy { it.second }
        .map { it.first }
}

/** Lower case, no accents or punctuation, Arabic letter variants unified, single spaces. */
fun normaliseForSearch(s: String): String {
    val src = if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFD)
    val sb = StringBuilder(src.length)
    var space = true
    for (ch in src) {
        val c = ch.lowercaseChar()
        when {
            Character.getType(c) == Character.NON_SPACING_MARK.toInt() || c == 'ـ' -> Unit
            c.isLetterOrDigit() -> {
                sb.append(
                    when (c) {
                        'أ', 'إ', 'آ' -> 'ا'
                        'ة' -> 'ه'
                        'ى' -> 'ي'
                        else -> c
                    },
                )
                space = false
            }
            !space -> {
                sb.append(' ')
                space = true
            }
        }
    }
    return sb.toString().trimEnd()
}

/**
 * True if [word] is a small typo away from [nameWord] or from its beginning (a word still being
 * typed): one slip for words of 4-6 letters, two from 7. Shorter words have to match exactly.
 */
private fun closeWord(word: String, nameWord: String): Boolean {
    if (word.length < 4 || nameWord.length < 3) return false
    // The first letter is rarely the typo (long words may slip there too); this also skips
    // most words quickly.
    if (word[0] != nameWord[0] && (word.length < 7 || word[1] != nameWord[1])) return false
    val max = if (word.length >= 7) 2 else 1
    if (nameWord.length < word.length - max) return false
    return prefixDistance(word, nameWord) <= max
}

/**
 * The fewest edits (insert, delete, change, swap two neighbours) turning [a] into [b] or into
 * any beginning of [b].
 */
private fun prefixDistance(a: String, b: String): Int {
    val n = a.length
    val m = minOf(b.length, a.length + 2)
    var prev2 = IntArray(m + 1)
    var prev = IntArray(m + 1) { it }
    var cur = IntArray(m + 1)
    for (i in 1..n) {
        cur[0] = i
        for (j in 1..m) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
            cur[j] = v
        }
        val t = prev2
        prev2 = prev
        prev = cur
        cur = t
    }
    return prev.min()
}
