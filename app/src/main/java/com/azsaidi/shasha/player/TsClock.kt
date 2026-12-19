package com.azsaidi.shasha.player

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Recordings: copies part of the kept channel with its clock made continuous. Where a connection was
 * joined on (Pause & record, a drop) the channel's clock jumps, often back to the start, and the
 * player then can't tell how long the file is: it showed a live bar without an end and couldn't
 * seek. Here the clock (PCR) and the picture and sound times (PTS/DTS) carry on across each join,
 * and the file starts at 10 s, so it plays like any video with its own length.
 */
internal object TsClock {
    private const val M = 1L shl 33 // the clock counts 90 000 a second and goes round at 2^33
    private const val START = 900_000L

    private fun wrap(v: Long) = ((v % M) + M) % M
    private fun diff(a: Long, b: Long): Long {
        var d = wrap(a - b)
        if (d > M / 2) d -= M
        return d
    }

    private fun u(b: ByteArray, i: Int) = b[i].toLong() and 0xFF
    private fun pid(b: ByteArray, p: Int) = ((b[p + 1].toInt() and 0x1F) shl 8) or (b[p + 2].toInt() and 0xFF)
    private fun hasPcr(b: ByteArray, p: Int) =
        (b[p + 3].toInt() and 0x20) != 0 && (b[p + 4].toInt() and 0xFF) >= 7 && (b[p + 5].toInt() and 0x10) != 0

    private fun readPcr(b: ByteArray, p: Int) =
        (u(b, p + 6) shl 25) or (u(b, p + 7) shl 17) or (u(b, p + 8) shl 9) or (u(b, p + 9) shl 1) or (u(b, p + 10) shr 7)

    private fun writePcr(b: ByteArray, p: Int, v: Long) {
        b[p + 6] = (v shr 25).toByte()
        b[p + 7] = (v shr 17).toByte()
        b[p + 8] = (v shr 9).toByte()
        b[p + 9] = (v shr 1).toByte()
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

    /**
     * Each whole packet in [from, until) to [onPacket] (buffer, start, file offset; it may change it),
     * then every byte, changed or not, in order to [out].
     */
    private fun scan(
        src: RandomAccessFile, from: Long, until: Long,
        onPacket: (ByteArray, Int, Long) -> Unit, out: ((ByteArray, Int, Int) -> Unit)?,
    ) {
        val buf = ByteArray((1 shl 16) + 188)
        var have = 0
        var bufAt = from
        var left = until - from
        src.seek(from)
        while (true) {
            if (left > 0) {
                val n = src.read(buf, have, minOf((buf.size - have).toLong(), left).toInt())
                if (n > 0) {
                    have += n
                    left -= n
                } else left = 0
            }
            var p = 0
            while (p + 188 <= have) {
                // A packet starts with 0x47, and so does the next one (a cut-off packet doesn't fool it).
                if (buf[p] != 0x47.toByte() || (p + 188 < have && buf[p + 188] != 0x47.toByte())) {
                    p++
                    continue
                }
                if (p + 188 == have && left > 0) break // the next one isn't read yet
                onPacket(buf, p, bufAt + p)
                p += 188
            }
            if (left <= 0) {
                out?.invoke(buf, 0, have)
                return
            }
            out?.invoke(buf, 0, p)
            System.arraycopy(buf, p, buf, 0, have - p)
            bufAt += p
            have -= p
        }
    }

    fun copy(src: RandomAccessFile, from: Long, until: Long, dest: File) {
        // First: where the clock jumps, and how far to move what follows so it carries on.
        val changes = ArrayList<Pair<Long, Long>>()
        var clockPid = -1
        var last = -1L
        var step = 3_600L
        var shift = 0L
        scan(src, from, until, { b, p, at ->
            if (hasPcr(b, p) && (clockPid < 0 || pid(b, p) == clockPid)) {
                clockPid = pid(b, p)
                val raw = readPcr(b, p)
                if (last < 0) {
                    shift = wrap(START - raw)
                    changes += at to shift
                } else {
                    val d = diff(wrap(raw + shift), last)
                    if (d < 0 || d > 5 * 90_000) {
                        shift = wrap(last + step - raw)
                        changes += at to shift
                    } else if (d > 0) step = minOf(d, 9_000)
                }
                last = wrap(raw + shift)
            }
        }, null)

        // Then the copy with the times moved.
        dest.outputStream().buffered(1 shl 16).use { o ->
            var next = 0
            var current = changes.firstOrNull()?.second ?: 0L
            var clock = START
            scan(src, from, until, { b, p, at ->
                if (changes.isEmpty()) return@scan
                while (next < changes.size && changes[next].first <= at) current = changes[next++].second
                if (hasPcr(b, p) && pid(b, p) == clockPid) {
                    clock = wrap(readPcr(b, p) + current)
                    writePcr(b, p, clock)
                }
                // The start of a picture or sound packet: its times.
                if ((b[p + 1].toInt() and 0x40) == 0 || (b[p + 3].toInt() and 0x10) == 0) return@scan
                var q = p + 4
                if ((b[p + 3].toInt() and 0x20) != 0) q += 1 + (b[p + 4].toInt() and 0xFF)
                if (q + 19 > p + 188 || b[q].toInt() != 0 || b[q + 1].toInt() != 0 || b[q + 2].toInt() != 1) return@scan
                val sid = b[q + 3].toInt() and 0xFF
                if (sid != 0xBD && sid !in 0xC0..0xEF) return@scan
                val flags = (b[q + 7].toInt() shr 6) and 3
                if (flags < 2) return@scan
                val pts = readTs(b, q + 9)
                // Just before the clock's jump, a packet may already be from the new connection.
                val s = changes.getOrNull(next)?.second
                    ?.takeIf { abs(diff(wrap(pts + it), clock)) < abs(diff(wrap(pts + current), clock)) } ?: current
                writeTs(b, q + 9, wrap(pts + s))
                if (flags == 3) writeTs(b, q + 14, wrap(readTs(b, q + 14) + s))
            }, { b, off, len -> o.write(b, off, len) })
        }
    }
}
