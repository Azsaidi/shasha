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
            contentRate = 0.0
            recordFrom = -1
            channel = channelKey
            copying = false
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

    /**
     * Bytes per second of picture, worked out from the player (bytes kept ÷ seconds of picture they
     * hold); the clock can't tell, as the player downloads in bursts. 0 until known.
     */
    @Volatile var contentRate = 0.0

    /** Bytes per second of the channel, once a few seconds are in. */
    fun byteRate(): Double {
        if (contentRate > 0) return contentRate
        val ms = receivedMs + if (receivingSince > 0) SystemClock.elapsedRealtime() - receivingSince else 0
        return if (ms < 3_000 || written <= 0) 0.0 else written * 1000.0 / ms
    }

    /** Seconds held. */
    fun seconds(): Double = byteRate().let { if (it <= 0) 0.0 else written / it }

    private fun append(buffer: ByteArray, offset: Int, length: Int) {
        synchronized(lock) {
            val f = file ?: return
            if (written + length > MAX_BYTES && recordFrom < 0 && readAt == 0L) {
                // Full: start over (not while recording or playing from it).
                runCatching { out?.close() }
                out = null
                f.delete()
                written = 0
                receivedMs = 0
                receivingSince = SystemClock.elapsedRealtime()
            }
            try {
                val o = out ?: RandomAccessFile(f, "rw").also { out = it; it.seek(written) }
                o.write(buffer, offset, length)
                written += length
            } catch (_: IOException) {
                // No room: keep playing without it.
            }
        }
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
            src.use {
                dest.outputStream().use { dst ->
                    src.seek(from)
                    val buf = ByteArray(1 shl 16)
                    var left = until - from
                    while (left > 0) {
                        val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        dst.write(buf, 0, n)
                        left -= n
                    }
                }
            }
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
                    conn.inputStream.use { input ->
                        val buf = ByteArray(1 shl 16)
                        while (reader === Thread.currentThread()) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) { append(buf, 0, n); failures = 0 }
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
            copy = copying && !path.endsWith(".m3u8", true) && !path.endsWith(".m3u", true)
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
            if (n > 0 && copy && copying) append(buffer, offset, n)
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
