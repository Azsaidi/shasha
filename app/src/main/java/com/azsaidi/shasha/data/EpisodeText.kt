package com.azsaidi.shasha.data

private val episodeCode = Regex("(?i)\\bS\\s?\\d{1,2}\\s*[-.]?\\s*E\\s?\\d{1,4}\\b")
private val edgeJunk = Regex("^[\\s\\-–—:·|.,_]+|[\\s\\-–—:·|.,_]+$")

/**
 * Providers often name episodes like "Transplant S01 E02", which just repeats what we already
 * show. Removes the series name and S/E codes; returns null if nothing meaningful is left.
 */
fun tidyEpisodeTitle(title: String?, seriesName: String?): String? {
    if (title.isNullOrBlank()) return null
    var t = title
    if (!seriesName.isNullOrBlank()) t = t.replace(seriesName.trim(), "", ignoreCase = true)
    t = t.replace(episodeCode, " ")
    t = t.replace(Regex("\\s{2,}"), " ")
    t = t.replace(edgeJunk, "")
    if (t.isBlank() || t.length < 2) return null
    // A bare "Episode 2" adds nothing either.
    if (Regex("(?i)^(episode|ep|e|الحلقة|حلقة)\\s*[0-9٠-٩]+$").matches(t)) return null
    return t
}

private val anyCode = Regex("\\bS\\s*(\\d+)\\s*E\\s*(\\d+)\\b|م\\s*([0-9٠-٩]+)\\s*ح\\s*([0-9٠-٩]+)")

/** "S1 E2" or "م1 ح2" (saved in whichever language the app had then) in the app's language now. */
fun localizedEpisodeCodes(text: String, context: android.content.Context): String = anyCode.replace(text) { m ->
    fun n(i: Int) = m.groups[i]?.value?.map { if (it in '\u0660'..'\u0669') '0' + (it - '\u0660') else it }?.joinToString("")?.toIntOrNull()
    val s = n(1) ?: n(3)
    val e = n(2) ?: n(4)
    if (s == null || e == null) m.value else context.getString(com.azsaidi.shasha.R.string.episode_code, s, e)
}

/** Subtitle for history cards: "S1 E2" plus the episode name only when it's a real name. */
fun WatchEntry.displaySubtitle(context: android.content.Context): String? {
    val sub = subtitle ?: return null
    if (kind != WatchKind.EPISODE) return sub
    val parts = sub.split(" · ")
    val code = localizedEpisodeCodes(parts.first(), context)
    val name = tidyEpisodeTitle(parts.drop(1).joinToString(" · "), seriesName ?: title)
    return listOfNotNull(code, name).joinToString(" · ")
}
