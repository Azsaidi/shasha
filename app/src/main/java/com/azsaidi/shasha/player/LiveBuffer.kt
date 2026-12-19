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
            join.feed(buffer, offset, length)
            if (fromPlayer && playerStart.isNaN()) playerStart = join.startTime()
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
    // What comes in is joined into a stream that never goes back in time (see [TsJoin]): a new
    // connection (pausing, going back, Pause & record) starts some seconds in the past. Marks every
    // half second say where each second of the channel is in the file.

    private const val SYNC = TsJoin.SYNC
    private fun wrap(v: Long) = TsJoin.wrap(v)
    private fun diff(a: Long, b: Long) = TsJoin.diff(a, b)
    private fun timesAt(b: ByteArray, p: Int) = TsJoin.timesAt(b, p)
    private fun readTs(b: ByteArray, i: Int) = TsJoin.readTs(b, i)

    private class Out : java.io.ByteArrayOutputStream(1 shl 17) {
        fun buf(): ByteArray = buf
    }

    private val pending = Out()
    private var connection = 0
    private var fromPlayer = false
    private var markOffsets = LongArray(4096)
    private var markTimes = LongArray(4096)
    private var marks = 0
    @Volatile private var playerStart = Double.NaN

    private val join = TsJoin { b, p, clock ->
        if (clock >= 0 && (marks == 0 || clock - markTimes[marks - 1] >= 45_000)) {
            if (marks == markOffsets.size) {
                markOffsets = markOffsets.copyOf(marks * 2)
                markTimes = markTimes.copyOf(marks * 2)
            }
            markOffsets[marks] = written + pending.size()
            markTimes[marks] = clock
            marks++
        }
        pending.write(b, p, 188)
    }

    private fun resetClock() {
        connection++
        join.reset()
        marks = 0
        playerStart = Double.NaN
    }

    /** A new connection's data comes next (the player's own, or the one receiving on its own). */
    fun newConnection(player: Boolean): Int = synchronized(lock) {
        connection++
        fromPlayer = player
        join.newConnection()
        if (player) playerStart = Double.NaN
        connection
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
    fun leadSeconds(): Double = join.lead / 90_000.0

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

    /** The live channels' own addresses (not playlists): reconnected quietly when they drop. */
    val liveUrls: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private class Source(private val upstream: DataSource) : DataSource {
        private var fileIn: RandomAccessFile? = null
        private var uri: Uri? = null
        private var copy = false
        private var id = -1
        private var position = 0L

        // A live channel: the connection ending or failing is quietly opened again and joined on.
        private var spec: DataSpec? = null
        private var join: TsJoin? = null
        private var q = ByteArray(1 shl 17)
        private var qStart = 0
        private var qEnd = 0
        private val incoming = ByteArray(1 shl 16)
        private var tries = 0
        private var sinceTry = 0L
        private var statAt = 0L
        private var statIn = 0L
        private var statOut = 0L
        private var statReads = 0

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
            val length = upstream.open(dataSpec)
            if (dataSpec.position == 0L && dataSpec.uri.toString() in liveUrls) {
                val icy = upstream.responseHeaders.entries.filter { it.key?.startsWith("icy", true) == true }
                android.util.Log.i("ShashaTV", "live: channel opened (length $length, icy headers ${icy.map { "${it.key}=${it.value}" }})")
                spec = dataSpec
                openedAt = SystemClock.elapsedRealtime()
                quickEnds = 0
                join = TsJoin { b, p, _ -> queue(b, p) }
                qStart = 0
                qEnd = 0
                tries = 0
                return C.LENGTH_UNSET.toLong()
            }
            return length
        }

        private fun queue(b: ByteArray, p: Int) {
            if (qEnd + 188 > q.size) {
                if (qStart > 0) {
                    System.arraycopy(q, qStart, q, 0, qEnd - qStart)
                    qEnd -= qStart
                    qStart = 0
                }
                if (qEnd + 188 > q.size) q = q.copyOf(q.size * 2)
            }
            System.arraycopy(b, p, q, qEnd, 188)
            qEnd += 188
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
            val j = join
            if (j != null) return readLive(j, buffer, offset, length)
            val n = upstream.read(buffer, offset, length)
            if (n > 0 && copy && copying) {
                if (id < 0) id = newConnection(player = true)
                append(id, buffer, offset, n)
            }
            return n
        }

        private fun readLive(j: TsJoin, buffer: ByteArray, offset: Int, length: Int): Int {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (now - statAt >= 5_000) {
                    if (statAt > 0) android.util.Log.i("ShashaTV", "live: in ${statIn / 1024} KB, to the player ${statOut / 1024} KB in $statReads reads (${j.state})")
                    statAt = now
                    statIn = 0
                    statOut = 0
                    statReads = 0
                }
                if (qEnd > qStart) {
                    val n = minOf(length, qEnd - qStart)
                    statOut += n
                    statReads++
                    System.arraycopy(q, qStart, buffer, offset, n)
                    qStart += n
                    if (qStart == qEnd) { qStart = 0; qEnd = 0 }
                    return n
                }
                if (length == 0) return 0
                val n = try {
                    upstream.read(incoming, 0, incoming.size)
                } catch (e: IOException) {
                    // Stopped by the player (pausing, another channel): not a drop.
                    if (stopped(e)) throw e
                    android.util.Log.i("ShashaTV", "live: connection failed (${e.message})")
                    -2
                }
                if (n > 0) {
                    statIn += n
                    // Steady again: the next drop gets the full set of tries.
                    sinceTry += n
                    if (sinceTry > 4 shl 20) tries = 0
                    val from = qEnd
                    j.feed(incoming, 0, n)
                    if (qEnd > from && copy && copying) {
                        if (id < 0) id = newConnection(player = true)
                        append(id, q, from, qEnd - from)
                    }
                    continue
                }
                if (n == 0) continue
                reconnect(j)
            }
        }

        /** The channel ended or failed: a new connection, joined on (the player doesn't notice). */
        /** The player stopped this read (an interrupt, perhaps wrapped): not the channel dropping. */
        private fun stopped(e: Throwable): Boolean {
            if (Thread.currentThread().isInterrupted) return true
            var c: Throwable? = e
            while (c != null) {
                if (c is java.io.InterruptedIOException || c is InterruptedException) return true
                c = c.cause
            }
            return false
        }

        private var openedAt = 0L
        private var quickEnds = 0

        /**
         * The channel ended or failed: a new connection, joined on (the player doesn't notice, with
         * some 25 s read ahead). Plans that allow one connection cut a new one a few seconds in while
         * they still count the last: reconnecting at once kept that going (every 5 s, for ever). So
         * after a connection that was cut soon, the next waits longer: 2, 4, then 8 s.
         */
        private fun reconnect(j: TsJoin) {
            val s = spec ?: throw IOException("live: no address")
            val lasted = SystemClock.elapsedRealtime() - openedAt
            quickEnds = if (lasted < 15_000) quickEnds + 1 else 0
            var wait = if (quickEnds == 0) 300L else 1_000L shl minOf(quickEnds, 3)
            runCatching { upstream.close() }
            while (true) {
                // Gone for good: the player's own reconnecting (with the ring) takes over.
                if (++tries > 8) throw IOException("live: the channel stopped coming")
                sinceTry = 0
                try {
                    Thread.sleep(wait)
                } catch (_: InterruptedException) {
                    throw java.io.InterruptedIOException()
                }
                try {
                    upstream.open(s)
                    openedAt = SystemClock.elapsedRealtime()
                    j.newConnection()
                    android.util.Log.i("ShashaTV", "live: reconnected quietly after ${wait} ms (lasted ${lasted / 1000} s, try $tries)")
                    return
                } catch (e: IOException) {
                    if (stopped(e)) throw e
                    android.util.Log.i("ShashaTV", "live: reconnecting failed (try $tries): ${e.message}")
                    runCatching { upstream.close() }
                    wait = 1_000
                }
            }
        }

        override fun getUri(): Uri? = if (fileIn != null) uri else upstream.uri

        // No response headers, as before 1.1.2.188: with them the player took a provider's "icy"
        // (internet radio) header at its word and cut bytes out of the picture (stutter, then a stop).
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

        override fun close() {
            val f = fileIn
            fileIn = null
            join = null
            spec = null
            if (f != null) {
                runCatching { f.close() }
                readAt = 0
            } else {
                upstream.close()
            }
        }
    }
}
