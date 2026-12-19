package com.azsaidi.shasha.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.azsaidi.shasha.data.Http
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * The live channel kept on the device as it plays, for pausing, the 30 s instant replay and recording.
 *
 * While watching live, what the player downloads is copied into a file (the same connection: plans
 * often allow only one). Paused or replaying, the player plays that file from a place in it while
 * [startReading] keeps adding the live stream to its end, so you're behind live and can catch up
 * ("Back to live"). A recording is the part of the file between pressing Record and Stop.
 */
@UnstableApi
object LiveBuffer {
    /** Plays the file from a byte: `shashabuffer://play/<byte>`. */
    const val SCHEME = "shashabuffer"

    /** Kept to this size (about an hour of HD) unless recording; then it starts over. */
    private const val MAX_BYTES = 2_000L shl 20

    private var file: File? = null
    private var out: RandomAccessFile? = null
    private val lock = Object()

    /** The channel the file holds, so zapping starts a new one. */
    var channel: String? = null
        private set

    /** Bytes in the file. */
    @Volatile var written = 0L
        private set

    /** Time spent receiving, for the bytes per second (live streams arrive in real time). */
    private var receivingSince = 0L
    private var receivedMs = 0L

    /** Where the player is reading the file (playing from it). */
    @Volatile var readAt = 0L
        private set

    /** True while copying what the player downloads (watching live). */
    @Volatile var copying = false
        private set

    private var recordFrom = -1L
    val recording get() = recordFrom >= 0

    fun init(context: Context) {
        if (file == null) file = File(context.cacheDir, "live-buffer.ts")
    }

    /** For tests: keeps the channel in [f]. */
    internal fun useFile(f: File) {
        file = f
    }

    /** A new channel: the file starts over. */
    fun reset(channelKey: String?) {
        stopReading()
        synchronized(lock) {
            runCatching { out?.close() }
            out = null
            file?.delete()
            written = 0
            readAt = 0
            receivedMs = 0
            receivingSince = 0
            copyOn = false
            readerOn = false
            recordFrom = -1
            channel = channelKey
            copying = false
            resetClock()
        }
    }

    /** Watching live: what the player downloads is added to the file. */
    fun copyLive(on: Boolean) {
        synchronized(lock) {
            if (copying == on) return
            copying = on
            copyOn = on
            receiving()
        }
    }

    /**
     * The time the channel is coming in (copied from the player or received on its own), for the
     * bytes per second. Both can overlap for a moment when switching: counted once.
     */
    private var copyOn = false
    private var readerOn = false

    private fun receiving() {
        val now = SystemClock.elapsedRealtime()
        val on = copyOn || readerOn
        if (on && receivingSince == 0L) receivingSince = now
        else if (!on && receivingSince > 0) { receivedMs += now - receivingSince; receivingSince = 0 }
    }

    /** Bytes per second of picture (from the channel's clock), once a few seconds are in. */
    fun byteRate(): Double = synchronized(lock) { rateLocked() }

    private fun rateLocked(): Double {
        if (marks >= 2 && markTimes[marks - 1] - markTimes[0] >= 3 * 90_000) {
            return (markOffsets[marks - 1] - markOffsets[0]) * 90_000.0 / (markTimes[marks - 1] - markTimes[0])
        }
        val ms = receivedMs + if (receivingSince > 0) SystemClock.elapsedRealtime() - receivingSince else 0
        return if (ms < 3_000 || written <= 0) 0.0 else written * 1000.0 / ms
    }

    /** Seconds held. */
    fun seconds(): Double = byteRate().let { if (it <= 0) 0.0 else written / it }

    /** Adds what connection [id] received (whole packets, the clock carried on: see below). */
    internal fun append(id: Int, buffer: ByteArray, offset: Int, length: Int) {
        synchronized(lock) {
            if (id != connection) return
            val f = file ?: return
            if (written + length > MAX_BYTES && recordFrom < 0 && readAt == 0L) {
                // Full: start over (not while recording or playing from it).
                runCatching { out?.close() }
                out = null
                f.delete()
                written = 0
                marks = 0
                receivedMs = 0
                receivingSince = SystemClock.elapsedRealtime()
            }
            pending.reset()
            var i = offset
            val end = offset + length
            if (carried > 0) {
                val n = minOf(188 - carried, length)
                System.arraycopy(buffer, i, carry, carried, n)
                carried += n
                i += n
                if (carried < 188) return
                carried = 0
                if (carry[0] == SYNC) packet(carry, 0)
            }
            while (i < end) {
                if (buffer[i] != SYNC) { i++; continue }
                if (end - i < 188) {
                    System.arraycopy(buffer, i, carry, 0, end - i)
                    carried = end - i
                    break
                }
                if (i + 188 < end && buffer[i + 188] != SYNC) { i++; continue }
                packet(buffer, i)
                i += 188
            }
            if (pending.size() == 0) return
            try {
                val o = out ?: RandomAccessFile(f, "rw").also { out = it; it.seek(written) }
                o.write(pending.buf(), 0, pending.size())
                written += pending.size()
            } catch (_: IOException) {
                // No room: keep playing without it.
            }
        }
    }

    // MARK: - The channel's clock
    //
    // Every connection to a channel starts some seconds in the past (the provider's own buffer), and
    // some start the channel's clock again. Joined on as it came (pausing, going back, Pause & record,
    // a drop), the kept stream went back in time at each join: the picture lagged and jumped back.
    // So the part of a new connection that's already kept is left out, and where its clock differs,
    // the clock (PCR) and picture and sound times (PTS/DTS) are moved to carry on. Marks every half
    // second say where each second of the channel is in the file.

    private const val SYNC = 0x47.toByte()
    private const val M = 1L shl 33 // the clock counts 90 000 a second and goes round at 2^33
    private fun wrap(v: Long) = ((v % M) + M) % M
    private fun diff(a: Long, b: Long): Long {
        var d = wrap(a - b)
        if (d > M / 2) d -= M
        return d
    }

    private class Out : java.io.ByteArrayOutputStream(1 shl 17) {
        fun buf(): ByteArray = buf
    }

    private val pending = Out()
    private val carry = ByteArray(188)
    private var carried = 0
    private val scratch = ByteArray(188)
    private var connection = 0
    private var fromPlayer = false
    /** A new connection's first packets, until its clock says where it belongs. */
    private var held: Out? = null
    private var dropping = false
    private var droppingFrom = 0L
    private var shift = 0L
    private var clockPid = -1
    private var lastPcr = -1L
    private var clock = 0L
    private var step = 3_600L
    private var lead = 63_000L
    private var markOffsets = LongArray(4096)
    private var markTimes = LongArray(4096)
    private var marks = 0
    private var connFirstPts = -1L
    @Volatile private var playerStart = Double.NaN

    private fun resetClock() {
        connection++
        carried = 0
        held = null
        dropping = false
        shift = 0
        clockPid = -1
        lastPcr = -1
        clock = 0
        step = 3_600
        lead = 63_000
        marks = 0
        connFirstPts = -1
        playerStart = Double.NaN
    }

    /** A new connection's data comes next (the player's own, or the one receiving on its own). */
    fun newConnection(player: Boolean): Int = synchronized(lock) {
        connection++
        fromPlayer = player
        carried = 0
        dropping = false
        connFirstPts = -1
        if (player) playerStart = Double.NaN
        held = if (lastPcr >= 0) Out() else null
        connection
    }

    private fun u(b: ByteArray, i: Int) = b[i].toLong() and 0xFF
    private fun pidOf(b: ByteArray, p: Int) = ((b[p + 1].toInt() and 0x1F) shl 8) or (b[p + 2].toInt() and 0xFF)
    private fun hasPcr(b: ByteArray, p: Int) =
        (b[p + 3].toInt() and 0x20) != 0 && (b[p + 4].toInt() and 0xFF) >= 7 && (b[p + 5].toInt() and 0x10) != 0
    private fun readPcr(b: ByteArray, p: Int) =
        (u(b, p + 6) shl 25) or (u(b, p + 7) shl 17) or (u(b, p + 8) shl 9) or (u(b, p + 9) shl 1) or (u(b, p + 10) shr 7)
    private fun writePcr(b: ByteArray, p: Int, v: Long) {
        b[p + 6] = (v shr 25).toByte(); b[p + 7] = (v shr 17).toByte(); b[p + 8] = (v shr 9).toByte(); b[p + 9] = (v shr 1).toByte()
        b[p + 10] = (((v and 1).toInt() shl 7) or (b[p + 10].toInt() and 0x7F)).toByte()
    }
    private fun readTs(b: ByteArray, i: Int) =
        (((u(b, i) shr 1) and 7) shl 30) or (u(b, i + 1) shl 22) or ((u(b, i + 2) shr 1) shl 15) or (u(b, i + 3) shl 7) or (u(b, i + 4) shr 1)
    private fun writeTs(b: ByteArray, i: Int, v: Long) {
        b[i] = ((b[i].toInt() and 0xF0) or (((v shr 30) and 7).toInt() shl 1) or 1).toByte()
        b[i + 1] = (v shr 22).toByte()
        b[i + 2] = ((((v shr 15) and 0x7F).toInt() shl 1) or 1).toByte()
        b[i + 3] = (v shr 7).toByte()
        b[i + 4] = (((v and 0x7F).toInt() shl 1) or 1).toByte()
    }

    /** Where a picture or sound packet's start has its times (PTS, then DTS when there is one), or -1. */
    private fun timesAt(b: ByteArray, p: Int): Int {
        if ((b[p + 1].toInt() and 0x40) == 0 || (b[p + 3].toInt() and 0x10) == 0) return -1
        var q = p + 4
        if ((b[p + 3].toInt() and 0x20) != 0) q += 1 + (b[p + 4].toInt() and 0xFF)
        if (q + 19 > p + 188 || b[q].toInt() != 0 || b[q + 1].toInt() != 0 || b[q + 2].toInt() != 1) return -1
        val sid = b[q + 3].toInt() and 0xFF
        if (sid != 0xBD && sid !in 0xC0..0xEF) return -1
        return if (((b[q + 7].toInt() shr 6) and 3) >= 2) q + 9 else -1
    }

    private fun packet(src: ByteArray, at: Int) {
        val b = scratch
        System.arraycopy(src, at, b, 0, 188)
        val pid = pidOf(b, 0)
        val pcr = if (hasPcr(b, 0) && (clockPid < 0 || pid == clockPid)) { clockPid = pid; readPcr(b, 0) } else -1L
        val t = timesAt(b, 0)
        if (fromPlayer && connFirstPts < 0 && t >= 0) connFirstPts = readTs(b, t)
        val h = held
        if (h != null) {
            h.write(b, 0, 188)
            if (pcr >= 0) {
                held = null
                val d = diff(wrap(pcr + shift), lastPcr)
                if (d in -30 * 90_000L..0L) {
                    // Already kept: left out until the new part.
                    dropping = true
                    droppingFrom = pcr
                } else {
                    // Its clock started again (or time was missed): carried on from the kept one.
                    if (d > 5 * 90_000 || d < -30 * 90_000) shift = wrap(lastPcr + step - pcr)
                    val all = h.buf()
                    var k = 0
                    while (k + 188 <= h.size()) { emit(all, k); k += 188 }
                }
            } else if (h.size() > 8 shl 20) {
                // No clock in it: as it is.
                held = null
                val all = h.buf()
                var k = 0
                while (k + 188 <= h.size()) { emit(all, k); k += 188 }
            }
            settleStart()
            return
        }
        if (dropping) {
            if (pcr < 0) return
            val d = diff(wrap(pcr + shift), lastPcr)
            if (d <= 0) {
                if (diff(pcr, droppingFrom) < 40 * 90_000) return
                // It never caught up: carried on from here instead.
                shift = wrap(lastPcr + step - pcr)
            }
            dropping = false
        }
        emit(b, 0)
        settleStart()
    }

    /** Writes a packet with its times moved by [shift]; marks the clock. */
    private fun emit(b: ByteArray, p: Int) {
        val isClock = hasPcr(b, p) && pidOf(b, p) == clockPid
        val t = timesAt(b, p)
        if (shift != 0L) {
            if (isClock) writePcr(b, p, wrap(readPcr(b, p) + shift))
            if (t >= 0) {
                writeTs(b, t, wrap(readTs(b, t) + shift))
                if (((b[t - 2].toInt() shr 6) and 3) == 3) writeTs(b, t + 5, wrap(readTs(b, t + 5) + shift))
            }
        }
        if (isClock) {
            val v = readPcr(b, p)
            if (lastPcr < 0) clock = v
            else {
                val d = diff(v, lastPcr)
                clock += d
                if (d in 1..9_000) step = d
            }
            lastPcr = v
            if (marks == 0 || clock - markTimes[marks - 1] >= 45_000) {
                if (marks == markOffsets.size) {
                    markOffsets = markOffsets.copyOf(marks * 2)
                    markTimes = markTimes.copyOf(marks * 2)
                }
                markOffsets[marks] = written + pending.size()
                markTimes[marks] = clock
                marks++
            }
        } else if (t >= 0 && lastPcr >= 0 && (b[t - 6].toInt() and 0xF0) == 0xE0) {
            // How far a picture's time is ahead of the clock where it is in the stream.
            val ahead = diff(readTs(b, t), lastPcr)
            if (ahead in 0..5 * 90_000L) lead = (lead * 15 + ahead) / 16
        }
        pending.write(b, p, 188)
    }

    /** The second of the channel the player's own connection starts at (its time 0). */
    private fun settleStart() {
        if (!fromPlayer || !playerStart.isNaN() || connFirstPts < 0 || held != null || lastPcr < 0) return
        playerStart = (clock + diff(wrap(connFirstPts + shift), lastPcr)) / 90_000.0
    }

    /** Seconds of the channel: at a byte of the file, and the newest. */
    fun timeAt(offset: Long): Double = synchronized(lock) { timeLocked(offset) }
    fun newestTime(): Double = synchronized(lock) { timeLocked(written) }

    private fun timeLocked(offset: Long): Double {
        if (marks == 0) return 0.0
        val rate = rateLocked()
        val last = marks - 1
        if (offset <= markOffsets[0]) return markTimes[0] / 90_000.0
        if (offset >= markOffsets[last]) return markTimes[last] / 90_000.0 + if (rate > 0) (offset - markOffsets[last]) / rate else 0.0
        var lo = 0
        var hi = last
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (markOffsets[mid] <= offset) lo = mid else hi = mid
        }
        val span = (markOffsets[hi] - markOffsets[lo]).coerceAtLeast(1)
        return (markTimes[lo] + (markTimes[hi] - markTimes[lo]) * (offset - markOffsets[lo]) / span) / 90_000.0
    }

    /** The byte (a packet's start) where second [time] of the channel is. */
    fun offsetAt(time: Double): Long = synchronized(lock) {
        if (marks == 0) return@synchronized 0L
        val t = (time * 90_000).toLong()
        if (t <= markTimes[0]) return@synchronized markOffsets[0]
        var lo = 0
        var hi = marks - 1
        if (t >= markTimes[hi]) return@synchronized markOffsets[hi]
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (markTimes[mid] <= t) lo = mid else hi = mid
        }
        markOffsets[lo]
    }

    /** Far enough in to pause and go back. */
    fun ready(): Boolean = synchronized(lock) { marks >= 2 && markTimes[marks - 1] - markTimes[0] >= 3 * 90_000 }

    /** How far pictures are ahead of the clock beside them in the stream, in seconds. */
    fun leadSeconds(): Double = lead / 90_000.0

    /** The second of the channel at the player's time 0, playing the channel itself (NaN until known). */
    fun playerStartTime(): Double = playerStart

    /** The second of the channel at the player's time 0, playing the file from [offset]. */
    fun startTimeFrom(offset: Long): Double {
        val f = file ?: return Double.NaN
        val base = timeAt(offset)
        return runCatching {
            RandomAccessFile(f, "r").use { r ->
                r.seek(offset)
                val b = ByteArray(1 shl 20)
                val n = r.read(b).coerceAtLeast(0)
                var p = 0
                var found = Double.NaN
                while (p + 188 <= n && found.isNaN()) {
                    if (b[p] != SYNC) { p++; continue }
                    val t = timesAt(b, p)
                    if (t >= 0) {
                        val ticks = (base * 90_000).toLong()
                        found = (ticks + diff(readTs(b, t), wrap(ticks))) / 90_000.0
                    }
                    p += 188
                }
                found
            }
        }.getOrDefault(Double.NaN)
    }

    // MARK: - Recording

    /** From [offset]: the picture on screen, not the newest data (some seconds ahead of it). */
    fun startRecording(offset: Long) {
        recordFrom = alignedDown(offset.coerceIn(0, written))
    }

    /** For copying recordings after the player has closed. */
    val saving = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /**
     * The recorded part, to copy in the background. The file is opened now: it stays readable even
     * if the channel changes and the kept stream starts over meanwhile.
     */
    fun takeRecording(end: Long = written): Part? {
        val from = recordFrom
        recordFrom = -1
        var until = alignedDown(end.coerceIn(0, written))
        val f = file ?: return null
        // Less than expected came in meanwhile (the channel dropped): everything from the start.
        if (until - from < 188 * 1000) until = alignedDown(written)
        if (from < 0 || until - from < 188 * 1000) return null
        return runCatching {
            synchronized(lock) { out?.fd?.sync() }
            Part(RandomAccessFile(f, "r"), from, until)
        }.getOrNull()
    }

    class Part(private val src: RandomAccessFile, private val from: Long, private val until: Long) {
        fun copyTo(dest: File): Boolean = runCatching {
            // With the channel's clock made continuous: the recording gets its own length and seeking.
            src.use { TsClock.copy(it, from, until, dest) }
            dest.length() > 0
        }.getOrDefault(false)
    }

    /** TS packets are 188 bytes: starting on one plays from the first picture. */
    fun alignedDown(bytes: Long) = (bytes / 188) * 188

    fun uriAt(byte: Long): Uri = Uri.parse("$SCHEME://play/${alignedDown(byte.coerceIn(0, written))}")

    // MARK: - Receiving on its own (paused or replaying)

    @Volatile private var reader: Thread? = null

    val reading get() = reader != null

    /** Keeps adding the channel to the file (the player is playing the file, not the channel). */
    fun startReading(url: String) {
        stopReading()
        // Only the stream itself: the player's playlist (.m3u8) parts can't be read on their own.
        val streamUrl = if (url.endsWith(".m3u8", ignoreCase = true)) url.dropLast(5) + ".ts" else url
        val thread = Thread {
            var failures = 0
            // On one-connection plans the provider can take a while to let go of the player's own
            // connection: up to about a minute of tries.
            while (reader === Thread.currentThread() && failures < 30) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        setRequestProperty("User-Agent", Http.USER_AGENT)
                    }
                    if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                    synchronized(lock) {
                        if (reader === Thread.currentThread()) {
                            readerOn = true
                            receiving()
                        }
                    }
                    val id = newConnection(player = false)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(1 shl 16)
                        while (reader === Thread.currentThread()) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) { append(id, buf, 0, n); failures = 0 }
                        }
                    }
                } catch (e: Exception) {
                    failures++
                    android.util.Log.i("ShashaTV", "live: kept stream couldn't connect ($failures): ${e.message}")
                    // The connection the player just let go may not be closed yet (one-connection plans).
                    runCatching { Thread.sleep(1_500L) }
                } finally {
                    synchronized(lock) {
                        if (reader === Thread.currentThread()) {
                            readerOn = false
                            receiving()
                        }
                    }
                    conn?.disconnect()
                }
            }
            if (reader === Thread.currentThread()) {
                reader = null
                android.util.Log.i("ShashaTV", "live: kept stream stopped at $written bytes")
            }
        }
        thread.name = "live-buffer"
        thread.isDaemon = true
        reader = thread
        // A moment for the player's own connection to close first.
        thread.start()
    }

    fun stopReading() {
        val r = reader
        synchronized(lock) {
            reader = null
            readerOn = false
            receiving()
        }
        r?.interrupt()
    }

    // MARK: - For the player

    /** Wraps the player's network source: copies live downloads into the file, and plays the file. */
    fun wrap(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory { Source(upstream.createDataSource()) }

    private class Source(private val upstream: DataSource) : DataSource {
        private var fileIn: RandomAccessFile? = null
        private var uri: Uri? = null
        private var copy = false
        private var id = -1
        private var position = 0L

        override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            if (dataSpec.uri.scheme == SCHEME) {
                val start = (dataSpec.uri.lastPathSegment?.toLongOrNull() ?: 0L) + dataSpec.position
                val f = file ?: throw IOException("no buffer")
                fileIn = RandomAccessFile(f, "r").also { it.seek(start) }
                position = start
                readAt = start
                return C.LENGTH_UNSET.toLong()
            }
            // A live stream's media (not its playlist).
            val path = dataSpec.uri.path.orEmpty()
            copy = !path.endsWith(".m3u8", true) && !path.endsWith(".m3u", true)
            id = -1
            return upstream.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val f = fileIn
            if (f != null) {
                // Up to what's there; then wait for more while the channel is still being received.
                var waited = 0
                while (true) {
                    val available = written - position
                    if (available > 0) {
                        val n = f.read(buffer, offset, minOf(length.toLong(), available).toInt())
                        if (n > 0) {
                            position += n
                            readAt = position
                            return n
                        }
                    }
                    if (!reading || waited > 60_000) return C.RESULT_END_OF_INPUT
                    if (Thread.currentThread().isInterrupted) throw IOException("interrupted")
                    try { Thread.sleep(40) } catch (_: InterruptedException) { throw IOException("interrupted") }
                    waited += 40
                }
            }
            val n = upstream.read(buffer, offset, length)
            if (n > 0 && copy && copying) {
                if (id < 0) id = newConnection(player = true)
                append(id, buffer, offset, n)
            }
            return n
        }

        override fun getUri(): Uri? = if (fileIn != null) uri else upstream.uri

        override fun close() {
            val f = fileIn
            fileIn = null
            if (f != null) {
                runCatching { f.close() }
                readAt = 0
            } else {
                upstream.close()
            }
        }
    }
}
