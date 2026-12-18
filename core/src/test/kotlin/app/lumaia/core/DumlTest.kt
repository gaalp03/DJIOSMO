package app.lumaia.core

import app.lumaia.core.gimbal.Duml
import app.lumaia.core.gimbal.DumlStreamParser
import app.lumaia.core.gimbal.OsmoMobileProtocol
import app.lumaia.core.gimbal.OsmoMobileProtocol.RotationMode
import app.lumaia.core.gimbal.hexToBytes
import app.lumaia.core.gimbal.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DumlTest {
    /** Body+payload+crc samples captured from real Osmo Mobile traffic (published in om-research gimbal.py). */
    private val captured = listOf(
        "02031c004003f8ef979092ef3963f55eaa",
        "02044700400414c20100002000050feb63",
        "02045e004004143efe00002000050fa2e7",
        "02047300400414c20100002000050f2f9a",
    )

    @Test fun headerCrc8MatchesPublishedHeaders() {
        // om-research: reveng -w8 -s 551504a9 550e0466 551904e4 55130403
        assertEquals(0xa9, Duml.crc8(hexToBytes("551504")))
        assertEquals(0x66, Duml.crc8(hexToBytes("550e04")))
        assertEquals(0xe4, Duml.crc8(hexToBytes("551904")))
        assertEquals(0x03, Duml.crc8(hexToBytes("551304")))
    }

    @Test fun crc16SeedAfterHeaderEqualsPublishedInit() {
        // om-research uses init 0xdf0c over body+payload, i.e. the standard seed after the 4 header bytes.
        assertEquals(0xdf0c, Duml.crc16(hexToBytes("551504a9")))
    }

    @Test fun crc16MatchesCapturedFrames() {
        for (s in captured) {
            val b = hexToBytes(s)
            val crc = Duml.crc16(b, 0, b.size - 2, seed = 0xdf0c)
            val expected = (b[b.size - 2].toInt() and 0xFF) or ((b[b.size - 1].toInt() and 0xFF) shl 8)
            assertEquals("frame $s", expected, crc)
        }
    }

    @Test fun rotateFrameIsByteIdenticalToReferenceImplementation() {
        // Reference: om-research gimbal.py rotate(yaw=1500, pitch=0, roll=0, time=10, mode=SPEED)
        val f = OsmoMobileProtocol.rotateFrame(1500, 0, 0, RotationMode.SPEED, 10)
        assertEquals(21, f.size)
        assertEquals("55 15 04 a9 02 04 01 00 00 04 0c dc 05 00 00 00 00 80 0a", f.copyOfRange(0, 19).toHex())
        val expectedCrc = Duml.crc16(f.copyOfRange(4, 19), seed = 0xdf0c)
        assertEquals(expectedCrc and 0xFF, f[19].toInt() and 0xFF)
        assertEquals(expectedCrc ushr 8, f[20].toInt() and 0xFF)
    }

    @Test fun angleFrameUsesCommand0x14AndYawRollPitchOrder() {
        val f = OsmoMobileProtocol.rotateFrame(450, -10, 32, RotationMode.ABSOLUTE, 15)
        assertEquals(0x14, f[10].toInt() and 0xFF)
        assertEquals("c2 01 f6 ff 20 00 05 0f", f.copyOfRange(11, 19).toHex())
    }

    @Test fun genericBuilderReproducesCapturedFrame() {
        // 02 04 47 00 40 04 14 | c2 01 00 00 20 00 05 0f | eb 63
        val f = Duml.build(0x02, 0x04, 0x0047, 0x40, 0x04, 0x14, hexToBytes("c2010000200005 0f"))
        assertEquals("02 04 47 00 40 04 14 c2 01 00 00 20 00 05 0f eb 63", f.copyOfRange(4, f.size).toHex())
    }

    @Test fun parserHandlesSplitAndMergedNotifications() {
        val a = Duml.build(0x04, 0x02, 7, 0, 0x05, 0x06, byteArrayOf(87, 0, 1))
        val b = Duml.build(0x04, 0x02, 8, 0, 0x04, 0x05, byteArrayOf(10, 0, 0, 0, (-25).toByte(), (-1).toByte()))
        val stream = byteArrayOf(0x13, 0x37) + a + b
        val p = DumlStreamParser()
        val out = p.feed(stream.copyOfRange(0, 9)) + p.feed(stream.copyOfRange(9, 20)) + p.feed(stream.copyOfRange(20, stream.size))
        assertEquals(2, out.size)
        assertTrue(out.all { it.crcOk })
        val battery = OsmoMobileProtocol.parseBattery(out[0])
        assertNotNull(battery)
        assertEquals(87, battery!!.level)
        assertTrue(battery.charging)
        val att = OsmoMobileProtocol.parseAttitudeCandidate(out[1])!!
        assertEquals(1.0f, att.pitch, 0.001f)
        assertEquals(-2.5f, att.yaw, 0.001f)
    }

    @Test fun attitudeCandidateKeepsAxesFromRealOsmoMobileSeFrame() {
        // 0x04:0x05 payload start captured from an Osmo Mobile SE (owner's diagnostic report, 2026-12-18).
        // The decode is still a hypothesis; this pins which field lands on which axis.
        val p = DumlStreamParser().feed(Duml.build(0x04, 0x02, 54959, 0, 0x04, 0x05,
            hexToBytes("15 f9 00 00 b6 ff 04 00 d0 fb 20 01"))).single()
        val a = OsmoMobileProtocol.parseAttitudeCandidate(p, 42L)!!
        assertEquals(-177.1f, a.pitch, 0.001f)
        assertEquals(0.0f, a.roll, 0.001f)
        assertEquals(-7.4f, a.yaw, 0.001f)
        assertEquals(42L, a.timestampMs)
    }

    @Test fun speedFrameMatchesTheOneThatMovedTheGimbal() {
        // Yaw +30 °/s at 10 units per °/s, 0.3 s window: the owner saw this exact frame turn an
        // Osmo Mobile SE in the right direction (diagnostic report, 2026-12-18).
        assertEquals("55 15 04 a9 02 04 01 00 00 04 0c 2c 01 00 00 00 00 80 03 aa cf",
            OsmoMobileProtocol.rotateFrame(300, 0, 0, RotationMode.SPEED, 3).toHex())
        // pitch +10 °/s: sent in the same test; its movement was not recorded separately
        assertEquals("55 15 04 a9 02 04 01 00 00 04 0c 00 00 00 00 64 00 80 03 e5 36",
            OsmoMobileProtocol.rotateFrame(0, 0, 100, RotationMode.SPEED, 3).toHex())
    }

    @Test fun chunkingRespectsMtu() {
        val f = OsmoMobileProtocol.rotateFrame(0, 0, 0, RotationMode.SPEED, 3)
        assertEquals(listOf(20, 1), OsmoMobileProtocol.chunk(f, 23).map { it.size })
        assertEquals(listOf(21), OsmoMobileProtocol.chunk(f, 185).map { it.size })
    }

    @Test fun int16Clamped() {
        val f = OsmoMobileProtocol.rotateFrame(100000, 0, 0, RotationMode.SPEED, 1)
        assertEquals("ff 7f", f.copyOfRange(11, 13).toHex())
    }
}
