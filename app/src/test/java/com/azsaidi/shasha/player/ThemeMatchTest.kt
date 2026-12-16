package com.azsaidi.shasha.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class ThemeMatchTest {
    private val rate = ThemeMatch.RATE

    /** A tune: a new chord every 0.4 s, the same every time it's made. */
    private fun theme(seconds: Int): FloatArray {
        val r = Random(7)
        val notes = List(seconds * 3) { List(3) { 200.0 + r.nextDouble() * 1500 } }
        return FloatArray(seconds * rate) { i ->
            val chord = notes[(i / (rate * 0.4)).toInt() % notes.size]
            (chord.sumOf { sin(2 * PI * it * i / rate) } * 0.2).toFloat()
        }
    }

    /** Something else each episode: changing noisy tones. */
    private fun filler(seconds: Int, seed: Int): FloatArray {
        val r = Random(seed)
        var f1 = 300.0
        var f2 = 900.0
        return FloatArray(seconds * rate) { i ->
            if (i % (rate / 3) == 0) { f1 = 150 + r.nextDouble() * 2500; f2 = 150 + r.nextDouble() * 2500 }
            ((sin(2 * PI * f1 * i / rate) + 0.7 * sin(2 * PI * f2 * i / rate)) * 0.2 + (r.nextFloat() - 0.5f) * 0.1).toFloat()
        }
    }

    /** 12 minutes with the theme at [at] seconds, a little noise on top, fed in 20 ms pieces from [shiftMs]. */
    private fun play(m: ThemeMatch, key: String, at: Int, seed: Int, tune: FloatArray) {
        val sound = filler(12 * 60, seed)
        val r = Random(seed * 31)
        for (i in tune.indices) sound[at * rate + i] = tune[i] + (r.nextFloat() - 0.5f) * 0.02f
        val shiftMs = seed * 7L % 32 // not on the 32 ms grid
        m.start("series", key)
        var i = 0
        val piece = rate / 50
        while (i + piece <= sound.size) {
            m.feed(key, SoundTap.Chunk(shiftMs + i * 1000L / rate, sound.copyOfRange(i, i + piece), 0))
            i += piece
        }
        m.idle()
    }

    @Test
    fun findsTheThemeAfterTwoEpisodes() {
        val dir: File = Files.createTempDirectory("themes").toFile()
        val found = mutableListOf<Triple<String, Long, Long>>()
        val m = ThemeMatch(dir) { k, s, e -> synchronized(found) { found.add(Triple(k, s, e)) } }
        val tune = theme(40)
        play(m, "ep1", at = 60, seed = 1, tune = tune)
        play(m, "ep2", at = 95, seed = 2, tune = tune)
        assertEquals(emptyList<Triple<String, Long, Long>>(), found)
        play(m, "ep3", at = 30, seed = 3, tune = tune)
        m.start(null, null)
        m.idle()
        val hit = found.firstOrNull { it.first == "ep3" }
        assertNotNull("theme not heard in ep3: $found", hit)
        println("ep3 intro: ${hit!!.second} .. ${hit.third} ms (expected 30000 .. 70000)")
        assert(abs(hit.second - 30_000) < 2_000) { "start ${hit.second}" }
        assert(abs(hit.third - 70_000) < 3_000) { "end ${hit.third}" }
    }
}
