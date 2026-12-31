package com.phairplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * RtpInterleavedTest — Unit tests for [RtpInterleaved].
 *
 * WHY: [RtpInterleaved] reads binary data from the network. It is critical that:
 * - Valid `$`-framed RTP frames are parsed correctly
 * - Non-`$` bytes are skipped without crashing (keep-alive RTSP text)
 * - Oversized frames are rejected (DoS prevention)
 * - EOF is handled cleanly
 * - RTP header is parsed correctly and presentation timestamp is computed
 *
 * HOW: We use [ByteArrayInputStream] to simulate the TCP InputStream,
 * avoiding real network sockets.
 */
class RtpInterleavedTest {

    // ─── Frame parsing ────────────────────────────────────────────────────────

    @Test
    fun `valid video RTP frame triggers onVideoNalUnit callback`() {
        val rtp = buildMinimalVideoRtpFrame(timestampRtp90k = 90000L)
        val stream = buildInterleavedStream(channel = 0, payload = rtp)

        var nalUnitReceived: ByteArray? = null
        var ptsReceived: Long = -1

        RtpInterleaved.readLoop(
            inputStream = stream,
            onVideoNalUnit = { nal, pts ->
                nalUnitReceived = nal
                ptsReceived = pts
            },
            onStreamEnded = {}
        )

        assertNotNull("NAL unit should be received", nalUnitReceived)
        // 90000 RTP ticks @ 90kHz = 1 second = 1_000_000 µs
        assertEquals(1_000_000L, ptsReceived)
    }

    @Test
    fun `non-video channel (channel 1 = RTCP) does not trigger callback`() {
        val rtp = buildMinimalVideoRtpFrame(timestampRtp90k = 0L)
        val stream = buildInterleavedStream(channel = 1, payload = rtp)  // RTCP

        var callbackInvoked = false
        RtpInterleaved.readLoop(
            inputStream = stream,
            onVideoNalUnit = { _, _ -> callbackInvoked = true },
            onStreamEnded = {}
        )

        assertTrue("RTCP channel should not trigger video callback", !callbackInvoked)
    }

    @Test
    fun `empty stream calls onStreamEnded without crash`() {
        val stream = ByteArrayInputStream(byteArrayOf())
        var streamEnded = false

        RtpInterleaved.readLoop(
            inputStream = stream,
            onVideoNalUnit = { _, _ -> },
            onStreamEnded = { streamEnded = true }
        )

        assertTrue("onStreamEnded should be called on empty stream", streamEnded)
    }

    @Test
    fun `non-dollar bytes are skipped`() {
        // Prepend some non-'$' garbage bytes before a valid frame
        val rtp = buildMinimalVideoRtpFrame(timestampRtp90k = 90000L)
        val frame = buildInterleavedFrame(channel = 0, payload = rtp)
        val garbage = byteArrayOf(0x41, 0x42, 0x43)  // "ABC" — not '$'
        val data = garbage + frame

        var nalReceived = false
        RtpInterleaved.readLoop(
            inputStream = ByteArrayInputStream(data),
            onVideoNalUnit = { _, _ -> nalReceived = true },
            onStreamEnded = {}
        )

        assertTrue("NAL unit should be received after garbage bytes", nalReceived)
    }

    @Test
    fun `RTP timestamp zero produces zero presentation time`() {
        val rtp = buildMinimalVideoRtpFrame(timestampRtp90k = 0L)
        val stream = buildInterleavedStream(channel = 0, payload = rtp)

        var ptsReceived = -1L
        RtpInterleaved.readLoop(
            inputStream = stream,
            onVideoNalUnit = { _, pts -> ptsReceived = pts },
            onStreamEnded = {}
        )

        assertEquals(0L, ptsReceived)
    }

    // ─── FU-A reassembly bounds (SEC-03) ─────────────────────────────────────

    @Test
    fun `FU-A unit that never ends is not delivered`() {
        val stream = ByteArrayInputStream(
            buildInterleavedFrame(0, buildFuaRtpFrame(start = true, end = false, dataSize = 100)) +
                buildInterleavedFrame(0, buildFuaRtpFrame(start = false, end = false, dataSize = 100))
        )
        var delivered = 0
        RtpInterleaved.readLoop(stream, { _, _ -> delivered++ }, {})
        assertEquals(0, delivered)
    }

    @Test
    fun `FU-A unit crossing the 8 MB cap is discarded`() {
        val stream = fuaStream(start = true, end = false, dataSize = FUA_FRAGMENT, count = OVERFLOW_FRAGMENTS)
        var delivered = 0
        RtpInterleaved.readLoop(stream, { _, _ -> delivered++ }, {})
        assertEquals(0, delivered)
    }

    @Test
    fun `FU-A recovery after overflow delivers the next clean unit`() {
        val frames = buildFuaList(start = true, end = false, dataSize = FUA_FRAGMENT, count = OVERFLOW_FRAGMENTS) +
            buildFuaRtpFrame(start = true, end = true, dataSize = 3, fill = 0x33)
        var delivered: ByteArray? = null
        RtpInterleaved.readLoop(streamOf(frames), { nal, _ -> delivered = nal }, {})
        assertNotNull(delivered)
        // Reconstructed NAL header (NRI 3 | type 5) + 3 payload bytes.
        assertEquals(4, delivered!!.size)
        assertEquals(0x65, delivered!![0].toInt() and 0xFF)
        assertEquals(0x33, delivered!![3].toInt() and 0xFF)
    }

    @Test
    fun `multi-fragment FU-A unit reassembles in order`() {
        val frames = listOf(
            buildFuaRtpFrame(start = true, end = false, dataSize = 4, fill = 0x11),
            buildFuaRtpFrame(start = false, end = false, dataSize = 4, fill = 0x22),
            buildFuaRtpFrame(start = false, end = true, dataSize = 4, fill = 0x33)
        )
        var delivered: ByteArray? = null
        RtpInterleaved.readLoop(streamOf(frames), { nal, _ -> delivered = nal }, {})
        assertNotNull(delivered)
        assertEquals(13, delivered!!.size)
        assertEquals(0x65, delivered!![0].toInt() and 0xFF)
        assertEquals(0x11, delivered!![1].toInt() and 0xFF)
        assertEquals(0x22, delivered!![5].toInt() and 0xFF)
        assertEquals(0x33, delivered!![9].toInt() and 0xFF)
    }

    @Test
    fun `large legitimate FU-A unit below the cap is delivered intact`() {
        val frames = buildFuaList(start = true, end = false, dataSize = FUA_FRAGMENT, count = LARGE_FRAGMENTS) +
            buildFuaRtpFrame(start = false, end = true, dataSize = 10, fill = 0x44)
        var delivered: ByteArray? = null
        RtpInterleaved.readLoop(streamOf(frames), { nal, _ -> delivered = nal }, {})
        assertNotNull(delivered)
        assertEquals(1 + LARGE_FRAGMENTS * FUA_FRAGMENT + 10, delivered!!.size)
        assertEquals(0x44, delivered!!.last().toInt() and 0xFF)
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    /** 65,000-byte FU-A fragment payload keeps each RTP frame under the 64 KB interleaved limit. */
    private val FUA_FRAGMENT = 65_000

    /** 130 fragments × 65 KB = 8.45 MB, just past the 8 MB reassembly cap. */
    private val OVERFLOW_FRAGMENTS = 130

    /** 115 fragments × 65 KB = 7.475 MB, a large but legitimate NAL unit. */
    private val LARGE_FRAGMENTS = 115

    private fun buildFuaList(
        start: Boolean,
        end: Boolean,
        dataSize: Int,
        count: Int,
        fill: Int = 0x5A
    ): List<ByteArray> = (0 until count).map { i ->
        buildFuaRtpFrame(
            start = start && i == 0,
            end = end && i == count - 1,
            dataSize = dataSize,
            fill = fill
        )
    }

    private fun fuaStream(start: Boolean, end: Boolean, dataSize: Int, count: Int): ByteArrayInputStream =
        streamOf(buildFuaList(start, end, dataSize, count))

    private fun streamOf(frames: List<ByteArray>): ByteArrayInputStream {
        val out = java.io.ByteArrayOutputStream()
        for (f in frames) out.write(buildInterleavedFrame(channel = 0, payload = f))
        return ByteArrayInputStream(out.toByteArray())
    }

    /** Builds an RTP frame carrying one FU-A fragment (RFC 6184 §5.8), NAL type 5 (IDR). */
    private fun buildFuaRtpFrame(
        start: Boolean,
        end: Boolean,
        dataSize: Int,
        fill: Int = 0x5A
    ): ByteArray {
        val header = ByteArray(12)
        header[0] = 0x80.toByte()
        header[1] = 0x60.toByte()
        header[2] = 0x00
        header[3] = 0x01
        val fuIndicator = 0x60 or 28          // NRI = 3, type = 28 (FU-A)
        var fuHeader = 5                       // original NAL type 5 (IDR)
        if (start) fuHeader = fuHeader or 0x80
        if (end) fuHeader = fuHeader or 0x40
        val data = ByteArray(dataSize) { fill.toByte() }
        return header + byteArrayOf(fuIndicator.toByte(), fuHeader.toByte()) + data
    }

    /**
     * Builds a minimal valid RTP frame (12-byte header + 4-byte dummy NAL payload).
     *
     * @param timestampRtp90k RTP timestamp in 90 kHz clock ticks.
     */
    private fun buildMinimalVideoRtpFrame(timestampRtp90k: Long): ByteArray {
        val header = ByteArray(12)
        header[0] = 0x80.toByte()  // V=2, P=0, X=0, CC=0
        header[1] = 0x60.toByte()  // M=0, PT=96
        header[2] = 0x00           // Seq high
        header[3] = 0x01           // Seq low = 1
        // Timestamp (big-endian 32-bit)
        header[4] = ((timestampRtp90k shr 24) and 0xFF).toByte()
        header[5] = ((timestampRtp90k shr 16) and 0xFF).toByte()
        header[6] = ((timestampRtp90k shr  8) and 0xFF).toByte()
        header[7] = ( timestampRtp90k         and 0xFF).toByte()
        // SSRC = 0 (bytes 8–11 already zero)
        val payload = byteArrayOf(0x65, 0x00, 0x00, 0x00)  // fake IDR NAL unit
        return header + payload
    }

    /** Wraps [payload] in an interleaved `$` frame with the given [channel]. */
    private fun buildInterleavedFrame(channel: Int, payload: ByteArray): ByteArray {
        val len = payload.size
        return byteArrayOf(
            0x24,                    // '$'
            channel.toByte(),
            (len shr 8).toByte(),    // length high byte
            (len and 0xFF).toByte()  // length low byte
        ) + payload
    }

    /** Creates a [ByteArrayInputStream] containing a single interleaved frame. */
    private fun buildInterleavedStream(channel: Int, payload: ByteArray): ByteArrayInputStream =
        ByteArrayInputStream(buildInterleavedFrame(channel, payload))
}
