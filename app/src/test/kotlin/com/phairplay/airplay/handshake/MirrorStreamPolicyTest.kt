package com.phairplay.airplay.handshake

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * MirrorStreamPolicyTest — pure-JVM tests for the AirPlay mirror rotation and reconnect
 * decisions (P0: follow sender rotation + survive a reopened data connection).
 *
 * WHAT WE TEST:
 *  - [AnnexBNalScanner]: finds SPS/PPS/IDR NAL units in Annex-B frames (3-/4-byte start
 *    codes, junk prefix, NAL at end of buffer, trailing zeros, truncated input).
 *  - [MirrorRotationPolicy]: reconfigures only for a parseable SPS whose resolution really
 *    changed and when a PPS is available; never drops a running decoder on garbage.
 *  - [MirrorReconnectPolicy]: waits for a reopened data connection while the session is up,
 *    ends it when the session is over or the reconnect limit is reached.
 */
class MirrorStreamPolicyTest {

    // ─── AnnexBNalScanner ─────────────────────────────────────────────────────

    @Test
    fun `scanner finds SPS after a 4-byte start code among other NALs`() {
        val sps = sps(1920, 1080)
        val frame = annexB(
            nal(0x09, 0xF0),          // AUD
            sps,
            pps(),
            nal(0x65, 0x88, 0x84),    // IDR slice
        )
        assertArrayEquals(sps, AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS))
    }

    @Test
    fun `scanner finds PPS and IDR with 3-byte start codes`() {
        val p = pps()
        val idr = nal(0x65, 0x11, 0x22)
        val frame = byteArrayOf(0, 0, 1) + sps(1280, 720) + byteArrayOf(0, 0, 1) + p +
            byteArrayOf(0, 0, 1) + idr
        assertArrayEquals(p, AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_PPS))
        assertArrayEquals(idr, AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SLICE_IDR))
    }

    @Test
    fun `scanner ignores bytes before the first start code`() {
        val s = sps(1280, 720)
        val frame = byteArrayOf(0x12, 0x34, 0x56, 0x78) + byteArrayOf(0, 0, 0, 1) + s
        assertArrayEquals(s, AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS))
    }

    @Test
    fun `scanner finds a NAL that ends at the end of the buffer`() {
        val frame = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F)
        assertArrayEquals(
            byteArrayOf(0x67, 0x42, 0x00, 0x1F),
            AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS),
        )
    }

    @Test
    fun `scanner trims trailing zero bytes before the next start code`() {
        // 00 00 before the next 00 00 01 start code belong to the start code/alignment, not the SPS
        val s = sps(1280, 720)
        val frame = byteArrayOf(0, 0, 0, 1) + s + byteArrayOf(0, 0, 0, 0, 1) + nal(0x65, 0x88)
        assertArrayEquals(s, AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS))
    }

    @Test
    fun `scanner returns null when the NAL type is absent`() {
        val frame = annexB(pps(), nal(0x65, 0x88))
        assertNull(AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS))
    }

    @Test
    fun `scanner returns null for empty or truncated input`() {
        assertNull(AnnexBNalScanner.findNal(ByteArray(0), AnnexBNalScanner.NAL_SPS))
        assertNull(AnnexBNalScanner.findNal(byteArrayOf(0, 0), AnnexBNalScanner.NAL_SPS))
        assertNull(AnnexBNalScanner.findNal(byteArrayOf(0, 0, 0, 1), AnnexBNalScanner.NAL_SPS))
        assertNull(AnnexBNalScanner.findNal(byteArrayOf(0, 0, 1), AnnexBNalScanner.NAL_SPS))
    }

    // ─── MirrorRotationPolicy ─────────────────────────────────────────────────

    @Test
    fun `frame without in-band SPS keeps the decoder`() {
        val d = MirrorRotationPolicy.evaluate(sps(1920, 1080), pps(), annexB(nal(0x65, 0x88)))
        assertFalse(d.reconfigure)
        assertNull(d.sps)
    }

    @Test
    fun `identical repeating SPS keeps the decoder`() {
        val s = sps(1920, 1080)
        val d = MirrorRotationPolicy.evaluate(s, pps(), annexB(s, pps(), nal(0x65, 0x88)))
        assertFalse(d.reconfigure)
    }

    @Test
    fun `new SPS with new resolution reconfigures using the cached PPS`() {
        val oldSps = sps(1080, 1920)
        val cachedPps = pps(1)
        val newSps = sps(1920, 1080)
        val d = MirrorRotationPolicy.evaluate(oldSps, cachedPps, annexB(newSps, nal(0x65, 0x88)))

        assertTrue(d.reconfigure)
        assertArrayEquals(newSps, d.sps)
        assertArrayEquals(cachedPps, d.pps)
        assertEquals(1920, d.width)
        assertEquals(1080, d.height)
    }

    @Test
    fun `in-band PPS is preferred over the cached PPS`() {
        val cachedPps = pps(1)
        val inBandPps = pps(2)
        val d = MirrorRotationPolicy.evaluate(
            sps(1080, 1920), cachedPps,
            annexB(sps(1920, 1080), inBandPps, nal(0x65, 0x88)),
        )
        assertTrue(d.reconfigure)
        assertArrayEquals(inBandPps, d.pps)
    }

    @Test
    fun `new SPS without any PPS keeps the decoder`() {
        val d = MirrorRotationPolicy.evaluate(
            sps(1080, 1920), null,
            annexB(sps(1920, 1080), nal(0x65, 0x88)),
        )
        assertFalse(d.reconfigure)
        assertEquals(1920, d.width)
        assertEquals(1080, d.height)
    }

    @Test
    fun `unparsable new SPS keeps the running decoder`() {
        val garbageSps = byteArrayOf(0x67, 0x42, 0x00, 0x1F)
        val d = MirrorRotationPolicy.evaluate(
            sps(1080, 1920), pps(),
            annexB(garbageSps, pps(), nal(0x65, 0x88)),
        )
        assertFalse(d.reconfigure)
    }

    @Test
    fun `implausible SPS size keeps the running decoder`() {
        // widthInMbs=1 → 32 px — below any real video picture
        val tinySps = sps(32, 32)
        val d = MirrorRotationPolicy.evaluate(
            sps(1080, 1920), pps(),
            annexB(tinySps, pps(), nal(0x65, 0x88)),
        )
        assertFalse(d.reconfigure)
    }

    @Test
    fun `different SPS bytes with the same resolution keep the decoder`() {
        // Same geometry, different level_idc — no rebuild needed
        val oldSps = sps(1920, 1080, levelIdc = 40)
        val newSps = sps(1920, 1080, levelIdc = 42)
        val d = MirrorRotationPolicy.evaluate(oldSps, pps(), annexB(newSps, pps(), nal(0x65, 0x88)))
        assertFalse(d.reconfigure)
        assertEquals(1920, d.width)
    }

    @Test
    fun `first config carried in band reconfigures when PPS travels with it`() {
        val s = sps(1920, 1080)
        val p = pps()
        val d = MirrorRotationPolicy.evaluate(null, null, annexB(s, p, nal(0x65, 0x88)))
        assertTrue(d.reconfigure)
        assertArrayEquals(s, d.sps)
        assertArrayEquals(p, d.pps)
    }

    // ─── MirrorReconnectPolicy ────────────────────────────────────────────────

    @Test
    fun `running session with no reconnects yet waits for the sender`() {
        assertEquals(
            MirrorReconnectPolicy.Action.WAIT_FOR_RECONNECT,
            MirrorReconnectPolicy.decide(sessionRunning = true, reconnectsSoFar = 0),
        )
    }

    @Test
    fun `running session below the reconnect limit still waits`() {
        assertEquals(
            MirrorReconnectPolicy.Action.WAIT_FOR_RECONNECT,
            MirrorReconnectPolicy.decide(
                sessionRunning = true,
                reconnectsSoFar = MirrorReconnectPolicy.MAX_RECONNECTS - 1,
            ),
        )
    }

    @Test
    fun `reconnect limit ends the session`() {
        assertEquals(
            MirrorReconnectPolicy.Action.END_SESSION,
            MirrorReconnectPolicy.decide(
                sessionRunning = true,
                reconnectsSoFar = MirrorReconnectPolicy.MAX_RECONNECTS,
            ),
        )
        assertEquals(
            MirrorReconnectPolicy.Action.END_SESSION,
            MirrorReconnectPolicy.decide(sessionRunning = true, reconnectsSoFar = 99),
        )
    }

    @Test
    fun `session that is already over never waits`() {
        assertEquals(
            MirrorReconnectPolicy.Action.END_SESSION,
            MirrorReconnectPolicy.decide(sessionRunning = false, reconnectsSoFar = 0),
        )
    }

    // ─── Fixtures ─────────────────────────────────────────────────────────────

    private fun pps(id: Int = 1): ByteArray = byteArrayOf(0x68, 0xCE.toByte(), 0x3C.toByte(), 0x80.toByte(), id.toByte())

    private fun nal(header: Int, vararg rest: Int): ByteArray =
        byteArrayOf(header.toByte()) + ByteArray(rest.size) { rest[it].toByte() }

    /** Joins NAL units with 4-byte Annex-B start codes. */
    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (n in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(n)
        }
        return out.toByteArray()
    }

    /**
     * Builds a minimal Main-profile SPS accepted by [com.phairplay.airplay.VideoDecoder].
     * Dimensions are padded to macroblocks and trimmed back with frame cropping (4:2:0,
     * frame_mbs_only = 1 → crop units of 2 in both axes), so any even size (e.g. 1080) works.
     */
    private fun sps(width: Int, height: Int, levelIdc: Int = 40): ByteArray {
        require(width % 2 == 0 && height % 2 == 0)
        val codedWidth = ((width + 15) / 16) * 16
        val codedHeight = ((height + 15) / 16) * 16
        val cropRight = (codedWidth - width) / 2
        val cropBottom = (codedHeight - height) / 2
        val hasCrop = cropRight != 0 || cropBottom != 0

        val w = BitWriter()
        w.byte(0x67)                       // NAL header: SPS
        w.byte(77)                         // profile_idc: Main
        w.byte(0x40)                       // constraint flags
        w.byte(levelIdc)
        w.ue(0)                            // seq_parameter_set_id
        w.ue(0)                            // log2_max_frame_num_minus4
        w.ue(0)                            // pic_order_cnt_type
        w.ue(4)                            // log2_max_pic_order_cnt_lsb_minus4
        w.ue(2)                            // max_num_ref_frames
        w.bit(0)                           // gaps_in_frame_num_value_allowed_flag
        w.ue(codedWidth / 16 - 1)          // pic_width_in_mbs_minus1
        w.ue(codedHeight / 16 - 1)         // pic_height_in_map_units_minus1
        w.bit(1)                           // frame_mbs_only_flag
        w.bit(1)                           // direct_8x8_inference_flag
        w.bit(if (hasCrop) 1 else 0)       // frame_cropping_flag
        if (hasCrop) {
            w.ue(0)          // crop_left
            w.ue(cropRight)  // crop_right
            w.ue(0)          // crop_top
            w.ue(cropBottom) // crop_bottom
        }
        return w.toByteArray()
    }

    private class BitWriter {
        private val bits = ArrayList<Int>()

        fun bit(b: Int) { bits.add(b and 1) }

        fun byte(v: Int) { for (i in 7 downTo 0) bit((v ushr i) and 1) }

        fun ue(v: Int) {
            if (v == 0) { bit(1); return }
            val leading = Integer.numberOfTrailingZeros(Integer.highestOneBit(v + 1))
            repeat(leading) { bit(0) }
            bit(1)
            val suffix = v - (1 shl leading) + 1
            for (i in leading - 1 downTo 0) bit((suffix ushr i) and 1)
        }

        fun toByteArray(): ByteArray {
            while (bits.size % 8 != 0) bits.add(0)
            return ByteArray(bits.size / 8) { idx ->
                var b = 0
                for (k in 0 until 8) b = (b shl 1) or bits[idx * 8 + k]
                b.toByte()
            }
        }
    }
}
