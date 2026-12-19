package com.azsaidi.shasha.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

class LiveBufferClockTest {
    private fun ts(v: Long, prefix: Int) = byteArrayOf(
        ((prefix shl 4) or (((v shr 30) and 7).toInt() shl 1) or 1).toByte(), (v shr 22).toByte(),
        ((((v shr 15) and 0x7F).toInt() shl 1) or 1).toByte(), (v shr 7).toByte(), (((v and 0x7F).toInt() shl 1) or 1).toByte(),
    )

    private fun pcrPacket(pcr: Long) = ByteArray(188).also { b ->
        b[0] = 0x47; b[1] = 0x01; b[2] = 0x00; b[3] = 0x20; b[4] = 183.toByte(); b[5] = 0x10
        b[6] = (pcr shr 25).toByte(); b[7] = (pcr shr 17).toByte(); b[8] = (pcr shr 9).toByte(); b[9] = (pcr shr 1).toByte()
        b[10] = (((pcr and 1).toInt() shl 7) or 0x7E).toByte()
    }

    private fun pesPacket(pts: Long) = ByteArray(188).also { b ->
        b[0] = 0x47; b[1] = 0x41; b[2] = 0x01; b[3] = 0x10
        val h = byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0xC0.toByte(), 10) + ts(pts, 3) + ts(pts - 3600, 1)
        System.arraycopy(h, 0, b, 4, h.size)
    }

    private fun read(b: ByteArray, i: Int): Long {
        fun u(k: Int) = b[k].toLong() and 0xFF
        return (((u(i) shr 1) and 7) shl 30) or (u(i + 1) shl 22) or ((u(i + 2) shr 1) shl 15) or (u(i + 3) shl 7) or (u(i + 4) shr 1)
    }

    /** A connection's bytes: from second [from] to [to] of a clock that reads [base] at second 0. */
    private fun stream(base: Long, from: Double, to: Double, pictureFirst: Boolean = false) = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x47, 9, 9)) // a cut-off packet, as a connection can start
        if (pictureFirst) write(pesPacket(base + (from * 90_000).toLong() + 63_000))
        var t = from
        while (t < to) {
            val pcr = base + (t * 90_000).toLong()
            write(pcrPacket(pcr)); write(pesPacket(pcr + 63_000)); t += 0.04
        }
    }.toByteArray()

    private fun feed(player: Boolean, bytes: ByteArray, random: Random) {
        val id = LiveBuffer.newConnection(player)
        var i = 0
        while (i < bytes.size) {
            val n = minOf(random.nextInt(1, 40_000), bytes.size - i)
            LiveBuffer.append(id, bytes, i, n)
            i += n
        }
    }

    @Test
    fun keptStreamNeverGoesBack() {
        val f = File.createTempFile("live", ".ts")
        f.delete()
        LiveBuffer.useFile(f)
        val random = Random(1)
        val base = 1_000L * 90_000
        feed(true, stream(base, 0.0, 20.0), random)                       // watching
        feed(false, stream(base, 15.0, 40.0), random)                     // paused: starts 5 s back
        feed(true, stream(126_000, 0.0, 10.0, pictureFirst = true), random) // live again: clock started again
        val b = f.readBytes()
        assertEquals(0, b.size % 188)
        var lastPcr = -1L
        var p = 0
        while (p < b.size) {
            assertEquals(0x47.toByte(), b[p])
            if (b[p + 3].toInt() == 0x20) {
                fun u(k: Int) = b[k].toLong() and 0xFF
                val pcr = (u(p + 6) shl 25) or (u(p + 7) shl 17) or (u(p + 8) shl 9) or (u(p + 9) shl 1) or (u(p + 10) shr 7)
                if (lastPcr >= 0) assertTrue("clock step ${pcr - lastPcr} at $p", pcr - lastPcr in 1..9_000)
                lastPcr = pcr
            } else if (lastPcr >= 0) {
                val pts = read(b, p + 13)
                assertTrue("picture ${pts - lastPcr} from the clock at $p", pts - lastPcr in 0..90_000)
            }
            p += 188
        }
        val start = LiveBuffer.timeAt(0)
        val span = LiveBuffer.newestTime() - start
        assertTrue("50 s kept: $span", span in 49.5..50.5)
        // The player's time 0 on the last connection: 40 s in, and its first picture 0.7 s on.
        assertEquals(40.7, LiveBuffer.playerStartTime() - start, 0.1)
        assertEquals(0.7, LiveBuffer.leadSeconds(), 0.05)
        // From a place: its second, and its first picture.
        val at = LiveBuffer.offsetAt(start + 25.0)
        assertEquals(25.0, LiveBuffer.timeAt(at) - start, 0.5)
        assertEquals(25.7, LiveBuffer.startTimeFrom(at) - start, 0.5)
        f.delete()
    }
}
