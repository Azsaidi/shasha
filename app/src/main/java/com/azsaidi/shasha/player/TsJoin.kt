package com.azsaidi.shasha.player

/**
 * Joins connections to one live channel (TS) into a stream that never goes back in time.
 *
 * Every connection to a channel starts some seconds in the past (the provider's own buffer), and
 * some start the channel's clock again. Joined on as they came, the stream went back in time at each
 * join: the picture lagged and jumped back. So the part of a new connection that's already been
 * passed on is left out, and where its clock differs, the clock (PCR) and picture and sound times
 * (PTS/DTS) are moved to carry on. Whole packets go to [out] (bytes, start, and the clock counting
 * on in 90 kHz for a packet that carries it, else -1).
 */
internal class TsJoin(private val out: (ByteArray, Int, Long) -> Unit) {
    private class Held : java.io.ByteArrayOutputStream(1 shl 16) {
        fun bytes(): ByteArray = buf
    }

    private val carry = ByteArray(188)
    private var carried = 0
    private val scratch = ByteArray(188)
    /** A new connection's first packets, until its clock says where it belongs. */
    private var held: Held? = null
    private var dropping = false
    private var droppingFrom = 0L
    private var shift = 0L
    private var clockPid = -1
    private var lastPcr = -1L
    private var step = 3_600L

    /** The clock of the last packet passed on, counting on (never going round). */
    var clock = 0L
        private set

    /** How far pictures' times are ahead of the clock beside them in the stream (90 kHz). */
    var lead = 63_000L
        private set

    /** The first picture or sound time of the current connection, as it came (-1 until seen). */
    private var firstPts = -1L

    val started get() = lastPcr >= 0

    /** For the log: waiting for a new connection's clock, or leaving out what was already passed on. */
    val state get() = if (held != null) "waiting for its clock" else if (dropping) "leaving out repeats" else "passing on"

    fun reset() {
        carried = 0
        held = null
        dropping = false
        shift = 0
        clockPid = -1
        lastPcr = -1
        clock = 0
        step = 3_600
        lead = 63_000
        firstPts = -1
    }

    /** The next bytes are from a new connection. */
    fun newConnection() {
        carried = 0
        dropping = false
        firstPts = -1
        held = if (lastPcr >= 0) Held() else null
    }

    /** The second (counting on) of the current connection's first picture or sound; NaN until known. */
    fun startTime(): Double {
        if (firstPts < 0 || held != null || lastPcr < 0) return Double.NaN
        return (clock + diff(wrap(firstPts + shift), lastPcr)) / 90_000.0
    }

    fun feed(buffer: ByteArray, offset: Int, length: Int) {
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
    }

    private fun packet(src: ByteArray, at: Int) {
        val b = scratch
        System.arraycopy(src, at, b, 0, 188)
        val pid = pidOf(b, 0)
        val pcr = if (hasPcr(b, 0) && (clockPid < 0 || pid == clockPid)) { clockPid = pid; readPcr(b, 0) } else -1L
        val t = timesAt(b, 0)
        if (firstPts < 0 && t >= 0) firstPts = readTs(b, t)
        val h = held
        if (h != null) {
            h.write(b, 0, 188)
            if (pcr >= 0) {
                held = null
                val d = diff(wrap(pcr + shift), lastPcr)
                if (d in -30 * 90_000L..0L) {
                    // Already passed on: left out until the new part.
                    dropping = true
                    droppingFrom = pcr
                } else {
                    // Its clock started again (or time was missed): carried on from the last one.
                    if (d > 5 * 90_000 || d < -30 * 90_000) shift = wrap(lastPcr + step - pcr)
                    emitAll(h)
                }
            } else if (h.size() > 8 shl 20) {
                // No clock in it: as it is.
                held = null
                emitAll(h)
            }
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
    }

    private fun emitAll(h: Held) {
        val all = h.bytes()
        var k = 0
        while (k + 188 <= h.size()) { emit(all, k); k += 188 }
    }

    /** Passes a packet on with its times moved by [shift]. */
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
        } else if (t >= 0 && lastPcr >= 0 && (b[t - 6].toInt() and 0xF0) == 0xE0) {
            // How far a picture's time is ahead of the clock where it is in the stream.
            val ahead = diff(readTs(b, t), lastPcr)
            if (ahead in 0..5 * 90_000L) lead = (lead * 15 + ahead) / 16
        }
        out(b, p, if (isClock) clock else -1L)
    }

    companion object {
        const val SYNC = 0x47.toByte()
        private const val M = 1L shl 33 // the clock counts 90 000 a second and goes round at 2^33

        fun wrap(v: Long) = ((v % M) + M) % M
        fun diff(a: Long, b: Long): Long {
            var d = wrap(a - b)
            if (d > M / 2) d -= M
            return d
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

        fun readTs(b: ByteArray, i: Int) =
            (((u(b, i) shr 1) and 7) shl 30) or (u(b, i + 1) shl 22) or ((u(b, i + 2) shr 1) shl 15) or (u(b, i + 3) shl 7) or (u(b, i + 4) shr 1)
        private fun writeTs(b: ByteArray, i: Int, v: Long) {
            b[i] = ((b[i].toInt() and 0xF0) or (((v shr 30) and 7).toInt() shl 1) or 1).toByte()
            b[i + 1] = (v shr 22).toByte()
            b[i + 2] = ((((v shr 15) and 0x7F).toInt() shl 1) or 1).toByte()
            b[i + 3] = (v shr 7).toByte()
            b[i + 4] = (((v and 0x7F).toInt() shl 1) or 1).toByte()
        }

        /** Where a picture or sound packet's start has its times (PTS, then DTS when there is one), or -1. */
        fun timesAt(b: ByteArray, p: Int): Int {
            if ((b[p + 1].toInt() and 0x40) == 0 || (b[p + 3].toInt() and 0x10) == 0) return -1
            var q = p + 4
            if ((b[p + 3].toInt() and 0x20) != 0) q += 1 + (b[p + 4].toInt() and 0xFF)
            if (q + 19 > p + 188 || b[q].toInt() != 0 || b[q + 1].toInt() != 0 || b[q + 2].toInt() != 1) return -1
            val sid = b[q + 3].toInt() and 0xFF
            if (sid != 0xBD && sid !in 0xC0..0xEF) return -1
            return if (((b[q + 7].toInt() shr 6) and 3) >= 2) q + 9 else -1
        }
    }
}
