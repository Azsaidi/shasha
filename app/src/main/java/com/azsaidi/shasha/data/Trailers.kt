package com.azsaidi.shasha.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The YouTube trailers some providers list with their films and series. */
object Trailers {
    private val ID = Regex("[A-Za-z0-9_-]{11}")
    private val IN_LINK = Regex("(?:[?&]v=|youtu\\.be/|/embed/|/shorts/|/v/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])")
    private val known = ConcurrentHashMap<String, Boolean>()

    /** The video's id. Providers send the id by itself or any kind of YouTube link. */
    fun idOf(text: String?): String? {
        val t = text?.trim().orEmpty()
        return if (ID.matches(t)) t else IN_LINK.find(t)?.groupValues?.get(1)
    }

    /** Asks YouTube whether the video still exists and may be shown inside other apps. */
    suspend fun playable(id: String): Boolean = known[id] ?: withContext(Dispatchers.IO) {
        val url = "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D$id"
        try {
            Http.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                // Anything but a clear answer (too many requests, a server error) is asked again next time.
                if (r.isSuccessful || r.code in 400..404) known[id] = r.isSuccessful
                r.isSuccessful
            }
        } catch (e: IOException) {
            false
        }
    }

    /** YouTube's player refused this one after all. */
    fun refused(id: String) {
        known[id] = false
    }
}
