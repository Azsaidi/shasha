package com.azsaidi.shasha.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

class TsClockTest {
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

    @Test
    fun clockCarriesOnAcrossJoins() {
        val out = ByteArrayOutputStream()
        // 30 s of one connection near where the clock goes round, junk, then a new one starting at 1.4 s
        // whose first picture comes before its first clock.
        var t = 0.0
        while (t < 30) {
            val pcr = ((((1L shl 33) - 20 * 90_000) + (t * 90_000).toLong()) % (1L shl 33))
            out.write(pcrPacket(pcr)); out.write(pesPacket((pcr + 63_000) % (1L shl 33))); t += 0.04
        }
        out.write(byteArrayOf(0x47, 1, 2, 3, 4))
        out.write(pesPacket(126_000 + 63_000))
        t = 0.0
        while (t < 30) {
            val pcr = 126_000 + (t * 90_000).toLong()
            out.write(pcrPacket(pcr)); out.write(pesPacket(pcr + 63_000)); t += 0.04
        }
        val src = File.createTempFile("rec", ".ts").apply { writeBytes(out.toByteArray()) }
        val dest = File.createTempFile("out", ".ts")
        TsClock.copy(RandomAccessFile(src, "r"), 0, src.length(), dest)
        val b = dest.readBytes()
        assertEquals(src.length(), b.size.toLong())
        var p = 0
        var lastPcr = -1L
        var pcrs = 0
        var pes = 0
        while (p + 188 <= b.size) {
            if (b[p] != 0x47.toByte() || (p + 188 < b.size && b[p + 188] != 0x47.toByte())) { p++; continue }
            if (b[p + 3].toInt() == 0x20) {
                fun u(k: Int) = b[k].toLong() and 0xFF
                val pcr = (u(p + 6) shl 25) or (u(p + 7) shl 17) or (u(p + 8) shl 9) or (u(p + 9) shl 1) or (u(p + 10) shr 7)
                if (lastPcr < 0) assertEquals(900_000L, pcr)
                else assertTrue("clock step ${pcr - lastPcr} at $p", pcr - lastPcr in 1..9_000)
                lastPcr = pcr; pcrs++
            } else {
                val pts = read(b, p + 4 + 9)
                assertTrue("picture time ${pts - lastPcr} from the clock at $p", pts - lastPcr in 0..90_000)
                assertEquals(pts - 3600, read(b, p + 4 + 14))
                pes++
            }
            p += 188
        }
        assertTrue(pcrs > 1400 && pes > 1400)
        assertTrue("about 60 s: ${(lastPcr - 900_000) / 90_000.0}", (lastPcr - 900_000) / 90_000.0 in 59.0..60.5)
    }
}
