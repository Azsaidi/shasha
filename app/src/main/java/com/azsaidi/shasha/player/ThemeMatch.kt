package com.azsaidi.shasha.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.sin

/*
 * Finds a series' intro by its sound, for series TheIntroDB doesn't know.
 *
 * While an episode plays, the first minutes of its sound are turned into a fingerprint: one 32-bit
 * number every 32 ms, saying which way the loudness moves across 33 pitch bands. Two episodes of the
 * same series share one long stretch, the theme. Once that has been found (after two episodes),
 * later episodes are listened to as they play: when the theme starts, "Skip intro" comes up and
 * goes to where the theme ends.
 *
 * Only works when the phone or TV decodes the sound itself; a soundbar given the untouched Dolby
 * stream (passthrough) leaves nothing to listen to.
 */

/** Hands the decoded sound, made small (mono, 8 kHz), to [ThemeMatch] on its way to the speakers. */
class SoundTap(sink: AudioSink) : ForwardingAudioSink(sink) {
    class Chunk(val mediaMs: Long, val samples: FloatArray, val arrivedAt: Long)

    private val queue = ArrayDeque<Chunk>()
    @Volatile private var pcm = false
    private var float = false
    private var channels = 2
    private var step = 6.0
    private var offsetUs = 0L
    private var lastBuffer: ByteBuffer? = null
    private var lastPts = Long.MIN_VALUE
    // The sum being made for the next small sample.
    private var sum = 0f
    private var count = 0.0

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        pcm = inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW &&
            (inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT || inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT)
        float = inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT
        channels = inputFormat.channelCount.coerceAtLeast(1)
        step = inputFormat.sampleRate.coerceAtLeast(8_000) / ThemeMatch.RATE.toDouble()
        resetSum()
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // The same buffer comes again until the speakers have taken all of it: read it once.
        if (pcm && !(buffer === lastBuffer && presentationTimeUs == lastPts)) {
            lastBuffer = buffer
            lastPts = presentationTimeUs
            val mediaMs = (presentationTimeUs - offsetUs) / 1000
            // Listening must never get in the way of the sound itself.
            if (mediaMs in 0 until ThemeMatch.LISTEN_MS) runCatching { read(buffer, mediaMs) }
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    private fun read(buffer: ByteBuffer, mediaMs: Long) {
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytes = if (float) 4 else 2
        val frames = b.remaining() / (bytes * channels)
        if (frames <= 0) return
        val out = FloatArray((frames / step).toInt() + 2)
        var n = 0
        var at = b.position()
        for (f in 0 until frames) {
            var v = 0f
            for (c in 0 until channels) {
                v += if (float) b.getFloat(at) else b.getShort(at) / 32768f
                at += bytes
            }
            sum += v / channels
            count += 1.0
            if (count >= step) {
                if (n < out.size) out[n++] = (sum / count).toFloat()
                sum = 0f
                count -= step
                if (count < 0) count = 0.0
            }
        }
        synchronized(queue) {
            queue.add(Chunk(mediaMs, out.copyOf(n), System.currentTimeMillis()))
            while (queue.size > 400) queue.poll()
        }
    }

    fun drain(): List<Chunk> = synchronized(queue) { queue.toList().also { queue.clear() } }

    override fun flush() {
        resetSum()
        lastBuffer = null
        synchronized(queue) { queue.clear() }
        super.flush()
    }

    private fun resetSum() {
        sum = 0f
        count = 0.0
    }
}

/** Fingerprints, the themes found in them, and listening for a theme in the episode playing. */
class ThemeMatch(private val dir: File, private val onFound: (episodeKey: String, startMs: Long, endMs: Long) -> Unit) {
    companion object {
        const val RATE = 8_000
        /** Only the start of an episode is listened to: intros come early. */
        const val LISTEN_MS = 12 * 60_000L
        private const val SIZE = 1024
        private const val HOP = 256
        /** 32 ms between fingerprint numbers. */
        const val FRAME_MS = HOP * 1000L / RATE
        private const val FRAMES = (LISTEN_MS / FRAME_MS).toInt()
        private const val MIN_THEME_FRAMES = (15_000 / FRAME_MS).toInt()
        private const val MAX_THEME_FRAMES = (150_000 / FRAME_MS).toInt()
        private const val CLOSE = 10 // differing bits still counted as the same sound
        private const val NEAR = 5 // differing bits for a first, stricter guess
        /** How far apart the theme may be in two episodes. */
        private const val MAX_SHIFT = (8 * 60_000 / FRAME_MS).toInt()
    }

    private val worker = Executors.newSingleThreadExecutor()

    // Worker-thread state.
    private var current: Print? = null
    private var theme: IntArray? = null
    private val votes = HashMap<Int, Int>()
    private var found = false

    /** What's playing now: an episode (to listen to), or nothing. */
    fun start(seriesKey: String?, episodeKey: String?) = worker.execute {
        finishCurrent()
        votes.clear()
        found = false
        theme = null
        if (seriesKey == null || episodeKey == null) return@execute
        current = Print(seriesKey, episodeKey)
        theme = loadTheme(seriesKey)
    }

    fun feed(episodeKey: String, chunk: SoundTap.Chunk) = worker.execute {
        val print = current?.takeIf { it.episodeKey == episodeKey } ?: return@execute
        for ((i, hash) in print.add(chunk)) listen(print, i, hash)
        if (print.frames >= FRAMES - 10 && !print.saved) finishCurrent(keep = true)
    }

    /** Waits until everything handed over so far is done (for tests). */
    internal fun idle() {
        worker.submit {}.get()
    }

    fun close() {
        worker.execute { finishCurrent() }
        worker.shutdown()
    }

    /** Is this new bit of the episode the theme? Each match votes for where the theme would have started. */
    private fun listen(print: Print, i: Int, hash: Int) {
        val t = theme ?: return
        if (found) return
        for (j in t.indices) {
            // Nearly the same number: a vote for where the theme would have started.
            if (Integer.bitCount(hash xor t[j]) > NEAR) continue
            val start = i - j
            votes[start] = (votes[start] ?: 0) + 1
            // Neighbours count too: the two episodes' 32 ms steps don't line up exactly.
            val v = (votes[start - 1] ?: 0) + votes[start]!! + (votes[start + 1] ?: 0)
            if (v >= 8) {
                val best = (start - 1..start + 1).maxByOrNull { score(print, t, it, i) }!!
                if (confirm(print, t, best, i)) {
                    found = true
                    onFound(print.episodeKey, best * FRAME_MS, (best + t.size) * FRAME_MS)
                    return
                }
            }
        }
        if (votes.size > 20_000) votes.clear()
    }

    /** The last 3 s or so really sound like the theme from `start`. */
    private fun confirm(print: Print, t: IntArray, start: Int, upTo: Int): Boolean {
        val (checked, same) = compare(print, t, start, upTo)
        return checked >= 40 && same * 2 >= checked
    }

    private fun score(print: Print, t: IntArray, start: Int, upTo: Int): Int = compare(print, t, start, upTo).second

    /** Over the last 3 s: moments compared, and how many sounded the same. */
    private fun compare(print: Print, t: IntArray, start: Int, upTo: Int): Pair<Int, Int> {
        var checked = 0
        var same = 0
        for (k in maxOf(start, upTo - 94, 0)..upTo) {
            val j = k - start
            if (j !in t.indices || k >= FRAMES || !print.has[k]) continue
            checked++
            if (Integer.bitCount(print.hashes[k] xor t[j]) <= CLOSE) same++
        }
        return checked to same
    }

    /** Saves the episode's fingerprint, and looks for the theme against earlier episodes if there's none yet. */
    private fun finishCurrent(keep: Boolean = false) {
        val print = current ?: return
        if (!keep) current = null
        if (print.saved || print.count < (180_000 / FRAME_MS)) return
        print.saved = true
        runCatching {
            val folder = File(dir, print.seriesFile).apply { mkdirs() }
            // The theme is known already: nothing more to learn.
            if (File(folder, "theme").exists()) return
            print.save(File(folder, print.episodeFile + ".fp"))
            val others = folder.listFiles { f -> f.name.endsWith(".fp") && f.name != print.episodeFile + ".fp" }
                .orEmpty().sortedByDescending { it.lastModified() }
            for (file in others.take(3)) {
                val other = Print.load(file) ?: continue
                val (from, to) = common(print, other) ?: continue
                saveTheme(folder, print.hashes.copyOfRange(from, to))
                break
            }
            // Old fingerprints aren't needed once there's a theme; keep a few otherwise.
            if (File(folder, "theme").exists()) {
                folder.listFiles { f -> f.name.endsWith(".fp") }?.forEach { it.delete() }
            } else {
                others.drop(4).forEach { it.delete() }
            }
        }
    }

    /** The longest stretch (15 s to 2.5 min) [a] shares with [b], as frames of [a]. */
    private fun common(a: Print, b: Print): Pair<Int, Int>? {
        // Every shift, checking every 6th moment: how often do the two sound nearly the same?
        val shifts = HashMap<Int, Int>()
        for (d in -MAX_SHIFT..MAX_SHIFT) {
            var v = 0
            var i = maxOf(0, -d)
            val end = minOf(FRAMES, FRAMES - d)
            while (i < end) {
                if (a.has[i] && b.has[i + d] && Integer.bitCount(a.hashes[i] xor b.hashes[i + d]) <= NEAR) v++
                i += 6
            }
            if (v >= 12) shifts[d] = v
        }
        var best: Pair<Int, Int>? = null
        for ((d, v) in shifts.entries.sortedByDescending { it.value }.take(8)) {
            // Walk along at this shift: the longest run of matching sound, small gaps allowed.
            var runStart = -1
            var lastGood = -1
            for (i in 0 until FRAMES) {
                val j = i + d
                val good = j in 0 until FRAMES && a.has[i] && b.has[j] &&
                    Integer.bitCount(a.hashes[i] xor b.hashes[j]) <= CLOSE
                if (good) {
                    if (runStart < 0 || i - lastGood > 30) runStart = i
                    lastGood = i
                    val length = lastGood - runStart + 1
                    if (length in MIN_THEME_FRAMES..MAX_THEME_FRAMES &&
                        length > (best?.let { it.second - it.first } ?: 0)
                    ) best = runStart to lastGood + 1
                }
            }
        }
        return best
    }

    private fun loadTheme(seriesKey: String): IntArray? = runCatching {
        DataInputStream(File(File(dir, fileName(seriesKey)), "theme").inputStream().buffered()).use { s ->
            IntArray(s.readInt()) { s.readInt() }
        }
    }.getOrNull()

    private fun saveTheme(folder: File, hashes: IntArray) {
        DataOutputStream(File(folder, "theme").outputStream().buffered()).use { s ->
            s.writeInt(hashes.size)
            hashes.forEach { s.writeInt(it) }
        }
    }

    /** One episode's fingerprint, built as its sound comes in. */
    private class Print(val seriesKey: String, val episodeKey: String) {
        val hashes = IntArray(FRAMES)
        val has = BooleanArray(FRAMES)
        var count = 0
        var frames = 0
        var saved = false
        val seriesFile get() = fileName(seriesKey)
        val episodeFile get() = fileName(episodeKey)

        private val window = FloatArray(SIZE)
        private var filled = 0
        private var windowStartMs = -1L
        private var expectedMs = -1L
        private var previous: DoubleArray? = null

        /** Adds sound; gives back the new fingerprint numbers (frame, number). */
        fun add(chunk: SoundTap.Chunk): List<Pair<Int, Int>> {
            val out = mutableListOf<Pair<Int, Int>>()
            // A jump (seeking): start the window again.
            if (expectedMs < 0 || abs(chunk.mediaMs - expectedMs) > 150) {
                filled = 0
                previous = null
                windowStartMs = chunk.mediaMs
            }
            expectedMs = chunk.mediaMs + chunk.samples.size * 1000L / RATE
            for (s in chunk.samples) {
                window[filled++] = s
                if (filled == SIZE) {
                    val i = ((windowStartMs + FRAME_MS / 2) / FRAME_MS).toInt()
                    val bands = bands(window)
                    val prev = previous
                    if (prev != null && i in 0 until FRAMES && bands != null) {
                        var h = 0
                        // Which of each two neighbouring bands is louder, averaged over this moment
                        // and the one before: steady from one episode to the next.
                        for (b in 0 until 32) {
                            if ((bands[b] + prev[b]) - (bands[b + 1] + prev[b + 1]) > 0) h = h or (1 shl b)
                        }
                        hashes[i] = h
                        if (!has[i]) count++
                        has[i] = true
                        frames = maxOf(frames, i + 1)
                        out.add(i to h)
                    }
                    previous = bands
                    System.arraycopy(window, HOP, window, 0, SIZE - HOP)
                    filled = SIZE - HOP
                    windowStartMs += FRAME_MS
                }
            }
            return out
        }

        fun save(file: File) = DataOutputStream(file.outputStream().buffered()).use { s ->
            s.writeInt(FRAMES)
            for (i in 0 until FRAMES) s.writeInt(if (has[i]) hashes[i] else 0)
            for (i in 0 until FRAMES) s.writeBoolean(has[i])
        }

        companion object {
            fun load(file: File): Print? = runCatching {
                DataInputStream(file.inputStream().buffered()).use { s ->
                    val n = s.readInt()
                    if (n != FRAMES) return null
                    val p = Print("", "")
                    for (i in 0 until n) p.hashes[i] = s.readInt()
                    for (i in 0 until n) p.has[i] = s.readBoolean()
                    p
                }
            }.getOrNull()

            private val hann = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1)) }
            // 33 bands, evenly spaced in pitch, 250 Hz to 3.5 kHz.
            private val edges = IntArray(34) {
                val hz = exp(ln(250.0) + (ln(3500.0) - ln(250.0)) * it / 33)
                (hz * SIZE / RATE).toInt()
            }

            /** Loudness in each band (log), or null when it's near silence. */
            fun bands(window: FloatArray): DoubleArray? {
                val re = DoubleArray(SIZE) { window[it] * hann[it] }
                val im = DoubleArray(SIZE)
                fft(re, im)
                val out = DoubleArray(33)
                var total = 0.0
                for (b in 0 until 33) {
                    var e = 0.0
                    for (k in edges[b] until maxOf(edges[b + 1], edges[b] + 1)) e += re[k] * re[k] + im[k] * im[k]
                    total += e
                    out[b] = ln(e + 1e-9)
                }
                return if (total < 1e-3) null else out
            }

            private fun fft(re: DoubleArray, im: DoubleArray) {
                val n = re.size
                var j = 0
                for (i in 1 until n) {
                    var bit = n shr 1
                    while (j and bit != 0) {
                        j = j xor bit
                        bit = bit shr 1
                    }
                    j = j xor bit
                    if (i < j) {
                        var t = re[i]; re[i] = re[j]; re[j] = t
                        t = im[i]; im[i] = im[j]; im[j] = t
                    }
                }
                var len = 2
                while (len <= n) {
                    val angle = -2 * PI / len
                    val wr = cos(angle)
                    val wi = sin(angle)
                    var i = 0
                    while (i < n) {
                        var cr = 1.0
                        var ci = 0.0
                        for (k in 0 until len / 2) {
                            val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                            val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                            re[i + k + len / 2] = re[i + k] - ar
                            im[i + k + len / 2] = im[i + k] - ai
                            re[i + k] += ar
                            im[i + k] += ai
                            val nr = cr * wr - ci * wi
                            ci = cr * wi + ci * wr
                            cr = nr
                        }
                        i += len
                    }
                    len = len shl 1
                }
            }
        }
    }
}

private fun fileName(key: String): String =
    MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
