package com.azsaidi.shasha.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TrailersTest {
    @Test
    fun `finds the video in what providers send`() {
        val id = "aqz-KE-bpKQ"
        for (text in listOf(
            id, " $id ", "https://www.youtube.com/watch?v=$id", "https://www.youtube.com/watch?app=desktop&v=$id&t=3",
            "https://youtu.be/$id?si=x", "//www.youtube.com/embed/$id", "https://m.youtube.com/shorts/$id",
        )) assertEquals(text, id, Trailers.idOf(text))
        for (text in listOf(null, "", "0", "null", "n/a", "https://www.youtube.com/", "https://youtu.be/${id}toolong", "http://example.com/trailer.mp4")) {
            assertEquals(text, null, Trailers.idOf(text))
        }
    }
}
